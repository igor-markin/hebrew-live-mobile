# libbergamot_jni for this computer (ReplayTest), from the same bridge as the phone's (app/src/main/cpp/bergamot_jni.cpp).
cmake_minimum_required(VERSION 3.18)
project(bergamot_jni_host CXX C)
set(CMAKE_CXX_STANDARD 17)
set(BERGAMOT_SRC "" CACHE PATH "translator engine checkout: third_party/translations/inference (scripts/fetch-deps.sh)")
set(STUB "" CACHE PATH "folder with android/log.h for the host")
find_package(JNI REQUIRED)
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
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# An arm64 computer (a Mac) gets the ARM definitions the phone build sets (app/src/main/cpp/CMakeLists.txt):
# without them the translator's own sources miss Marian's sse2neon headers.
if(CMAKE_SYSTEM_PROCESSOR MATCHES "^(arm64|aarch64)$")
  add_compile_definitions(ARM FMA SSE)
endif()
if(APPLE)
  # The macOS SDK (27.2) breaks the engine's sources in three places:
  # - zlib's zutil.h defines fdopen as NULL for macOS unless fdopen is already a macro, clashing with <stdio.h>;
  # - some sources call fenv.h functions without including it;
  # - newer Apple clang errors on variable-length arrays in C++ (handled after add_subdirectory below).
  add_compile_definitions(fdopen=fdopen)
  add_compile_options(-include fenv.h)
endif()
add_subdirectory(${BERGAMOT_SRC} bergamot EXCLUDE_FROM_ALL)
if(APPLE)
  # Marian adds its own -Wall -Werror per target (marian-fork/src/CMakeLists.txt), after any global option, and
  # -Wall turns vla-cxx-extension back on: switch it off on the marian target itself, after Marian's flags.
  include(CheckCXXCompilerFlag)
  check_cxx_compiler_flag(-Wno-vla-cxx-extension HAS_NO_VLA_CXX_EXTENSION)
  if(HAS_NO_VLA_CXX_EXTENSION)
    target_compile_options(marian PRIVATE -Wno-vla-cxx-extension)
  endif()
endif()
add_library(bergamot_jni SHARED ${CMAKE_CURRENT_LIST_DIR}/../../app/src/main/cpp/bergamot_jni.cpp)
target_include_directories(bergamot_jni PRIVATE ${JNI_INCLUDE_DIRS} ${STUB})
target_link_libraries(bergamot_jni PRIVATE bergamot-translator-source)
