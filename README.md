# Hebrew Live for Android (trial build)

A self-contained trial of the Hebrew Live stack on one phone (Pixel 10 Pro XL, Tensor G5,
Android 17), with no Mac in the loop. The live screen is a port of the desktop's append-only screen
(`append_live.py`, `clause_mt.py` and their checks in the desktop repository); this repository holds only
the phone app.

```text
microphone or call audio 16 kHz ─► sherpa-onnx zipformer2 (ivrit.ai, int8, CPU, 2 threads)
                                      │ words with times; a pause = endpoint (0.8 s of silence)
                                      ▼
                    append-only screen (live/AppendLive): a call at a clause end once a word after it is heard,
                    or before the first untranslated word waits too long; a pause or a sentence end closes the card
                                      │ the whole open sentence, its translation so far as a forced prefix
                                      ▼
                    MiLMMT-46-4B GGUF ─► llama.cpp (CPU); stops at the next Hebrew word (AlignAtt),
                                      │ at a sentence end the Hebrew has not reached, or on a loop
                                      ▼
                    screen: Hebrew above (translated words bright), Russian below; it is only ever added to
```

| Part | Desktop | Android trial |
| --- | --- | --- |
| Recognition | zipformer2-66m streaming, sherpa-onnx | same model and hashes, sherpa-onnx 1.12.21 AAR, bundled in the APK (72 MB) |
| Pauses | Silero VAD | sherpa-onnx endpoint rules |
| Translation | MiLMMT-46-4B 4-bit MLX | MiLMMT-46-4B v1.0 Q4_K_M or Q4_0 GGUF, llama.cpp, same prompt and stop tokens |
| Live screen | `append_live.py`, `clause_mt.py` | `live/AppendLive.kt`, `live/ClauseMt.kt`, same rules |
| Stop before the Hebrew | AlignAtt on 4 translation heads (mlx attention patched) | AlignAtt on the same heads (llama.cpp eval callback, flash attention off), or a word count |
| Checks | weekday_guard, number_guard, menu_words, vocabulary | `live/WeekdayGuard.kt`, `NumberGuard.kt`, `MenuWords.kt`, `Vocabulary.kt` |
| Audio | microphone, phone call via scrcpy | microphone; during a phone call the other side's voice via Shizuku |

The translation model is not in the APK. The app downloads it once from the pinned Hugging Face
revision (`ModelStore.kt`, SHA-256 checked), or it can be copied over adb:

```sh
adb push MiLMMT-46-4B-v1.0.Q4_K_M.gguf /sdcard/Android/data/com.markin.hebrewlive/files/models/
```

Then press **Проверить** in the app (it checks the SHA-256 once).

## Control panel

**Пульт** opens the switches of the live screen (`live/LiveSettings.kt`). Each one takes effect at the next
translation call, also in the middle of a recording, and is kept across launches. Every tap goes to the
journal as `settings` (which switch, from, to, and all of them), every closed card in the session file
carries the settings it was translated with.

| Switch | Values | Default |
| --- | --- | --- |
| Остановка (`alignatt`) | by attention (AlignAtt) / by a count of words (1.4 Russian words per Hebrew word + 1) | attention |
| Ждать слово (`deadline`) | 2 / 3 / 4.5 s that the first untranslated word may wait | 3 s |
| Контекст (`context`) | 0 / 1 / 2 previous sentences in the prompt | 1 |
| Уточнения (`recheck`) | a closed sentence whose number or day differs from its Hebrew is translated again: «(Уточнение: …)» | on |
| Уточнения внутри карточки (`recheck_split`) | the same for a sentence split off inside a card | off |
| Дни недели, Числа, Меню «нажмите», Словарь | the desktop's checks and the owner's vocabulary | on |
| Переводчик (`translator`) | MiLMMT-4B on the CPU / Gemma 4 E2B on the Tensor G5 NPU / Gemma 4 E2B on the GPU / Gemma 4 E4B on the GPU | MiLMMT-4B |

The defaults come from a replay of a recorded call (below): with the desktop's 4.5 s and 2 sentences the
translator was busy almost all the time on a long sentence, and the lag grew.

## Gemma 4 on the NPU and the GPU

**Переводчик** on the control panel switches the translator, also during a recording: the new one is loaded
next to the old one and takes over between two calls. The Gemma files are Google's LiteRT-LM builds from Hugging Face
(`litert-community/gemma-4-E2B-it-litert-lm`, `gemma-4-E4B-it-litert-lm`, pinned revisions, SHA-256 checked,
`ModelStore.GEMMAS`): `gemma-4-E2B-it_Google_Tensor_G5.litertlm` is compiled ahead of time for the G5 NPU, the
`-gpu` files run on the GPU. `GemmaTranslator` runs them through `com.google.ai.edge.litertlm:litertlm-android` and
`litert-npu-runtime-google-tensor`. The live screen's prompt goes in as one Gemma turn, and the translation shown so
far opens the model's answer, so Gemma continues it as MiLMMT does. Gemma gives no attention, so AlignAtt falls back
to the word count. The journal's `mt` lines carry `backend` and `session_ms`.

## Vocabulary

The owner's names and terms (the desktop's vocabulary JSON) are built into the APK, never into the
repository: `./gradlew assembleRelease -Pvocabulary=/path/to/vocabulary.json` copies the file to
`build/generated/vocabulary/` and from there into the APK's assets. Without the property the app has none.

## Phone calls

During a call Android silences the microphone of every ordinary app, so the app cannot hear the call by
itself. When Shizuku is running and has allowed Hebrew Live, the app starts `CallAudioService` as a Shizuku
user service: a separate process under the shell user that records `VOICE_DOWNLINK` (the other side, as the
desktop phone mode; `VOICE_CALL` if that fails) and passes 16 kHz PCM to the app through a pipe. The app
switches to it when the phone enters a call and back to the microphone when the call ends.

## Faster model and test builds

**Быстрая Q4_0** downloads the Q8_0 GGUF (4.13 GB, SHA-256 checked) and requantizes it on the phone to Q4_0
for every tensor (`--pure`), so that the ARM repacked kernels cover all of them; the Q8_0 file is deleted
afterwards. **Замер перевода** tries 2 to 6 threads and keeps the fastest. `-Pkleidiai=true` builds the same
app with Arm KleidiAI kernels in llama.cpp (`./scripts/fetch-deps.sh --kleidiai` first).

## Build

```sh
./scripts/fetch-deps.sh     # llama.cpp at a pinned commit, sherpa-onnx AAR, recognizer files; all SHA-256 checked
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleRelease -Pvocabulary=/path/to/vocabulary.json   # JDK 17+, Android SDK 36, NDK 28.2.13676358, CMake 3.31.6
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release APK is signed with the local debug key: it is a trial for one phone, not for distribution.

## Tests

- `./gradlew testReleaseUnitTest` runs `PortCasesTest`: 20 130 cases where the desktop's Python functions
  (menu words, weekdays, numbers, vocabulary, loop and quote rules, the changed-words note) and their Kotlin
  ports must give the same answer. `scripts/port_cases.py DESKTOP_REPO …` makes the cases from the texts of
  the desktop tests. The port has one deliberate difference, in both: «ימי» (days of) is a day word, so
  «בימי שישי … וימי שבת» no longer turns «пятницу» into «субботу».
- `ReplayTest` (only with `-Preplay.events`) plays a recorded call through `AppendLive` in real time, with a
  computer build of the same JNI translator and the same GGUF: `scripts/asr_events.py` turns the WAV into the
  recognizer's events, `scripts/host_jni.sh` builds `libhebrewlive.so`, `scripts/replay.sh EVENTS OUT
  [switches]` runs it, `scripts/replay_summary.py` prints the lag and the cards. On this machine the
  translator ran at the phone's speed (generation 105–116 ms per token, phone journals 115–129 ms).

## Journal for tuning

Every launch writes `files/logs/<time>.jsonl`, one JSON line per event with `t` (ms since launch) and `ev`:
`app_start`, `mt_loaded`, `settings` (the control panel), `session_start` (settings), `input` and `silenced`,
`audio`, `asr_endpoint`, `mt` (each model call: exact prompt, output, why it stopped, the attention check,
prompt and generation times, reused prompt tokens), `append_chunk` (what a call added and the lag of each
word), `close_recheck`, `weekday_check`, `system` (memory, heat, battery temperature, CPU clocks), `bench_*`,
errors and crashes. **Поделиться журналом** packs the journals of this and the previous launch, their WAVs,
`bench.txt` and the app's logcat into `Downloads/hebrew-live-log-<time>.zip` and opens the share sheet.
These files hold call audio and text: they stay on the phone until shared and must not be committed.

Each session also writes `files/sessions/<time>.jsonl` (one line per closed card: Hebrew, Russian, why it
closed, its audio times, the settings) and `<time>.wav` (16 kHz mono).
