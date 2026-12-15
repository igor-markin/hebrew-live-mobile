# Hebrew Live for Android (trial build)

A self-contained trial of the Hebrew Live stack on one phone (Pixel 10 Pro XL, Tensor G5,
Android 17), with no Mac in the loop. The live screen is a port of the desktop's append-only screen
(`append_live.py`, `clause_mt.py` and their checks in the desktop repository); this repository holds only
the phone app.

```text
microphone (+20 dB, limiter) or call audio 16 kHz ─► sherpa-onnx zipformer2 (ivrit.ai, int8, CPU, 2 threads, beam 4 + meeting terms)
                                      │ words with times; a pause = endpoint (0.8 s of silence)
                                      ▼
                    append-only screen (live/AppendLive): a call at a clause end once a word after it is heard,
                    or before the first untranslated word waits too long; a pause or a sentence end closes the card
                                      │ the open sentence's words no earlier call translated: the draft
                                      ▼
                    Bergamot (Firefox's translator): he→en with Mozilla's tiny int8 model, then en→ru (3.0)
                                      │ a closed card is translated as a whole sentence: the final, by the same
                                      │ tiny he→en model, then en→ru
                                      ▼
                    screen: Hebrew above (translated words bright), Russian below; it is only ever added to
```

The app is text only (0.32.0, Igor 10.12): it listens to the other side and shows the translation. It has no voice
into the call and plays no translated voice.

| Part | Desktop | Android |
| --- | --- | --- |
| Recognition | zipformer2-66m streaming, sherpa-onnx | same model and hashes, sherpa-onnx 2.0.3 AAR, bundled in the APK (72 MB) |
| Pauses | Silero VAD | sherpa-onnx endpoint rules |
| Translation | MiLMMT-46-4B 4-bit MLX | Firefox's translator engine v0.6.0 (mozilla/translations, pinned commit): Mozilla's tiny he→en (draft and final) and en→ru 3.0, through English |
| Live screen | `append_live.py`, `clause_mt.py` | `live/AppendLive.kt`, `live/ClauseMt.kt`, `BergamotEngine.chunk` |
| Checks | weekday_guard, number_guard, menu_words, vocabulary | `live/WeekdayGuard.kt`, `NumberGuard.kt`, `MenuWords.kt`; `Vocabulary.kt` is kept but not used since 0.20.0 |
| Audio | microphone, phone call via scrcpy | microphone; during a phone call the other side's voice via the app's own shell process (Wireless debugging) |

The translation models are not in the APK: Настройки → Модели перевода downloads and deletes the two sets
(`ModelStore.kt`, `LangPacks`), each file with its size and SHA-256 pinned, both from Mozilla's Remote Settings CDN.
The big OPUS-MT he→en model of 0.32.0–0.32.1 is gone (Igor 11.12: «убери big»: worse than the draft in 3 of 8 phrases
of a call); 0.32.2 deletes `files/bergamot/heen-big` from the phone once.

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
| Ждать слово (`deadline`), Пауза в речи (`pause`) | not on screen since 0.20.2 (Igor 06.12); a saved value is dropped at launch | 3 s, 0.8 s |
| Уточнения (`recheck`) | a closed sentence whose number or day differs from its Hebrew is translated again: «(Уточнение: …)» | on |
| Уточнения внутри карточки (`recheck_split`) | the same for a sentence split off inside a card | off |
| Дни недели, Числа, Меню «нажмите» | the desktop's checks | on |

The 3 s default comes from a replay of a recorded call (below): with the desktop's 4.5 s the lag grew.

«Для отладки» also has, since 0.20.2, what «Языки» had: memory (`загружено`, `работает`, the app's RAM), space
(each model's size) and the English/Russian recognizers of the other side. The first run's setup has no
test call; back and «Готово» go to Главная.

## Text only (0.32.0)

Igor 10.12: «полностью удаляй русский голос — текст — ивритский голос. Оставляем только текст». Removed: the path
from my Russian speech through the Hebrew text to the Hebrew voice in the call (the «Сказать» button, `MyVoice`,
`CallVoice`, BlueTTS and its Hebrew letters-to-IPA model, Vosk Russian, the redirect and relay of the call's audio in
`CallAudioService`, the voice speed and the choice «Я говорю как»), and the other side's Russian voice read to me.
What stays of the call audio: the other side's voice for recognition, the microphone's mute (🎙️) and the call
recording. The history of 0.21–0.31 (the probes of voice into the call, my voice, BlueTTS) is in git.

On the first start of 0.32.0 the app deletes what the removed parts left on the phone and the models that are no longer
used (`Cleanup.kt`, once; the journal has `cleanup`): `bergamot/enhe`, `ruen` and `enru` (en→ru 2.1), everything in
`models/` except Parakeet and Kroko English, the temporary sound files in the cache and the saved voice choices.

## Both sides of a call (0.34.0)

The call recording is stereo: the other side on the left, me on the right (`Recorder.kt`). Igor 13.12: «склеить
финальную запись». The call's menu now saves it either as two tracks («Сохранить запись, две дорожки») or as one
(«Сохранить запись одной дорожкой», `Wav.mix`: both sides added sample by sample). The debug WAV («звук распознавания»)
stays the other side only.

My side is transcribed after the call from the right track. Until 0.33 it was heard as Hebrew only, so an interview
answered in English (call of 13.12) left no line of mine. With the English/Russian recognizer loaded, each phrase of
my side is now Hebrew, English or Russian as on the other side's «Определить сами» (`transcribeSide` "auto"), and is
translated from its own language; the journal's `me_auto` line counts the lines by language.

Hi-tech words said in Hebrew letters («מאנדיי», «דאטה אנג'ינירס», «קפקא», «רעג») come from the shared dictionary
(tirgum-core, topic `tech`) as English before the he→en model: before it, «Monday» became «понедельник» and
«engineers» «ангина».

## Louder microphone and meeting terms (0.35.0)

From the recording of the meetup of 14.12 (1:48 of a talk in a hall, scored against ivrit-ai whisper large-v3; the
comparison is `asr-candidates.md` of 15.12 in the assistant's project files):

- The microphone's sound gets +20 dB with a limiter before the recognizer (`MicGain`, switch «Усиливать микрофон»,
  on by default). The phone recorded the hall at -42.5 LUFS; the gain took WER from 31.8 % to 30.6 %. Calls are not
  touched. Noise suppressors are not used: RNNoise (34.1 %) and DeepFilterNet3 (40.8 %) cut the quiet consonants.
- The Hebrew recognizer decodes with `modified_beam_search` over 4 paths instead of greedy, and the terms typed in
  «Настройки → Перевод → Термины встречи» are its hotwords (score 1.5, word pieces from
  `assets/hotwords/bpe.vocab`, made from the model's `bpe.model`). On the talk with its 20 terms: same WER, 110 terms
  right of 135 against 101, about +25 % recognizer time on 2 threads. `blank_penalty` stays 0 (0.5-2.0: WER 32.8-38.5 %).
- The journal has `asr_terms` (how many hotwords a stream got) and the switches in `settings` (`mic_gain`, `terms`).

## Translator: Bergamot (0.20.0)

Igor 06.12: «полностью переходим на переводчик от файрфокс». The translator is Firefox's bergamot-translator
(`BergamotEngine.kt`, `cpp/bergamot_jni.cpp`), built from a pinned commit by CMake with the app, with the settings
Firefox runs these models with (beam 1, int8 shiftAlphaAll, shortlist). Mozilla trains only pairs with English, so
Hebrew to Russian is he→en then en→ru in one native call (`pivotMultiple`).

Since 0.24 the engine is v0.6.0 from the live repository mozilla/translations (`inference/`, what Firefox builds
its translator from; Igor 06.12), instead of browsermt/bergamot-translator of 12.05.2024: the same API, the library
target renamed to `bergamot-translator-source`. Checked 06.12 on the host build (x86, intgemm) with the phone's models
and settings: 100 phrases of calls give the same Russian word for word, 1.7–2.7 s for both engines in 3 runs. The
phone's ruy is not measured by that.

- **Модели перевода** in Настройки: two sets (`LangPacks`). Mozilla's tiny he→en 1.0 (`heen`) writes the drafts and the
  final text, and the second step to Russian, like the English calls, is en→ru 3.0 (`enru30`). A set downloads into
  `files/bergamot/<folder>/`, resumes after a break, is checked by SHA-256 and can be deleted (the translator is
  reloaded without it). A call needs both.
- Draft and final: the words of an open sentence go through the tiny model (`BergamotEngine.chunk`), and a closed
  sentence is translated again whole by the same model (`finalChunk`, from `AppendLive.refine`; the offline pass after a
  call and the translation of a saved call do the same). Since 0.32.2 `RawModel.finalDiffers` is false in the app, so
  the shortcut of a short call that takes the whole sentence's draft as its final is on.
- It is not a language model: no prompt, no forced prefix, no attention, no context. Each live call translates only
  the open sentence's words no earlier call covered (`BergamotEngine.chunk`), so the screen still only adds words; the
  final pass (always on) then translates the closed sentence whole.
- Each load translates one check phrase; when it is not Russian (most letters not Cyrillic) the new translator is
  dropped. The journal's `mt_loaded` line has the phrase and the output.
- Numbers and menus (`live/TranslatorText.kt`): the Hebrew the translator gets has numbers said in words as digits
  («בין שמונה לשתם עשרה» → «בין 8 ל-12», «בשמונים ושמונה» → «ב-88», «עשר וחצי» → «10:30») and «יש להקיש/הקישו N» as
  «לחצו N.», one menu item a sentence; the Russian has «НИШ» as «шекелей» and an English number word as digits.
- Gender and «ты» (`live/Gender.kt`, Igor 06.12): English «I» and «you» lose them. The speaker's gender comes from the
  Hebrew («אני חושבת») and holds for the call; the owner can set it on the live screen («Собеседник: М/Ж») and on the
  call's screen (the call is then translated again); the other way (the one the call is translated to) is the setting `me`, a man for now. The Russian is mended word for word:
  «я пришёл» → «я пришла», «ты ушла» → «ты ушёл» after «אתה», and «вы» → «ты» with its verbs when one person is spoken
  to («в иврите нет обращения на вы»): a call unless the Hebrew says «אתם», «-תם», «-כם». The journal's `gender` line
  has each change.
- Speed: every call adds to `Speed.kt` (ms per translation, the slowest, how many); the live screen and each call
  of the history show it.
- Measured 06.12 on 376 phrases of the Mac's test set (chrF++): Bergamot 53.5 against MiLMMT-1B 55.4 (difference
  −1.9, 95 % interval −3.9…+0.1); on recorded calls 40.9 against 33.7; invented numbers 7 against 15, weekdays 1
  against 6; 0.04 s a phrase against 0.31 s (Mac, Rosetta).

Removed in 0.20.0: MiLMMT, Gemma 4 and llama.cpp with KleidiAI, the second translation after a call, the reply-card
measurement, the speed tests, the model and shortlist choices, guessing, AlignAtt, unloading, the context switch and
the word list (`Vocabulary.kt` stays for a later return). The history of 0.9–0.19 is in git.

Removed in 0.32.0: the translations into Hebrew and from Russian (en→he, ru→en), en→ru 2.1 and the second try through it
for a lost digit, the number checks of the Russian side's own words and everything of the voice (above).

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

## Build

```sh
./scripts/fetch-deps.sh     # the translator engine (mozilla/translations) at a pinned commit, sherpa-onnx AAR, recognizer files; all SHA-256 checked
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleRelease   # JDK 17+, Android SDK 36, NDK 28.2.13676358, CMake 3.31.6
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
  computer build of the same JNI bridge (`scripts/host_jni.sh` builds `libbergamot_jni`) and a folder of the
  language sets (`-Preplay.model=<folder with heen/ and enru/>`): `scripts/asr_events.py` turns the WAV into the
  recognizer's events, `scripts/replay.sh EVENTS OUT [switches]` runs it, `scripts/replay_summary.py` prints the
  lag and the cards.

## Journal for tuning

Every launch writes `files/logs/<time>.jsonl`, one JSON line per event with `t` (ms since launch) and `ev`:
`app_start`, `mt_loaded`, `settings` (the control panel), `session_start` (settings), `input` and `silenced`,
`audio`, `asr_endpoint`, `mt` (each translator call: source, output, why it stopped, time), `append_chunk` (what a call added and the lag of each
word), `close_recheck`, `weekday_check`, `system` (memory, heat, battery temperature, CPU clocks),
errors and crashes. **Поделиться журналом** packs the journals of this and the previous launch, their WAVs
and the app's logcat into `Downloads/hebrew-live-log-<time>.zip` and opens the share sheet.
These files hold call audio and text: they stay on the phone until shared and must not be committed.

Each session also writes `files/sessions/<time>.jsonl` (one line per closed card: Hebrew, Russian, why it
closed, its audio times, the settings) and `<time>.wav` (16 kHz mono).
