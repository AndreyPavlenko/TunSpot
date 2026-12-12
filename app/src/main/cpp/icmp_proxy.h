#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>

#include "epoll_loop.h"

namespace tunspot {

// All methods must be called on the EpollLoop thread. The destructor implies
// shutdown().
class IcmpProxy {
public:
  IcmpProxy(EpollLoop &loop, TunSink &sink);
  ~IcmpProxy();

  // icmp_pkt is an unfragmented ICMP message of any type, starting at the ICMP
  // header; icmp_len >= 8.
  void handle_packet(uint32_t src_be, uint32_t dst_be, const uint8_t *icmp_pkt,
                     size_t icmp_len, uint64_t now_ms);

  void tick(uint64_t now_ms);

  // Closes all sockets. Idempotent.
  void shutdown();

  uint32_t active_sessions() const;

private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

} // namespace tunspot
