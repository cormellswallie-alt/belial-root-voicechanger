cmake_minimum_required(VERSION 3.22.1)
project(belial_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

option(BELIAL_BUILD_DAEMON "Build belial_audiod standalone root daemon" ON)
option(BELIAL_BUILD_ZYGISK "Build libbelial_zygisk.so Zygisk v4 module" OFF)
option(BELIAL_BUILD_TESTS  "Build host C++ unit tests" OFF)
set(BELIAL_ORT_INCLUDE_DIR "" CACHE PATH "Path to official onnxruntime_c_api.h directory")

set(BELIAL_CORE_SOURCES
    src/fft.cpp
    src/spectral_denoiser.cpp
    src/formant_vocoder.cpp
    src/dsp_effects.cpp
    src/soundboard_mixer.cpp
    src/ai_onnx_engine.cpp
    src/voice_engine.cpp
    src/ipc_client.cpp
)

add_library(belial_core STATIC ${BELIAL_CORE_SOURCES})
target_include_directories(belial_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include)
target_compile_options(belial_core PRIVATE -O3 -ffast-math -fPIC -Wall -Wextra)

if(BELIAL_ORT_INCLUDE_DIR AND EXISTS "${BELIAL_ORT_INCLUDE_DIR}/onnxruntime_c_api.h")
    message(STATUS "Belial AI: Enabling official ONNX Runtime C API headers from ${BELIAL_ORT_INCLUDE_DIR}")
    target_include_directories(belial_core PUBLIC "${BELIAL_ORT_INCLUDE_DIR}")
    target_compile_definitions(belial_core PUBLIC BELIAL_HAVE_ORT_HEADERS=1)
else()
    message(STATUS "Belial AI: Building without ORT headers (streaming pipeline + test runner enabled)")
    target_compile_definitions(belial_core PUBLIC BELIAL_HAVE_ORT_HEADERS=0)
endif()

if(UNIX AND NOT ANDROID)
    target_link_libraries(belial_core PUBLIC pthread dl)
elseif(ANDROID)
    target_link_libraries(belial_core PUBLIC log dl)
endif()

if(BELIAL_BUILD_DAEMON)
    add_executable(belial_audiod daemon/belial_audiod.cpp)
    target_link_libraries(belial_audiod PRIVATE belial_core)
    if(ANDROID)
        target_link_options(belial_audiod PRIVATE -Wl,--gc-sections)
    endif()
endif()

if(BELIAL_BUILD_ZYGISK AND ANDROID)
    add_library(belial_zygisk SHARED
        zygisk/plt_hook.cpp
        zygisk/module_main.cpp
    )
    target_include_directories(belial_zygisk PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/zygisk)
    target_link_libraries(belial_zygisk PRIVATE belial_core log dl)
    target_compile_options(belial_zygisk PRIVATE -fvisibility=hidden -O3)
    target_link_options(belial_zygisk PRIVATE -Wl,--gc-sections)
endif()

if(BELIAL_BUILD_TESTS)
    add_executable(test_belial_engine tests/test_engine.cpp)
    target_link_libraries(test_belial_engine PRIVATE belial_core)
endif()
