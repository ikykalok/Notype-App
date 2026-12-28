# Notype Release Notes

All notable releases for **Notype for Android**.
Zero accounts, zero telemetry, zero ads — 100% private BYOK & Offline dictation.

## v1.0.3

### Highlights
- **Rock-Solid Auto-Show Typing Mic (`TYPE_ACCESSIBILITY_OVERLAY`):** Rebuilt the smart floating mic directly inside `NotypeAccessibilityService` using `TYPE_ACCESSIBILITY_OVERLAY` + dual-signal IME & editable-node detection, eliminating Android 14/15/16 background `ForegroundServiceStartNotAllowedException` blocks! Stays 100% hidden while browsing apps and appears immediately when you tap any text box in WhatsApp, Telegram, Chrome, Gmail, or Notes. Includes live Accessibility/Mic/Battery status and an in-app **Tap here to test Auto-Show Mic** box.
- **8 Smart Dictation Modes + Per-App Memory:** Added horizontal quick-mode pills across Home, Voice Keyboard, and the Floating Mic pill: **⚡ Turbo (Instant <5ms)**, **💬 Chat / Hinglish**, **✨ Clean**, **👔 Pro**, **📝 Bullets**, **💻 Code**, **🌍 Translate**, and **🤖 Assistant**, with automatic Per-App Mode Memory, Spoken Commands (*"new line"*, *"new paragraph"*, *"scratch that"*), 3s **Undo** / 6s **Paste Again** chips, and local weekly **WPM / time-saved** stats.
- **Ultra-Fast & Hyper-Accurate Engine:** Added async TLS/HTTP2 host pre-warming the instant you tap record, `<150ms` silent-tap auto-skip, `whisper.cpp` Flash Attention (`cparams.flash_attn = true`) + ARM64 `armv8.2-a+fp16+dotprod` optimizations, and bounded `max_tokens` for snappy Groq / FreeLLMAPI responses.
- **100% Android-Only Focus:** Removed desktop codebases and CI jobs; streamlined GitHub Actions to build and publish signed `Notype v1.0.3.apk` cleanly in place (`versionCode=10003`, same permanent signing certificate).

### Platform Downloads
- **Android:** `Notype v1.0.3.apk` (Signed with permanent certificate — upgrades cleanly over `v1.0.0`–`v1.0.2` without uninstalling!)

## v1.0.2

### Highlights
- **Strict Input-Field-Only Smart Mic (WhatsApp-Style Precision):** The floating mic now stays completely hidden when merely opening or browsing apps, activates only on explicit tap/focus of a real non-password text field, anchors cleanly near the active input box, smoothly steps aside when you type manually so the app's Send button stays unobstructed, and adds WhatsApp-style Mic ↔ Send morphing in Notype's own composer fields.
- **Maximum Speed & Accuracy (Online + Offline):** Added hardware `NoiseSuppressor`, `AutomaticGainControl`, and `AcousticEchoCanceler` with `MIC` fallback, `200ms` VAD lead padding, and soft-limiter PCM normalization; upgraded `whisper.cpp` with `-DNDEBUG`, `initial_prompt` custom vocabulary injection, `no_context` short-utterance anti-hallucination, and background model warm-up; and tuned Groq/FreeLLMAPI fast defaults (`llama-3.1-8b-instant` / `auto:fast`) with transient HTTP 502/503/504 retries.
- **Complete Typewriter Repair:** Migrated to cursor-preserving `TextFieldValue` with `imePadding()`, 50-step Undo/Redo, cursor-aware Heading/Bullets/Checklist/Table formatting, cursor-exact dictation & selection replacement, debounced + lifecycle-safe auto-save, delete-Undo snackbar, SAF `.md` file export, and automatic sound muting while recording.

### Platform Downloads
- **Android:** `Notype v1.0.2.apk` (Signed with permanent certificate — upgrades cleanly over `v1.0.0` and `v1.0.1` without uninstalling!)
- **Windows:** `Notype v1.0.2 Windows.exe`

## v1.0.1

### Highlights
- **100% Working Offline Mode & In-App Model Downloader:** Fixed Hugging Face CDN SSL redirects (`302` follow) and added long download timeouts + `?download=true`, application-scoped downloads that never cancel when switching tabs, RIFF `"data"` subchunk WAV parsing, and bundled `ggml-silero-v6.2.0.bin` in APK assets.
- **Single-Box Paste-Key Auto-Detect & Validation:** Paste any Groq (`gsk_`), OpenRouter (`sk-or-`), Anthropic (`sk-ant-`), Gemini (`AIza`), OpenAI (`sk-`), or FreeLLMAPI (`127.0.0.1:31415/v1`) key and tap **Connect** — Notype automatically detects the provider, validates real vs. fake keys (`401` rejected), selects verified working models, and auto-pairs STT for LLM-only keys.
- **Wispr Flow-Style Smart Floating Mic:** The floating mic now auto-appears **only when you tap a text box** (WhatsApp, Gmail, Chrome, Notes) and automatically hides when typing ends (400ms debounced, zero touch-blocking when hidden).
- **Fixed Onboarding "Test It Live" & Simplified Settings:** Eliminated hold-tap race conditions, added automatic On-Device / Offline live-test fallback, added **Hinglish (Roman Hindi)** + 99+ languages with English-only offline model warning, and streamlined Settings into 4 clean groups.

### Platform Downloads
- **Android:** `Notype v1.0.1.apk` (Signed with permanent certificate — upgrades cleanly over `v1.0.0` without uninstalling!)
- **Windows:** `Notype v1.0.1 Windows.exe`

## v1.0.0

### Highlights
- **100% Offline Zero-API Mode (`whisper.cpp` + Silero VAD):** Download official quantized GGML Whisper & Silero VAD models in-app (or import `.bin` files) and dictate in airplane mode with zero API keys, zero accounts, and zero internet required.
- **Full Android Support (`com.ikykalok.notype`):** Native Kotlin + Jetpack Compose app preserving Notype's exact typewriter aesthetic & uncropped launcher icon, with Voice Keyboard (IME), Draggable Floating Overlay + Notch Pill, Opt-In Accessibility Original-Field Insertion, Quick Settings Tile, `ACTION_PROCESS_TEXT` ("Notype Edit"), and `ACTION_SEND` audio/video share-to-transcribe.
- **Instant Streaming, Voice Assistant, Edit Mode & Meeting Mode:** Real-time WhisperFlow WebSocket streaming, dedicated Translation Mode (with Whisper `turbo` safety router), Voice Assistant command mode, VAD Cut & Merge + Context-Aware Interleaved Batching, TinyDiarize speaker turns, and `.srt` / `.vtt` / `.ass` / `.tsv` / `.md` / `.json` exports.
- **Effortless Custom API & First-Class FreeLLMAPI:** Clean 3-field provider setup with 1-tap presets (Groq, FreeLLMAPI with `auto:*` router pinning, OpenAI, Sarvam AI `Saaras v3/v4`, Anthropic, Google Gemini, Deepgram, ElevenLabs, Ollama, LM Studio, WhisperFlow WS, Custom ASR), independent STT + LLM routing, and localhost/LAN HTTP cleartext support.

### New Features
- **Offline Model Manager & Engine:** Official curated catalog (`tiny` through `large-v3`, `small.en-tdrz` TinyDiarize, `silero-vad-v6.2.0`) with resumable downloads, GGML integrity checks, and idle RAM auto-unload.
- **Mobile & Desktop Typewriter Notes + Meetings:** Paper-toned `Special Elite` workspace, folders, pinning, full-text search, Voice Snippets expansion, and 1-tap AI meeting summaries & action items.
- **Hardened Release Engineering:** Non-blocking Main Thread startup, self-recovering Android Keystore wrapper, sanitized local crash diagnostics, and on-demand privacy-first GitHub Releases update checker.

### Performance & Stability Improvements
- Zero-jank `AppContainer` lazy IO initialization on Android cold launch.
- Silero VAD silence trimming and VAD-first audio segmentation before STT inference/upload.
- R8 release shrinker hardening for Kotlinx Serialization, Room, Tink, OkHttp, and JNI bindings.
- Cross-platform `<think>...</think>` stripping, multilingual Whisper hallucination filtering, and standalone `"1"` English text normalizer alignment.

### Platform Downloads
- **Android:** `Notype v1.0.0.apk` (Persistently signed release APK — upgrades in place!)
- **Windows:** `Notype-v1.0.0-Windows.exe`
- **macOS:** `Notype-v1.0.0-macOS.dmg`
- **Linux:** `Notype-v1.0.0-Linux.deb`
