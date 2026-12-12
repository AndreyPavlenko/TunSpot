#pragma once

#include <sys/epoll.h>
#include <unistd.h>

#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <span>
#include <vector>

namespace tunspot {

struct EpollHandler {
  virtual void on_epoll_event(int fd, uint32_t events) = 0;
  virtual ~EpollHandler() = default;
};

struct TunSink {
  // Writes one raw IPv4 packet towards the client. False if the packet was
  // dropped.
  virtual bool write_packet(const uint8_t *data, size_t len) = 0;
  virtual ~TunSink() = default;
};

// Level-triggered, single-threaded. Handlers may add/mod/del any fd and destroy
// any handler (themselves included) while being dispatched, provided del(fd) is
// called before the fd is closed and before its handler is destroyed.
class EpollLoop {
public:
  EpollLoop() = default;
  EpollLoop(const EpollLoop &) = delete;
  EpollLoop &operator=(const EpollLoop &) = delete;
  ~EpollLoop() { close(); }

  bool init() {
    close();
    ep_ = epoll_create1(EPOLL_CLOEXEC);
    return ep_ >= 0;
  }

  void close() {
    if (ep_ >= 0)
      ::close(ep_);
    ep_ = -1;
    slots_.clear();
  }

  bool add(int fd, uint32_t events, EpollHandler *h) {
    if (fd < 0 || !ctl(EPOLL_CTL_ADD, fd, events, ++gen_))
      return false;
    if (static_cast<size_t>(fd) >= slots_.size())
      slots_.resize(static_cast<size_t>(fd) + 1);
    slots_[fd] = {h, gen_};
    return true;
  }

  bool mod(int fd, uint32_t events, EpollHandler *h) {
    if (!registered(fd) || !ctl(EPOLL_CTL_MOD, fd, events, slots_[fd].gen))
      return false;
    slots_[fd].handler = h;
    return true;
  }

  void del(int fd) {
    if (!registered(fd))
      return;
    ctl(EPOLL_CTL_DEL, fd, 0, 0);
    slots_[fd].handler = nullptr;
  }

  // Returns the number of events received, or -1 (errno set) if epoll_wait()
  // failed.
  int poll_once(int timeout_ms) {
    epoll_event evs[64];
    const int n =
        epoll_wait(ep_, evs, static_cast<int>(std::size(evs)), timeout_ms);
    if (n < 0)
      return errno == EINTR ? 0 : -1;
    for (const auto &ev : std::span(evs, static_cast<size_t>(n))) {
      const int fd = static_cast<int>(static_cast<uint32_t>(ev.data.u64));
      if (registered(fd) && slots_[fd].gen == ev.data.u64 >> 32)
        slots_[fd].handler->on_epoll_event(fd, ev.events);
    }
    return n;
  }

private:
  // The generation tells a stale event of a closed fd from one of a new fd that
  // reused its number in the same batch.
  struct Slot {
    EpollHandler *handler = nullptr;
    uint32_t gen = 0;
  };

  bool registered(int fd) const {
    return fd >= 0 && static_cast<size_t>(fd) < slots_.size() &&
           slots_[fd].handler;
  }

  bool ctl(int op, int fd, uint32_t events, uint32_t gen) const {
    epoll_event ev{};
    ev.events = events;
    ev.data.u64 = uint64_t{gen} << 32 | static_cast<uint32_t>(fd);
    return epoll_ctl(ep_, op, fd, &ev) == 0;
  }

  int ep_ = -1;
  uint32_t gen_ = 0;
  std::vector<Slot> slots_; // indexed by fd
};

} // namespace tunspot
