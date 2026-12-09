cmake_minimum_required(VERSION 3.22)

project(freeraven_speech C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Always optimise the native code, even in debug APKs (AGP passes Debug for the
# debug variant, and an unoptimised ggml is many times slower).
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

# whisper.cpp v1.9.6 (commit 96ec4d9823e9d0211944172da35f9f29134af990), pinned in
# third_party/whisper.cpp.
set(WHISPER_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/whisper.cpp)

# The app also ships llama.cpp, which builds its own ggml as shared libraries
# (libggml*.so). To avoid duplicate .so names in the APK and two ggml copies
# resolving each other's symbols at runtime, whisper and its ggml are built as
# static archives, linked into the one JNI library below, and hidden: only the
# Java_* functions are exported.
set(CMAKE_C_VISIBILITY_PRESET       hidden)
set(CMAKE_CXX_VISIBILITY_PRESET     hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Lets --gc-sections drop the parts of ggml/whisper this library never calls.
add_compile_options(-ffunction-sections -fdata-sections)

set(BUILD_SHARED_LIBS      OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL        OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS  OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)
# Baseline every recent Snapdragon supports (8 Gen 3 included): Armv8.2 with
# dot-product and half-precision arithmetic. Passed to ggml-cpu as -march=.
set(GGML_CPU_ARM_ARCH      "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
set(GGML_OPENMP            OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE         OFF CACHE BOOL "" FORCE)
# KleidiAI would be downloaded at configure time; not worth it for whisper.
set(GGML_CPU_KLEIDIAI      OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS       OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES    OFF CACHE BOOL "" FORCE)

set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(WHISPER_CURL           OFF CACHE BOOL "" FORCE)
set(WHISPER_SDL2           OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS   OFF CACHE BOOL "" FORCE)

# EXCLUDE_FROM_ALL: only what freeraven_speech links is built (not parakeet etc.).
add_subdirectory(${WHISPER_SRC} build-whisper EXCLUDE_FROM_ALL)

add_library(freeraven_speech SHARED whisper_jni.cpp)

target_include_directories(freeraven_speech PRIVATE
        ${WHISPER_SRC}/include
        ${WHISPER_SRC}/ggml/include)

target_compile_options(freeraven_speech PRIVATE
        -fvisibility=hidden
        -fvisibility-inlines-hidden)

target_link_options(freeraven_speech PRIVATE
        -Wl,--exclude-libs,ALL
        -Wl,--gc-sections)

target_link_libraries(freeraven_speech
        whisper
        android
        log)
