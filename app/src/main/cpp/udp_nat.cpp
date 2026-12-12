#include "udp_nat.h"

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <array>
#include <cerrno>
#include <iterator>
#include <list>
#include <unordered_map>

#include "net_utils.h"

namespace tunspot {
namespace {

constexpr size_t kMaxSessions = 512;
constexpr uint64_t kIdleTimeoutMs = 60'000;
constexpr int kRecvBatch = 32;
constexpr size_t kHdrLen = 28; // IPv4 + UDP

uint64_t key_of(uint32_t src_be, uint16_t src_port) {
  return uint64_t{src_be} << 16 | src_port;
}

} // namespace

struct UdpNat::Impl {
  struct Session final : EpollHandler {
    Session(Impl &n, int f, uint32_t ip_be, uint16_t port)
        : nat(n), fd(f), src_be(ip_be), src_port(port) {}
    ~Session() override {
      nat.loop.del(fd);
      ::close(fd);
    }
    void on_epoll_event(int, uint32_t events) override {
      nat.on_socket(*this, events);
    }

    Impl &nat;
    const int fd;
    const uint32_t src_be;
    const uint16_t src_port;
    uint64_t last_active_ms = 0;
    std::list<Session>::iterator self;
  };

  Impl(EpollLoop &l, TunSink &s, DnsBridge &d, uint16_t m)
      : loop(l), sink(s), dns(d), mtu(m) {}
  ~Impl() { shutdown(); }

  void shutdown() {
    index.clear();
    sessions.clear();
  }

  void destroy(Session &s) {
    index.erase(key_of(s.src_be, s.src_port));
    sessions.erase(s.self);
  }

  void touch(Session &s) {
    s.last_active_ms = now;
    sessions.splice(sessions.end(), sessions, s.self);
  }

  // Returns null if no socket is available.
  Session *obtain(uint32_t src_be, uint16_t src_port) {
    const uint64_t key = key_of(src_be, src_port);
    if (const auto it = index.find(key); it != index.end())
      return it->second;

    if (sessions.size() >= kMaxSessions)
      destroy(sessions.front());
    const int fd =
        ::socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (fd < 0)
      return nullptr;
    Session &s = sessions.emplace_back(*this, fd, src_be, src_port);
    if (!loop.add(fd, EPOLLIN, &s)) {
      sessions.pop_back();
      return nullptr;
    }
    s.self = std::prev(sessions.end());
    index.emplace(key, &s);
    return &s;
  }

  // May destroy s.
  void on_socket(Session &s, uint32_t events) {
    bool received = false;
    for (int i = 0; i < kRecvBatch; ++i) {
      sockaddr_in peer{};
      socklen_t peer_len = sizeof(peer);
      const ssize_t n =
          ::recvfrom(s.fd, buf.data() + kHdrLen, buf.size() - kHdrLen, 0,
                     reinterpret_cast<sockaddr *>(&peer), &peer_len);
      if (n < 0) {
        if (errno == EINTR)
          continue;
        // Unconnected sockets do not report ICMP errors, so an error means the
        // socket itself is dead, e.g. aborted by Android on a network change.
        // The next outbound datagram opens a new one.
        if (errno != EAGAIN || (!received && events & (EPOLLERR | EPOLLHUP)))
          return destroy(s);
        break;
      }
      received = true;
      const size_t len = build_udp_ipv4_packet(
          buf.data(), buf.size(), peer.sin_addr.s_addr, ntohs(peer.sin_port),
          s.src_be, s.src_port, buf.data() + kHdrLen, static_cast<size_t>(n));
      if (len)
        sink.write_packet(buf.data(), len);
    }
    if (received)
      touch(s);
  }

  EpollLoop &loop;
  TunSink &sink;
  DnsBridge &dns;
  const uint16_t mtu;
  uint64_t now = 0; // the latest now_ms from the caller, at most one tick old
  std::list<Session> sessions; // least recently active first
  std::unordered_map<uint64_t, Session *> index;
  std::array<uint8_t, 0xFFFF> buf;
};

UdpNat::UdpNat(EpollLoop &loop, TunSink &sink, DnsBridge &dns, uint16_t mtu)
    : impl_(std::make_unique<Impl>(loop, sink, dns, mtu)) {}

UdpNat::~UdpNat() = default;

void UdpNat::handle_packet(uint32_t src_be, uint16_t src_port, uint32_t dst_be,
                           uint16_t dst_port, const uint8_t *payload,
                           size_t len, const uint8_t *orig_pkt, size_t orig_len,
                           uint64_t now_ms) {
  Impl &nat = *impl_;
  if (dst_be == htonl(kDnsSentinelIpHost) && dst_port == kDnsPort) {
    nat.dns.handle_udp_query(src_be, src_port, payload, len, now_ms);
    return;
  }

  nat.now = now_ms;
  Impl::Session *s = nat.obtain(src_be, src_port);
  if (!s)
    return;
  nat.touch(*s);

  sockaddr_in dst{};
  dst.sin_family = AF_INET;
  dst.sin_port = htons(dst_port);
  dst.sin_addr.s_addr = dst_be;
  if (::sendto(s->fd, payload, len, 0, reinterpret_cast<const sockaddr *>(&dst),
               sizeof(dst)) >= 0 ||
      errno != EMSGSIZE)
    return;
  const size_t n =
      build_icmp_frag_needed(nat.buf.data(), nat.buf.size(), htonl(kTunIpHost),
                             src_be, nat.mtu, orig_pkt, orig_len);
  if (n)
    nat.sink.write_packet(nat.buf.data(), n);
}

void UdpNat::tick(uint64_t now_ms) {
  Impl &nat = *impl_;
  nat.now = now_ms;
  while (!nat.sessions.empty() &&
         nat.sessions.front().last_active_ms + kIdleTimeoutMs <= now_ms)
    nat.destroy(nat.sessions.front());
}

void UdpNat::shutdown() { impl_->shutdown(); }

uint32_t UdpNat::active_sessions() const {
  return static_cast<uint32_t>(impl_->sessions.size());
}

} // namespace tunspot
