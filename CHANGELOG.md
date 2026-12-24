# Changelog

All notable changes to Notype are documented here. This project follows [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.0.0] - 2026-12-24

### Added

- Full Android support (`com.ikykalok.notype`) with Voice Keyboard (IME), Floating Overlay + Notch Pill, Opt-In Accessibility Original-Field Insertion, Quick Settings Tile, `ACTION_PROCESS_TEXT` Edit Mode, `ACTION_SEND` audio/video share-to-transcribe, and Typewriter Desk using `Special Elite`.
- 100% Offline Zero-API Mode (`whisper.cpp` + Silero VAD GGML) with in-app model downloader across Android, macOS, Windows, and Linux.
- WhisperFlow WebSocket v1 streaming, VAD Cut & Merge + Context-Aware Interleaved Batching, TinyDiarize speaker turns, Voice Snippets, Voice Assistant Mode, Dedicated Translation Mode, FreeLLMAPI (`auto:*` router pinning excluding `fusion`), and Sarvam AI / Anthropic / Gemini / Deepgram / ElevenLabs / Ollama / LM Studio presets.
- Automated 4-platform GitHub Actions release pipeline publishing persistently signed Android APK, Windows EXE, macOS DMG, and Linux DEB.
