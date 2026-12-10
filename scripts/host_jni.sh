#!/bin/bash
# The phone's JNI translator (app/src/main/cpp/bergamot_jni.cpp) built for this computer, for ReplayTest:
#   scripts/host_jni.sh OUT_DIR
# Uses the translator engine checkout of scripts/fetch-deps.sh (third_party/translations/inference).
# Everything the build needs lives in the repository or build/: the macOS compiler flags are in
# scripts/host-jni/CMakeLists.txt, so no wrappers outside the repository are needed.
set -e
cd "$(dirname "$0")/.."
OUT=$(python3 -c "import os,sys; print(os.path.abspath(sys.argv[1]))" "$1"); mkdir -p "$OUT"
BUILD="$PWD/build/host-jni"

# cmake from PATH, else the newest one of the Android SDK (a Mac with Android Studio has no other).
CMAKE=$(command -v cmake || true)
if [ -z "$CMAKE" ]; then
    for SDK in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do
        [ -n "$SDK" ] && [ -d "$SDK/cmake" ] || continue
        CMAKE=$(ls -d "$SDK"/cmake/*/bin/cmake 2>/dev/null | sort -V | tail -1)
        [ -n "$CMAKE" ] && break
    done
fi
[ -x "$CMAKE" ] || { echo "cmake not found: install it or the Android SDK's CMake (ANDROID_HOME)" >&2; exit 1; }

# A JDK for the JNI headers: JAVA_HOME, else macOS's java_home, else Android Studio's bundled one.
if [ -z "${JAVA_HOME:-}" ]; then
    for JDK in "$(/usr/libexec/java_home 2>/dev/null || true)" \
               "/Applications/Android Studio.app/Contents/jbr/Contents/Home" $(ls -d "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home 2>/dev/null) "$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
        if [ -n "$JDK" ] && [ -f "$JDK/include/jni.h" ]; then export JAVA_HOME="$JDK"; break; fi
    done
fi
if [ -z "${JAVA_HOME:-}" ] && { [ "$(uname)" = Darwin ] || ! command -v javac >/dev/null; }; then  # macOS has a javac stub
    echo "no JDK found: set JAVA_HOME to a JDK (one with include/jni.h)" >&2; exit 1
fi

# A cache made by another cmake, or one that points at files gone since (temporary wrappers, a deleted stub),
# cannot build again: start the folder over.
if [ -f "$BUILD/CMakeCache.txt" ]; then
    stale=""
    [ "$(sed -n 's/^CMAKE_COMMAND:INTERNAL=//p' "$BUILD/CMakeCache.txt")" = "$CMAKE" ] || stale="another cmake"
    for key in CMAKE_C_COMPILER CMAKE_CXX_COMPILER; do
        path=$(sed -n "s/^$key:[A-Z]*=//p" "$BUILD/CMakeCache.txt")
        [ -z "$path" ] || [ -e "$path" ] || stale="$key $path is gone"
    done
    if [ -n "$stale" ]; then echo "build/host-jni starts over: $stale" >&2; rm -rf "$BUILD"; fi
fi

# android/log.h for the host, kept beside the build: the cache remembers its folder.
STUB="$PWD/build/host-jni-stub"; mkdir -p "$STUB/android"
cat > "$STUB/android/log.h" <<'H'
#pragma once
#include <cstdio>
#define ANDROID_LOG_INFO 4
#define ANDROID_LOG_WARN 5
#define ANDROID_LOG_ERROR 6
#define __android_log_print(level, tag, ...) (fprintf(stderr, __VA_ARGS__), fprintf(stderr, "\n"))
H
"$CMAKE" -S scripts/host-jni -B "$BUILD" -DCMAKE_BUILD_TYPE=Release -DBERGAMOT_SRC="$PWD/third_party/translations/inference" -DSTUB="$STUB" >/dev/null
# -j with a number: a bare -j under Makefiles starts every job at once and runs out of memory.
"$CMAKE" --build "$BUILD" --target bergamot_jni -j "$(getconf _NPROCESSORS_ONLN)" >/dev/null
cp "$BUILD"/libbergamot_jni.* "$OUT/"
ls "$OUT"/libbergamot_jni.*
