cmake_minimum_required(VERSION 3.22)
project(netovpn C CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_compile_options(-fvisibility=hidden -ffunction-sections -fdata-sections)

set(ENABLE_TESTING OFF CACHE BOOL "")
set(ENABLE_PROGRAMS OFF CACHE BOOL "")
add_subdirectory(${DEPS}/mbedtls mbedtls EXCLUDE_FROM_ALL)

# OpenVPN 3 checks the server with the CA, remote-cert-tls and verify-x509-name of the setup, not with a host name.
target_compile_definitions(mbedtls PRIVATE MBEDTLS_SSL_CLI_ALLOW_WEAK_CERTIFICATE_VERIFICATION_WITHOUT_HOSTNAME)

add_library(netovpn SHARED netovpn.cpp
    ${DEPS}/openvpn3/openvpn/crypto/data_epoch.cpp
    ${DEPS}/lz4/lib/lz4.c
    ${DEPS}/jsoncpp/src/lib_json/json_reader.cpp
    ${DEPS}/jsoncpp/src/lib_json/json_value.cpp
    ${DEPS}/jsoncpp/src/lib_json/json_writer.cpp)
target_include_directories(netovpn PRIVATE ${DEPS}/openvpn3 ${DEPS}/asio/asio/include
    ${DEPS}/lz4/lib ${DEPS}/jsoncpp/include ${DEPS}/xxhash)
target_compile_definitions(netovpn PRIVATE ASIO_STANDALONE USE_ASIO USE_MBEDTLS HAVE_LZ4 HAVE_JSON)
target_link_libraries(netovpn PRIVATE mbedtls mbedx509 mbedcrypto)
target_link_options(netovpn PRIVATE -static-libstdc++ -Wl,--gc-sections,--exclude-libs,ALL,-z,max-page-size=16384)
