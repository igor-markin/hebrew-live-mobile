#!/usr/bin/env bash
# Fetches pinned build inputs for the Android trial build and checks their SHA-256.
# Nothing here is committed: bergamot-translator source, the sherpa-onnx AAR and the recognizer model. The translator's
# language models are not here: the app downloads them (Настройки → Языки).
set -euo pipefail
cd "$(dirname "$0")/.."

# bergamot-translator (Firefox's translator), main of 05.12.2026: it builds for arm64 Android (ruy for the int8 GEMM).
BERGAMOT_COMMIT=9271618ebbdc5d21ac4dc4df9e72beb7ce644774
SHERPA_AAR=sherpa-onnx-2.0.3.aar
SHERPA_AAR_SHA=4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
ASR_REPO=ivrit-ai/zipformer2-66m-streaming-he
ASR_REV=ee769a2a13b887f91572eec349458bfb0fe79e7a

check() {  # file sha
    echo "$2  $1" | shasum -a 256 -c - >/dev/null || { echo "SHA-256 mismatch: $1" >&2; rm -f "$1"; exit 1; }
}

if [ "$(git -C third_party/bergamot-translator rev-parse HEAD 2>/dev/null || true)" != "$BERGAMOT_COMMIT" ]; then
    rm -rf third_party/bergamot-translator
    mkdir -p third_party
    git init -q third_party/bergamot-translator
    git -C third_party/bergamot-translator remote add origin https://github.com/browsermt/bergamot-translator
    git -C third_party/bergamot-translator fetch -q --depth 1 origin "$BERGAMOT_COMMIT"
    git -C third_party/bergamot-translator checkout -q FETCH_HEAD
    git -C third_party/bergamot-translator submodule update -q --init --recursive --depth 1
fi

mkdir -p app/libs
if [ ! -f "app/libs/$SHERPA_AAR" ]; then
    curl -fsSLo "app/libs/$SHERPA_AAR" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/$SHERPA_AAR"
fi
check "app/libs/$SHERPA_AAR" "$SHERPA_AAR_SHA"

mkdir -p app/src/main/assets/asr
while read -r name sha; do
    f="app/src/main/assets/asr/$name"
    [ -f "$f" ] || curl -fsSLo "$f" "https://huggingface.co/$ASR_REPO/resolve/$ASR_REV/sherpa-onnx/$name"
    check "$f" "$sha"
done <<'LIST'
encoder.int8.onnx 6c6febcb74a09435315a1d872a6539f6e7fc2c333533f14c74edc0e85c49ffcd
decoder.int8.onnx feb03e7c8aa761593a9284a6fa1e91259be3702de75f630062256c1a59c5a906
joiner.int8.onnx 1d2c6d8e6dabc5eb52de52e95718e9bdfbffbfe7ead3808fb5ffd74e83bd9cae
tokens.txt e4ebb5e72a6aeef47437a55fa2308ebbedb7c51c557de7a89bf965c23ea9af4a
LIST
echo "deps ok"
