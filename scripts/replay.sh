#!/bin/bash
# A recorded call through the phone's live screen on this computer, in real time (ReplayTest):
#   scripts/replay.sh EVENTS.jsonl OUT.jsonl [alignatt=true,deadline=3.0,context=1,...]
# EVENTS from scripts/asr_events.py. Needs HL_MODEL (a MiLMMT GGUF), HL_HOSTLIB (the folder with
# libhebrewlive.so from scripts/host_jni.sh) and optionally HL_VOCABULARY (the vocabulary JSON).
# The third argument sets the control panel's switches (LiveSettings), by their journal names.
set -e
cd "$(dirname "$0")/.."
: "${HL_MODEL:?set HL_MODEL to the GGUF}" "${HL_HOSTLIB:?set HL_HOSTLIB to the folder of libhebrewlive.so}"
./gradlew testReleaseUnitTest --tests '*ReplayTest*' --rerun -Preplay.events="$(realpath "$1")" -Preplay.out="$(realpath -m "$2")" \
  -Preplay.model="$HL_MODEL" -Preplay.lib="$HL_HOSTLIB" ${HL_VOCABULARY:+-Preplay.vocabulary="$HL_VOCABULARY"} \
  ${3:+-Preplay.settings="$3"} 2>&1 | grep -E "FAILED|BUILD|Exception" | head -5
