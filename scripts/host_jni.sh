#!/bin/bash
# The phone's JNI translator (app/src/main/cpp/bergamot_jni.cpp) built for this computer, for ReplayTest:
#   scripts/host_jni.sh OUT_DIR
# Uses the translator engine checkout of scripts/fetch-deps.sh (third_party/translations/inference).
set -e
cd "$(dirname "$0")/.."
OUT=$(python3 -c "import os,sys; print(os.path.abspath(sys.argv[1]))" "$1"); mkdir -p "$OUT"
STUB=$(mktemp -d); mkdir -p "$STUB/android"
cat > "$STUB/android/log.h" <<'H'
#pragma once
#include <cstdio>
#define ANDROID_LOG_INFO 4
#define ANDROID_LOG_WARN 5
#define ANDROID_LOG_ERROR 6
#define __android_log_print(level, tag, ...) (fprintf(stderr, __VA_ARGS__), fprintf(stderr, "\n"))
H
cmake -S scripts/host-jni -B build/host-jni -DCMAKE_BUILD_TYPE=Release -DBERGAMOT_SRC="$PWD/third_party/translations/inference" -DSTUB="$STUB" >/dev/null
cmake --build build/host-jni --target bergamot_jni -j >/dev/null
cp build/host-jni/libbergamot_jni.* "$OUT/"
rm -rf "$STUB"
ls "$OUT"/libbergamot_jni.*
