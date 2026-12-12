#include "net_utils.h"

#include <arpa/inet.h>
#include <netinet/in.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>

namespace tunspot {
namespace {

constexpr size_t kIpHdrLen = 20;
constexpr size_t kL4HdrLen = 8; // UDP and ICMP
constexpr size_t kHdrLen = kIpHdrLen + kL4HdrLen;
constexpr size_t kMaxPacket = 0xFFFF;
constexpr size_t kMaxIcmpError = 576; // RFC 1812, 4.3.2.3

void put16(uint8_t *p, uint16_t v) {
  p[0] = static_cast<uint8_t>(v >> 8);
  p[1] = static_cast<uint8_t>(v);
}

// Sums native-order words: the one's complement sum is byte order independent
// up to a final swap (RFC 1071).
uint64_t sum(const void *data, size_t len, uint64_t acc = 0) {
  auto p = static_cast<const uint8_t *>(data);
  for (; len >= 4; p += 4, len -= 4) {
    uint32_t w;
    memcpy(&w, p, 4);
    acc += w;
  }
  if (len) {
    uint32_t w = 0;
    memcpy(&w, p, len);
    acc += w;
  }
  return acc;
}

uint16_t finish(uint64_t acc) {
  while (acc >> 16)
    acc = (acc & 0xFFFF) + (acc >> 16);
  return ntohs(static_cast<uint16_t>(~acc));
}

// Fills in the IPv4 header for a kHdrLen + payload_len packet and moves the
// payload in place. Returns the total length, or 0 if it does not fit.
size_t begin_packet(uint8_t *out, size_t cap, uint32_t src_be, uint32_t dst_be,
                    uint8_t proto, const uint8_t *payload, size_t payload_len) {
  if (payload_len > kMaxPacket - kHdrLen || cap < kHdrLen + payload_len)
    return 0;
  // DF is left clear so that the kernel can fragment large datagrams towards
  // the client, hence the unique id.
  static std::atomic<uint16_t> next_id{0};
  const size_t total = kHdrLen + payload_len;
  if (payload_len)
    memmove(out + kHdrLen, payload, payload_len);
  out[0] = 0x45;
  out[1] = 0;
  put16(out + 2, static_cast<uint16_t>(total));
  put16(out + 4, next_id.fetch_add(1, std::memory_order_relaxed));
  put16(out + 6, 0);
  out[8] = 64;
  out[9] = proto;
  put16(out + 10, 0);
  memcpy(out + 12, &src_be, 4);
  memcpy(out + 16, &dst_be, 4);
  put16(out + 10, ip4_checksum(out, kIpHdrLen));
  return total;
}

size_t build_icmp(uint8_t *out, size_t cap, uint32_t src_be, uint32_t dst_be,
                  uint8_t type, uint8_t code, uint16_t word1, uint16_t word2,
                  const uint8_t *payload, size_t payload_len) {
  const size_t total = begin_packet(out, cap, src_be, dst_be, IPPROTO_ICMP,
                                    payload, payload_len);
  if (!total)
    return 0;
  uint8_t *icmp = out + kIpHdrLen;
  icmp[0] = type;
  icmp[1] = code;
  put16(icmp + 2, 0);
  put16(icmp + 4, word1);
  put16(icmp + 6, word2);
  put16(icmp + 2, inet_checksum(icmp, total - kIpHdrLen));
  return total;
}

} // namespace

uint16_t inet_checksum(const void *data, size_t len) {
  return finish(sum(data, len));
}

uint16_t ip4_checksum(const uint8_t *hdr, size_t hdr_len) {
  return inet_checksum(hdr, hdr_len);
}

uint16_t transport_checksum(uint32_t src_be, uint32_t dst_be, uint8_t proto,
                            const uint8_t *payload, size_t len) {
  const uint64_t pseudo = uint64_t{src_be} + dst_be + htons(proto) +
                          htons(static_cast<uint16_t>(len));
  return finish(sum(payload, len, pseudo));
}

bool is_bogon_or_loop(uint32_t dst_host, uint8_t proto, uint16_t dst_port) {
  const uint32_t net8 = dst_host >> 24;
  if (net8 == 0 || net8 == 127 || net8 >= 224 || dst_host >> 16 == 0xA9FE)
    return true;
  if (dst_host >> 8 != kTunIpHost >> 8)
    return false;
  return dst_host != kDnsSentinelIpHost || dst_port != kDnsPort ||
         (proto != IPPROTO_TCP && proto != IPPROTO_UDP);
}

size_t build_icmp_frag_needed(uint8_t *out, size_t cap, uint32_t src_be,
                              uint32_t dst_be, uint16_t next_hop_mtu,
                              const uint8_t *orig_pkt, size_t orig_len) {
  if (orig_len < kIpHdrLen || cap < kHdrLen)
    return 0;
  const size_t quote =
      std::min({orig_len, kMaxIcmpError - kHdrLen, cap - kHdrLen});
  // The receiver needs at least the original IP header and 8 bytes to find the
  // socket.
  if (quote < (orig_pkt[0] & 0x0Fu) * 4 + 8)
    return 0;
  return build_icmp(out, cap, src_be, dst_be, 3, 4, 0, next_hop_mtu, orig_pkt,
                    quote);
}

size_t build_udp_ipv4_packet(uint8_t *out, size_t cap, uint32_t src_be,
                             uint16_t src_port, uint32_t dst_be,
                             uint16_t dst_port, const uint8_t *payload,
                             size_t payload_len) {
  const size_t total =
      begin_packet(out, cap, src_be, dst_be, IPPROTO_UDP, payload, payload_len);
  if (!total)
    return 0;
  uint8_t *udp = out + kIpHdrLen;
  const size_t udp_len = total - kIpHdrLen;
  put16(udp, src_port);
  put16(udp + 2, dst_port);
  put16(udp + 4, static_cast<uint16_t>(udp_len));
  put16(udp + 6, 0);
  const uint16_t sum =
      transport_checksum(src_be, dst_be, IPPROTO_UDP, udp, udp_len);
  put16(udp + 6, sum ? sum : 0xFFFF);
  return total;
}

size_t build_icmp_echo_reply(uint8_t *out, size_t cap, uint32_t src_be,
                             uint32_t dst_be, uint16_t icmp_id,
                             uint16_t icmp_seq, const uint8_t *payload,
                             size_t payload_len) {
  return build_icmp(out, cap, src_be, dst_be, 0, 0, icmp_id, icmp_seq, payload,
                    payload_len);
}

uint64_t monotonic_ms() {
  using namespace std::chrono;
  return static_cast<uint64_t>(
      duration_cast<milliseconds>(steady_clock::now().time_since_epoch())
          .count());
}

} // namespace tunspot

extern "C" uint32_t sys_now(void) {
  return static_cast<uint32_t>(tunspot::monotonic_ms());
}
