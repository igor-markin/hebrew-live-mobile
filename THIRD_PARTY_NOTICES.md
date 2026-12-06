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
