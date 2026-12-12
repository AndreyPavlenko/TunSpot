#pragma once

#include <cstddef>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <string_view>
#include <vector>

#include "epoll_loop.h"

namespace tunspot {

struct DnsRewriteResult {
  bool rewritten = false;
  std::string orig_qname;
  std::string full_qname;
  std::vector<uint8_t> query;
};

// pkt/resp are bare DNS messages (no IP/UDP headers, no TCP length prefix).
DnsRewriteResult
maybe_rewrite_single_label_query(const uint8_t *pkt, size_t len,
                                 std::string_view search_domain);
std::vector<uint8_t> rewrite_response_qname(const uint8_t *resp, size_t len,
                                            std::string_view orig_qname,
                                            std::string_view full_qname);

// All methods must be called on the EpollLoop thread. The destructor implies
// shutdown().
class DnsBridge {
public:
  DnsBridge(EpollLoop &loop, TunSink &sink);
  ~DnsBridge();

  void set_search_domain(std::string domain);

  // The reply goes to TunSink as a UDP packet from kDnsSentinelIpHost:kDnsPort
  // to src_be:src_port.
  void handle_udp_query(uint32_t src_be, uint16_t src_port,
                        const uint8_t *payload, size_t len, uint64_t now_ms);

  // dns_msg and data carry no TCP length prefix.
  using TcpReplyFn = std::function<void(const uint8_t *data, size_t len)>;

  // reply_cb is called at most once; calling it before this method returns is
  // allowed. If the query fails or times out, it should be called with
  // (nullptr, 0). reply_cb never calls back into DnsBridge. Returns the id for
  // cancel_tcp_query(), or 0 if nothing is pending (already replied or failed).
  uint64_t handle_tcp_query(const uint8_t *dns_msg, size_t len, uint64_t now_ms,
                            TcpReplyFn reply_cb);

  // reply_cb must not be called after this returns. Unknown, completed and 0
  // ids are ignored.
  void cancel_tcp_query(uint64_t req_id);

  void tick(uint64_t now_ms);

  // Closes all sockets and drops pending queries without calling their
  // reply_cb. Idempotent.
  void shutdown();

private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};

} // namespace tunspot
