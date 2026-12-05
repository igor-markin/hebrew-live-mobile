#!/usr/bin/env bash
# The Bergamot trial (-Pbergamot=true): builds libbergamot_jni.so for arm64 Android from Mozilla's bergamot-translator
# (pinned commit) and fetches the he→en 1.0 and en→ru 2.1 models Firefox downloads from Remote Settings (SHA-256 as
# Mozilla publishes them). Output in third_party/bergamot-out (not committed). Needs ANDROID_HOME with NDK 28.2.13676358
# and CMake 3.31.6 (as the app).
set -euo pipefail
cd "$(dirname "$0")/.."

BERGAMOT_COMMIT=9271618ebbdc5d21ac4dc4df9e72beb7ce644774
NDK="${ANDROID_HOME:?set ANDROID_HOME}/ndk/28.2.13676358"
CMAKE_BIN="$ANDROID_HOME/cmake/3.31.6/bin"
SRC=third_party/bergamot-translator
OUT=third_party/bergamot-out
CDN=https://firefox-settings-attachments.cdn.mozilla.net/main-workspace/translations-models

check() {  # file sha
    echo "$2  $1" | shasum -a 256 -c - >/dev/null || { echo "SHA-256 mismatch: $1" >&2; rm -f "$1"; exit 1; }
}

if [ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null || true)" != "$BERGAMOT_COMMIT" ]; then
    rm -rf "$SRC"
    git init -q "$SRC"
    git -C "$SRC" remote add origin https://github.com/browsermt/bergamot-translator
    git -C "$SRC" fetch -q --depth 1 origin "$BERGAMOT_COMMIT"
    git -C "$SRC" checkout -q FETCH_HEAD
    git -C "$SRC" submodule update -q --init --recursive --depth 1
fi

"$CMAKE_BIN/cmake" -S bergamot -B build/bergamot -G Ninja -DCMAKE_MAKE_PROGRAM="$CMAKE_BIN/ninja" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 \
    -DCMAKE_BUILD_TYPE=Release -DBERGAMOT_SRC="$PWD/$SRC" >/dev/null
"$CMAKE_BIN/ninja" -C build/bergamot bergamot_jni >/dev/null
mkdir -p "$OUT/jniLibs/arm64-v8a"
cp build/bergamot/libbergamot_jni.so "$OUT/jniLibs/arm64-v8a/"

# pair, file in the APK, Remote Settings attachment, SHA-256 (records he-en 1.0 and en-ru 2.1, read 05.12.2026)
while read -r pair name id sha; do
    f="$OUT/assets/bergamot/$pair/$name"
    mkdir -p "$(dirname "$f")"
    [ -f "$f" ] || curl -fsSLo "$f" "$CDN/$id"
    check "$f" "$sha"
done <<'LIST'
heen model.bin eb972efb-b367-4196-b695-ff7dc92272a6.bin 7291cab3ec483b8cf524da96201fe947dca8c550132be21a06badeb946b5c079
heen lex.bin f565a912-e45d-476c-a94d-c69ec0224b25.bin 427c88732cb93b28d2a947cace79f62aabceb7d6f4438516e85994b14a73b68e
heen vocab.spm b8975592-4c98-4b56-8111-83125b8200d1.spm 45f5d413b9208c5f24340ab0e20a63604a572784d289baa2d788deea946f79a2
enru model.bin db6b48bb-b563-4ea1-bbf4-b033fa9cc482.bin 184cb5cda528eeefc0f75f5d0035d787b71d74af135e3c5608d01ae02ecfb920
enru lex.bin e88cc45c-0e0b-45d3-a957-8d1ba3a9b5aa.bin 4d91839726b960e70b6d05c53d0cffd16262832b1c0e1ea99d66f412dcc6a239
enru vocab.spm 568807dd-9620-4c4d-a0b5-d651d64c0ab0.spm 56ee63e14e8cb926c394242adc3ed7cc602644c3d33058cff2ce2959d52a6258
LIST
echo "bergamot ok: $OUT"
