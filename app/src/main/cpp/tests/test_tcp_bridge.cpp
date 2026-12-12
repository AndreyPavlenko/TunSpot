// Drives TunEngine with a minimal TCP client over a socketpair that stands in
// for the TUN device.

#include <arpa/inet.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cstring>
#include <span>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#include "check.h"
#include "engine.h"
#include "net_utils.h"

using namespace tunspot;

namespace {

constexpr int kSkipped = 77; // SKIP_RETURN_CODE in CMakeLists.txt
constexpr uint16_t kMtu = 1280;
constexpr uint16_t kMss = kMtu - 40;
constexpr uint16_t kWindow = 0xFFFF;
constexpr uint64_t kIdleMs = 5'000;

constexpr uint8_t kFin = 1, kSyn = 2, kRst = 4, kAck = 16;

uint16_t get16(const uint8_t *p) {
  return static_cast<uint16_t>(p[0] << 8 | p[1]);
}
uint32_t get32(const uint8_t *p) {
  return uint32_t{get16(p)} << 16 | get16(p + 2);
}
void put16(uint8_t *p, uint16_t v) {
  p[0] = static_cast<uint8_t>(v >> 8);
  p[1] = static_cast<uint8_t>(v);
}
void put32(uint8_t *p, uint32_t v) {
  put16(p, static_cast<uint16_t>(v >> 16));
  put16(p + 2, static_cast<uint16_t>(v));
}

struct Fd {
  explicit Fd(int f) : fd(f) {}
  Fd(const Fd &) = delete;
  Fd &operator=(const Fd &) = delete;
  ~Fd() { ::close(fd); }
  const int fd;
};

// An address of this host that the engine does not drop, or 0.
uint32_t local_ip_be() {
  ifaddrs *list = nullptr;
  if (getifaddrs(&list) != 0)
    return 0;
  uint32_t res = 0;
  for (const ifaddrs *i = list; i && !res; i = i->ifa_next) {
    if (!i->ifa_addr || i->ifa_addr->sa_family != AF_INET ||
        !(i->ifa_flags & IFF_UP))
      continue;
    const uint32_t ip =
        reinterpret_cast<const sockaddr_in *>(i->ifa_addr)->sin_addr.s_addr;
    if (!is_bogon_or_loop(ntohl(ip), IPPROTO_TCP, 0))
      res = ip;
  }
  freeifaddrs(list);
  return res;
}

// More than the kernel, the engine and the echo server can buffer together.
size_t unbufferable_size() {
  size_t max_sndbuf =
      4 * 1024 *
      1024; // the usual default; the engine's sockets grow up to this limit
  if (FILE *f = std::fopen("/proc/sys/net/ipv4/tcp_wmem", "re")) {
    if (std::fscanf(f, "%*u %*u %zu", &max_sndbuf) != 1)
      std::perror("tcp_wmem");
    std::fclose(f);
  }
  return 2 * max_sndbuf + 1024 * 1024;
}

// A TCP socket bound to a free port. Until it listens, connections to the port
// are refused.
struct BoundSocket : Fd {
  explicit BoundSocket(uint32_t ip_be)
      : Fd(::socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0)) {
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = ip_be;
    socklen_t len = sizeof addr;
    CHECK(::bind(fd, reinterpret_cast<const sockaddr *>(&addr), len) == 0);
    CHECK(::getsockname(fd, reinterpret_cast<sockaddr *>(&addr), &len) == 0);
    port = ntohs(addr.sin_port);
  }
  uint16_t port = 0;
};

// Serves one connection at a time. Echoes until EOF, then closes.
class EchoServer {
public:
  explicit EchoServer(uint32_t ip_be) : listener_(ip_be) {
    // Accepted sockets inherit the sizes. Small buffers make the backpressure
    // reach the client sooner.
    const int size = 16 * 1024;
    setsockopt(listener_.fd, SOL_SOCKET, SO_RCVBUF, &size, sizeof size);
    setsockopt(listener_.fd, SOL_SOCKET, SO_SNDBUF, &size, sizeof size);
    CHECK(::listen(listener_.fd, 4) == 0);
    thread_ = std::thread([this] { run(); });
  }
  ~EchoServer() {
    ::shutdown(listener_.fd, SHUT_RDWR);
    thread_.join();
  }
  uint16_t port() const { return listener_.port; }

private:
  void run() {
    char buf[8 * 1024];
    for (int fd; (fd = ::accept(listener_.fd, nullptr, nullptr)) >= 0;) {
      const Fd conn(fd);
      for (ssize_t n; (n = ::recv(fd, buf, sizeof buf, 0)) > 0;)
        if (::send(fd, buf, static_cast<size_t>(n), MSG_NOSIGNAL) != n)
          break; // blocking: all or an error
    }
  }

  BoundSocket listener_;
  std::thread thread_;
};

// The socketpair neither loses nor reorders packets, so the client never
// retransmits and treats gaps as failures.
class Client {
public:
  Client(int tun, uint32_t dst_be, uint16_t dst_port)
      : tun_(tun), dst_be_(dst_be), dst_port_(dst_port) {
    static uint16_t next_port = 40'000;
    port_ = next_port++;
  }

  // Returns with the handshake completed. `window` is what is advertised from
  // then on.
  bool connect(uint16_t window = kWindow) {
    const uint8_t options[] = {2, 4, kMss >> 8, kMss & 0xFF,
                               3, 3, 0,         1}; // MSS, window scale 0, NOP
    emit(kSyn, {}, options);
    ++snd_nxt_;
    window_ = window;
    return run_until([this] { return established_; });
  }

  void send(std::span<const uint8_t> data) {
    tx_.insert(tx_.end(), data.begin(), data.end());
  }
  void close() { closing_ = true; }
  void open_window() {
    window_ = kWindow;
    emit(kAck);
  }

  // Runs the connection until pred() is true. Gives up, returning false, after
  // idle_ms without progress.
  template <class Pred> bool run_until(Pred pred, uint64_t idle_ms = kIdleMs) {
    uint64_t deadline = monotonic_ms() + idle_ms;
    while (!pred()) {
      const uint32_t before[] = {snd_una_, snd_nxt_, rcv_nxt_};
      const bool sent = output();
      const uint64_t now = monotonic_ms();
      if (now >= deadline)
        return false;
      pollfd p{tun_, POLLIN, 0};
      if (::poll(&p, 1, sent ? 0 : static_cast<int>(deadline - now)) > 0)
        input();
      const uint32_t after[] = {snd_una_, snd_nxt_, rcv_nxt_};
      if (!std::ranges::equal(before, after))
        deadline = monotonic_ms() + idle_ms;
    }
    return true;
  }

  const std::vector<uint8_t> &received() const { return rx_; }
  size_t unsent() const { return tx_.size() - tx_off_; }
  bool all_acked() const { return snd_una_ == snd_nxt_; }
  bool got_fin() const { return got_fin_; }
  bool got_rst() const { return got_rst_; }

private:
  void emit(uint8_t flags, std::span<const uint8_t> data = {},
            std::span<const uint8_t> options = {}) {
    uint8_t pkt[kMtu] = {};
    const size_t tcp_hdr = 20 + options.size();
    const size_t tcp_len = tcp_hdr + data.size();
    pkt[0] = 0x45;
    put16(pkt + 2, static_cast<uint16_t>(20 + tcp_len));
    pkt[8] = 64;
    pkt[9] = IPPROTO_TCP;
    memcpy(pkt + 12, &kSrcBe, 4);
    memcpy(pkt + 16, &dst_be_, 4);
    put16(pkt + 10, ip4_checksum(pkt, 20));

    uint8_t *tcp = pkt + 20;
    put16(tcp, port_);
    put16(tcp + 2, dst_port_);
    put32(tcp + 4, snd_nxt_);
    put32(tcp + 8, flags & kAck ? rcv_nxt_ : 0);
    tcp[12] = static_cast<uint8_t>(tcp_hdr / 4 << 4);
    tcp[13] = flags;
    put16(tcp + 14, window_);
    std::ranges::copy(options, tcp + 20);
    std::ranges::copy(data, tcp + tcp_hdr);
    put16(tcp + 16,
          transport_checksum(kSrcBe, dst_be_, IPPROTO_TCP, tcp, tcp_len));
    CHECK(::write(tun_, pkt, 20 + tcp_len) ==
          static_cast<ssize_t>(20 + tcp_len));
  }

  // Sends at most one segment, so that the incoming queue is drained in
  // between.
  bool output() {
    if (!established_ || got_rst_ || fin_sent_)
      return false;
    const uint32_t in_flight = snd_nxt_ - snd_una_;
    const size_t n = std::min<size_t>(
        {unsent(), kMss, snd_wnd_ > in_flight ? snd_wnd_ - in_flight : 0});
    const bool fin = closing_ && n == unsent();
    if (!n && !fin)
      return false;
    emit(fin ? kAck | kFin : kAck, std::span(tx_).subspan(tx_off_, n));
    tx_off_ += n;
    snd_nxt_ += static_cast<uint32_t>(n) + fin;
    fin_sent_ = fin;
    return true;
  }

  void input() {
    uint8_t pkt[2 * kMtu];
    const ssize_t len = ::read(tun_, pkt, sizeof pkt);
    const bool valid = len >= 40 && len <= kMtu && pkt[0] == 0x45 &&
                       get16(pkt + 2) == len && pkt[9] == IPPROTO_TCP &&
                       ip4_checksum(pkt, 20) == 0;
    CHECK(valid);
    if (!valid)
      return;

    const uint8_t *tcp = pkt + 20;
    const size_t tcp_len = static_cast<size_t>(len) - 20;
    if (get16(tcp + 2) != port_)
      return; // a leftover of the previous connection
    CHECK(memcmp(pkt + 12, &dst_be_, 4) == 0 &&
          memcmp(pkt + 16, &kSrcBe, 4) == 0 && get16(tcp) == dst_port_);
    CHECK(transport_checksum(dst_be_, kSrcBe, IPPROTO_TCP, tcp, tcp_len) == 0);

    const size_t hdr = tcp[12] >> 4 << 2;
    const bool hdr_ok = hdr >= 20 && hdr <= tcp_len;
    CHECK(hdr_ok);
    if (hdr_ok)
      on_segment(tcp, hdr, {tcp + hdr, tcp_len - hdr});
  }

  void on_segment(const uint8_t *tcp, size_t hdr,
                  std::span<const uint8_t> data) {
    const uint32_t seq = get32(tcp + 4);
    const uint32_t ack = get32(tcp + 8);
    const uint8_t flags = tcp[13];
    if (flags & kRst) {
      CHECK(!established_ ||
            seq == rcv_nxt_); // or a real client would ignore it
      got_rst_ = true;
      return;
    }
    CHECK(flags & kAck);
    CHECK(ack - snd_una_ <= snd_nxt_ - snd_una_);
    snd_una_ = ack;

    if (flags & kSyn) {
      if (!established_) {
        rcv_nxt_ = seq + 1;
        snd_wnd_ = get16(tcp + 14); // never scaled in a SYN
        snd_scale_ = window_scale({tcp + 20, hdr - 20});
        established_ = true;
      }
      emit(kAck);
      return;
    }
    snd_wnd_ = uint32_t{get16(tcp + 14)} << snd_scale_;

    const bool fin = flags & kFin;
    if (data.empty() && !fin)
      return;
    const uint32_t seen = rcv_nxt_ - seq; // not 0 if it is a retransmission
    const bool in_order = static_cast<int32_t>(seen) >= 0;
    CHECK(in_order);
    // With a closed window only probes may arrive, and their data is dropped.
    if (!window_)
      CHECK(data.size() <= 1);
    if (in_order && window_ && seen < data.size() + fin) {
      if (seen < data.size())
        rx_.insert(rx_.end(), data.begin() + seen, data.end());
      rcv_nxt_ = seq + static_cast<uint32_t>(data.size()) + fin;
      got_fin_ |= fin;
    }
    emit(kAck);
  }

  static uint8_t window_scale(std::span<const uint8_t> options) {
    while (options.size() >= 3 && options[0] != 0) {
      if (options[0] == 3)
        return options[2];
      options = options.subspan(
          options[0] == 1 ? 1
                          : std::clamp<size_t>(options[1], 2, options.size()));
    }
    return 0;
  }

  static inline const uint32_t kSrcBe = inet_addr("10.111.0.5");

  const int tun_;
  const uint32_t dst_be_;
  const uint16_t dst_port_;
  uint16_t port_;
  uint32_t snd_una_ =
      0xFFFFFF00; // sequence numbers wrap around early in every test
  uint32_t snd_nxt_ = snd_una_;
  uint32_t snd_wnd_ = 0;
  uint8_t snd_scale_ = 0;
  uint32_t rcv_nxt_ = 0;
  uint16_t window_ = kWindow;
  std::vector<uint8_t> tx_;
  size_t tx_off_ = 0;
  std::vector<uint8_t> rx_;
  bool established_ = false;
  bool closing_ = false;
  bool fin_sent_ = false;
  bool got_fin_ = false;
  bool got_rst_ = false;
};

struct Env {
  TunEngine &engine;
  int tun;
  uint32_t ip_be;

  // The engine publishes the counter every 250 ms.
  bool wait_sessions(uint32_t n) const {
    const uint64_t deadline = monotonic_ms() + kIdleMs;
    while (engine.stats().tcp_sessions != n) {
      if (monotonic_ms() >= deadline)
        return false;
      std::this_thread::sleep_for(std::chrono::milliseconds(10));
    }
    return true;
  }
};

void finish(const Env &env, Client &c) {
  c.close();
  CHECK(c.run_until([&] { return c.got_fin() && c.all_acked(); }));
  CHECK(!c.got_rst());
  CHECK(env.wait_sessions(0));
}

void test_echo(const Env &env, uint16_t port) {
  const auto text = [](std::string_view s) {
    return std::vector<uint8_t>(s.begin(), s.end());
  };
  Client c(env.tun, env.ip_be, port);
  CHECK(c.connect());
  c.send(text("hello"));
  CHECK(c.run_until([&] { return c.received().size() >= 5; }));
  CHECK(c.received() == text("hello"));
  CHECK(!c.got_fin());
  CHECK(env.wait_sessions(1));

  c.send(text(", world")); // goes along with the FIN, so the reply needs the
                           // other half to stay open
  finish(env, c);
  CHECK(c.received() == text("hello, world"));
}

void test_transfer(const Env &env, uint16_t port, size_t size,
                   bool stalled_reader) {
  std::vector<uint8_t> data(size);
  uint32_t x = 1;
  for (auto &b : data)
    b = static_cast<uint8_t>((x = x * 1'664'525 + 1'013'904'223) >> 24);

  Client c(env.tun, env.ip_be, port);
  CHECK(c.connect(stalled_reader ? 0 : kWindow));
  c.send(data);
  if (stalled_reader) {
    // The client does not read, so the engine has to stop the client once all
    // buffers on the way are full.
    CHECK(!c.run_until([&] { return c.unsent() == 0; }, 700));
    CHECK(c.received().empty());
    c.open_window();
  }
  CHECK(c.run_until([&] { return c.received().size() >= size; }));
  finish(env, c);
  CHECK(c.received() == data);
}

void test_refused(const Env &env) {
  const BoundSocket closed(env.ip_be);
  Client c(env.tun, env.ip_be, closed.port);
  CHECK(c.connect()); // the engine accepts first and connects afterwards
  CHECK(c.run_until([&] { return c.got_rst(); }));
  CHECK(!c.got_fin());
  CHECK(env.wait_sessions(0));
}

} // namespace

int main() {
  const uint32_t ip_be = local_ip_be();
  if (!ip_be) {
    std::fprintf(stderr, "skipped: no usable non-loopback IPv4 address\n");
    return kSkipped;
  }
  int sv[2];
  if (socketpair(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0, sv) != 0) {
    std::perror("socketpair");
    return 1;
  }
  const Fd tun(sv[1]);
  // O_NONBLOCK is set by the engine on its own end only. A write stuck for that
  // long fails the test.
  const timeval timeout{5, 0};
  setsockopt(tun.fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof timeout);

  EchoServer server(ip_be);
  TunEngine engine;
  const bool started = engine.start(sv[0], kMtu, "", [](int, std::string msg) {
    ++g_failures;
    std::fprintf(stderr, "engine error: %s\n", msg.c_str());
  });
  CHECK(started);
  if (!started)
    return 1;

  const Env env{engine, tun.fd, ip_be};
  test_echo(env, server.port());
  test_transfer(env, server.port(), 256 * 1024, false);
  test_transfer(env, server.port(), unbufferable_size(), true);
  test_refused(env);
  engine.stop();
  return test_result();
}
