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
                    MiLMMT-46-1B GGUF ─► llama.cpp (CPU); stops at the next Hebrew word (AlignAtt),
                                      │ at a sentence end the Hebrew has not reached, or on a loop
                                      ▼
                    screen: Hebrew above (translated words bright), Russian below; it is only ever added to
```

| Part | Desktop | Android trial |
| --- | --- | --- |
| Recognition | zipformer2-66m streaming, sherpa-onnx | same model and hashes, sherpa-onnx 2.0.3 AAR, bundled in the APK (72 MB) |
| Pauses | Silero VAD | sherpa-onnx endpoint rules |
| Translation | MiLMMT-46-4B 4-bit MLX | MiLMMT-46-1B v1.0 Q8_0 GGUF, llama.cpp on the CPU (4 threads), same prompt and stop tokens |
| Live screen | `append_live.py`, `clause_mt.py` | `live/AppendLive.kt`, `live/ClauseMt.kt`, same rules |
| Stop before the Hebrew | AlignAtt on 4 translation heads (mlx attention patched) | AlignAtt on the same heads (llama.cpp eval callback, flash attention off), or a word count |
| Checks | weekday_guard, number_guard, menu_words, vocabulary | `live/WeekdayGuard.kt`, `NumberGuard.kt`, `MenuWords.kt`, `Vocabulary.kt` |
| Audio | microphone, phone call via scrcpy | microphone; during a phone call the other side's voice via the app's own shell process (Wireless debugging) |

The translation models are not in the APK. The app downloads them from pinned Hugging Face
revisions (`ModelStore.kt`, SHA-256 checked), or they can be copied over adb:

```sh
adb push MiLMMT-46-1B-v1.0.Q8_0.gguf /sdcard/Android/data/com.markin.hebrewlive/files/models/
```

Then press **Проверить** under the model in Настройки → Модели (it checks the SHA-256 once).

## Bergamot trial (Hebrew Live B)

`scripts/build-bergamot.sh`, then `./gradlew assembleRelease -Pbergamot=true`: a second app, «Hebrew Live B»
(`com.markin.hebrewlive.bergamot`), installed beside the main one, whose live translator is Firefox's
(bergamot-translator, Mozilla's tiny he→en and en→ru models, through English as Firefox does; 57 MB in the APK).
It has no prompt, forced prefix or attention: each call of the live screen translates only the Hebrew words no
earlier call of the sentence translated (`BergamotEngine.chunk`), so the screen still only adds words. Not done
there: the owner's word list, the context sentences, Hebrew as a target (the prompter). The second translation after
a call stays MiLMMT. On 20 phrases of 23.11 (cloud, 05.12): chrF++ 55.2 against 52.6 for the 1B, 0.06 s a phrase on
an x86 server; not measured on the phone.

## Install, privacy, licences

- [INSTALL.ru.md](INSTALL.ru.md): how to install the APK, the restricted-settings step and the one-time Wireless debugging pairing (in Russian).
- [PRIVACY.md](PRIVACY.md): what the app keeps on the phone and what goes over the network.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [NOTICE](NOTICE): models, data and libraries with their licences.

## Control panel

**Пульт** opens the switches of the live screen (`live/LiveSettings.kt`). Each one takes effect at the next
translation call, also in the middle of a recording, and is kept across launches. Every tap goes to the
journal as `settings` (which switch, from, to, and all of them), every closed card in the session file
carries the settings it was translated with.

| Switch | Values | Default |
| --- | --- | --- |
| Ждать слово (`deadline`) | 2 / 3 / 4.5 s that the first untranslated word may wait | 3 s |
| Контекст (`context`) | 0 / 1 / 2 previous sentences in the prompt | 1 |
| Уточнения (`recheck`) | a closed sentence whose number or day differs from its Hebrew is translated again: «(Уточнение: …)» | on |
| Уточнения внутри карточки (`recheck_split`) | the same for a sentence split off inside a card | off |
| Дни недели, Числа, Меню «нажмите», Словарь | the desktop's checks and the owner's vocabulary | on |

The defaults come from a replay of a recorded call (below): with the desktop's 4.5 s and 2 sentences the
translator was busy almost all the time on a long sentence, and the lag grew.

## One translator: MiLMMT-1B Q8_0 on the CPU

The translator is MiLMMT-46-1B through llama.cpp on the CPU, 4 threads, the stop by attention (AlignAtt): the Q8_0
GGUF from `mradermacher/MiLMMT-46-1B-v1.0-GGUF` (pinned revision, 1.07 GB, SHA-256 checked). The panel has no
translator settings since 0.9.4 (Igor, 27.11). Q4_0 made on the phone (0.9.0–0.9.3) was 15 % faster on the phone
(24.5 against 21 tokens/s on the first phrase) and worse in names, so it went.

The GPU was tried in 0.9.0–0.9.2 through llama.cpp's Vulkan backend and dropped: on the Pixel 10's PowerVR
(D-Series DXT-48-1536) the output was right only with every step serialized, 3.3 tokens/s against 36 on the CPU;
otherwise garbage, and test-backend-ops failed in many ops. Google's LiteRT-LM GPU build of Gemma 4 gave garbage too.

Each load translates one check phrase and shows the result. When it is not Russian (most letters not Cyrillic), the
new translator is dropped and the old one stays. The journal's `mt_loaded` line has the phrase and the output.

Earlier versions' files (MiLMMT-4B, Gemma 4 LiteRT-LM, the NPU build) are left in the models folder until the owner
presses **Удалить** under «Память телефона» and confirms.

## Vocabulary

The owner's names and terms (the desktop's vocabulary JSON) are built into the APK, never into the
repository: `./gradlew assembleRelease -Pvocabulary=/path/to/vocabulary.json` copies the file to
`build/generated/vocabulary/` and from there into the APK's assets. Without the property the app has none.

## Phone calls

During a call Android silences the microphone of every ordinary app, so the app cannot hear the call by
itself. The app gets there without Shizuku or a computer: its own adb client (`adb/`, libadb-android) pairs
once with Wireless debugging (the six-digit code goes into a notification), connects to adbd on the phone and
starts `shell/ShellMain` with `app_process` from the APK. That process runs as the shell user (uid 2000) and hands
its `CallAudioService` binder to the app through `shell/ShellProvider` (shell uid and a per-install token are
checked). It records `VOICE_DOWNLINK` (the other side, as the
desktop phone mode; `VOICE_CALL` if that fails) and passes 16 kHz PCM to the app through a pipe. The app
switches to it when the phone enters a call and back to the microphone when the call ends.

The first start also runs `pm grant … WRITE_SECURE_SETTINGS`, so after a reboot the app switches Wireless debugging
on for a moment by itself (`adb_wifi_enabled`), starts the process and switches it off again. Android 17 refuses that
write (it wants MANAGE_DEBUGGING, which shell cannot grant), so there the user switches Wireless debugging on and
presses «Запустить» after a reboot. After an app update the running process starts the new APK's one itself
(`ICallAudio.relaunch`, from versionCode 42 on; an older process counts as not running). The process lives
until the phone restarts; it outlives the adb session and Wireless debugging being off. Nothing reads
`adb_enabled`: Android 17 on Pixel shows it as 0 to every app (that is Shizuku's «USB debugging is not enabled»).
Every start goes to the journal as `shell_link`.

## Models, speed and KleidiAI (0.19.0)

**Модели** in Настройки is a catalog (`ModelStore.kt`, `Catalog.ALL`): each model is a GGUF at a pinned Hugging Face
revision with its size and SHA-256, and the tasks it may be chosen for. A new model is a new line there.

| Task | Default | Also | Runs since |
| --- | --- | --- | --- |
| Перевод во время звонка | MiLMMT-1B Q8_0 | MiLMMT-4B Q4_K_M | 0.19.0 |
| Второй перевод после звонка | MiLMMT-4B Q4_K_M | MiLMMT-1B, Gemma 4 E4B Q4_K_M | 0.19.1 |

The spare models (MiLMMT-4B Q6_K, Gemma 4 E2B, Qwen3.5-4B) and the task «Разбор звонка» left the catalog in 0.19.4.0;
a file of theirs on the phone is one of «Файлы прошлых моделей» and goes with its «Удалить».

Models are loaded for a task and closed after it (**Выгружать модели после звонка**, on by default): a session loads
the live translator when it begins (a model call waits for it up to 30 s), and 15 s after the call, its final passes
and the pass over my side, the translator is closed (`mt_unloaded` in the journal). Off: loaded at start, as before.

**Шортлист** is per translator: выкл, русский (Russian letters, digits and signs, 18.6 thousand of 262 thousand rows)
or русский + английский (Latin letters too: LinkedIn, Zoom, addresses; about 60 % of the vocabulary).

**KleidiAI**: the translator is `libhebrewlive_kleidiai.so`, llama.cpp with Arm KleidiAI (CMake builds llama.cpp with
`GGML_CPU_KLEIDIAI=ON` as an ExternalProject). From 0.19.0 to 0.19.3 the APK also had `libhebrewlive.so` without it and
a switch with **Перезапустить приложение**; 0.19.4.0 keeps only KleidiAI (Igor 01.12). The English/Russian
recognizer's bridge is its own library, `libhebrewforeign.so`.

**Speed**: every model call adds to a counter (`Speed.kt`): tokens per second and milliseconds per token of the
generation, tokens per forward pass (above 1 when guesses are taken) and the time to the first token. The live screen
shows it under the chips, each call of the history keeps it, and **Замер скорости** runs the same 20 phrases
(`SpeedTest.kt`, each first half, then whole) through a chosen translator with the switches as they are; the result
goes to the screen, the journal (`bench_speed`) and `bench.txt`.

**Угадывать по черновику 1B**: with it, a speed test of a model other than the 1B first translates the phrases with the
1B and gives each draft to the measured model as its guess (`NativeTranslator.hint`: the tokens of the prompt and the
draft join the earlier calls the guesses are looked up in). The second translation after a call uses it from 0.19.1.

### Second translation after the call (0.19.1)

- After a call, once my side is done, the «second» model (MiLMMT-4B Q4_K_M by default) translates every Hebrew line again, whole sentence, with the sentence before it on the same side as context. The live translator is closed first: one big model in memory at a time.
- With «Угадывать по черновику 1B» the live (1B) translation of each line is given to the 4B as its guess (`hint`): where the two agree the 4B takes several tokens per pass.
- A call that begins stops it at the next token; the lines done stay (`ru2` in the history), the rest follows after that call. It runs by itself for calls from the first start of 0.19.1 on; older calls have «Второй перевод (4B)» on the call's screen. Switch: «Второй перевод после звонка».
- The call's screen shows the 4B text, its speed and seconds, and «Сравнить с 1B» puts the live line under each one where it differs.

### Settings by section (0.19.1.1)

- Настройки opens on a list of sections, each with an icon and what is in it now: Звонки, Перевод, Записи, Модели, Скорость, Журнал; then Проверить разрешения and Для отладки. A tap opens the section on its own page (`settings/<section>`).
- A choice (`ChoiceRow`) shows its value in an outlined field with a caret, and its menu stays open while the screen is redrawn each second: the rows read `state.tick` (`watch`) instead of being rebuilt by `key(tick)`, which closed an open menu within a second.
- Модели has «Память»: which model is in memory now, the app's memory and the phone's free memory, and «Выгрузить сейчас» while a translator is loaded and idle.
- Модели lists the models we use (the spare ones left the catalog in 0.19.4.0). The shortlists moved to Скорость.
- Measured 30.11 on the Pixel: MiLMMT-4B as the live translator lags (a word 9.3 s late as a rule, the model busy 90 % of the call, against 2.6 s and 31 % for the 1B), so the 4B stays the second translation.

### KV cache and context (0.19.1.2)

- The translator keeps the longest common start of the last prompt in its context (`translator_jni.cpp`, `reused_tokens` in the journal; the second translation's calls write it too from 0.19.1.2). On the Pixel 30.11, 36 % of the 1B's prompt tokens came from the cache: the open sentence sits before the Russian context, and everything after it is read again.
- The context as pairs, one «Hebrew/Russian» line per earlier sentence (all of the prompt's start in the cache), was measured on the Mac 30.11 and dropped: chrF++ of the 1B fell from 50.6 to 28–30, the model translated the neighbouring sentence. More context in the present format is worse too (1 sentence 49.6, 2 47.7, 4 45.9); «Контекст: Нет» halves the prompt.

### Second translation: Gemma and no context (0.19.1.3)

- «Второй перевод после звонка» may be Gemma 4 E4B too: `DirectModel` sends the translator's prompt as Gemma 4's chat (`SecondPass.chatPrompt`: `<|turn>user … <turn|>`, the Russian already on the line starts the model's turn; it stops on `<turn|>`, id 106).
- «Контекст второго перевода» (Для отладки, `second_context`, 0 by default; Igor 30.11): on the Mac one sentence of context cost MiLMMT-4B 5 chrF++ on 376 phrases; on the Maccabi menu of 30.11 21:06 it helped.
- `SecondHostTest` runs the second translation of a recorded session on this computer through the host JNI build (`-Preplay.events=<session .jsonl> -Preplay.model=<GGUF> -Preplay.lib=<dir> -Preplay.settings=<catalog id>`).

### Reply cards in a call: the phone measurement (0.19.2.0)

- **Замер подсказок** (Настройки → Скорость, with Gemma 4 E4B on the phone) measures the reply-card prototype of the desktop repository (`experiments/call-prompter`, hebrew-live PR #49) on the phone: Gemma writes the cards for a call to Maccabi Dent before the call (the Mac's prompt v2, up to 1500 tokens), then picks 3 of the Mac's 26 cards for 15 invented clerk lines, alone and then with MiLMMT-1B loaded beside it (the 1B drafts the lines first).
- The journal gets `bench_prompter_cards` (Gemma's whole answer, tokens, times, memory), `bench_prompter_pick` (every pick, its time and whether a right card is among the three) and `bench_prompter`; the cards go to `files/prompter-<time>.json`, the line to the screen and `bench.txt`.
- No real numbers anywhere: the prompts and cards have placeholders ({ТЗ}, {ТЕЛ}, {ДР}, {ИМЯ}) only (`PrompterTest`).

### Removed in 0.19.4.0 (Igor 01.12)

- «Разбор звонка» and the spare models (MiLMMT-4B Q6_K, Gemma 4 E2B, Qwen3.5-4B) are out of the catalog; Gemma 4 E4B stays for the second translation and «Замер подсказок».
- The translator without KleidiAI, the KleidiAI switch and «Перезапустить приложение» (with the `Restart` activity).
- The test «Две модели сразу» (1B + 4B), «На английский» and «На иврит» under «Перевести» for recordings (Russian only, as on the desktop), the switches `translator` and `threads` that had no screen (the live translator runs on 4 threads).
- From the APK: `libsherpa-onnx-cxx-api.so` (nothing loads it) and BouncyCastle's Picnic tables (`org/bouncycastle/pqc/crypto/picnic/`, 1.2 MB; the app signs only the adb key's RSA certificate).

## Build

```sh
./scripts/fetch-deps.sh     # llama.cpp and KleidiAI at pinned commits, sherpa-onnx AAR, recognizer files; all SHA-256 checked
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

## Gemma's system prompt (0.19.1.4)

The second translation by Gemma 4 E4B uses the system prompt the Mac measured it with (chrF++ 62.1): the Hebrew line alone in the user's turn, the owner's words as the start of the model's turn. On the 21:06 call it fixed «позвоните 3» → «нажмите 3».

## Weekdays in the second translation (0.19.1.5)

The second translation goes through the same weekday check as the live one (`WeekdayGuard`), and the check takes «בימין», as the recognizer hears «בימים», before a letter day with its geresh. Call *6300 (30.11): «בימין א' עד ה' … ימי ו'» came out «с понедельника по пятницу … в четверг» from Gemma; now «с воскресенья по четверг … в пятницу».

## Fixes from call *6300 and a smaller APK (0.19.1.6)

- Greeting: «привет» and «приветствие» for a greeting שלום become «здравствуйте», as «мир» did.
- Heard as: «מכבי דן / דהיית שלום» → «מכבי דנט שלום», «בימין א'» → «בימים א'», «חמיש» → «חמש» (menu and number checks know «חמיש» too).
- R8 shrinks the release code without renaming (`app/proguard-rules.pro`): code 28 MB → 6 MB, APK 122 MB → 100 MB. The Hebrew recognizer (72 MB) stays inside the APK.

## Gemma faster after the call (0.19.1.7)

- The output shortlist works for Gemma 4 too (`patches/llama-output-rows.patch`: Gemma 4's head takes the shortlist's rows, 18,557 of 262k). Host replay of calls 21:06 and *6300: 20.3 → 17.9 s and 15.4 → 14.8 s, the same text but «нажмите 5».
- One load for the queue: after a call's second translation the model stays loaded for the next call that waits for one, and is closed after the last.
- «Потоки второго перевода» (debug screen), 6 by default.
- The call's button says the chosen model, «Второй перевод: Gemma 4 E4B», and shows again when the call was translated by another model than the chosen one: no need for «Перевести», which translates the whole call again with the live model (for another language).
