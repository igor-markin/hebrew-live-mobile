# Third-party libraries

Checked on 2026-11-29 against the licence published by each project; updated for 0.38.0 on 2026-12-16, when the
phone's own recognizer and translator, their models and the word lists were removed (the app bundles and downloads no
models any more; recognition and translation run on the owner's Mac).

## Libraries

| Library | Licence |
| --- | --- |
| [OkHttp](https://github.com/square/okhttp) 4.12.0 with Okio (the WebSocket to the Mac) | Apache 2.0 |
| [libadb-android](https://github.com/MuntashirAkon/libadb-android) 3.1.1 (on-device adb client) | GPL-3.0-or-later OR Apache-2.0; used under Apache 2.0 |
| [spake2-java](https://github.com/MuntashirAkon/spake2-java) 2.2.1 (adb pairing, a separate native library) | LGPL-3.0 |
| [Conscrypt](https://github.com/google/conscrypt) 2.5.3 (TLS 1.3 for adb pairing) | Apache 2.0 |
| [Bouncy Castle](https://www.bouncycastle.org/) bcprov 1.81 (the adb key's certificate) | MIT |
| AndroidX, Jetpack Compose, Kotlin coroutines | Apache 2.0 |

## Still to do before a public build

- An "About" screen in the app with these credits and links.
- A licence for this repository's own code: there is none yet.
