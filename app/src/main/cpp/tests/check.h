#pragma once

#include <atomic>
#include <cstdio>

// Unlike assert(), works in release builds and lets the remaining checks run.
// Thread-safe.
inline std::atomic<int> g_failures{0};

#define CHECK(...)                                                             \
  do {                                                                         \
    if (!(__VA_ARGS__)) {                                                      \
      ++g_failures;                                                            \
      std::fprintf(stderr, "%s:%d: failed: %s\n", __FILE__, __LINE__,          \
                   #__VA_ARGS__);                                              \
    }                                                                          \
  } while (false)

// The value to return from main().
inline int test_result() { return g_failures ? 1 : 0; }
