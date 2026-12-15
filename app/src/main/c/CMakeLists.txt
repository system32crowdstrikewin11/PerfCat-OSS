cmake_minimum_required(VERSION 3.22.1)
project("perfcat_adb" C CXX)

set(CMAKE_C_STANDARD 11)

find_package(boringssl REQUIRED CONFIG)
find_package(cxx REQUIRED CONFIG)

set(PERFCAT_COMMON_LINK_OPTS -Wl,--gc-sections)
if(CMAKE_SIZEOF_VOID_P EQUAL 8)
    list(APPEND PERFCAT_COMMON_LINK_OPTS -Wl,-z,max-page-size=16384)
endif()

add_library(perfcat_adb SHARED adb_pairing.c)

target_compile_options(perfcat_adb PRIVATE
    -Os
    -fdata-sections
    -ffunction-sections
    -fvisibility=hidden
)

target_link_options(perfcat_adb PRIVATE
    -Wl,--exclude-libs,ALL
    ${PERFCAT_COMMON_LINK_OPTS}
)

target_link_libraries(perfcat_adb log boringssl::crypto_static cxx::cxx)

add_library(perfcat_pty SHARED perfcat_pty.c)

target_compile_options(perfcat_pty PRIVATE
    -Os
    -fdata-sections
    -ffunction-sections
)

target_link_options(perfcat_pty PRIVATE
    ${PERFCAT_COMMON_LINK_OPTS}
)

add_library(perfcat_mali SHARED perfcat_mali.c)

target_compile_options(perfcat_mali PRIVATE
    -Os
    -fdata-sections
    -ffunction-sections
)

target_link_options(perfcat_mali PRIVATE
    ${PERFCAT_COMMON_LINK_OPTS}
)
