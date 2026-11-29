#!/bin/bash
# The phone's JNI translator (app/src/main/cpp/translator_jni.cpp) built for this computer, for ReplayTest:
#   scripts/host_jni.sh LLAMA_CPP OUT_DIR
# LLAMA_CPP: a llama.cpp checkout at the commit of scripts/fetch-deps.sh, built with
#   cmake -B build-host -DBUILD_SHARED_LIBS=ON -DCMAKE_BUILD_TYPE=Release && cmake --build build-host -j
set -e
L=$(realpath "$1"); OUT=$(realpath -m "$2"); mkdir -p "$OUT"
JH=$(dirname "$(dirname "$(readlink -f "$(which javac)")")")
STUB=$(mktemp -d); mkdir -p "$STUB/android"
cat > "$STUB/android/log.h" <<'H'
#pragma once
#include <cstdio>
#define ANDROID_LOG_INFO 4
#define ANDROID_LOG_WARN 5
#define ANDROID_LOG_ERROR 6
#define __android_log_print(level, tag, ...) (fprintf(stderr, __VA_ARGS__), fprintf(stderr, "\n"))
H
g++ -O2 -shared -fPIC -std=c++17 -Wno-deprecated-declarations -I"$JH/include" -I"$JH/include/linux" -I"$L/include" \
  -I"$L/ggml/include" -I"$STUB" "$(dirname "$0")/../app/src/main/cpp/translator_jni.cpp" -o "$OUT/libhebrewlive.so" \
  -L"$L/build-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$L/build-host/bin"
rm -rf "$STUB"
echo "$OUT/libhebrewlive.so"
