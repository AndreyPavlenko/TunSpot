#include "tcp_bridge.h"

#include <arpa/inet.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <cerrno>
#include <list>
#include <mutex>
#include <utility>
#include <vector>

#include "lwip/init.h"
#include "lwip/ip4.h"
#include "lwip/netif.h"
#include "lwip/pbuf.h"
#include "lwip/priv/tcp_priv.h"
#include "lwip/tcp.h"
#include "lwip/timeouts.h"
#include "net_utils.h"

namespace tunspot {
namespace {

constexpr size_t kReadChunk = 16 * 1024;
// tcp_write() is all-or-nothing: small pieces let it progress when the lwIP
// heap is nearly full.
constexpr size_t kWriteChunk = 4 * TCP_MSS;
constexpr size_t kMaxDnsInflight = 64;
constexpr size_t kMaxDnsBacklog = 128 * 1024;
constexpr uint16_t kMaxIdlePolls = 4 * 60 * 2; // 4 minutes of 500 ms polls

class ByteQueue {
public:
  bool empty() const { return buf_.empty(); }
  size_t size() const { return buf_.size() - off_; }
  const uint8_t *data() const { return buf_.data() + off_; }

  void append(const void *data, size_t len) {
    if (off_ > buf_.size() / 2) {
      buf_.erase(buf_.begin(), buf_.begin() + static_cast<ptrdiff_t>(off_));
      off_ = 0;
    }
    auto p = static_cast<const uint8_t *>(data);
    buf_.insert(buf_.end(), p, p + len);
  }

  void consume(size_t len) {
    off_ += len;
    if (off_ < buf_.size())
      return;
    buf_.clear();
    off_ = 0;
  }

private:
  std::vector<uint8_t> buf_;
  size_t off_ = 0;
};

bool transient() { return errno == EAGAIN || errno == EINTR; }

// Returns the number of bytes the kernel took, or -1 on a fatal error.
ssize_t send_some(int fd, const void *data, size_t len, int flags = 0) {
  const ssize_t n = ::send(fd, data, len, flags | MSG_NOSIGNAL);
  return n >= 0 ? n : transient() ? 0 : -1;
}

} // namespace

struct TcpBridge::Impl {
  struct DnsQuery {
    uint32_t token;
    uint64_t id;
  };

  // Sessions are destroyed only by destroy(), which is reached only from the
  // top-level entry points: lwIP callbacks, on_socket() and shutdown(). DNS
  // replies may arrive in the middle of those, so dns_reply() never destroys.
  struct Session final : EpollHandler {
    Session(Impl &b, tcp_pcb *p) : bridge(b), pcb(p) {}
    void on_epoll_event(int, uint32_t events) override {
      bridge.on_socket(*this, events);
    }

    bool is_dns() const { return fd < 0; }
    bool can_read() const {
      // Less than an MSS of free space implies data in flight, so on_sent() is
      // going to resume reading.
      return pcb && !connecting && !remote_eof && to_client.empty() &&
             tcp_sndbuf(pcb) >= TCP_MSS;
    }

    Impl &bridge;
    std::list<Session>::iterator self;
    tcp_pcb *pcb; // null once both FINs are exchanged: lwIP frees such PCBs
                  // without notice
    int fd = -1;
    uint32_t events = 0; // registered in epoll, 0 if not registered
    bool connecting = false;
    bool client_eof = false;
    bool remote_eof = false; // a FIN has been sent to the client
    bool write_shut = false;
    uint16_t idle_polls = 0;
    ByteQueue to_remote; // not yet tcp_recved(), so bounded by TCP_WND; DNS: an
                         // incomplete query
    ByteQueue to_client; // what lwIP had no memory for; nothing is read from fd
                         // until it is empty
    std::vector<DnsQuery> queries;
    uint32_t last_token = 0;
  };

  Impl(EpollLoop &l, TunSink &s, DnsBridge &d, uint16_t mtu)
      : loop(l), sink(s), dns(d), flat(mtu) {
    static std::once_flag once;
    std::call_once(once, lwip_init);
    sys_restart_timeouts(); // lwIP timers do not tolerate sys_now() wrapping
                            // around between two runs

    ip4_addr_t ip, mask, gw;
    ip4_addr_set_u32(&ip, htonl(kTunIpHost));
    ip4_addr_set_u32(&mask, htonl(0xFFFFFF00u));
    ip4_addr_set_zero(&gw);
    up = netif_add(&nif, &ip, &mask, &gw, this, on_netif_init, ip4_input) !=
         nullptr;
    if (!up)
      return;
    netif_set_default(&nif);
    netif_set_link_up(&nif);
    netif_set_up(&nif);

    tcp_pcb *pcb = tcp_new();
    if (!pcb)
      return;
    listener = tcp_listen(
        pcb); // deliberately not bound: port 0 makes it a wildcard one
    if (!listener) {
      tcp_close(pcb);
      return;
    }
    tcp_arg(listener, this);
    tcp_accept(listener, on_accept);
  }

  ~Impl() { shutdown(); }

  void shutdown() {
    if (!std::exchange(up, false))
      return;
    while (!sessions.empty())
      abort(sessions.front());
    // PCBs without a session: half-open or finishing on their own.
    while (tcp_active_pcbs)
      tcp_abort(tcp_active_pcbs);
    while (tcp_tw_pcbs)
      tcp_abort(tcp_tw_pcbs);
    if (listener)
      tcp_close(std::exchange(listener, nullptr));
    netif_remove(&nif);
  }

  void input(const uint8_t *pkt, size_t len) {
    if (!up || len > 0xFFFF)
      return;
    pbuf *p = pbuf_alloc(PBUF_RAW, static_cast<u16_t>(len), PBUF_POOL);
    if (!p)
      return;
    pbuf_take(p, pkt, static_cast<u16_t>(len));
    if (nif.input(p, &nif) != ERR_OK)
      pbuf_free(p);
  }

  // --- lwIP callbacks. They return ERR_ABRT if and only if the PCB has been
  // aborted.

  static err_t on_netif_init(netif *n) {
    n->name[0] = 't';
    n->name[1] = 's';
    n->mtu = static_cast<u16_t>(static_cast<Impl *>(n->state)->flat.size());
    n->output = on_output;
    return ERR_OK;
  }

  static err_t on_output(netif *n, pbuf *p, const ip4_addr_t *) {
    auto &b = *static_cast<Impl *>(n->state);
    auto pkt = static_cast<const uint8_t *>(p->payload);
    if (p->next) {
      if (p->tot_len > b.flat.size())
        return ERR_BUF;
      pbuf_copy_partial(p, b.flat.data(), p->tot_len, 0);
      pkt = b.flat.data();
    }
    return b.sink.write_packet(pkt, p->tot_len) ? ERR_OK : ERR_IF;
  }

  static err_t on_accept(void *arg, tcp_pcb *pcb, err_t err) {
    if (!pcb || err != ERR_OK)
      return ERR_VAL; // out of PCBs, nothing to accept
    auto &b = *static_cast<Impl *>(arg);
    auto &s = b.sessions.emplace_front(b, pcb);
    s.self = b.sessions.begin();
    tcp_arg(pcb, &s);
    tcp_recv(pcb, on_recv);
    tcp_sent(pcb, on_sent);
    tcp_err(pcb, on_err);
    tcp_poll(pcb, on_poll, 1);
    tcp_nagle_disable(pcb);
    ip_set_option(pcb, SOF_KEEPALIVE);

    const uint32_t dst_be = ip4_addr_get_u32(ip_2_ip4(&pcb->local_ip));
    if (dst_be == htonl(kDnsSentinelIpHost) && pcb->local_port == kDnsPort)
      return ERR_OK;
    return connect(s, dst_be, pcb->local_port) ? b.settle(s) : b.abort(s);
  }

  static err_t on_recv(void *arg, tcp_pcb *, pbuf *p, err_t) {
    auto &s = *static_cast<Session *>(arg);
    auto &b = s.bridge;
    s.idle_polls = 0;
    const bool ok = !p           ? client_fin(s)
                    : s.is_dns() ? b.dns_data(s, p)
                                 : client_data(s, p);
    if (p)
      pbuf_free(p);
    return ok ? b.settle(s) : b.abort(s);
  }

  static err_t on_sent(void *arg, tcp_pcb *, u16_t) {
    auto &s = *static_cast<Session *>(arg);
    s.idle_polls = 0;
    flush_to_client(s);
    return s.bridge.settle(s);
  }

  static err_t on_poll(void *arg, tcp_pcb *) {
    auto &s = *static_cast<Session *>(arg);
    // lwIP keepalive does not cover FIN_WAIT_2, so vanished clients have to be
    // detected here.
    if ((s.is_dns() || s.remote_eof) && ++s.idle_polls > kMaxIdlePolls)
      return s.bridge.abort(s);
    flush_to_client(s);
    return s.bridge.settle(s);
  }

  static void on_err(void *arg, err_t) {
    auto &s = *static_cast<Session *>(arg);
    s.pcb = nullptr; // already freed by lwIP
    s.bridge.destroy(s, true);
  }

  // --- Client to remote

  static bool connect(Session &s, uint32_t dst_be, uint16_t port) {
    s.fd = ::socket(AF_INET, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (s.fd < 0)
      return false;
    const int on = 1;
    setsockopt(s.fd, IPPROTO_TCP, TCP_NODELAY, &on, sizeof on);
    setsockopt(s.fd, SOL_SOCKET, SO_KEEPALIVE, &on, sizeof on);
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = dst_be;
    addr.sin_port = htons(port);
    s.connecting = true;
    return ::connect(s.fd, reinterpret_cast<const sockaddr *>(&addr),
                     sizeof addr) == 0 ||
           errno == EINPROGRESS;
  }

  static bool client_data(Session &s, const pbuf *p) {
    size_t sent = 0;
    size_t off = 0;
    if (!s.connecting && s.to_remote.empty()) {
      for (; p; p = p->next) {
        const ssize_t n =
            send_some(s.fd, p->payload, p->len, p->next ? MSG_MORE : 0);
        if (n < 0)
          return false;
        off = static_cast<size_t>(n);
        sent += off;
        if (off < p->len)
          break;
      }
    }
    for (; p; p = p->next, off = 0)
      s.to_remote.append(static_cast<const uint8_t *>(p->payload) + off,
                         p->len - off);
    open_window(s, sent);
    return true;
  }

  static bool client_fin(Session &s) {
    s.client_eof = true;
    if (s.remote_eof)
      detach(s);
    return s.is_dns() || s.connecting || flush_to_remote(s);
  }

  static bool flush_to_remote(Session &s) {
    if (!s.to_remote.empty()) {
      const ssize_t n = send_some(s.fd, s.to_remote.data(), s.to_remote.size());
      if (n < 0)
        return false;
      s.to_remote.consume(static_cast<size_t>(n));
      open_window(s, static_cast<size_t>(n));
    }
    if (s.client_eof && !s.write_shut && s.to_remote.empty()) {
      ::shutdown(s.fd, SHUT_WR);
      s.write_shut = true;
    }
    return true;
  }

  static void open_window(Session &s, size_t len) {
    if (!s.pcb)
      return;
    while (len) { // TCP_WND does not fit into u16_t
      const auto n = static_cast<u16_t>(std::min<size_t>(len, 0xFFFF));
      tcp_recved(s.pcb, n);
      len -= n;
    }
  }

  // --- Remote to client

  bool read_remote(Session &s) {
    if (!s.can_read())
      return true;
    const ssize_t n = ::recv(
        s.fd, buf.data(), std::min<size_t>(tcp_sndbuf(s.pcb), buf.size()), 0);
    if (n < 0)
      return transient();
    if (n == 0)
      return send_fin(s);
    const auto len = static_cast<size_t>(n);
    const size_t done = write_client(s.pcb, buf.data(), len);
    if (done < len)
      s.to_client.append(buf.data() + done, len - done);
    return true;
  }

  // Returns how much lwIP accepted; the rest has to be retried from on_sent()
  // or on_poll().
  static size_t write_client(tcp_pcb *pcb, const uint8_t *data, size_t len) {
    size_t done = 0;
    while (done < len) {
      const auto n = static_cast<u16_t>(
          std::min({len - done, size_t{tcp_sndbuf(pcb)}, kWriteChunk}));
      if (n == 0 ||
          tcp_write(pcb, data + done, n, TCP_WRITE_FLAG_COPY) != ERR_OK)
        break;
      done += n;
    }
    if (done)
      tcp_output(pcb);
    return done;
  }

  static void flush_to_client(Session &s) {
    if (!s.to_client.empty())
      s.to_client.consume(
          write_client(s.pcb, s.to_client.data(), s.to_client.size()));
  }

  static bool send_fin(Session &s) {
    s.remote_eof = true;
    if (tcp_shutdown(s.pcb, 0, 1) != ERR_OK)
      return false;
    if (s.client_eof)
      detach(s);
    return true;
  }

  // --- DNS over TCP

  bool dns_data(Session &s, const pbuf *p) {
    const u16_t received = p->tot_len;
    for (; p; p = p->next)
      s.to_remote.append(p->payload, p->len);
    open_window(s, received); // a 64K query plus its length prefix would not
                              // fit into TCP_WND

    while (s.to_remote.size() >= 2) {
      const uint8_t *frame = s.to_remote.data();
      const size_t len = static_cast<size_t>(frame[0] << 8 | frame[1]);
      if (len == 0)
        return false;
      if (s.to_remote.size() < 2 + len)
        break;
      if (s.queries.size() >= kMaxDnsInflight ||
          s.to_client.size() > kMaxDnsBacklog)
        return false;

      const uint32_t token = ++s.last_token;
      s.queries.push_back({token, 0});
      const uint64_t id =
          dns.handle_tcp_query(frame + 2, len, monotonic_ms(),
                               [&s, token](const uint8_t *d, size_t n) {
                                 dns_reply(s, token, d, n);
                               });
      // The query is not there anymore if it has been replied to synchronously.
      const auto q = std::ranges::find(s.queries, token, &DnsQuery::token);
      if (q != s.queries.end()) {
        if (id)
          q->id = id;
        else
          s.queries.erase(q);
      }
      s.to_remote.consume(2 + len);
    }
    return true;
  }

  static void dns_reply(Session &s, uint32_t token, const uint8_t *data,
                        size_t len) {
    std::erase_if(s.queries,
                  [token](const DnsQuery &q) { return q.token == token; });
    if (len == 0 || len > 0xFFFF)
      return;
    const uint8_t prefix[] = {static_cast<uint8_t>(len >> 8),
                              static_cast<uint8_t>(len)};
    s.to_client.append(prefix, sizeof prefix);
    s.to_client.append(data, len);
    flush_to_client(s);
  }

  // --- Lifecycle

  void on_socket(Session &s, uint32_t ev) {
    if (s.connecting) {
      int err = 0;
      socklen_t len = sizeof err;
      if (getsockopt(s.fd, SOL_SOCKET, SO_ERROR, &err, &len) != 0 || err ||
          !(ev & EPOLLOUT)) {
        abort(s);
        return;
      }
      s.connecting = false;
    }
    // EPOLLERR and EPOLLHUP need no special care: send() or recv() reports the
    // error after delivering pending data.
    const bool ok = (!(ev & ~EPOLLIN) || flush_to_remote(s)) &&
                    (!(ev & ~EPOLLOUT) || read_remote(s));
    if (ok)
      settle(s);
    else
      abort(s);
  }

  // Epilogue of every event: finishes what is complete and updates epoll
  // interest. The session may be gone afterwards.
  err_t settle(Session &s) {
    if (s.is_dns() && s.client_eof && s.queries.empty() &&
        s.to_client.empty() && !send_fin(s))
      return abort(s);
    if (!s.pcb && (s.is_dns() || s.write_shut)) {
      destroy(s, false);
      return ERR_OK;
    }
    if (!s.is_dns() && !update_events(s))
      return abort(s);
    return ERR_OK;
  }

  bool update_events(Session &s) {
    const uint32_t want =
        (s.connecting || !s.to_remote.empty() ? EPOLLOUT : 0u) |
        (s.can_read() ? EPOLLIN : 0u);
    if (want == s.events)
      return true;
    const uint32_t old = std::exchange(s.events, want);
    if (!want) {
      // An empty mask is not enough: EPOLLHUP is always reported and would make
      // the loop spin.
      loop.del(s.fd);
      return true;
    }
    return old ? loop.mod(s.fd, want, &s) : loop.add(s.fd, want, &s);
  }

  static tcp_pcb *detach(Session &s) {
    tcp_pcb *pcb = std::exchange(s.pcb, nullptr);
    tcp_arg(pcb, nullptr);
    tcp_recv(pcb, nullptr);
    tcp_sent(pcb, nullptr);
    tcp_err(pcb, nullptr);
    tcp_poll(pcb, nullptr, 0);
    return pcb;
  }

  // Resets both sides. The result is what an lwIP callback has to return.
  err_t abort(Session &s) {
    const err_t res = s.pcb ? ERR_ABRT : ERR_OK;
    if (s.pcb)
      tcp_abort(detach(s));
    destroy(s, true);
    return res;
  }

  void destroy(Session &s, bool reset) {
    for (const auto &q : s.queries)
      dns.cancel_tcp_query(q.id);
    if (s.fd >= 0) {
      loop.del(s.fd);
      if (reset) { // do not let the remote mistake an aborted upload for a
                   // complete one
        const linger l{1, 0};
        setsockopt(s.fd, SOL_SOCKET, SO_LINGER, &l, sizeof l);
      }
      ::close(s.fd);
    }
    sessions.erase(s.self);
  }

  EpollLoop &loop;
  TunSink &sink;
  DnsBridge &dns;
  netif nif{};
  tcp_pcb *listener = nullptr;
  bool up = false;
  std::list<Session> sessions;
  std::vector<uint8_t> flat; // MTU sized, linearizes chained output pbufs
  std::array<uint8_t, kReadChunk> buf;
};

TcpBridge::TcpBridge(EpollLoop &loop, TunSink &sink, DnsBridge &dns,
                     uint16_t mtu)
    : impl_(std::make_unique<Impl>(loop, sink, dns, mtu)) {}

TcpBridge::~TcpBridge() = default;

bool TcpBridge::ok() const { return impl_->listener; }

void TcpBridge::handle_packet(const uint8_t *pkt, size_t len) {
  impl_->input(pkt, len);
}

void TcpBridge::tick() { sys_check_timeouts(); }

void TcpBridge::shutdown() { impl_->shutdown(); }

uint32_t TcpBridge::active_sessions() const {
  return static_cast<uint32_t>(impl_->sessions.size());
}

} // namespace tunspot
