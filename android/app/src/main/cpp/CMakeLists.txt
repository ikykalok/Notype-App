cmake_minimum_required(VERSION 3.22.1)
project(notype_whisper C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/whisper_vendor")

# Static single-DSO build optimized for Android CI without external network fetches
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_STATIC OFF CACHE BOOL "" FORCE)
set(GGML_CPU ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LTO OFF CACHE BOOL "" FORCE)
set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_SYCL OFF CACHE BOOL "" FORCE)
set(GGML_RPC OFF CACHE BOOL "" FORCE)

add_subdirectory("${WHISPER_DIR}/ggml" "${CMAKE_CURRENT_BINARY_DIR}/ggml")

find_library(LOG_LIB log)
find_library(ANDROID_LIB android)

add_library(
    notype_whisper
    SHARED
    "${WHISPER_DIR}/src/whisper.cpp"
    "${WHISPER_DIR}/src/aneforge/whisper-aneforge.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/notype_whisper_jni.cpp"
)

target_include_directories(
    notype_whisper
    PRIVATE
    "${WHISPER_DIR}"
    "${WHISPER_DIR}/include"
    "${WHISPER_DIR}/src"
    "${WHISPER_DIR}/ggml/include"
    "${WHISPER_DIR}/ggml/src"
)

target_compile_definitions(
    notype_whisper
    PRIVATE
    GGML_USE_CPU
    WHISPER_VERSION="1.7.6"
)

if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    target_compile_options(notype_whisper PRIVATE -O3 -DNDEBUG -fvisibility=hidden -fno-math-errno -ffunction-sections -fdata-sections)
    target_link_options(notype_whisper PRIVATE -Wl,--gc-sections)
endif()

if (ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(notype_whisper PRIVATE -march=armv8.2-a+fp16+dotprod)
elseif (ANDROID_ABI STREQUAL "armeabi-v7a")
    target_compile_options(notype_whisper PRIVATE -mfpu=neon-vfpv4)
endif()

target_link_libraries(
    notype_whisper
    PRIVATE
    ggml
    ${LOG_LIB}
    ${ANDROID_LIB}
)
