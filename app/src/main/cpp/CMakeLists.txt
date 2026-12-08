cmake_minimum_required(VERSION 3.22)
project("hebrewlive" C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED BERGAMOT_SRC)
    message(FATAL_ERROR "BERGAMOT_SRC is not set; run scripts/fetch-deps.sh")
endif()

# The translator: Firefox's engine (mozilla/translations inference/, v0.6.0 since 0.24) with its JNI bridge; its
# library target is bergamot-translator-source (bergamot-translator before 0.24).
set(COMPILE_PYTHON OFF CACHE BOOL "" FORCE)
set(COMPILE_WASM OFF CACHE BOOL "" FORCE)
set(COMPILE_TESTS OFF CACHE BOOL "" FORCE)
set(COMPILE_UNIT_TESTS OFF CACHE BOOL "" FORCE)
set(SSPLIT_COMPILE_LIBRARY_ONLY ON CACHE BOOL "" FORCE)
set(SSPLIT_USE_INTERNAL_PCRE2 ON CACHE BOOL "" FORCE)
set(COMPILE_LIBRARY_ONLY ON CACHE BOOL "" FORCE)
set(USE_MKL OFF CACHE BOOL "" FORCE)
set(GIT_SUBMODULE OFF CACHE BOOL "" FORCE)
set(USE_SENTENCEPIECE ON CACHE BOOL "" FORCE)
set(USE_STATIC_LIBS ON CACHE BOOL "" FORCE)
set(USE_FBGEMM OFF CACHE BOOL "" FORCE)
set(USE_DOXYGEN OFF CACHE BOOL "" FORCE)
set(BUILD_ARCH "armv8.2-a" CACHE STRING "" FORCE)
# Marian sets its ARM definitions (sse2neon through simd_utils) for marian-fork/ only; since 0.24 the translator's own
# sources sit beside it, not under it, and include the same headers, so they get them here.
add_compile_definitions(ARM FMA SSE)
add_compile_options(-flax-vector-conversions)
add_subdirectory(${BERGAMOT_SRC} bergamot EXCLUDE_FROM_ALL)
add_library(bergamot_jni SHARED bergamot_jni.cpp)
target_link_libraries(bergamot_jni PRIVATE bergamot-translator-source log)
target_link_options(bergamot_jni PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384 -s)

# The English/Russian recognizer's bridge (sherpa-onnx C API).
add_library(hebrewforeign SHARED foreign_jni.cpp)
target_compile_options(hebrewforeign PRIVATE -Wno-deprecated-declarations)
target_link_libraries(hebrewforeign android log dl)
