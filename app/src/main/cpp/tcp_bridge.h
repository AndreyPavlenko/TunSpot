#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>

#include "dns_bridge.h"
#include "epoll_loop.h"

namespace tunspot {

// Terminates client TCP connections in lwIP and relays them over kernel
// sockets. lwIP state is global: at most one instance may exist at a time, and
// all methods must be called on one thread at a time (the EpollLoop thread
// while the loop is running). The destructor implies shutdown().
class TcpBridge {
public:
  TcpBridge(EpollLoop &loop, TunSink &sink, DnsBridge &dns, uint16_t mtu);
  ~TcpBridge();

  // False if the lwIP interface or listener could not be created.
  bool ok() const;

  // pkt is a whole IPv4 packet carrying TCP.
  void handle_packet(const uint8_t *pkt, size_t len);

  // Drives lwIP timers (sys_check_timeouts()); call at least every 250 ms.
  void tick();

  // Resets all connections on both sides and releases all lwIP resources.
  // Idempotent.
  void shutdown();

  uint32_t active_sessions() const;

private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

} // namespace tunspot
