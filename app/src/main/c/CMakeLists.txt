cmake_minimum_required(VERSION 3.22.1)
project("perfcat_adb" C CXX)

set(CMAKE_C_STANDARD 11)

find_package(boringssl REQUIRED CONFIG)
find_package(cxx REQUIRED CONFIG)

add_library(perfcat_adb SHARED adb_pairing.c)

target_compile_options(perfcat_adb PRIVATE
    -Os
    -fdata-sections
    -ffunction-sections
    -fvisibility=hidden
)

target_link_options(perfcat_adb PRIVATE
    -Wl,--exclude-libs,ALL
    -Wl,--gc-sections
    -Wl,-z,max-page-size=16384
)

target_link_libraries(perfcat_adb log boringssl::crypto_static cxx::cxx)


add_library(perfcat_pty SHARED perfcat_pty.c)

target_compile_options(perfcat_pty PRIVATE
    -Os
    -fdata-sections
    -ffunction-sections
)

target_link_options(perfcat_pty PRIVATE
    -Wl,--gc-sections
    -Wl,-z,max-page-size=16384
)
