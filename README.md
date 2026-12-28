# Notype for Android

**Voice to clean text, anywhere on Android — 100% private, zero accounts, zero telemetry.**

Notype (`com.ikykalok.notype`) is a native Kotlin + Jetpack Compose voice dictation, rewriting, and typewriter workspace app for Android 8.0–16 (API 26–35). Bring your own API key (Groq, FreeLLMAPI, OpenAI, Sarvam AI, Gemini, Anthropic, OpenRouter, Ollama, LM Studio, WhisperFlow) or run **100% offline** on-device with bundled `whisper.cpp` + Silero VAD.

---

## Key Features

- **Smart Auto-Show Floating Mic (`TYPE_ACCESSIBILITY_OVERLAY`):** Stays hidden while browsing apps and pops up automatically when you tap a text box in WhatsApp, Telegram, Chrome, Gmail, Notes, or Termux—without Android 14/15/16 background foreground-service blocks.
- **Notype Voice Keyboard (IME) & `ACTION_PROCESS_TEXT` ("Notype Edit"):** Dictate directly via a clean voice keyboard strip or highlight text in any app and tap **Notype Edit** to rewrite it.
- **8 Smart Dictation Modes + Per-App Memory:**
  - **Turbo (Instant):** Direct STT + <5ms local polish (zero LLM round-trip).
  - **Chat / Hinglish:** Warm, concise messaging tone with smooth Roman Hinglish support.
  - **Clean (Default):** Balanced grammar, punctuation, and context-aware cleanup.
  - **Professional / Email:** Crisp, polite email/business structure.
  - **Bullets & Notes:** Converts spoken thoughts straight into structured bullet lists.
  - **Code & Prompt:** Preserves `camelCase`, `snake_case`, flags, file paths, and symbols.
  - **Translate:** Speak in any of 99+ languages and output in your chosen target language.
  - **Assistant:** Spoken commands & answers pasted or shown in a clean card.
- **100% Offline Zero-API Mode (`whisper.cpp` + Silero VAD):** Native ARM64 C++/JNI `whisper.cpp` with Flash Attention (`libnotype_whisper.so`), bundled `ggml-silero-v6.2.0.bin` VAD, and an in-app resumable GGML model downloader.
- **1-Box API Auto-Detect & First-Class FreeLLMAPI:** Paste any API key (`gsk_...`, `sk-...`, `sk-ant-...`, `AIza...`, `sk-or-...`) or connect local/LAN **FreeLLMAPI** (`http://127.0.0.1:31415/v1` with `auto:*` router pinning).
- **Typewriter Desk & Local Run Log:** Distraction-free paper writing workspace with `Special Elite` font, 50-step Undo/Redo, formatting tools, SAF `.md` export, meeting summaries, and 500-entry local history.

---

## Repository Structure

```text
android/                      # Native Kotlin + Jetpack Compose + C++/JNI Android app
├── app/src/main/cpp/         # whisper.cpp + ggml JNI bridge (libnotype_whisper.so)
├── app/src/main/assets/      # Bundled ggml-silero-v6.2.0.bin VAD model
├── app/src/main/java/        # UI, Services (Accessibility/IME/Overlay), Pipeline, Data
├── app/src/main/res/         # Special Elite / Figtree / EB Garamond fonts & uncropped icon
└── app/src/test/             # JVM unit tests
.github/workflows/release.yml # Automated signed Android APK release CI
scripts/extract_release_notes.py
```

---

## Installation

Download the latest signed **`Notype v1.0.3.apk`** from [GitHub Releases](https://github.com/ikykalok/Notype-App/releases) and install directly on Android 8.0+. Subsequent releases upgrade cleanly in place with the same signing key.
