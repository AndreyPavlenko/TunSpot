#include <algorithm>
#include <string>
#include <string_view>
#include <vector>

#include "check.h"
#include "dns_bridge.h"

using namespace tunspot;

namespace {

constexpr std::string_view kOrig = "home-pc";
constexpr std::string_view kDomain = "tail1234.ts.net";
constexpr std::string_view kFull = "home-pc.tail1234.ts.net";

// Offsets in a message whose first question is kFull.
constexpr uint16_t kFullPtr = 0xC00C;
constexpr uint16_t kDomainPtr = 0xC014; // tail1234.ts.net
constexpr uint16_t kTsNetPtr = 0xC01D;  // ts.net

constexpr uint16_t kA = 1, kCname = 5, kSoa = 6, kPtr = 12, kMx = 15, kTxt = 16,
                   kAaaa = 28, kOpt = 41;

struct Msg {
  std::vector<uint8_t> data;

  Msg() = default;
  Msg(uint16_t flags, uint16_t qd, uint16_t an, uint16_t ns, uint16_t ar) {
    u16(0x1234).u16(flags).u16(qd).u16(an).u16(ns).u16(ar);
  }

  Msg &raw(std::initializer_list<uint8_t> bytes) {
    data.insert(data.end(), bytes);
    return *this;
  }
  Msg &u16(unsigned v) {
    return raw({static_cast<uint8_t>(v >> 8), static_cast<uint8_t>(v)});
  }
  Msg &u32(uint32_t v) { return u16(v >> 16).u16(v & 0xFFFF); }
  Msg &labels(std::string_view name) {
    while (!name.empty()) {
      const size_t n = std::min(name.find('.'), name.size());
      data.push_back(static_cast<uint8_t>(n));
      data.insert(data.end(), name.begin(),
                  name.begin() + static_cast<ptrdiff_t>(n));
      name.remove_prefix(std::min(n + 1, name.size()));
    }
    return *this;
  }
  Msg &name(std::string_view n) { return labels(n).raw({0}); }
  Msg &question(std::string_view n, uint16_t type) {
    return name(n).u16(type).u16(1);
  }
  // What follows the owner name of a record.
  Msg &record(uint16_t type, const Msg &rdata) {
    u16(type).u16(1).u32(300).u16(static_cast<unsigned>(rdata.data.size()));
    data.insert(data.end(), rdata.data.begin(), rdata.data.end());
    return *this;
  }
};

const Msg kIp4 = Msg().raw({100, 64, 0, 1});
const Msg kIp6 = Msg().raw(
    {0xFD, 0x7A, 0x11, 0x5C, 0xA1, 0xE0, 0, 0, 0, 0, 0, 0, 0xC0, 0x0C, 0, 1});

Msg query(std::string_view name, uint16_t type) {
  return Msg(0x0100, 1, 0, 0, 0).question(name, type);
}

DnsRewriteResult rewrite_query(const Msg &q,
                               std::string_view domain = kDomain) {
  return maybe_rewrite_single_label_query(q.data.data(), q.data.size(), domain);
}

std::vector<uint8_t> rewrite_response(const std::vector<uint8_t> &r) {
  return rewrite_response_qname(r.data(), r.size(), kOrig, kFull);
}

void test_query_rewritten() {
  for (const uint16_t type : {kA, kAaaa}) {
    for (const std::string_view domain :
         {kDomain, std::string_view(".tail1234.ts.net.")}) {
      const auto res = rewrite_query(query(kOrig, type), domain);
      CHECK(res.rewritten);
      CHECK(res.orig_qname == kOrig);
      CHECK(res.full_qname == kFull);
      CHECK(res.query == query(kFull, type).data);
    }
  }
}

void test_query_with_edns() {
  // The root owner, then a 1232-byte UDP payload size, the DO bit and a cookie
  // option.
  const auto with_opt = [](std::string_view name) {
    return Msg(0x0100, 1, 0, 0, 1)
        .question(name, kA)
        .raw({0})
        .u16(kOpt)
        .u16(1232)
        .u32(0x8000)
        .u16(12)
        .raw({0, 10, 0, 8, 1, 2, 3, 4, 5, 6, 0xC0, 0x0C});
  };
  const auto res = rewrite_query(with_opt(kOrig));
  CHECK(res.rewritten);
  CHECK(res.query == with_opt(kFull).data);
}

void test_query_not_rewritten() {
  const auto untouched = [](const DnsRewriteResult &res) {
    return !res.rewritten && res.query.empty();
  };
  CHECK(untouched(rewrite_query(query(kFull, kA))));
  CHECK(untouched(rewrite_query(query("example.com", kA))));
  CHECK(untouched(rewrite_query(query("example.com", kAaaa))));
  CHECK(untouched(rewrite_query(query("", kA)))); // the root
  for (const uint16_t type : {kPtr, kTxt, kMx, kSoa})
    CHECK(untouched(rewrite_query(query(kOrig, type))));
  for (const std::string_view domain : {"", ".", ".."})
    CHECK(untouched(rewrite_query(query(kOrig, kA), domain)));
  CHECK(untouched(rewrite_query(
      query(kOrig, kA), std::string(64, 'x')))); // a label is at most 63 bytes
  CHECK(untouched(rewrite_query(
      Msg(0x8180, 1, 0, 0, 0).question(kOrig, kA)))); // a response

  std::string long_domain = "x";
  while (long_domain.size() < 250)
    long_domain += ".x"; // fits on its own, but not with the label prepended
  CHECK(untouched(rewrite_query(query(kOrig, kA), long_domain)));
}

void test_query_malformed() {
  const auto valid = query(kOrig, kA).data;
  for (size_t len = 0; len < valid.size(); ++len) {
    const std::vector<uint8_t> cut(
        valid.begin(),
        valid.begin() + static_cast<ptrdiff_t>(len)); // exact for ASan
    CHECK(
        !maybe_rewrite_single_label_query(cut.data(), len, kDomain).rewritten);
  }
  CHECK(!rewrite_query(Msg(0x0100, 1, 0, 0, 0).u16(0xC00C).u16(kA).u16(1))
             .rewritten);
}

// Expected messages below have no compression: the rewriter expands every name
// it touches.

void test_address_responses() {
  for (const auto &[type, rdata] : {std::pair{kA, kIp4}, {kAaaa, kIp6}}) {
    const auto res = rewrite_response(Msg(0x8180, 1, 1, 0, 0)
                                          .question(kFull, type)
                                          .u16(kFullPtr)
                                          .record(type, rdata)
                                          .data);
    CHECK(res == Msg(0x8180, 1, 1, 0, 0)
                     .question(kOrig, type)
                     .name(kOrig)
                     .record(type, rdata)
                     .data);
  }
}

void test_nxdomain() {
  const auto timers = [](Msg m) {
    return m.u32(1).u32(900).u32(300).u32(604'800).u32(60);
  };
  const Msg soa = timers(
      Msg().labels("ns1").u16(kDomainPtr).labels("hostmaster").u16(kTsNetPtr));
  const Msg expanded_soa =
      timers(Msg().name("ns1.tail1234.ts.net").name("hostmaster.ts.net"));

  const auto res = rewrite_response(Msg(0x8183, 1, 0, 1, 0)
                                        .question(kFull, kA)
                                        .u16(kDomainPtr)
                                        .record(kSoa, soa)
                                        .data);
  CHECK(res == Msg(0x8183, 1, 0, 1, 0)
                   .question(kOrig, kA)
                   .name(kDomain)
                   .record(kSoa, expanded_soa)
                   .data);
  CHECK(res.size() > 3 && (res[3] & 0x0F) == 3);
}

Msg cname_chain() {
  Msg m = Msg(0x8180, 1, 3, 0, 0).question(kFull, kA);
  constexpr size_t kOwnerAndRecordHdr = 12;
  const size_t web = 0xC000 + m.data.size() + kOwnerAndRecordHdr;
  m.u16(kFullPtr).record(kCname, Msg().labels("web").u16(kDomainPtr));
  const size_t cdn = 0xC000 + m.data.size() + kOwnerAndRecordHdr;
  m.u16(static_cast<unsigned>(web))
      .record(kCname, Msg().name("cdn.example.com"));
  return m.u16(static_cast<unsigned>(cdn)).record(kA, kIp4);
}

void test_cname_chain() {
  CHECK(rewrite_response(cname_chain().data) ==
        Msg(0x8180, 1, 3, 0, 0)
            .question(kOrig, kA)
            .name(kOrig)
            .record(kCname, Msg().name("web.tail1234.ts.net"))
            .name("web.tail1234.ts.net")
            .record(kCname, Msg().name("cdn.example.com"))
            .name("cdn.example.com")
            .record(kA, kIp4)
            .data);
}

// Malformed responses are passed through as is.
void test_malformed_responses() {
  const auto valid = cname_chain().data;
  for (size_t len = 0; len < valid.size(); ++len) {
    const std::vector<uint8_t> cut(valid.begin(),
                                   valid.begin() + static_cast<ptrdiff_t>(len));
    CHECK(rewrite_response(cut) == cut);
  }

  const auto passed_through = [](const Msg &m) {
    return rewrite_response(m.data) == m.data;
  };
  const Msg header(0x8180, 1, 0, 0, 0);
  CHECK(passed_through(
      Msg(header).u16(0xC00C).u16(kA).u16(1))); // points to itself
  CHECK(passed_through(Msg(header).u16(0xC00E).u16(0xC00C).u16(kA).u16(
      1))); // two pointers to each other
  CHECK(passed_through(
      Msg(header).labels("a").u16(0xC00C).u16(kA).u16(1))); // grows forever
  CHECK(passed_through(
      Msg(header).u16(0xFFFF).u16(kA).u16(1))); // points outside of the message
  CHECK(passed_through(
      Msg(header).raw({0x80, 0}).u16(kA).u16(1))); // reserved label type
  CHECK(passed_through(
      Msg(0x8180, 1, 0xFFFF, 0xFFFF, 0xFFFF).question(kFull, kA)));
  // A CNAME target longer than its RDLENGTH.
  CHECK(passed_through(Msg(0x8180, 1, 1, 0, 0)
                           .question(kFull, kA)
                           .u16(kFullPtr)
                           .u16(kCname)
                           .u16(1)
                           .u32(0)
                           .u16(1)
                           .name("a.b")));

  // Any corruption must be survived; the result is checked by sanitizers, if
  // enabled.
  for (size_t i = 0; i < valid.size(); ++i) {
    for (const uint8_t v : {0x00, 0x01, 0x3F, 0x40, 0xC0, 0xFF}) {
      auto corrupted = valid;
      corrupted[i] = v;
      CHECK(!rewrite_response(corrupted).empty());
    }
  }
}

} // namespace

int main() {
  test_query_rewritten();
  test_query_with_edns();
  test_query_not_rewritten();
  test_query_malformed();
  test_address_responses();
  test_nxdomain();
  test_cname_chain();
  test_malformed_responses();
  return test_result();
}
