#pragma once

#include <cstddef>
#include <cstdint>

// Byte order: parameters suffixed `_be` are in network order, everything else
// is in host order.
namespace tunspot {

inline constexpr uint32_t kTunIpHost = 0x0A6F0001u;         // 10.111.0.1
inline constexpr uint32_t kDnsSentinelIpHost = 0x0A6F0002u; // 10.111.0.2
inline constexpr uint16_t kDnsPort = 53;

// Checksums are returned in host order (store with htons()). With the checksum
// field zeroed they yield the value to store, over data that already contains a
// valid checksum they yield 0.
uint16_t inet_checksum(const void *data, size_t len);
uint16_t ip4_checksum(const uint8_t *hdr, size_t hdr_len);
// `payload` is the whole transport segment: transport header + data. The UDP "0
// means no checksum" rule is up to the caller (build_udp_ipv4_packet() follows
// it).
uint16_t transport_checksum(uint32_t src_be, uint32_t dst_be, uint8_t proto,
                            const uint8_t *payload, size_t len);

// True if a packet to this destination must be dropped. dst_port is ignored for
// protocols without ports.
bool is_bogon_or_loop(uint32_t dst_host, uint8_t proto, uint16_t dst_port);

// Packet builders return the total IPv4 packet length, or 0 if it does not fit
// into cap. `payload` may already be in place inside `out` (offset 28), so it
// can be received straight into the packet.

// src_be/dst_be are the addresses of the ICMP packet itself. Quotes as much of
// orig_pkt as RFC 1812 allows.
size_t build_icmp_frag_needed(uint8_t *out, size_t cap, uint32_t src_be,
                              uint32_t dst_be, uint16_t next_hop_mtu,
                              const uint8_t *orig_pkt, size_t orig_len);
size_t build_udp_ipv4_packet(uint8_t *out, size_t cap, uint32_t src_be,
                             uint16_t src_port, uint32_t dst_be,
                             uint16_t dst_port, const uint8_t *payload,
                             size_t payload_len);
size_t build_icmp_echo_reply(uint8_t *out, size_t cap, uint32_t src_be,
                             uint32_t dst_be, uint16_t icmp_id,
                             uint16_t icmp_seq, const uint8_t *payload,
                             size_t payload_len);

uint64_t monotonic_ms();

} // namespace tunspot

// lwIP time source.
extern "C" uint32_t sys_now(void);
