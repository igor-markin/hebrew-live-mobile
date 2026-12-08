#!/bin/bash
# A recorded call through the phone's live screen on this computer, in real time (ReplayTest):
#   scripts/replay.sh EVENTS.jsonl OUT.jsonl [deadline=3.0,numbers=true,...]
# EVENTS from scripts/asr_events.py. Needs HL_MODEL (a folder with the Bergamot models' folders as on the phone:
# heen/, enru/) and HL_HOSTLIB (the folder with libbergamot_jni from scripts/host_jni.sh).
# The third argument sets the control panel's switches (LiveSettings), by their journal names.
set -e
cd "$(dirname "$0")/.."
: "${HL_MODEL:?set HL_MODEL to the folder of the models}" "${HL_HOSTLIB:?set HL_HOSTLIB to the folder of libbergamot_jni}"
./gradlew testReleaseUnitTest --tests '*ReplayTest*' --rerun -Preplay.events="$(realpath "$1")" -Preplay.out="$(python3 -c "import os,sys; print(os.path.abspath(sys.argv[1]))" "$2")" \
  -Preplay.model="$HL_MODEL" -Preplay.lib="$HL_HOSTLIB" \
  ${3:+-Preplay.settings="$3"} 2>&1 | grep -E "FAILED|BUILD|Exception" | head -5
