#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>

#include "dns_bridge.h"
#include "epoll_loop.h"

namespace tunspot {

// All methods must be called on the EpollLoop thread. The destructor implies
// shutdown().
class UdpNat {
public:
  UdpNat(EpollLoop &loop, TunSink &sink, DnsBridge &dns, uint16_t mtu);
  ~UdpNat();

  // Receives every valid, unfragmented, non-bogon UDP datagram, including those
  // to kDnsSentinelIpHost:kDnsPort, which belong to
  // DnsBridge::handle_udp_query(). orig_pkt is the whole IPv4 packet that
  // contains payload.
  void handle_packet(uint32_t src_be, uint16_t src_port, uint32_t dst_be,
                     uint16_t dst_port, const uint8_t *payload, size_t len,
                     const uint8_t *orig_pkt, size_t orig_len, uint64_t now_ms);

  void tick(uint64_t now_ms);

  // Closes all sockets. Idempotent.
  void shutdown();

  uint32_t active_sessions() const;

private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

} // namespace tunspot
