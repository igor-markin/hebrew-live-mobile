package com.markin.hebrewlive;

// Runs in the app's own shell process (shell/ShellMain, uid 2000), which may record call audio.
interface ICallAudio {
    // Starts recording `source` (MediaRecorder.AudioSource); returns the read end of a pipe
    // carrying 16 kHz mono 16-bit little-endian PCM, or null when recording could not start.
    // Stops whatever this service recorded before, the second recording too.
    ParcelFileDescriptor start(int source) = 1;
    // 1 when Android silences this recording, 0 when it is audible, -1 when not recording.
    int silenced() = 2;
    // Short description of the last start or of its error, for the status line.
    String info() = 3;
    void stop() = 4;
    // A second recording beside the first (my own voice, VOICE_UPLINK, for the call recording); same pipe format.
    ParcelFileDescriptor startSecond(int source) = 5;
    void stopSecond() = 6;
    // Sends one key to the window in front (the dialer): KeyEvent.KEYCODE_0..9, STAR, POUND. 0 when `input` ran.
    int key(int keyCode) = 7;
    // Lets `pkg` follow calls as a non-UI InCallService (app op MANAGE_ONGOING_CALLS), for real DTMF tones.
    // The output of `appops set`, or "error: …".
    String allowCallControl(String pkg) = 8;
    // Starts a shell process from `apk` (the app's updated APK) with `version`, the same way adb started this one;
    // this one goes on until the app ends it (destroy). "ok", or why not. Since versionCode 42: an older process
    // does not have it.
    String relaunch(String apk, int version) = 9;
    // Voice into the call (0.21.0 probe, Igor 06.12: TTS in Hebrew to the other side, my own voice not heard).
    // Plays 16-bit mono PCM at `rate` from `pcm` (after `skip` bytes) into the call's uplink: `how` 0 through
    // AudioManager.getCallUplinkInjectionAudioTrack, 1 through an AudioTrack of USAGE_CALL_ASSISTANT. Returns what
    // happened (route, frames, error). Blocks until played.
    String playToCall(in ParcelFileDescriptor pcm, int skip, int rate, int how) = 10;
    // Mutes or unmutes the microphone (AudioManager.setMicrophoneMute); returns the state after and the audio mode.
    String micMute(boolean on) = 11;
    // The microphone's level over `ms` (VOICE_RECOGNITION), in dBFS, and the audio route, for the probe.
    String micLevel(int ms) = 12;
    // Call through the app (0.21.1 probe, Pixel 06.12: muting the microphone silences every capture, -120 dBFS, so the
    // app could not hear Igor while the other side did not). `on`: the audio mode becomes MODE_CALL_REDIRECT, the
    // other side's voice (getCallDownlinkExtractionAudioRecord) is relayed to Igor (`output` 0 the earpiece, 1 the
    // loudspeaker), the microphone no longer feeds the call and stays free for the app. `off` gives the mode back to
    // the dialer. While on, the app calls it again every 2 s while the call goes on; 6 s without it, 10 minutes, or
    // the end of this process end it. Returns the state after.
    String redirect(boolean on, int output) = 13;
    // My own voice for the translation into Hebrew (0.22, Igor 06.12): a third recording beside the other two, of
    // `source` (VOICE_COMMUNICATION: the microphone, with echo cancelling where the phone has it), during a call
    // through the app. Same pipe format; null when it could not start ([info] says why).
    ParcelFileDescriptor startMine(int source) = 14;
    void stopMine() = 15;
    /** The other side's loudness in the redirect, 0..1 (0.24.5: the balance against the Russian said to me). */
    String relayVolume(float gain) = 17;
    // The input events of `ms` (0.26.0, a headset's mute button as «Рация»): `getevent -lt` run as the shell, its
    // device list and key lines, at most 16 KB.
    String inputEvents(int ms) = 18;
    // A VoIP call (WhatsApp, Telegram; 0.26.0 probe, T-497): each capture source for `ms` as the shell (opened? level,
    // zeros, silenced), and the players and recordings Android lists now. Not while this service records.
    String captureProbe(int ms) = 19;
    // Ends the shell process (a newer one replaces it, or «Остановить»).
    void destroy() = 16777114;
}
