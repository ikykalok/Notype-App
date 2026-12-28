# Changelog

All notable changes to Notype are documented here. This project follows [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.0.2] - 2026-12-29

### Fixed & Improved

- Strict input-field-only Smart Floating Mic with explicit tap/focus gating, composer-bounds anchoring, manual-typing auto-hide, and WhatsApp-style Mic ↔ Send composer morphing.
- Audio & engine speed/accuracy upgrade: Android `NoiseSuppressor`/`AutomaticGainControl`/`AcousticEchoCanceler`, 200ms VAD lead padding, soft-limiter PCM normalization, `whisper.cpp` `initial_prompt` + `-DNDEBUG` + background model warm-up, and fast Groq `llama-3.1-8b-instant` / transient retry support.
- Full Typewriter repair: cursor-preserving `TextFieldValue`, 50-step Undo/Redo, cursor-aware formatting (Heading, Bullets, Checklist, Table), debounced & lifecycle-safe auto-save, delete-Undo snackbar, SAF `.md` export, and mic-recording sound mute.

## [1.0.1] - 2026-12-24

### Fixed & Improved

- Fixed Hugging Face CDN SSL redirects, download timeouts, and lifecycle cancellation in the in-app offline GGML model downloader; bundled `ggml-silero-v6.2.0.bin` into Android assets.
- Added single-box API key auto-detection and live auth verification (Groq, OpenAI, OpenRouter, Anthropic, Gemini, FreeLLMAPI), plus Whisper language/format fallbacks.
- Implemented Wispr Flow-style Smart Floating Mic auto-showing on external text field / IME focus and auto-hiding when typing stops.
- Fixed Onboarding "Try it live" race condition, added Hinglish & 99+ language quick chips, and simplified Settings into 4 clean groups.

## [1.0.0] - 2026-12-24

### Added

- Full Android support (`com.ikykalok.notype`) with Voice Keyboard (IME), Floating Overlay + Notch Pill, Opt-In Accessibility Original-Field Insertion, Quick Settings Tile, `ACTION_PROCESS_TEXT` Edit Mode, `ACTION_SEND` audio/video share-to-transcribe, and Typewriter Desk using `Special Elite`.
- 100% Offline Zero-API Mode (`whisper.cpp` + Silero VAD GGML) with in-app model downloader across Android, macOS, Windows, and Linux.
- WhisperFlow WebSocket v1 streaming, VAD Cut & Merge + Context-Aware Interleaved Batching, TinyDiarize speaker turns, Voice Snippets, Voice Assistant Mode, Dedicated Translation Mode, FreeLLMAPI (`auto:*` router pinning excluding `fusion`), and Sarvam AI / Anthropic / Gemini / Deepgram / ElevenLabs / Ollama / LM Studio presets.
- Automated 4-platform GitHub Actions release pipeline publishing persistently signed Android APK, Windows EXE, macOS DMG, and Linux DEB.
