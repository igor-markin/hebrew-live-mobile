# Call audio probe

Question: can an ordinary app (no Shizuku, no root) hear a phone call on Android 17?

The probe rotates five audio sources (MIC, VOICE_RECOGNITION, VOICE_COMMUNICATION, CAMCORDER,
UNPROCESSED) every 3 s and logs each second: audio mode, whether the speaker is the call device,
whether its accessibility service is on, level in dBFS, peak and `isClientSilenced`. It also writes
one WAV per source into `Android/data/dev.markin.callprobe/files/probe-*`.

Runs to compare: a call without speakerphone, with speakerphone, then both again with the
"Call Probe" accessibility service on. A silenced client logs `silenced=true` and about -120 dB.

`./build.sh` (needs `ANDROID_HOME`); the APK is in `out/call-probe.apk`.
