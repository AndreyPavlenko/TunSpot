#include "dns_bridge.h"

#include <arpa/inet.h>

#include <algorithm>
#include <array>
#include <cstring>
#include <iterator>
#include <list>
#include <span>
#include <utility>

#include "net_utils.h"

#ifdef __ANDROID__
#include <android/multinetwork.h>
#else
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>
#endif

namespace tunspot {
namespace {

using Bytes = std::span<const uint8_t>;

constexpr size_t kMaxPending = 256;
constexpr uint64_t kTimeoutMs = 5'000;
constexpr size_t kIpUdpHdrLen = 28;
constexpr size_t kDnsHdrLen = 12;
constexpr size_t kRecordHdrLen = 10; // type, class, TTL, RDLENGTH
constexpr size_t kMinUdpPayload = 512;
constexpr int kMaxPointers = 127;

constexpr uint16_t kTypeA = 1;
constexpr uint16_t kTypeNs = 2;
constexpr uint16_t kTypeCname = 5;
constexpr uint16_t kTypeSoa = 6;
constexpr uint16_t kTypePtr = 12;
constexpr uint16_t kTypeMx = 15;
constexpr uint16_t kTypeAaaa = 28;
constexpr uint16_t kTypeOpt = 41;
constexpr uint16_t kClassIn = 1;

uint16_t get16(const uint8_t *p) {
  return static_cast<uint16_t>(p[0] << 8 | p[1]);
}

void put16(uint8_t *p, size_t v) {
  p[0] = static_cast<uint8_t>(v >> 8);
  p[1] = static_cast<uint8_t>(v);
}

// An uncompressed name in the wire format, including the root label.
struct Name {
  uint8_t data[255];
  size_t len = 0;
};

// ASCII case-insensitive. Length bytes are below 'A', so they are compared as
// is.
bool equal(const Name &a, const Name &b) {
  const auto lower = [](uint8_t c) {
    return c >= 'A' && c <= 'Z' ? c + ('a' - 'A') : int{c};
  };
  return std::equal(
      a.data, a.data + a.len, b.data, b.data + b.len,
      [lower](uint8_t x, uint8_t y) { return lower(x) == lower(y); });
}

// Parses a dotted name. False if it is empty or not a valid name.
bool parse_name(std::string_view s, Name &name) {
  name.len = 0;
  do {
    const size_t n = std::min(s.find('.'), s.size());
    if (n == 0 || n > 63 || name.len + n + 2 > sizeof(name.data))
      return false;
    name.data[name.len++] = static_cast<uint8_t>(n);
    memcpy(name.data + name.len, s.data(), n);
    name.len += n;
    s.remove_prefix(std::min(n + 1, s.size()));
  } while (!s.empty());
  name.data[name.len++] = 0;
  return true;
}

// Expands the name at pos and moves pos past it. On success pos <= msg.size().
bool read_name(Bytes msg, size_t &pos, Name &name) {
  name.len = 0;
  int pointers = 0;
  for (size_t p = pos;;) {
    if (p >= msg.size())
      return false;
    const size_t n = msg[p];
    if (n >= 0xC0) {
      if (msg.size() - p < 2 || ++pointers > kMaxPointers)
        return false;
      if (pointers == 1)
        pos = p + 2;
      p = get16(&msg[p]) & 0x3FFFu;
      continue;
    }
    if (n > 63 || n >= msg.size() - p || n >= sizeof(name.data) - name.len)
      return false;
    memcpy(name.data + name.len, &msg[p], n + 1);
    name.len += n + 1;
    p += n + 1;
    if (n)
      continue;
    if (!pointers)
      pos = p;
    return true;
  }
}

// Copies msg, replacing `from` with `to` in questions, record owners and CNAME
// targets. All names that may be compressed are expanded, so no offset in the
// result depends on their length. Returns an empty vector if msg is malformed.
std::vector<uint8_t> replace_name(Bytes msg, const Name &from, const Name &to) {
  if (msg.size() < kDnsHdrLen)
    return {};
  std::vector<uint8_t> out;
  out.reserve(msg.size() * 2);
  size_t pos = 0;

  const auto copy = [&](size_t n) {
    if (n > msg.size() - pos)
      return false;
    out.insert(out.end(), msg.data() + pos, msg.data() + pos + n);
    pos += n;
    return true;
  };
  const auto copy_name = [&](bool replace) {
    Name name;
    if (!read_name(msg, pos, name))
      return false;
    const Name &res = replace && equal(name, from) ? to : name;
    out.insert(out.end(), res.data, res.data + res.len);
    return true;
  };

  copy(kDnsHdrLen);
  for (unsigned n = get16(&msg[4]); n; --n)
    if (!copy_name(true) || !copy(4) || out.size() > 0xFFFF)
      return {};

  for (unsigned n = 0u + get16(&msg[6]) + get16(&msg[8]) + get16(&msg[10]); n;
       --n) {
    if (!copy_name(true) || !copy(kRecordHdrLen))
      return {};
    const size_t rdata = out.size();
    const uint16_t type = get16(&out[rdata - kRecordHdrLen]);
    const size_t end = pos + get16(&out[rdata - 2]);
    if (end > msg.size())
      return {};

    const bool one_name = type == kTypeCname || type == kTypeNs ||
                          type == kTypePtr || type == kTypeMx;
    if (type == kTypeMx && !copy(2))
      return {};
    for (int names = type == kTypeSoa ? 2 : one_name; names; --names)
      if (!copy_name(type == kTypeCname))
        return {};
    if (pos > end)
      return {};
    copy(end - pos);
    if (out.size() - rdata > 0xFFFF || out.size() > 0xFFFF)
      return {};
    put16(&out[rdata - 2], out.size() - rdata);
  }
  return out;
}

// Returns the offset of the first record, or 0 if msg is malformed.
size_t skip_questions(Bytes msg) {
  size_t pos = kDnsHdrLen;
  Name name;
  for (unsigned n = get16(&msg[4]); n; --n) {
    if (!read_name(msg, pos, name) || msg.size() - pos < 4)
      return 0;
    pos += 4;
  }
  return pos;
}

// The largest UDP response the sender of the query accepts (RFC 6891).
size_t max_udp_response(Bytes query) {
  size_t pos = skip_questions(query);
  if (!pos)
    return kMinUdpPayload;
  Name name;
  for (unsigned n =
           0u + get16(&query[6]) + get16(&query[8]) + get16(&query[10]);
       n; --n) {
    if (!read_name(query, pos, name) || query.size() - pos < kRecordHdrLen)
      break;
    if (get16(&query[pos]) == kTypeOpt)
      return std::max<size_t>(kMinUdpPayload, get16(&query[pos + 2]));
    pos += kRecordHdrLen + get16(&query[pos + 8]);
  }
  return kMinUdpPayload;
}

// Platform resolver. send_query() returns an fd that becomes readable with the
// reply, or a negative value. recv_reply() and cancel_query() close that fd, so
// it must be removed from the loop before calling them.
#ifdef __ANDROID__

int send_query(Bytes query) {
  return android_res_nsend(NETWORK_UNSPECIFIED, query.data(), query.size(), 0);
}

ssize_t recv_reply(int fd, std::span<uint8_t> buf) {
  int rcode = 0; // also present in the reply itself
  return android_res_nresult(fd, &rcode, buf.data(), buf.size());
}

void cancel_query(int fd) { android_res_cancel(fd); }

#else

int send_query(Bytes query) {
  const int fd =
      ::socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
  if (fd < 0)
    return -1;
  sockaddr_in dst{};
  dst.sin_family = AF_INET;
  dst.sin_port = htons(kDnsPort);
  dst.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  if (::connect(fd, reinterpret_cast<const sockaddr *>(&dst), sizeof(dst)) ==
          0 &&
      ::send(fd, query.data(), query.size(), 0) >= 0)
    return fd;
  ::close(fd);
  return -1;
}

ssize_t recv_reply(int fd, std::span<uint8_t> buf) {
  const ssize_t n = ::recv(fd, buf.data(), buf.size(), 0);
  ::close(fd);
  return n;
}

void cancel_query(int fd) { ::close(fd); }

#endif

} // namespace

DnsRewriteResult
maybe_rewrite_single_label_query(const uint8_t *pkt, size_t len,
                                 std::string_view search_domain) {
  const size_t begin = search_domain.find_first_not_of('.');
  if (begin == std::string_view::npos)
    return {};
  search_domain = search_domain.substr(
      begin, search_domain.find_last_not_of('.') - begin + 1);

  const Bytes msg(pkt, len);
  if (len < kDnsHdrLen || pkt[2] & 0x80 || get16(pkt + 4) == 0)
    return {};
  Name name;
  size_t pos = kDnsHdrLen;
  if (!read_name(msg, pos, name) || len - pos < 4)
    return {};
  const uint16_t type = get16(pkt + pos);
  if ((type != kTypeA && type != kTypeAaaa) || get16(pkt + pos + 2) != kClassIn)
    return {};

  // One non-empty label and the root. A dot inside of a label cannot be
  // represented in a dotted name.
  if (name.len == 1 || name.len != name.data[0] + size_t{2} ||
      memchr(name.data + 1, '.', name.data[0]))
    return {};

  DnsRewriteResult res;
  res.orig_qname.assign(reinterpret_cast<const char *>(name.data + 1),
                        name.data[0]);
  res.full_qname.append(res.orig_qname).append(1, '.').append(search_domain);
  Name full;
  if (!parse_name(res.full_qname, full))
    return {};
  res.query = replace_name(msg, name, full);
  if (res.query.empty())
    return {};
  res.rewritten = true;
  return res;
}

std::vector<uint8_t> rewrite_response_qname(const uint8_t *resp, size_t len,
                                            std::string_view orig_qname,
                                            std::string_view full_qname) {
  Name orig, full;
  if (parse_name(orig_qname, orig) && parse_name(full_qname, full))
    if (auto out = replace_name({resp, len}, full, orig); !out.empty())
      return out;
  return {resp, resp + len};
}

struct DnsBridge::Impl {
  struct Request final : EpollHandler {
    Request(Impl &d, int f) : dns(d), fd(f) {}
    ~Request() override {
      if (fd < 0)
        return;
      dns.loop.del(fd);
      cancel_query(fd);
    }
    void on_epoll_event(int, uint32_t) override { dns.on_reply(*this); }

    Impl &dns;
    int fd;
    uint64_t id = 0;
    uint64_t deadline_ms = 0;
    std::string orig_qname;
    std::string full_qname; // empty if the query has not been rewritten
    TcpReplyFn reply; // null for UDP queries, the fields below are for them
    uint32_t src_be = 0;
    uint16_t src_port = 0;
    size_t max_response = 0;
    std::list<Request>::iterator self;
  };

  Impl(EpollLoop &l, TunSink &s) : loop(l), sink(s) {}

  // Returns null if the query cannot be sent.
  Request *submit(Bytes msg, uint64_t now_ms) {
    if (msg.size() < kDnsHdrLen || requests.size() >= kMaxPending)
      return nullptr;
    auto rewrite =
        maybe_rewrite_single_label_query(msg.data(), msg.size(), search_domain);
    const int fd = send_query(rewrite.rewritten ? Bytes(rewrite.query) : msg);
    if (fd < 0)
      return nullptr;
    Request &r = requests.emplace_back(*this, fd);
    if (!loop.add(fd, EPOLLIN, &r)) {
      requests.pop_back();
      return nullptr;
    }
    r.self = std::prev(requests.end());
    r.id = ++last_id;
    r.deadline_ms = now_ms + kTimeoutMs;
    r.orig_qname = std::move(rewrite.orig_qname);
    r.full_qname = std::move(rewrite.full_qname);
    return &r;
  }

  // Requests are unlinked before they are completed, so a cancel can never find
  // a completed one.
  std::list<Request> unlink(Request &r) {
    std::list<Request> done;
    done.splice(done.end(), requests, r.self);
    return done;
  }

  // Destroys r.
  void on_reply(Request &r) {
    const auto done = unlink(r);
    loop.del(r.fd);
    const std::span<uint8_t> payload = std::span(buf).subspan(kIpUdpHdrLen);
    const ssize_t n = recv_reply(std::exchange(r.fd, -1), payload);
    if (n < static_cast<ssize_t>(kDnsHdrLen) ||
        static_cast<size_t>(n) > payload.size()) {
      if (r.reply)
        r.reply(nullptr, 0);
      return;
    }

    std::span<uint8_t> resp = payload.first(static_cast<size_t>(n));
    std::vector<uint8_t> rewritten;
    if (!r.full_qname.empty()) {
      rewritten = rewrite_response_qname(resp.data(), resp.size(), r.orig_qname,
                                         r.full_qname);
      resp = rewritten;
    }
    if (r.reply) {
      r.reply(resp.data(), resp.size());
      return;
    }

    // The system resolver falls back to TCP on its own, so the reply may be
    // larger than the client can receive.
    if (resp.size() > r.max_response) {
      const size_t end = skip_questions(resp);
      if (!end || end > r.max_response)
        return;
      resp = resp.first(end);
      resp[2] |= 0x02; // TC
      std::ranges::fill(resp.subspan(6, 6), uint8_t{0});
    }
    const size_t len = build_udp_ipv4_packet(
        buf.data(), buf.size(), htonl(kDnsSentinelIpHost), kDnsPort, r.src_be,
        r.src_port, resp.data(), resp.size());
    if (len)
      sink.write_packet(buf.data(), len);
  }

  EpollLoop &loop;
  TunSink &sink;
  std::string search_domain;
  uint64_t last_id = 0;
  std::list<Request> requests; // oldest first
  std::array<uint8_t, kIpUdpHdrLen + 0xFFFF> buf;
};

DnsBridge::DnsBridge(EpollLoop &loop, TunSink &sink)
    : impl_(std::make_unique<Impl>(loop, sink)) {}

DnsBridge::~DnsBridge() { shutdown(); }

void DnsBridge::set_search_domain(std::string domain) {
  impl_->search_domain = std::move(domain);
}

void DnsBridge::handle_udp_query(uint32_t src_be, uint16_t src_port,
                                 const uint8_t *payload, size_t len,
                                 uint64_t now_ms) {
  const Bytes msg(payload, len);
  Impl::Request *r = impl_->submit(msg, now_ms);
  if (!r)
    return;
  r->src_be = src_be;
  r->src_port = src_port;
  r->max_response = max_udp_response(msg);
}

uint64_t DnsBridge::handle_tcp_query(const uint8_t *dns_msg, size_t len,
                                     uint64_t now_ms, TcpReplyFn reply_cb) {
  Impl::Request *r = impl_->submit({dns_msg, len}, now_ms);
  if (!r) {
    reply_cb(nullptr, 0);
    return 0;
  }
  r->reply = std::move(reply_cb);
  return r->id;
}

void DnsBridge::cancel_tcp_query(uint64_t req_id) {
  auto &requests = impl_->requests;
  if (const auto it = std::ranges::find(requests, req_id, &Impl::Request::id);
      it != requests.end())
    requests.erase(it);
}

void DnsBridge::tick(uint64_t now_ms) {
  auto &requests = impl_->requests;
  while (!requests.empty() && requests.front().deadline_ms <= now_ms) {
    const auto done = impl_->unlink(requests.front());
    if (const auto &reply = done.front().reply)
      reply(nullptr, 0);
  }
}

void DnsBridge::shutdown() { impl_->requests.clear(); }

} // namespace tunspot
