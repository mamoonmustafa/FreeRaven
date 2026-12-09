cmake_minimum_required(VERSION 3.22)

project(freeraven_llm C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Always optimise the native code, even in debug APKs: AGP passes
# CMAKE_BUILD_TYPE=Debug for the debug variant, and an unoptimised ggml is
# many times slower.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

# llama.cpp v1.1.0, pinned in third_party/llama.cpp.
set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/llama.cpp)

# Configuration follows llama.cpp's own Android example (examples/llama.android).
# Every Arm CPU variant is built as a separate backend .so; at runtime ggml picks
# the best one the phone supports (on the Snapdragon 8 Gen 3: dotprod + i8mm).
set(BUILD_SHARED_LIBS     ON  CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL       ON  CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON  CACHE BOOL "" FORCE)
set(GGML_NATIVE           OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE        OFF CACHE BOOL "" FORCE)
# ggml's own thread pool; OpenMP packaging on Android is not supported upstream.
set(GGML_OPENMP           OFF CACHE BOOL "" FORCE)
# Arm-optimised matmul kernels (downloaded by ggml's CMake at configure time).
set(GGML_CPU_KLEIDIAI     ON  CACHE BOOL "" FORCE)
set(GGML_SYSTEM_ARCH      ARM CACHE STRING "" FORCE)

set(LLAMA_BUILD_COMMON    ON  CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES  OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP       OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL         OFF CACHE BOOL "" FORCE)
# Photos in chat: the multimodal library (vision projectors), without its command-line tools.
set(LLAMA_BUILD_MTMD      ON  CACHE BOOL "" FORCE)

add_subdirectory(${LLAMA_SRC} build-llama)

add_library(freeraven_llm SHARED llama_jni.cpp)

target_include_directories(freeraven_llm PRIVATE
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/tools/mtmd)

target_link_libraries(freeraven_llm
        llama
        llama-common
        mtmd
        android
        log)
