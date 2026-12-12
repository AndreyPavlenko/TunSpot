#include "icmp_proxy.h"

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

constexpr size_t kMaxSessions = 256;
constexpr uint64_t kIdleTimeoutMs = 30'000;
constexpr int kRecvBatch = 32;
constexpr size_t kIpHdrLen = 20;
constexpr size_t kIcmpHdrLen = 8;
constexpr uint8_t kEchoReply = 0;
constexpr uint8_t kEchoRequest = 8;

uint16_t get16(const uint8_t *p) {
  return static_cast<uint16_t>(p[0] << 8 | p[1]);
}

uint64_t key_of(uint32_t src_be, uint16_t icmp_id) {
  return uint64_t{src_be} << 16 | icmp_id;
}

} // namespace

struct IcmpProxy::Impl {
  struct Session final : EpollHandler {
    Session(Impl &p, int f, uint32_t ip_be, uint16_t id)
        : proxy(p), fd(f), src_be(ip_be), icmp_id(id) {}
    ~Session() override {
      proxy.loop.del(fd);
      ::close(fd);
    }
    void on_epoll_event(int, uint32_t events) override {
      proxy.on_socket(*this, events);
    }

    Impl &proxy;
    const int fd;
    const uint32_t src_be;
    const uint16_t
        icmp_id; // the client's one, the kernel uses its own on the wire
    uint64_t last_active_ms = 0;
    std::list<Session>::iterator self;
  };

  Impl(EpollLoop &l, TunSink &s) : loop(l), sink(s) {}
  ~Impl() { shutdown(); }

  void shutdown() {
    index.clear();
    sessions.clear();
  }

  void destroy(Session &s) {
    index.erase(key_of(s.src_be, s.icmp_id));
    sessions.erase(s.self);
  }

  void touch(Session &s) {
    s.last_active_ms = now;
    sessions.splice(sessions.end(), sessions, s.self);
  }

  // Returns null if no socket is available, e.g. net.ipv4.ping_group_range does
  // not include this process.
  Session *obtain(uint32_t src_be, uint16_t icmp_id) {
    const uint64_t key = key_of(src_be, icmp_id);
    if (const auto it = index.find(key); it != index.end())
      return it->second;

    if (sessions.size() >= kMaxSessions)
      destroy(sessions.front());
    const int fd = ::socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC,
                            IPPROTO_ICMP);
    if (fd < 0)
      return nullptr;
    Session &s = sessions.emplace_back(*this, fd, src_be, icmp_id);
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
    // The ICMP header is received where the built packet has it, so the payload
    // is already in place.
    uint8_t *const icmp = buf.data() + kIpHdrLen;
    bool received = false;
    for (int i = 0; i < kRecvBatch; ++i) {
      sockaddr_in peer{};
      socklen_t peer_len = sizeof(peer);
      const ssize_t n =
          ::recvfrom(s.fd, icmp, buf.size() - kIpHdrLen, 0,
                     reinterpret_cast<sockaddr *>(&peer), &peer_len);
      if (n < 0) {
        if (errno == EINTR)
          continue;
        // Unconnected sockets do not report ICMP errors, so an error means the
        // socket itself is dead. The next echo request opens a new one.
        if (errno != EAGAIN || (!received && events & (EPOLLERR | EPOLLHUP)))
          return destroy(s);
        break;
      }
      received = true;
      const auto icmp_len = static_cast<size_t>(n);
      if (icmp_len < kIcmpHdrLen || icmp[0] != kEchoReply)
        continue;
      const size_t len = build_icmp_echo_reply(
          buf.data(), buf.size(), peer.sin_addr.s_addr, s.src_be, s.icmp_id,
          get16(icmp + 6), icmp + kIcmpHdrLen, icmp_len - kIcmpHdrLen);
      if (len)
        sink.write_packet(buf.data(), len);
    }
    if (received)
      touch(s);
  }

  EpollLoop &loop;
  TunSink &sink;
  uint64_t now = 0; // the latest now_ms from the caller, at most one tick old
  std::list<Session> sessions; // least recently active first
  std::unordered_map<uint64_t, Session *> index;
  std::array<uint8_t, 0xFFFF> buf;
};

IcmpProxy::IcmpProxy(EpollLoop &loop, TunSink &sink)
    : impl_(std::make_unique<Impl>(loop, sink)) {}

IcmpProxy::~IcmpProxy() = default;

void IcmpProxy::handle_packet(uint32_t src_be, uint32_t dst_be,
                              const uint8_t *icmp_pkt, size_t icmp_len,
                              uint64_t now_ms) {
  if (icmp_len < kIcmpHdrLen || icmp_pkt[0] != kEchoRequest || icmp_pkt[1] != 0)
    return;

  Impl &proxy = *impl_;
  proxy.now = now_ms;
  Impl::Session *s = proxy.obtain(src_be, get16(icmp_pkt + 4));
  if (!s)
    return;
  proxy.touch(*s);

  sockaddr_in dst{};
  dst.sin_family = AF_INET;
  dst.sin_addr.s_addr = dst_be;
  // The kernel replaces the id and the checksum. A failure is a lost ping.
  ::sendto(s->fd, icmp_pkt, icmp_len, 0,
           reinterpret_cast<const sockaddr *>(&dst), sizeof(dst));
}

void IcmpProxy::tick(uint64_t now_ms) {
  Impl &proxy = *impl_;
  proxy.now = now_ms;
  while (!proxy.sessions.empty() &&
         proxy.sessions.front().last_active_ms + kIdleTimeoutMs <= now_ms)
    proxy.destroy(proxy.sessions.front());
}

void IcmpProxy::shutdown() { impl_->shutdown(); }

uint32_t IcmpProxy::active_sessions() const {
  return static_cast<uint32_t>(impl_->sessions.size());
}

} // namespace tunspot
