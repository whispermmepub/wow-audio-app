# Third-party notices

WoW Audio is a free accessibility application for Myanmar readers, including
blind and low-vision users. Its only speech engine is the offline Nara voice.

## Nara Mini v1

- Project: Nara Mini v1 offline Burmese/English speech synthesis
- Copyright: 2026 Nara contributors
- Source: https://naraaudio.app
- Voice packages: https://huggingface.co/YeeNyunn/nara-mini-v1
  (pinned revision in `NaraVoiceCatalog`, SHA-256 verified on download)
- License: **Apache License 2.0** \u2014 https://www.apache.org/licenses/LICENSE-2.0

Nara Mini v1 is adapted from Kokoro (hexgrad, Apache License 2.0,
https://huggingface.co/hexgrad/Kokoro-82M). The four preset voices were
developed using synthetic speech generated with VoxCPM2 (OpenBMB, Apache
License 2.0, https://huggingface.co/openbmb/VoxCPM2). Nara adaptations include
Burmese pronunciation processing, number verbalization, voice adaptation, and
mobile ONNX export with selective decoder quantization.

The full license and notice ship in the app assets under `nara-mini/` and
`nara_frontend/`.

## ONNX Runtime

- Project: ONNX Runtime (Android), https://github.com/microsoft/onnxruntime
- License: **MIT License**

ONNX Runtime is a general-purpose inference library; it is not a speech
service and makes no network requests. All Nara synthesis runs on-device.
