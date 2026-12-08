#!/usr/bin/env bash
# BlueTTS for the app (0.23): downloads BlueV3-onnx (MIT) from Hugging Face, quantizes its RenikudPlus G2P to int8
# (1.2 GB → 309 MB, the same IPA on 10 phrases, 06.12.2026) and pushes what the app reads to the phone over adb:
#   models/bluev3/onnx/{duration_predictor_style,text_encoder,vector_estimator.int8,vocoder,reference_encoder}.onnx,
#   onnx/{vocab,tts}.json, voices/*.json, frontend/renikud/model.int8.onnx   (about 0.65 GB)
# Usage: scripts/blue-models.sh [work dir, default ~/.cache/hebrew-live/bluev3] [--no-push]
# Needs: uv (https://docs.astral.sh/uv/), adb with the phone connected.
set -euo pipefail
WORK="${1:-$HOME/.cache/hebrew-live/bluev3}"
PUSH=1
[[ "${2:-}" == "--no-push" || "${1:-}" == "--no-push" ]] && PUSH=0
[[ "$WORK" == "--no-push" ]] && WORK="$HOME/.cache/hebrew-live/bluev3"
mkdir -p "$WORK"

uv run --no-project --with huggingface_hub --with onnx --with onnxruntime python - "$WORK" <<'PY'
import os, sys
from huggingface_hub import snapshot_download
work = sys.argv[1]
snapshot_download("notmax123/BlueV3-onnx", local_dir=work,
                  allow_patterns=["onnx/duration_predictor_style.onnx", "onnx/text_encoder.onnx",
                                  "onnx/vector_estimator.int8.onnx", "onnx/vocoder.onnx", "onnx/reference_encoder.onnx",
                                  "onnx/vocab.json", "onnx/tts.json", "voices/*.json", "frontend/renikud/*"])
src = os.path.join(work, "frontend/renikud/model.onnx")
dst = os.path.join(work, "frontend/renikud/model.int8.onnx")
if not os.path.exists(dst):
    import onnx
    from onnxruntime.quantization import quantize_dynamic, QuantType
    m = onnx.load(src)
    # stale shape annotations stop the quantizer's shape inference (ShapeInferenceError); the graph needs none
    del m.graph.value_info[:]
    tmp = src + ".clean.onnx"
    onnx.save(m, tmp)
    quantize_dynamic(tmp, dst, weight_type=QuantType.QInt8)
    os.remove(tmp)
print("ready:", work, round(os.path.getsize(dst) / 1e6), "MB renikud int8")
PY

if [[ $PUSH == 1 ]]; then
  PHONE=/sdcard/Android/data/com.markin.hebrewlive/files/models/bluev3
  adb shell mkdir -p "$PHONE/onnx" "$PHONE/voices" "$PHONE/frontend/renikud"
  for f in duration_predictor_style.onnx text_encoder.onnx vector_estimator.int8.onnx vocoder.onnx reference_encoder.onnx vocab.json tts.json; do
    adb push "$WORK/onnx/$f" "$PHONE/onnx/$f"
  done
  adb push "$WORK/voices/." "$PHONE/voices/"
  adb push "$WORK/frontend/renikud/model.int8.onnx" "$PHONE/frontend/renikud/model.int8.onnx"
  adb shell ls -l "$PHONE/onnx" "$PHONE/frontend/renikud"
fi
