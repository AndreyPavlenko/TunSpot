foreach(test test_net_utils test_dns_rewrite test_tcp_bridge)
  add_executable(${test} ${test}.cpp)
  target_compile_options(${test} PRIVATE -fno-exceptions -fno-rtti -Wall
                                         -Wextra)
  target_link_libraries(${test} PRIVATE tunspot_core)
  add_test(NAME ${test} COMMAND ${test})
  set_tests_properties(${test} PROPERTIES TIMEOUT 60 SKIP_RETURN_CODE 77)
endforeach()
