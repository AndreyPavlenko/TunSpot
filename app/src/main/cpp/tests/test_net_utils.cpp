#include "net_utils.h"

#include <arpa/inet.h>
#include <netinet/in.h>

#include <algorithm>
#include <cstring>
#include <numeric>
#include <vector>

#include "check.h"

using namespace tunspot;

namespace {

using Bytes = std::vector<uint8_t>;

constexpr size_t kHdrLen = 28;

uint16_t get16(const uint8_t *p) {
  return static_cast<uint16_t>(p[0] << 8 | p[1]);
}

uint32_t get32_be(const uint8_t *p) {
  uint32_t v;
  memcpy(&v, p, 4);
  return v;
}

void store(uint8_t *p, uint16_t checksum) {
  const uint16_t be = htons(checksum);
  memcpy(p, &be, 2);
}

uint32_t ip(const char *s) { return ntohl(inet_addr(s)); }

Bytes pattern(size_t len) {
  Bytes v(len);
  std::iota(v.begin(), v.end(), uint8_t{0xA7});
  return v;
}

// The textbook byte-wise RFC 1071 algorithm.
uint16_t reference_checksum(const Bytes &data) {
  uint64_t acc = 0;
  for (size_t i = 0; i < data.size(); ++i)
    acc += i % 2 ? data[i] : data[i] << 8;
  while (acc >> 16)
    acc = (acc & 0xFFFF) + (acc >> 16);
  return static_cast<uint16_t>(~acc);
}

void test_inet_checksum() {
  const uint8_t rfc1071[] = {0x00, 0x01, 0xF2, 0x03, 0xF4, 0xF5, 0xF6, 0xF7};
  CHECK(inet_checksum(rfc1071, sizeof rfc1071) == 0x220D);
  const uint8_t odd[] = {0x01, 0x02, 0x03};
  CHECK(inet_checksum(odd, sizeof odd) == 0xFBFD);
  CHECK(inet_checksum(nullptr, 0) == 0xFFFF);

  for (size_t len = 0; len <= 70; ++len) {
    const Bytes data = pattern(len);
    CHECK(inet_checksum(data.data(), len) == reference_checksum(data));
  }
  const Bytes ones(0xFFFF, 0xFF); // the most carries
  CHECK(inet_checksum(ones.data(), ones.size()) == reference_checksum(ones));
}

void test_ip4_checksum() {
  uint8_t hdr[] = {0x45, 0x00, 0x00, 0x73, 0x00, 0x00, 0x40, 0x00, 0x40, 0x11,
                   0x00, 0x00, 0xC0, 0xA8, 0x00, 0x01, 0xC0, 0xA8, 0x00, 0xC7};
  CHECK(ip4_checksum(hdr, sizeof hdr) == 0xB861);
  store(hdr + 10, 0xB861);
  CHECK(hdr[10] == 0xB8 && hdr[11] == 0x61);
  CHECK(ip4_checksum(hdr, sizeof hdr) == 0);
}

void test_transport_checksum() {
  const uint32_t src = inet_addr("10.111.0.5"), dst = inet_addr("100.64.0.1");
  for (const uint8_t proto : {IPPROTO_UDP, IPPROTO_TCP}) {
    const size_t field = proto == IPPROTO_UDP ? 6 : 16;
    for (size_t len = 20; len <= 41; ++len) {
      Bytes segment = pattern(len);
      store(&segment[field], 0);

      Bytes with_pseudo(12);
      memcpy(&with_pseudo[0], &src, 4);
      memcpy(&with_pseudo[4], &dst, 4);
      with_pseudo[9] = proto;
      with_pseudo[11] = static_cast<uint8_t>(len);
      with_pseudo.insert(with_pseudo.end(), segment.begin(), segment.end());

      const uint16_t sum =
          transport_checksum(src, dst, proto, segment.data(), len);
      CHECK(sum == reference_checksum(with_pseudo));
      store(&segment[field], sum);
      CHECK(transport_checksum(src, dst, proto, segment.data(), len) == 0);
    }
  }
}

void test_icmp_checksum() {
  uint8_t echo[] = {8, 0, 0, 0, 0x12, 0x34, 0x00, 0x01, 'a', 'b', 'c'};
  const uint16_t sum = inet_checksum(echo, sizeof echo);
  // 0800 + 1234 + 0001 + 6162 + 6300 = DE97
  CHECK(sum == 0x2168);
  store(echo + 2, sum);
  CHECK(inet_checksum(echo, sizeof echo) == 0);
}

void test_is_bogon_or_loop() {
  for (const uint8_t proto : {IPPROTO_UDP, IPPROTO_TCP, IPPROTO_ICMP}) {
    for (const char *dst :
         {"0.0.0.0", "0.1.2.3", "0.255.255.255", "127.0.0.1", "127.255.255.255",
          "169.254.1.1", "224.0.0.1", "239.255.255.250", "240.0.0.1",
          "255.255.255.255", "10.111.0.0", "10.111.0.1", "10.111.0.5",
          "10.111.0.255"})
      for (const uint16_t port : {53, 80})
        CHECK(is_bogon_or_loop(ip(dst), proto, port));

    CHECK(is_bogon_or_loop(ip("10.111.0.2"), proto, 80));
    CHECK(is_bogon_or_loop(ip("10.111.0.2"), proto, 53) ==
          (proto == IPPROTO_ICMP));

    for (const char *dst :
         {"1.0.0.0", "8.8.8.8", "100.64.0.1", "192.168.1.10", "10.110.255.255",
          "10.111.1.1", "126.255.255.255", "128.0.0.1", "169.253.255.255",
          "169.255.0.1", "223.255.255.255"})
      for (const uint16_t port : {0, 53, 80})
        CHECK(!is_bogon_or_loop(ip(dst), proto, port));
  }
}

void check_ip_header(const uint8_t *pkt, size_t total, uint8_t proto,
                     uint32_t src, uint32_t dst) {
  CHECK(pkt[0] == 0x45);
  CHECK(get16(pkt + 2) == total);
  CHECK((get16(pkt + 6) & 0x3FFF) == 0); // not a fragment
  CHECK(pkt[8] > 0);
  CHECK(pkt[9] == proto);
  CHECK(get32_be(pkt + 12) == src);
  CHECK(get32_be(pkt + 16) == dst);
  CHECK(ip4_checksum(pkt, 20) == 0);
}

void test_build_udp() {
  const uint32_t src = inet_addr("10.111.0.2"), dst = inet_addr("10.111.0.5");
  for (const size_t len : {0, 1, 2, 511, 1200}) {
    const Bytes payload = pattern(len);
    Bytes separate(kHdrLen + len), in_place(kHdrLen + len);
    std::ranges::copy(payload, in_place.begin() + kHdrLen);

    const uint8_t *const sources[] = {payload.data(),
                                      in_place.data() + kHdrLen};
    Bytes *const outputs[] = {&separate, &in_place};
    for (int i = 0; i < 2; ++i) {
      const Bytes &out = *outputs[i];
      CHECK(build_udp_ipv4_packet(outputs[i]->data(), out.size(), src, 53, dst,
                                  40'000, sources[i], len) == out.size());
      check_ip_header(out.data(), out.size(), IPPROTO_UDP, src, dst);
      const uint8_t *udp = out.data() + 20;
      CHECK(get16(udp) == 53);
      CHECK(get16(udp + 2) == 40'000);
      CHECK(get16(udp + 4) == 8 + len);
      CHECK(get16(udp + 6) != 0);
      CHECK(transport_checksum(src, dst, IPPROTO_UDP, udp, 8 + len) == 0);
      CHECK(std::equal(payload.begin(), payload.end(), out.begin() + kHdrLen,
                       out.end()));
    }
  }
}

// A computed checksum of 0 must be sent as 0xFFFF: 0 means "no checksum".
void test_build_udp_zero_checksum() {
  const uint32_t src = inet_addr("8.8.8.8"), dst = inet_addr("10.111.0.5");
  uint8_t out[kHdrLen + 2] = {};
  build_udp_ipv4_packet(out, sizeof out, src, 53, dst, 1234, out + kHdrLen, 2);
  memcpy(out + kHdrLen, out + 26, 2); // makes the sum 0xFFFF
  CHECK(build_udp_ipv4_packet(out, sizeof out, src, 53, dst, 1234,
                              out + kHdrLen, 2) == sizeof out);
  CHECK(get16(out + 26) == 0xFFFF);
  CHECK(transport_checksum(src, dst, IPPROTO_UDP, out + 20, 10) == 0);
}

void test_build_limits() {
  const Bytes payload = pattern(65'508);
  Bytes out(70'000);
  CHECK(build_udp_ipv4_packet(out.data(), out.size(), 1, 1, 2, 2,
                              payload.data(), 65'507) == 65'535);
  CHECK(build_udp_ipv4_packet(out.data(), out.size(), 1, 1, 2, 2,
                              payload.data(), 65'508) == 0);
  CHECK(build_udp_ipv4_packet(out.data(), kHdrLen + 9, 1, 1, 2, 2,
                              payload.data(), 10) == 0);
  CHECK(build_udp_ipv4_packet(out.data(), kHdrLen - 1, 1, 1, 2, 2,
                              payload.data(), 0) == 0);
  CHECK(build_icmp_echo_reply(out.data(), out.size(), 1, 2, 1, 1,
                              payload.data(), 65'508) == 0);
  CHECK(build_icmp_echo_reply(out.data(), kHdrLen + 9, 1, 2, 1, 1,
                              payload.data(), 10) == 0);
}

void test_build_echo_reply() {
  const uint32_t src = inet_addr("8.8.8.8"), dst = inet_addr("10.111.0.5");
  for (const size_t len : {0, 1, 56, 57}) {
    const Bytes payload = pattern(len);
    Bytes out(kHdrLen + len);
    std::ranges::copy(payload, out.begin() + kHdrLen);
    CHECK(build_icmp_echo_reply(out.data(), out.size(), src, dst, 0xBEEF,
                                0x0102, out.data() + kHdrLen,
                                len) == out.size());
    check_ip_header(out.data(), out.size(), IPPROTO_ICMP, src, dst);
    const uint8_t *icmp = out.data() + 20;
    CHECK(icmp[0] == 0 && icmp[1] == 0);
    CHECK(get16(icmp + 4) == 0xBEEF);
    CHECK(get16(icmp + 6) == 0x0102);
    CHECK(inet_checksum(icmp, 8 + len) == 0);
    CHECK(std::equal(payload.begin(), payload.end(), out.begin() + kHdrLen,
                     out.end()));
  }
}

void test_build_frag_needed() {
  const uint32_t src = inet_addr("8.8.8.8"), dst = inet_addr("10.111.0.5");
  Bytes orig = pattern(1400);
  orig[0] = 0x45;
  Bytes out(2000);

  const auto check = [&](size_t orig_len, size_t cap, size_t quote) {
    const size_t total = build_icmp_frag_needed(out.data(), cap, src, dst, 1280,
                                                orig.data(), orig_len);
    CHECK(total == kHdrLen + quote);
    if (total != kHdrLen + quote)
      return;
    check_ip_header(out.data(), total, IPPROTO_ICMP, src, dst);
    const uint8_t *icmp = out.data() + 20;
    CHECK(icmp[0] == 3 && icmp[1] == 4);
    CHECK(get16(icmp + 4) == 0);
    CHECK(get16(icmp + 6) == 1280);
    CHECK(inet_checksum(icmp, total - 20) == 0);
    CHECK(std::equal(orig.begin(), orig.begin() + static_cast<ptrdiff_t>(quote),
                     out.begin() + kHdrLen));
  };
  check(1400, out.size(), 576 - kHdrLen); // RFC 1812 limit
  check(28, out.size(), 28);
  check(101, out.size(), 101);
  check(1400, kHdrLen + 31, 31);

  const auto build = [&](size_t cap, size_t orig_len) {
    return build_icmp_frag_needed(out.data(), cap, src, dst, 1280, orig.data(),
                                  orig_len);
  };
  CHECK(build(out.size(), 19) == 0);
  CHECK(build(out.size(), 27) == 0);
  CHECK(build(kHdrLen + 27, 1400) == 0);
  CHECK(build(kHdrLen - 1, 1400) == 0);
  orig[0] = 0x46; // IP options must be quoted too
  CHECK(build(out.size(), 31) == 0);
  check(32, out.size(), 32);
}

} // namespace

int main() {
  test_inet_checksum();
  test_ip4_checksum();
  test_transport_checksum();
  test_icmp_checksum();
  test_is_bogon_or_loop();
  test_build_udp();
  test_build_udp_zero_checksum();
  test_build_limits();
  test_build_echo_reply();
  test_build_frag_needed();
  return test_result();
}
