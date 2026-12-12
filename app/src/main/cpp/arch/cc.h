#pragma once

#include <inttypes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/time.h>

#define LWIP_TIMEVAL_PRIVATE 0
#define LWIP_NO_STDINT_H 0
#define LWIP_NO_INTTYPES_H 0
// htons() and friends come from the system headers; lwIP's macros would clash
// with them.
#define LWIP_DONT_PROVIDE_BYTEORDER_FUNCTIONS

#define LWIP_PLATFORM_DIAG(x)                                                  \
  do {                                                                         \
    printf x;                                                                  \
  } while (0)
#define LWIP_PLATFORM_ASSERT(x)                                                \
  do {                                                                         \
    fprintf(stderr, "lwIP assertion \"%s\" failed at %s:%d\n", x, __FILE__,    \
            __LINE__);                                                         \
    abort();                                                                   \
  } while (0)
