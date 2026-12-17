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
    // A second recording beside the first (my own side, VOICE_UPLINK, for the call recording); same pipe format.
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
    // Mutes or unmutes the microphone (AudioManager.setMicrophoneMute); returns the state after and the audio mode.
    String micMute(boolean on) = 11;
    // A VoIP call (WhatsApp, Telegram; 0.26.0 probe, T-497): each capture source for `ms` as the shell (opened? level,
    // zeros, silenced), and the players and recordings Android lists now. Not while this service records.
    String captureProbe(int ms) = 19;
    // Trial 16.12 (T-737): the call redirected (MODE_CALL_REDIRECT). The other side's voice
    // (getCallDownlinkExtractionAudioRecord) is played to Igor by this service: `output` 0 as a voice call, 1 as media
    // (headphones when connected, else the loudspeaker), 2 as media on the earpiece. Igor's microphone goes into the call
    // (getCallUplinkInjectionAudioTrack). `on` true again each 2 s keeps it on; without it for 6 s it ends.
    // The state, the steps' times, or why not.
    String redirect(boolean on, int output) = 13;
    // The other side's loudness in the redirect, 0..1.
    String relayVolume(float gain) = 17;
    // One line on the redirect: levels of both sides, seconds relayed, output device; "" when off.
    String relayInfo() = 20;
    // Ends the shell process (a newer one replaces it, or «Остановить»).
    void destroy() = 16777114;
}
