# Tirgum Live for Android (trial build)

The phone app of [Tirgum Live](https://github.com/igor-markin/tirgum-live): live Hebrew-to-Russian text for phone calls and conversations nearby. Everything runs on the owner's own devices, a phone and a Mac, with no cloud. Inside the app it is still called Hebrew Live.

<!-- DEMO: put the 60–90 s live call video here when it is recorded -->

Up to 0.37.0 the phone recognized and translated by itself, with Mozilla's compact Bergamot as the translator: 0.13–0.46 s per phrase, and the final phrase on screen 0.7–2.1 s after the speaker stopped, measured on real calls. Bergamot got the meaning right in 65 of 100 Common Voice phrases. Since 0.37.0 the phone is only a client, and the Mac's larger models do the work (87 of 100 for the 1.8B model, see Tirgum Live):

- it captures the audio (the other side of a phone call, or the microphone);
- it sends the audio to the Tirgum core server on the owner's Mac over Tailscale;
- it shows the Hebrew and the Russian the Mac sends back.

Recognition and translation run on the Mac. The phone's own recognizer and translator were removed in 0.38.0 and are
in git history up to 0.37.0.

```text
call audio (shell process) ─┐
                            ├─► 16 kHz PCM over a WebSocket (wss, Tailscale) ─► Tirgum core on the Mac
microphone (+20 dB, limiter)┘                                                  recognizes and translates
                                                                                       │
screen of the call / microphone ◄── {"t":"partial"} Hebrew heard so far + draft Russian ◄┘
                                     {"t":"card"} a closed phrase's draft
history, call recording              {"t":"final"} a phrase: Hebrew + Russian (replaces its draft)
```

The app shows text only. It plays nothing into a call and speaks no translation aloud.

## The Mac link (`MacLink.kt`)

- The address is a build property (`-PmacUrl=wss://<mac>.<tailnet>.ts.net:8770/ws`). It is kept out of the
  repository and can be changed on the screen «Перевод на Маке». Tailscale Serve terminates TLS on the tailnet and
  lets in only the logins on the Mac's allow list.
- Protocol (the docstring of `core/server.py` in igor-markin/tirgum-live):
  - phone to Mac: `hello` (device, mode `call` or `meeting`, `other_gender` `"f"`, `"m"` or null), `gender` (the same
    when the owner changes it), binary PCM frames of 100 ms, and `ping`;
  - Mac to phone: `ready`, `busy`, `hb` once a second, `pong`, `partial` (`he`, and the draft `ru`), `card` (`id`,
    `he`, `ru`, `closed`, `final`), `final` (`id`, `he`, `ru`, times) and `err`.
- Drafts (0.39.0): the open phrase shows its Hebrew and, under it, its draft Russian (`partial.ru`, marked ✎); a closed
  phrase waiting for its final pass stays as a «черновик» card (`card` with `closed`), and its `final` replaces it in
  place by `id`. A Mac that sends only `partial.he` and `final` works as before.
- The other side's gender (0.39.0): «Собеседник 👩 Женщина / 👨 Мужчина / ❔ Авто» on the call screen and on «Перевод на
  Маке», a sign and a word, the chosen one filled, framed and ticked. Every call starts as 👩 (as in 0.24.6–0.35.0);
  «Авто» lets the Mac guess from the Hebrew. It goes to the Mac at once and in every `hello` after a reconnect, the
  call's history keeps it (`other_gender`), and it is back to 👩 for the next call. A Mac without this ignores it.
- The Mac says it is alive once a second. After 3 s with no word from it, the screens show «Мак недоступен», large.
  Audio read meanwhile is thrown away, never queued, and the link tries again every 2 s.
- Every session goes through the Mac: a call (autostart or a press) and the microphone. `Core` owns the session and
  gives the link a sink:
  - the Mac's phrases become the call screen's cards, the answering machine's menu strip (`live/IvrMenu.kt`) and the
    history's lines;
  - every block of audio read also goes to the call recording, whether the Mac is reachable or not.
- The Mac's state is always shown as a word, a sign and a colour, never a colour alone: «✓ Мак на связи · 32 мс»,
  «… Подключаюсь к Маку», «⛔ Мак занят», «✕ Мак недоступен».
- The Mac records every session (WAV and transcript) on the Mac itself.

## Phone calls

During a call Android silences the microphone of every ordinary app, so the app cannot hear the call by itself. The
app gets there without Shizuku or a computer:

1. Its own adb client (`adb/`, libadb-android) pairs once with Wireless debugging. The six-digit code goes into a
   notification.
2. It connects to adbd on the phone and starts `shell/ShellMain` with `app_process` from the APK.
3. That process runs as the shell user (uid 2000) and hands its `CallAudioService` binder to the app through
   `shell/ShellProvider`, which checks the shell uid and a per-install token.
4. It records `VOICE_DOWNLINK` (the other side) and passes 16 kHz PCM to the app through a pipe (`CallAudio`,
   `CallStream`). The call recording also takes my side (`VOICE_UPLINK`, a second stream) and is saved as stereo Opus
   (`Recorder.kt`).

Further details:

- The call service (`CallService`) sees a call by the audio mode. With autostart on, it opens the call's screen and
  starts the session.
- `CallWatch` (an `InCallService` with no UI) gives the contact's name, the call's mute and DTMF for the menu strip.
- The process lives until the phone restarts. After an app update the running process starts the new APK's own copy
  (`ICallAudio.relaunch`).
- After a reboot, the owner switches Wireless debugging on and presses «Запустить». Android 17 refuses the app's own
  `adb_wifi_enabled` write.
- Every start goes to the journal as `shell_link`.

«Пробный звонок» plays a file as the other side of a call, through the same Mac link, without a real call.

## Install, privacy, licences

- [INSTALL.ru.md](INSTALL.ru.md): how to install the APK, the restricted-settings step and the one-time Wireless
  debugging pairing (in Russian).
- [PRIVACY.md](PRIVACY.md): what the app keeps on the phone and what goes over the network.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [NOTICE](NOTICE): the libraries with their licences.

## Build

```sh
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleRelease -PmacUrl=wss://<mac>.<tailnet>.ts.net:8770/ws   # JDK 17+, Android SDK 36
adb install -r app/build/outputs/apk/release/app-release.apk
```

Nothing is fetched besides the Gradle dependencies: no native build, no models. The release APK is about 7 MB. It is
signed with the local debug key, because it is a trial build for one phone, not for distribution.

On its first start 0.38.0 deletes what the phone's own recognizer and translator left behind, once (`Cleanup.kt`; the
journal has `cleanup`):

- the downloaded models in `files/bergamot` and `files/models`;
- the saved switches that went with them.

## Tests

- `./gradlew testDebugUnitTest` runs all unit tests, including the Compose screens under Robolectric (`ScreensTest`;
  `-Pscreens.out=<dir>` saves them as PNG).
- `testReleaseUnitTest` cannot run `ScreensTest`, because the test activity's manifest (`ui-test-manifest`) is a
  debug-only dependency.

## Journal

Every launch writes `files/logs/<time>.jsonl`: one JSON line per event, with `t` (ms since launch) and `ev`. The events
include:

- `app_start` and `settings`;
- `session_begin` and `session_end`;
- the Mac link: `mac_start`, `mac_online`, `mac_lost`, `mac_busy`, `mac_err`, `mac_stop`;
- the call audio: `shell_link`, `call_access`, `call_watch`, `uplink`, `dtmf`;
- `system` (memory, heat, battery, CPU clocks), errors and crashes.

«Сохранить журнал» saves the journals to `Downloads/Hebrew Live`, and «Отправить» opens the share sheet. These files
hold call text: they stay on the phone until shared and must not be committed.
