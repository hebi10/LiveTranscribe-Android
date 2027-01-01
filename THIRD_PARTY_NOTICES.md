# Third-party notices / 제3자 라이선스

This project is a personal derivative of [LiveCaptionN](https://github.com/chartmann1590/LiveTranscribe-Android), distributed under the MIT License. Preserve the original copyright notice in [LICENSE](LICENSE).

## Components in the online-only version

The Android app sends consented audio or recognized comic text to the operator's HTTPS and WebSocket relay. The relay uses a server-side credential to call the OpenAI APIs for speech recognition and translation.

| Component | Purpose |
| --- | --- |
| AndroidX, Jetpack Compose, Material 3, Kotlin and coroutines | App UI, settings and task management |
| OkHttp | HTTPS and secure WebSocket connections to the operator's relay |
| Google ML Kit Text Recognition for Latin, Japanese and Chinese scripts | Bundled on-device OCR for comic pages and selected images. Images stay on the device. |
| Google Mobile Ads SDK (Next-Gen) and User Messaging Platform | Home banner and ad consent management |
| Google Play Billing and Play Integrity | Existing ad-removal subscriptions and verification. The gated time-pack checkout uses Play Billing and server purchase verification. |
| AndroidX Credentials, Google Identity and Firebase Authentication | Google sign-in and reauthentication when time metering is enabled |
| Firebase Admin SDK, Cloud Firestore client, Google Auth and cryptography | Optional server-side identity checks, transactional usage records, Play authorization and protected deletion retries |
| Google Play In-App Updates | App update availability and installation prompts |

See the [Android dependencies](app/build.gradle.kts), [relay dependencies](server/requirements-free-relay.txt) and [privacy audit](PRIVACY_AUDIT.md). Retain the applicable copyright notices and license terms for the components distributed in each build, including transitive dependencies.

## Earlier offline builds

Earlier releases used the components below for local recognition and translation. The online-only version no longer packages the engines or downloads the model files. The historical sources and license files are linked to the [pre-change source revision](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/README.md) so that attribution remains available for earlier distributions.

| Component | Historical use | License and attribution |
| --- | --- | --- |
| [Qwen3-ASR 0.6B](https://huggingface.co/Qwen/Qwen3-ASR-0.6B) | On-device speech recognition with downloaded int8 ONNX model files. | Qwen Team, Apache License 2.0. [License](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/licenses/Qwen3-ASR-LICENSE.txt) and [model/export provenance](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/licenses/Qwen3-ASR-PROVENANCE.md). |
| [Hy-MT2 1.8B](https://huggingface.co/tencent/Hy-MT2-1.8B-GGUF) | Korean translation with downloaded Tencent Q4_K_M GGUF weights. | Tencent, Apache License 2.0. [License](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/licenses/Hy-MT2-LICENSE.txt). |
| [llama.cpp](https://github.com/ggml-org/llama.cpp) | CPU translation runtime. | MIT License. [License](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/licenses/llama.cpp-LICENSE.txt). |
| [sherpa-onnx 1.13.8](https://github.com/k2-fsa/sherpa-onnx/tree/v1.13.8) | Native Android speech and language-identification runtime. | Apache License 2.0. [License](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/licenses/sherpa-onnx-LICENSE.txt). |
| [Whisper Tiny](https://github.com/openai/whisper) | Bundled multilingual int8 acoustic language identification. | OpenAI, MIT License. [License](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/licenses/Whisper-LICENSE.txt) and [support provenance](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/licenses/support-PROVENANCE.md). |
| [Silero VAD](https://github.com/snakers4/silero-vad) | Bundled voice activity detection. | Copyright (c) 2020-present Silero Team, MIT License. [License](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/model-licenses/SILERO-MIT.txt). |

The earlier [model catalog](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/java/com/charles/livecaptionn/models/OfflineModelCatalog.kt) recorded pinned revisions, sizes and hashes. The Qwen export credited Wasser1462's Qwen3-ASR ONNX work. Build inputs are documented in the archived [language identification](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/scripts/prepare_language_id.py), [speech support](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/scripts/prepare_speech_support.py) and [native translation](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/scripts/prepare_native_translation.py) scripts.

When redistributing earlier builds or model files, preserve the [original notices](https://github.com/hebi10/LiveTranscribe-Android/blob/cbe4d199cad079aeab5943059c75929056e999e0/app/src/main/assets/model-licenses/NOTICE.txt) and applicable license texts, including the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).
