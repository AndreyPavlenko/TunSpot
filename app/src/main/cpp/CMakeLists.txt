cmake_minimum_required(VERSION 3.22.1)
project(tunspot LANGUAGES C CXX)

option(TUNSPOT_HOST_TESTS "Build host tests" OFF)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

find_package(Threads REQUIRED)

get_filename_component(
  LWIP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third-party/lwip/src"
  ABSOLUTE)

add_library(
  lwip STATIC
  ${LWIP_DIR}/core/def.c
  ${LWIP_DIR}/core/inet_chksum.c
  ${LWIP_DIR}/core/init.c
  ${LWIP_DIR}/core/ip.c
  ${LWIP_DIR}/core/mem.c
  ${LWIP_DIR}/core/memp.c
  ${LWIP_DIR}/core/netif.c
  ${LWIP_DIR}/core/pbuf.c
  ${LWIP_DIR}/core/tcp.c
  ${LWIP_DIR}/core/tcp_in.c
  ${LWIP_DIR}/core/tcp_out.c
  ${LWIP_DIR}/core/timeouts.c
  ${LWIP_DIR}/core/ipv4/ip4.c
  ${LWIP_DIR}/core/ipv4/ip4_addr.c
  ${LWIP_DIR}/core/ipv4/ip4_frag.c)
# lwipopts.h and arch/cc.h live next to this file.
target_include_directories(lwip SYSTEM PUBLIC ${LWIP_DIR}/include)
target_include_directories(lwip PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(lwip PRIVATE -O2)

add_library(tunspot_core STATIC net_utils.cpp tcp_bridge.cpp udp_nat.cpp
                                icmp_proxy.cpp dns_bridge.cpp engine.cpp)
target_compile_options(tunspot_core PRIVATE -O2 -fno-exceptions -fno-rtti -Wall
                                            -Wextra)
target_link_libraries(tunspot_core PUBLIC lwip Threads::Threads)
# lwIP needs sys_now() from net_utils.cpp.
target_link_libraries(lwip INTERFACE $<LINK_ONLY:tunspot_core>)

if(ANDROID)
  add_library(tunspot SHARED jni_bridge.cpp)
  target_compile_options(tunspot PRIVATE -O2 -fno-exceptions -fno-rtti -Wall
                                         -Wextra)
  target_link_libraries(tunspot PRIVATE tunspot_core android log)
  # Devices with 16 KB pages.
  target_link_options(tunspot PRIVATE -Wl,-z,max-page-size=16384)
endif()

if(TUNSPOT_HOST_TESTS AND EXISTS
                          ${CMAKE_CURRENT_SOURCE_DIR}/tests/CMakeLists.txt)
  enable_testing()
  add_subdirectory(tests)
endif()
