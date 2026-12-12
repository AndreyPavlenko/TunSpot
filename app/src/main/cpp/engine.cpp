#include "engine.h"

#include <arpa/inet.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <pthread.h>
#include <sys/eventfd.h>
#include <sys/timerfd.h>
#include <unistd.h>

#include <array>
#include <atomic>
#include <cerrno>
#include <cstring>
#include <mutex>
#include <optional>
#include <thread>
#include <utility>

#include "dns_bridge.h"
#include "epoll_loop.h"
#include "icmp_proxy.h"
#include "net_utils.h"
#include "tcp_bridge.h"
#include "udp_nat.h"

namespace tunspot {
namespace {

constexpr int kBatch = 64;
constexpr long kTickNs = 250'000'000;
constexpr uint16_t kMinMtu = 576;

using ErrorFn = std::function<void(int, std::string)>;

struct Counters {
  std::atomic<uint64_t> rx{0};
  std::atomic<uint64_t> tx{0};
  std::atomic<uint32_t> tcp{0};
  std::atomic<uint32_t> udp{0};
  std::atomic<uint32_t> icmp{0};
};

// Counters of the engine the current thread belongs to, null outside of engine
// threads.
thread_local const Counters *t_engine = nullptr;

struct Fd {
  explicit Fd(int f = -1) : fd(f) {}
  Fd(const Fd &) = delete;
  Fd &operator=(const Fd &) = delete;
  ~Fd() {
    if (fd >= 0)
      ::close(fd);
  }
  int fd;
};

uint16_t get16(const uint8_t *p) {
  return static_cast<uint16_t>(p[0] << 8 | p[1]);
}

// One start()..stop() cycle.
class Run final : public EpollHandler, public TunSink {
public:
  Run(int tun_fd, ErrorFn on_error, Counters &counters)
      : counters_(counters), on_error_(std::move(on_error)), tun_(tun_fd) {}

  ~Run() override {
    if (!thread_.joinable())
      return;
    stop_.store(true, std::memory_order_relaxed);
    eventfd_write(wake_.fd, 1);
    thread_.join();
  }

  // Returns 0 and starts the engine thread, or returns an errno value and sets
  // msg.
  int init(uint16_t mtu, std::string domain, std::string &msg) {
    const auto failed = [&msg](const char *what, int err = errno) {
      msg = describe(what, err);
      return err;
    };

    if (mtu < kMinMtu)
      return failed("mtu", EINVAL);
    const int flags = fcntl(tun_.fd, F_GETFL);
    if (flags < 0 || fcntl(tun_.fd, F_SETFL, flags | O_NONBLOCK) < 0)
      return failed("tun fcntl");
    // SELinux may deny access to a TUN created by another domain, which shows
    // only on the first read.
    ssize_t n;
    do
      n = ::read(tun_.fd, buf_.data(), buf_.size());
    while (n < 0 && errno == EINTR);
    if (n < 0 && errno != EAGAIN)
      return failed("tun read");
    if (n > 0)
      probed_ = static_cast<size_t>(n);

    if (!loop_.init())
      return failed("epoll_create1");
    wake_.fd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    if (wake_.fd < 0)
      return failed("eventfd");
    timer_.fd = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
    const itimerspec period{{0, kTickNs}, {0, kTickNs}};
    if (timer_.fd < 0 || timerfd_settime(timer_.fd, 0, &period, nullptr) < 0)
      return failed("timerfd");
    for (const int fd : {tun_.fd, wake_.fd, timer_.fd})
      if (!loop_.add(fd, EPOLLIN, this))
        return failed("epoll_ctl");

    dns_.emplace(loop_, *this);
    dns_->set_search_domain(std::move(domain));
    udp_.emplace(loop_, *this, *dns_, mtu);
    icmp_.emplace(loop_, *this);
    tcp_.emplace(loop_, *this, *dns_, mtu);
    if (!tcp_->ok())
      return failed("lwip", ENOMEM);

    thread_ = std::thread([this] { run(); });
    return 0;
  }

  void set_search_domain(std::string domain) {
    {
      std::lock_guard lock(domain_mutex_);
      domain_ = std::move(domain);
    }
    eventfd_write(wake_.fd, 1);
  }

  void on_epoll_event(int fd, uint32_t events) override {
    if (fd == tun_.fd) {
      read_tun(events);
      return;
    }
    eventfd_t count;
    eventfd_read(fd, &count); // a timerfd is read the same way
    if (fd == timer_.fd) {
      tick();
      return;
    }
    std::optional<std::string> domain;
    {
      std::lock_guard lock(domain_mutex_);
      domain.swap(domain_);
    }
    if (domain)
      dns_->set_search_domain(std::move(*domain));
  }

  bool write_packet(const uint8_t *data, size_t len) override {
    ssize_t n;
    do
      n = ::write(tun_.fd, data, len);
    while (n < 0 && errno == EINTR);
    if (n < 0)
      return false;
    counters_.tx.fetch_add(len, std::memory_order_relaxed);
    return true;
  }

private:
  static std::string describe(const char *what, int err) {
    return std::string(what) + ": " + strerror(err);
  }

  void run() {
    t_engine = &counters_;
    pthread_setname_np(pthread_self(), "tunspot");
    if (probed_)
      on_packet(probed_, monotonic_ms());
    while (!err_ && !stop_.load(std::memory_order_relaxed))
      if (loop_.poll_once(-1) < 0)
        fail("epoll_wait", errno);

    tcp_->shutdown();
    udp_->shutdown();
    icmp_->shutdown();
    dns_->shutdown();
    update_sessions();
    if (err_ && on_error_ && !stop_.load(std::memory_order_relaxed))
      on_error_(err_, describe(err_what_, err_));
  }

  void fail(const char *what, int err) {
    err_what_ = what;
    err_ = err;
  }

  void tick() {
    const uint64_t now = monotonic_ms();
    tcp_->tick();
    udp_->tick(now);
    icmp_->tick(now);
    dns_->tick(now);
    update_sessions();
  }

  void update_sessions() {
    counters_.tcp.store(tcp_->active_sessions(), std::memory_order_relaxed);
    counters_.udp.store(udp_->active_sessions(), std::memory_order_relaxed);
    counters_.icmp.store(icmp_->active_sessions(), std::memory_order_relaxed);
  }

  void read_tun(uint32_t events) {
    const uint64_t now = monotonic_ms();
    for (int i = 0; i < kBatch; ++i) {
      const ssize_t n = ::read(tun_.fd, buf_.data(), buf_.size());
      if (n > 0) {
        on_packet(static_cast<size_t>(n), now);
      } else if (n == 0) {
        return fail("tun closed", ENODEV);
      } else if (errno == EAGAIN) {
        // Nothing to read, yet epoll keeps reporting the fd: the interface is
        // gone.
        if (i == 0 && events & (EPOLLERR | EPOLLHUP))
          fail("tun closed", ENODEV);
        return;
      } else if (errno != EINTR) {
        return fail("tun read", errno);
      }
    }
  }

  void on_packet(size_t len, uint64_t now) {
    counters_.rx.fetch_add(len, std::memory_order_relaxed);
    const uint8_t *pkt = buf_.data();
    if (len < 20 || pkt[0] >> 4 != 4)
      return;
    const size_t ihl = (pkt[0] & 0x0Fu) * 4;
    const size_t total = get16(pkt + 2);
    if (ihl < 20 || total < ihl || total > len)
      return;

    const uint8_t proto = pkt[9];
    const uint16_t frag = get16(pkt + 6);
    const bool fragmented = frag & 0x3FFF; // MF or a non-zero offset
    uint32_t src_be, dst_be;
    memcpy(&src_be, pkt + 12, 4);
    memcpy(&dst_be, pkt + 16, 4);
    const uint8_t *l4 = pkt + ihl;
    const size_t l4_len = total - ihl;
    const bool has_ports = (proto == IPPROTO_TCP || proto == IPPROTO_UDP) &&
                           !fragmented && l4_len >= 4;
    const uint16_t dst_port = has_ports ? get16(l4 + 2) : 0;
    if (is_bogon_or_loop(ntohl(dst_be), proto, dst_port))
      return;

    // shortcut: fragmented UDP and ICMP is dropped, reassemble if clients turn
    // out to need it. lwIP does it for TCP.
    switch (proto) {
    case IPPROTO_TCP:
      tcp_->handle_packet(pkt, total);
      break;
    case IPPROTO_UDP: {
      if (fragmented || l4_len < 8)
        return;
      const size_t udp_len = get16(l4 + 4);
      if (udp_len < 8 || udp_len > l4_len)
        return;
      udp_->handle_packet(src_be, get16(l4), dst_be, dst_port, l4 + 8,
                          udp_len - 8, pkt, total, now);
      break;
    }
    case IPPROTO_ICMP:
      if (!fragmented && l4_len >= 8)
        icmp_->handle_packet(src_be, dst_be, l4, l4_len, now);
      break;
    default:
      break;
    }
  }

  Counters &counters_;
  const ErrorFn on_error_;
  std::atomic<bool> stop_{false};
  int err_ = 0;
  const char *err_what_ = "";
  size_t probed_ = 0; // length of a packet consumed by the startup probe

  std::mutex domain_mutex_;
  std::optional<std::string> domain_;

  // The modules below use the fds and the loop, so they are declared, and
  // therefore destroyed, in this order.
  Fd tun_;
  Fd wake_;
  Fd timer_;
  EpollLoop loop_;
  std::optional<DnsBridge> dns_;
  std::optional<UdpNat> udp_;
  std::optional<IcmpProxy> icmp_;
  std::optional<TcpBridge> tcp_;
  std::thread thread_;
  std::array<uint8_t, 0xFFFF> buf_;
};

} // namespace

struct TunEngine::Impl {
  bool on_engine_thread() const { return t_engine == &counters; }

  Counters counters;
  std::mutex mutex; // guards run; held while joining, so never take it on the
                    // engine thread
  std::unique_ptr<Run> run;
};

TunEngine::TunEngine() : impl_(std::make_unique<Impl>()) {}

TunEngine::~TunEngine() { stop(); }

bool TunEngine::start(int tun_fd, uint16_t mtu, std::string search_domain,
                      ErrorFn on_error) {
  if (impl_->on_engine_thread()) {
    const Fd closer(tun_fd);
    return false;
  }
  int err;
  std::string msg;
  {
    std::lock_guard lock(impl_->mutex);
    impl_->run.reset();
    impl_->counters.rx.store(0, std::memory_order_relaxed);
    impl_->counters.tx.store(0, std::memory_order_relaxed);
    auto run = std::make_unique<Run>(tun_fd, on_error, impl_->counters);
    err = run->init(mtu, std::move(search_domain), msg);
    if (!err)
      impl_->run = std::move(run);
  }
  if (err && on_error)
    on_error(err, std::move(msg));
  return !err;
}

void TunEngine::stop() {
  if (impl_->on_engine_thread())
    return;
  std::lock_guard lock(impl_->mutex);
  impl_->run.reset();
}

void TunEngine::update_search_domain(std::string search_domain) {
  if (impl_->on_engine_thread())
    return;
  std::lock_guard lock(impl_->mutex);
  if (impl_->run)
    impl_->run->set_search_domain(std::move(search_domain));
}

EngineStats TunEngine::stats() const {
  const auto &c = impl_->counters;
  return {c.rx.load(std::memory_order_relaxed),
          c.tx.load(std::memory_order_relaxed),
          c.tcp.load(std::memory_order_relaxed),
          c.udp.load(std::memory_order_relaxed),
          c.icmp.load(std::memory_order_relaxed)};
}

} // namespace tunspot
