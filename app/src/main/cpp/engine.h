#pragma once

#include <cstdint>
#include <functional>
#include <memory>
#include <string>

namespace tunspot {

struct EngineStats {
  uint64_t rx_bytes = 0; // read from the TUN: client upload
  uint64_t tx_bytes = 0; // written to the TUN: client download
  uint32_t tcp_sessions = 0;
  uint32_t udp_sessions = 0;
  uint32_t icmp_sessions = 0;
};

// Thread-safe. At most one engine may be running per process (lwIP state is
// global).
class TunEngine {
public:
  TunEngine();
  TunEngine(const TunEngine &) = delete;
  TunEngine &operator=(const TunEngine &) = delete;
  ~TunEngine();

  // Always takes ownership of tun_fd, even on failure. Stops the previous run,
  // if any. on_error is called at most once per start(): on the calling thread
  // if start() fails (returns false), or on the engine thread, as its last
  // action, if the running engine dies. It must not destroy the engine, and
  // called on the engine thread, start() fails and stop() is a no-op: restart
  // from another thread.
  bool start(int tun_fd, uint16_t mtu, std::string search_domain,
             std::function<void(int err_code, std::string msg)> on_error);

  // Joins the engine thread and closes tun_fd.
  void stop();

  void update_search_domain(std::string search_domain);

  // Byte counters survive stop() and are reset by start().
  EngineStats stats() const;

private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

} // namespace tunspot
