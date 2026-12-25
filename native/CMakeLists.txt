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

add_subdirectory(whisper.cpp)

find_package(JNI QUIET)   # desktop only; the NDK provides jni.h itself
add_library(javwhisper SHARED jni/jav_whisper.cpp)
target_link_libraries(javwhisper PRIVATE whisper)
if (ANDROID)
    target_link_libraries(javwhisper PRIVATE log android)
elseif (JNI_FOUND)
    target_include_directories(javwhisper PRIVATE ${JNI_INCLUDE_DIRS})
endif()
if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    target_compile_options(javwhisper PRIVATE -O3 -fvisibility=hidden)
endif()
