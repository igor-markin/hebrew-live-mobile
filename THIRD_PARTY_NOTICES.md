# Third-party models, data and libraries

Checked on 2026-11-29 against the licence published by each project.

## Models

| What | Where it comes from | Licence | In the APK? | What it asks of us |
| --- | --- | --- | --- | --- |
| Hebrew streaming recognizer zipformer2-66m | [ivrit-ai/zipformer2-66m-streaming-he](https://huggingface.co/ivrit-ai/zipformer2-66m-streaming-he) (ivrit.ai, from Zengwei's icefall zipformer) | CC BY 4.0 | yes, `assets/asr` | credit ivrit.ai, link the licence, say if changed (not changed) |
| English/Russian recognizer NeMo Parakeet TDT 0.6B v3 (int8) | [nvidia/parakeet-tdt-0.6b-v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3), ONNX by [csukuangfj](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8) | CC BY 4.0 | no, downloaded on press | credit NVIDIA, link the licence |
| My Russian speech: Vosk small streaming Russian (zipformer, int8) | [alphacep/vosk-model-small-streaming-ru](https://huggingface.co/alphacep/vosk-model-small-streaming-ru), ONNX by [csukuangfj](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16) (checked 06.12.2026) | Apache 2.0 | no, downloaded on press | keep the licence notice |
| Translator: Mozilla Firefox Translations models he→en 1.0, en→he 1.0, en→ru 2.1, ru→en 2.1 (tiny, int8) | [Firefox Remote Settings](https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/translations-models/records), [mozilla/firefox-translations-models](https://github.com/mozilla/firefox-translations-models) | MPL 2.0 (repository licence) | no, downloaded on press (Настройки → Языки) | keep the licence notice; changes to MPL files stay MPL (not changed) |
| Hebrew voice and my cloned voice: BlueTTS BlueV3 (ONNX: duration, text encoder, vector estimator int8, vocoder, reference encoder; the men's voices) | [notmax123/BlueV3-onnx](https://huggingface.co/notmax123/BlueV3-onnx), code ported from [maxmelichov/BlueTTS](https://github.com/maxmelichov/BlueTTS) (checked 06.12.2026) | MIT (model card and repository) | no, put on the phone from a computer (`models/bluev3`, about 0.6 GB) | keep the copyright and licence notice |
| Hebrew letters to IPA for BlueTTS: RenikudPlus, quantized here to int8 | [notmax123/RenikudPlus](https://huggingface.co/notmax123/RenikudPlus) (weights: Apache 2.0), the bundle's `frontend/renikud`; runtime ported from `renikud-plus` 0.5.0 ([PyPI](https://pypi.org/project/renikud-plus/): MIT). The GitHub repository's LICENSE file reads CC BY 4.0 (checked 06.12.2026) | Apache 2.0 weights, MIT runtime; CC BY 4.0 in the repository | no, with BlueTTS | keep the notices; credit the author and say it was changed (quantized to int8) |
| Translator, optional: OPUS-MT transformer-big he→en (Helsinki-NLP, Tatoeba opusTCv20210807+bt, 2022-03-13), converted for Bergamot 08.12 (intgemm8, vocab padded to 60272, SentencePiece ids renumbered) | [original](https://object.pouta.csc.fi/Tatoeba-MT-models/heb-eng/opusTCv20210807+bt_transformer-big_2022-03-13.zip), [model card](https://huggingface.co/Helsinki-NLP/opus-mt-tc-big-he-en); converted files in [tirgum-models models-v3-heen-big](https://github.com/igor-markin/tirgum-models/releases/tag/models-v3-heen-big) | CC-BY 4.0, © Language Technology Research Group, University of Helsinki | no, downloaded on press (Настройки → Языки) | attribution and the list of changes (this row) |

## Data

| What | Where it comes from | Licence | What it asks of us |
| --- | --- | --- | --- |
| Word lists `assets/lex/{he,ru,en}.txt` (top 50k / 50k / 30k words) | [hermitdave/FrequencyWords](https://github.com/hermitdave/FrequencyWords), OpenSubtitles 2018 | CC BY-SA 4.0 (content) | credit, link the licence; the lists (and any changed version of them) stay CC BY-SA 4.0. The app code is not affected |

## Libraries

| Library | Licence |
| --- | --- |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.3 AAR | Apache 2.0 |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) 1.28.2 (inside the sherpa-onnx AAR); its Java API from onnxruntime-android 1.28.0 (`classes.jar`, and the JNI library with its symbol version relabelled to 1.28.2 by `scripts/ort_vers_patch.py`) | MIT |
| [libadb-android](https://github.com/MuntashirAkon/libadb-android) 3.1.1 (on-device adb client) | GPL-3.0-or-later OR Apache-2.0; used under Apache 2.0 |
| [spake2-java](https://github.com/MuntashirAkon/spake2-java) 2.2.1 (adb pairing, a separate native library) | LGPL-3.0 |
| [Conscrypt](https://github.com/google/conscrypt) 2.5.3 (TLS 1.3 for adb pairing) | Apache 2.0 |
| Firefox's translator engine v0.6.0 ([mozilla/translations](https://github.com/mozilla/translations) `inference/`, pinned commit) with its Marian fork, SentencePiece, ruy, ssplit, PCRE2 | MPL 2.0 (Marian MIT, SentencePiece and ruy Apache 2.0, PCRE2 BSD) |
| [Bouncy Castle](https://www.bouncycastle.org/) bcprov 1.81 (the adb key's certificate) | MIT |
| AndroidX, Jetpack Compose, Kotlin coroutines | Apache 2.0 |

## Still to do before a public build

- An "About" screen in the app with these credits and links (CC BY needs the credit where users see the work).
- A licence for this repository's own code: there is none yet.
