# NanoVoice

Super-lightweight, blazing-fast native Android local voice-to-text app (**Kotlin + Jetpack Compose + Material 3**, `arm64-v8a`) powered by **Cohere Transcribe 2.0 Nano (450M)** via `onnxruntime-android` (`1.32.0`, `com.microsoft::MatMulNBits`).

## Features

- **100% On-Device Inference**: Exact pure-Kotlin 16 kHz log-mel spectrogram frontend (`frontend.f32`), streaming `tokenizer.json` BPE/SentencePiece + byte-fallback decoder, and 3-graph ONNX Runtime pipeline (`encoder` → `cache_init` → autoregressive KV-cached `decoder`).
- **Near-Zero Idle Footprint**: Sessions are lazy-loaded only when dictation is invoked and automatically unloaded after an idle timeout (default 2 minutes, configurable), keeping background RAM near ~0 MB and CPU at 0%.
- **Voice Keyboard (`InputMethodService`)**: Minimal dark OLED voice-dictation keyboard with live waveform, Clean/Verbatim quick pill, hold-to-repeat Backspace, smart Enter, and automatic switch-back to your previous keyboard.
- **System Voice Input (`RecognitionService`)**: Integrates directly with HeliBoard, Gboard, Samsung Keyboard, and any app invoking Android's `SpeechRecognizer` API.
- **Model Manager**: One-tap resumable HTTP Range download of [`melser/cohere-transcribe-2.0-nano-onnx`](https://huggingface.co/melser/cohere-transcribe-2.0-nano-onnx) (~482 MB) via foreground service with full `SHA256SUMS` verification.
- **14 Languages + Auto-Detect**: `auto`, `ar`, `de`, `el`, `en`, `es`, `fr`, `it`, `ja`, `ko`, `nl`, `pl`, `pt`, `vi`, `zh`, supporting both **Clean** (default) and **Verbatim** output modes.

## License

Apache License 2.0. Model weights (`melser/cohere-transcribe-2.0-nano-onnx` / `CohereLabs/cohere-transcribe-2.0-nano`) are Apache 2.0.
