cmake_minimum_required(VERSION 3.22)
project("hebrewlive" C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED LLAMA_SRC)
    message(FATAL_ERROR "LLAMA_SRC is not set; run scripts/fetch-deps.sh")
endif()

# The translator twice, in one APK (0.19.0): libhebrewlive.so without Arm KleidiAI, libhebrewlive_kleidiai.so with it.
# The app loads one of them at start (NativeTranslator.kleidiai, the switch in Настройки). ggml's targets can be
# configured only once per CMake tree, so the KleidiAI build of llama.cpp is a separate build (ExternalProject) of
# the same sources with the same options, whose static libraries the second translator links.

# 1. Without KleidiAI: llama.cpp in this tree, as before.
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
add_subdirectory(${LLAMA_SRC} build-llama)

add_library(hebrewlive SHARED translator_jni.cpp)
target_compile_options(hebrewlive PRIVATE -Wno-deprecated-declarations)
target_include_directories(hebrewlive PRIVATE ${LLAMA_SRC}/include ${LLAMA_SRC}/ggml/include)
target_link_libraries(hebrewlive llama ggml android log dl)

# 2. With KleidiAI: the same llama.cpp built again with GGML_CPU_KLEIDIAI=ON.
if(NOT DEFINED KLEIDIAI_SRC)
    message(FATAL_ERROR "KLEIDIAI_SRC is not set; run scripts/fetch-deps.sh")
endif()
include(ExternalProject)
set(KAI_BIN ${CMAKE_CURRENT_BINARY_DIR}/build-llama-kleidiai)
set(KAI_LIBS
    ${KAI_BIN}/src/libllama.a
    ${KAI_BIN}/ggml/src/libggml.a
    ${KAI_BIN}/ggml/src/libggml-cpu.a
    ${KAI_BIN}/ggml/src/libggml-base.a
    ${KAI_BIN}/_deps/kleidiai-build/libkleidiai.a)
ExternalProject_Add(llama_kleidiai
    SOURCE_DIR ${LLAMA_SRC}
    BINARY_DIR ${KAI_BIN}
    CMAKE_GENERATOR ${CMAKE_GENERATOR}
    CMAKE_ARGS
        -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
        -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM}
        -DANDROID_NDK=${ANDROID_NDK}
        -DCMAKE_ANDROID_ARCH_ABI=${CMAKE_ANDROID_ARCH_ABI}
        -DCMAKE_BUILD_TYPE=Release
        -DCMAKE_C_FLAGS=${CMAKE_C_FLAGS}
        -DCMAKE_CXX_FLAGS=${CMAKE_CXX_FLAGS}
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        -DBUILD_SHARED_LIBS=OFF
        -DLLAMA_BUILD_COMMON=OFF
        -DLLAMA_BUILD_TESTS=OFF
        -DLLAMA_BUILD_EXAMPLES=OFF
        -DLLAMA_BUILD_TOOLS=OFF
        -DLLAMA_BUILD_SERVER=OFF
        -DLLAMA_OPENSSL=OFF
        -DLLAMA_CURL=OFF
        -DGGML_NATIVE=OFF
        -DGGML_OPENMP=OFF
        -DGGML_LLAMAFILE=OFF
        -DGGML_CPU_KLEIDIAI=ON
        -DFETCHCONTENT_SOURCE_DIR_KLEIDIAI=${KLEIDIAI_SRC}
        -DGGML_CPU_ARM_ARCH=${GGML_CPU_ARM_ARCH}
    BUILD_COMMAND ${CMAKE_COMMAND} --build ${KAI_BIN} --target llama ggml ggml-cpu ggml-base kleidiai
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS ${KAI_LIBS}
    BUILD_ALWAYS OFF)

add_library(hebrewlive_kleidiai SHARED translator_jni.cpp)
add_dependencies(hebrewlive_kleidiai llama_kleidiai)
target_compile_options(hebrewlive_kleidiai PRIVATE -Wno-deprecated-declarations)
target_include_directories(hebrewlive_kleidiai PRIVATE ${LLAMA_SRC}/include ${LLAMA_SRC}/ggml/include)
target_link_libraries(hebrewlive_kleidiai -Wl,--start-group ${KAI_LIBS} -Wl,--end-group android log dl)

# The English/Russian recognizer's bridge (sherpa-onnx C API): no llama.cpp in it, so it is one library for both.
add_library(hebrewforeign SHARED foreign_jni.cpp)
target_compile_options(hebrewforeign PRIVATE -Wno-deprecated-declarations)
target_link_libraries(hebrewforeign android log dl)
