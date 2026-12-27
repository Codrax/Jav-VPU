# libjavwhisper: JNI wrapper around whisper.cpp. Built for the desktop JVM (host compiler, see
# app-desktop/build.gradle.kts) and for Android (NDK, externalNativeBuild in app-android).
cmake_minimum_required(VERSION 3.22)
project(javwhisper C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if (NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

# whisper + ggml as static libraries inside the one JNI .so
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)    # ggml's own thread pool: no libomp/libgomp to ship

if (ANDROID)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    if (ANDROID_ABI STREQUAL "arm64-v8a")
        # Snapdragon 8 Gen 2 (S23) and most phones since 2018: fp16 + dot product.
        set(GGML_CPU_ARM_ARCH "armv8.2-a+fp16+dotprod" CACHE STRING "" FORCE)
    endif()
endif()

# Phone NPU: -DJAV_NPU=ON on Android arm64 with HEXAGON_SDK_ROOT / HEXAGON_TOOLS_ROOT (android-host passes them when
# the Hexagon SDK is installed). ggml's Hexagon backend; the DSP half (libggml-htp-v73.so) is copied to JAV_HTP_OUT.
# ggml comes from the brain's llama.cpp (JAV_GGML_DIR, ../Jav-Brain) so the Javy app, which bundles both, ships ONE
# libggml-htp-v73.so built from one ggml (whisper.cpp v1.9.6 builds against it fine).
option(JAV_NPU "Build whisper.cpp with the Hexagon NPU backend (Android arm64)" OFF)
set(JAV_HTP_OUT "" CACHE PATH "Where to copy the NPU library (libggml-htp-*.so)")
set(JAV_GGML_DIR "" CACHE PATH "A ggml source tree to use instead of whisper.cpp's own")
if (JAV_NPU AND ANDROID AND ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
    set(PREBUILT_LIB_DIR "android_aarch64" CACHE STRING "" FORCE)
    set(JAV_WITH_NPU ON)
endif()
# Desktop GPU (owner: large-v3-turbo on the GPU): -DJAV_VULKAN=ON (needs vulkan-headers + glslc); app-desktop turns it on
# when both are there, like the brain's llama.cpp, and builds against the brain's ggml (JAV_GGML_DIR): whisper.cpp's own
# wants SPIRV-Headers for Vulkan.
option(JAV_VULKAN "Build whisper.cpp with the Vulkan backend" OFF)
if (JAV_VULKAN AND NOT ANDROID)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
endif()

if (JAV_GGML_DIR AND EXISTS ${JAV_GGML_DIR}/CMakeLists.txt)
    add_subdirectory(${JAV_GGML_DIR} ggml)   # whisper.cpp skips its own ggml when the target exists
    set(_ggml_bin ${CMAKE_BINARY_DIR}/ggml)
else()
    set(_ggml_bin ${CMAKE_BINARY_DIR}/whisper.cpp/ggml)
endif()

add_subdirectory(whisper.cpp)

if (JAV_WITH_NPU)
    # whisper.cpp puts its KV caches on the main backend; the NPU can't run the copies into them (CPY), so the
    # graph aborts. Keep the caches in CPU memory instead (the matmuls still run on the NPU): a patched copy of
    # whisper.cpp's source compiled in place of the original (the submodule stays untouched).
    set(_src ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp/src/whisper.cpp)
    file(READ ${_src} _code)
    set(_from "cache.buffer = ggml_backend_alloc_ctx_tensors(ctx, backend);")
    string(FIND "${_code}" "${_from}" _at)
    if (_at EQUAL -1)
        message(FATAL_ERROR "whisper.cpp changed: the KV-cache patch for the NPU no longer applies")
    endif()
    string(REPLACE "${_from}" "cache.buffer = ggml_backend_alloc_ctx_tensors_from_buft(ctx, ggml_backend_cpu_buffer_type()); (void) backend;" _code "${_code}")
    file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/whisper-npu.cpp "${_code}")
    get_target_property(_srcs whisper SOURCES)
    list(TRANSFORM _srcs REPLACE "^(.*/)?whisper\\.cpp$" "${CMAKE_CURRENT_BINARY_DIR}/whisper-npu.cpp")
    set_property(TARGET whisper PROPERTY SOURCES ${_srcs})
    target_include_directories(whisper PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp/src)
endif()

find_package(JNI QUIET)   # desktop only; the NDK provides jni.h itself
add_library(javwhisper SHARED jni/jav_whisper.cpp)
target_link_libraries(javwhisper PRIVATE whisper)
if (JAV_WITH_NPU)
    add_dependencies(javwhisper htp-v73)
    target_compile_definitions(javwhisper PRIVATE JAV_NPU=1)
    if (JAV_HTP_OUT)
        add_custom_command(TARGET javwhisper POST_BUILD
            COMMAND ${CMAKE_COMMAND} -E make_directory ${JAV_HTP_OUT}
            COMMAND ${CMAKE_COMMAND} -E copy_if_different ${_ggml_bin}/src/ggml-hexagon/libggml-htp-v73.so ${JAV_HTP_OUT}/)
    endif()
endif()
if (ANDROID)
    target_link_libraries(javwhisper PRIVATE log android)
elseif (JNI_FOUND)
    target_include_directories(javwhisper PRIVATE ${JNI_INCLUDE_DIRS})
endif()
if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    target_compile_options(javwhisper PRIVATE -O3 -fvisibility=hidden)
endif()
