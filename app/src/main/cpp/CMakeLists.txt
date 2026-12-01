cmake_minimum_required(VERSION 3.22.1)
project(belial_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(BELIAL_BUILD_DAEMON OFF CACHE BOOL "" FORCE)
set(BELIAL_BUILD_ZYGISK OFF CACHE BOOL "" FORCE)
set(BELIAL_BUILD_TESTS  OFF CACHE BOOL "" FORCE)

add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../native ${CMAKE_CURRENT_BINARY_DIR}/belial_native)

add_library(belial_engine SHARED
    jni_bridge.cpp
)

target_link_libraries(belial_engine PRIVATE belial_core log dl)
target_compile_options(belial_engine PRIVATE -O3 -ffast-math -Wall -Wextra)
target_link_options(belial_engine PRIVATE -Wl,--gc-sections)
