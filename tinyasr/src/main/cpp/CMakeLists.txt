cmake_minimum_required(VERSION 3.22.1)
project(tinyasr_jni C)

# The Rust library, built for this ABI before Gradle runs. When it is missing, this module builds
# nothing: the app then has no TinyASR engine, and its settings say so instead of crashing.
set(TINYASR_LIB "${CMAKE_CURRENT_SOURCE_DIR}/libs/${ANDROID_ABI}/libtinyasr.a")
if(NOT EXISTS "${TINYASR_LIB}")
  message(WARNING "No TinyASR library for ${ANDROID_ABI}; the TinyASR engine will not be in this build")
  return()
endif()

add_library(tinyasr_jni SHARED tinyasr_jni.c)
target_include_directories(tinyasr_jni PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/include")
target_link_libraries(tinyasr_jni "${TINYASR_LIB}" log m)
