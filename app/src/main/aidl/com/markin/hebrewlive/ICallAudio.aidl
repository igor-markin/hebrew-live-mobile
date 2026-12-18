package com.markin.hebrewlive;

// Runs in the shell process Shizuku starts for the app (uid 2000), which may record call audio.
interface ICallAudio {
    // Starts recording `source` (MediaRecorder.AudioSource); returns the read end of a pipe
    // carrying 16 kHz mono 16-bit little-endian PCM, or null when recording could not start.
    // Stops whatever this service recorded before.
    ParcelFileDescriptor start(int source) = 1;
    // 1 when Android silences this recording, 0 when it is audible, -1 when not recording.
    int silenced() = 2;
    // Short description of the last start or of its error, for the status line.
    String info() = 3;
    void stop() = 4;
    // Sends one key to the window in front (the dialer): KeyEvent.KEYCODE_0..9, STAR, POUND. 0 when `input` ran.
    int key(int keyCode) = 7;
    // Lets `pkg` follow calls as a non-UI InCallService (app op MANAGE_ONGOING_CALLS), for real DTMF tones and
    // answering, and answer a ringing call itself (ANSWER_PHONE_CALLS). The output of `appops set` and `pm grant`.
    String allowCallControl(String pkg) = 8;
    // Mutes or unmutes the microphone (AudioManager.setMicrophoneMute); returns the state after and the audio mode.
    String micMute(boolean on) = 11;
    // Ends the shell process (Shizuku's own transaction code for a user service).
    void destroy() = 16777114;
}
