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
                                      │ the open sentence's words no earlier call translated
                                      ▼
                    Bergamot (Firefox's translator): he→en, then en→ru, Mozilla's tiny int8 models on the CPU
                                      │ a closed card is translated once more as a whole sentence (the final pass)
                                      ▼
                    screen: Hebrew above (translated words bright), Russian below; it is only ever added to
```

| Part | Desktop | Android |
| --- | --- | --- |
| Recognition | zipformer2-66m streaming, sherpa-onnx | same model and hashes, sherpa-onnx 2.0.3 AAR, bundled in the APK (72 MB) |
| Pauses | Silero VAD | sherpa-onnx endpoint rules |
| Translation | MiLMMT-46-4B 4-bit MLX | Firefox's translator engine v0.6.0 (mozilla/translations, pinned commit), Mozilla's he↔en and ru↔en models, through English |
| Live screen | `append_live.py`, `clause_mt.py` | `live/AppendLive.kt`, `live/ClauseMt.kt`, `BergamotEngine.chunk` |
| Checks | weekday_guard, number_guard, menu_words, vocabulary | `live/WeekdayGuard.kt`, `NumberGuard.kt`, `MenuWords.kt`; `Vocabulary.kt` is kept but not used since 0.20.0 |
| Audio | microphone, phone call via scrcpy | microphone; during a phone call the other side's voice via the app's own shell process (Wireless debugging) |

The translation models are not in the APK: Настройки → Языки downloads and deletes the language sets
(`ModelStore.kt`, `LangPacks`), each file from Mozilla's Remote Settings CDN with its size and SHA-256 pinned.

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
(each model's size, the files of 0.19 and before) and the English/Russian recognizer. The first run's setup has no
test call; back and «Готово» go to Главная.

## Voice into the call: probe (0.21.0)

Igor 06.12: «Я говорю на русском -> моментальный перевод на иврит и озвучка через TTS на иврите собеседнику. Мой голос
оригинальный не слышит человек». An ordinary app cannot play into a call or mute the call's microphone. The Pixel 10
Pro XL (Android 17) has an `in-call-playback` output (AUDIO_OUTPUT_FLAG_INCALL_MUSIC) mixed into `telephony-tx` with the
microphones, and the shell user holds CALL_AUDIO_INTERCEPTION, MODIFY_PHONE_STATE and MODIFY_AUDIO_ROUTING (dumpsys,
06.12). «Для отладки → Голос в звонок (проба)» lists the phone's Hebrew and Russian voices (`CallVoice.kt`, journal
`tts_voices`), plays each to Igor, and during a call speaks a Hebrew test phrase into it from the shell process
(`ICallAudio.playToCall`: 1 = `AudioManager.getCallUplinkInjectionAudioTrack`, 2 = an AudioTrack of
USAGE_CALL_ASSISTANT), mutes and unmutes the microphone and measures its level (`call_voice*` in the journal). Whether
the other side hears the phrase, and not Igor, with the microphone muted is what the probe is for.

Calls on 06.12 (0.21.0.1): the other side heard the phrase both ways, and did not hear Igor with the microphone muted.
But muting silences every capture: `micLevel` gave −120 dBFS, and the call recording had no Igor in it. So 0.21.1
probes the call through the app: «Звонок через приложение» (`ICallAudio.redirect`) sets MODE_CALL_REDIRECT from the
shell process, relays the other side (`getCallDownlinkExtractionAudioRecord`) to the earpiece and leaves the
microphone to the app, while «В звонок 1» still injects into the uplink. It ends with the call, after 10 minutes, with
«Звонок как обычно», or with the shell process (the mode request dies with its binder). Journal: `call_voice_redirect`.

Call at 12:20 (0.21.1.0): the mode became CALL_REDIRECT, the other side heard only the Hebrew phrase and not Igor. But
Igor heard nothing from the earpiece, the app's session ended on the new mode (fixed in 0.21.1.1: `inCall` counts mode
5), and at 12:27 the call ended while redirected and the mode stayed until the shell process died (a read() waiting for a
downlink that never came). 0.21.1.2: a watchdog asks Telecom every 0.5 s and gives the mode back; the relay goes to the
earpiece («Через приложение: трубка») or the loudspeaker as media («…: динамик»), and logs the other side's level and
the route every second (logcat `HebrewLiveCall`).

Call at 12:53 (0.21.1.2): in the redirect the app hears Igor (`micLevel` −29 dBFS, not muted) and the Hebrew phrase
goes out. But the watchdog could not ask Telecom from the shell process («SystemFeaturesCache not initialized»), so the
mode and the relay stayed after the call. 0.21.1.3: the app, which follows calls (`CallWatch`), confirms the call every
2 s (`redirect(true)` again) and turns the redirect off when the call is gone; the shell ends it after 6 s without a
confirmation.

## My voice in Hebrew (0.22)

Since 0.22.5 both voices of a call are chosen in Настройки → Голоса (Igor 06.12: «надо выбирать голос TTS мною в
настройках»): the Hebrew one the other side hears instead of me and the Russian one I hear the other side in, each with
«Послушать». Only the phone's own voices (no network); the choice is kept.

The call screen has three modes (Igor 06.12: «переключатель или режим рации», «типа голосовые сообщения делаю»):
«Говорю сам» (the call as usual), «Перевожу» (every phrase after a 0.8 s pause) and «Рация» (only what is said while
the button is held, sent on release). In the last two the call goes through the app, relayed to the loudspeaker (the
earpiece stayed silent in 0.21.1.2), so the other side hears only the Hebrew voice. `MyVoice.kt`: the microphone from
the shell process (`ICallAudio.startMine`, VOICE_COMMUNICATION, else VOICE_RECOGNITION) → Vosk small streaming Russian
(`VoskPack.kt`, 28.6 MB, downloaded in the settings) → Bergamot ru→en→he → the phone's Hebrew voice into the call
(`CallVoice.toCall`, the uplink injection track). The other side's gender (the chip «Собеседник», else as heard, else
a man) goes in as an address in front of the English, «Madam,» or «Sir,», and its Hebrew is cut off (`MyText.kt`,
after Moryossef et al. 2019). Measured on the tiny en→he model (host build, 12 phrases): «I told her:» changed nothing,
«Madam,» gave the feminine in all 10 phrases with a gender. The first switch of a call says a ready warning
(`MyVoice.INTRO`, as short as it can be since 0.23.4: «אני מדבר דרך מתרגם.», «I speak through a translator»). The relay prefers connected headphones to the loudspeaker. Journal: `my_voice_*`.

First try on 0.22.0 (13:26): the microphone from the shell process as VOICE_COMMUNICATION gave nothing but silence
(−90 dBFS) while the call went through the app, and came alive the moment it stopped; Vosk heard empty phrases, so
nothing was translated or said. 0.22.2 opens VOICE_RECOGNITION first (−29 dBFS in the same mode at 12:53), then MIC,
then VOICE_COMMUNICATION, and moves to the next source when one stays silent for 2.5 s (`my_voice_source*`).

Call at 13:42 (0.22.2): the warning and all six phrases went into the call (`call_voice ok`), 2–4 s from the end of
a phrase to its Hebrew. «Madam,» in front left «you» masculine when it came later in a long sentence («ואתה תשמע»), so
0.22.3 mends the Hebrew for a woman (`MyText.feminine`: «אתה» → «את» and the verb after it). 0.22.3 also says the other
side's finished cards in Russian to Igor alone while the call goes through the app (`voice_to_me`, its own TTS engine);
in «Перевожу» the microphone is not listened to while it speaks, and pressing «Рация» stops it.

Call at 13:53 (0.22.3): the feminine held («את שומעת», «ואת יכולה», «שאת הולכת»), but 4 of 9 Russian phrases started
while Igor held «Рация» («голос перебивает меня»): a card that closes while the button is held now waits for its
release (0.22.4).

### My own voice: BlueTTS (0.23)

Igor 06.12: «мне очень нужна возможность клонировать мой голос и делать озвучку моим голосом», «без цены, только
локально», «нужно, чтобы это работало моментально»; after hearing the clone of his voice note: «Похож, встраивай».
[BlueTTS](https://github.com/maxmelichov/BlueTTS) BlueV3 (MIT) speaks Hebrew offline and takes a voice from a few
seconds of speech. `blue/`: `BlueText.kt` (the IPA normalisation and the ids `<he>`…`</he>`, numbers in Hebrew words),
`BlueG2P.kt` (RenikudPlus letters → IPA, one model run a phrase, gender of «you» from the other side), `BlueTts.kt`
(duration → text encoder → 8 flow steps → vocoder at 44.1 kHz; the voice from a recording by the reference encoder),
`BlueVoice.kt` (the app's side). Checked on the host JVM against the Python package: the IPA is the same on 10
phrases, the fp32 graphs give the same sound (max difference 2.5·10⁻⁴). On 4 CPU cores: load 1.6 s, a phrase 0.3–0.6 s.

Настройки → Голоса → «Мой голос»: read the text on the screen for up to 15 s, or «Выбрать файл» (any sound Android
decodes, its first 20 s, or a BlueTTS voice `.json`). The sound is cleaned here: rumble under 70 Hz out, silence at the
ends cut, −20 dBFS RMS, peaks under −2 dBFS; the voice (`me.json`, `me.wav`) is chosen for the call by itself. «Мой
голос» and the bundle's men's voices stand first in the Hebrew list, each with ▶. In a call, a «blue:…» voice goes
through BlueTTS at 24 kHz into the same uplink track as the phone's voice; if BlueTTS fails, the phone's voice says the
phrase. The models are not in the APK: from a computer, into
`/sdcard/Android/data/com.markin.hebrewlive/files/models/bluev3/` (`onnx/*`, `voices/*`,
`frontend/renikud/model.int8.onnx`, about 0.6 GB). ONNX Runtime's Java API is `onnxruntime-android` 1.28.0's; its JNI
library is relabelled to sherpa-onnx's ONNX Runtime 1.28.2, the one native copy (`scripts/ort_vers_patch.py`). Journal: `blue_load`, `blue_say`, `blue_record`,
`blue_clone`.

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

- **Языки** in Настройки: one set per language, to and from English. Иврит is he→en 1.0 and en→he 1.0, Русский is
  en→ru 2.1 and ru→en 2.1 (`LangPacks`). A set downloads into `files/bergamot/<pair>/`, resumes after a break, is
  checked by SHA-256 and can be deleted (the translator is reloaded without it). A call needs both.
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
  call's screen (the call is then translated again); mine is the setting `me`. The Russian is mended word for word:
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
the word list (`Vocabulary.kt` stays for a later return). Files of 0.19 and before (`files/models/`) are shown under
Языки → Место and go with «Удалить старые модели». The history of 0.9–0.19 is in git.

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
  language sets (`-Preplay.model=<folder with heen/, enru/>`): `scripts/asr_events.py` turns the WAV into the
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
