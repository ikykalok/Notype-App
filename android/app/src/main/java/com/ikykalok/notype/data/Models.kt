package com.ikykalok.notype.data

import kotlinx.serialization.Serializable

enum class DictationMode(val storageValue: String, val label: String) {
    DICTATE("dictation", "Dictate"),
    TRANSLATE("translate", "Translate"),
    ASSISTANT("assistant", "Assistant"),
    EDIT_AUTO("command:automatic", "Edit"),
    EDIT_MANUAL("command:manual", "Edit"),
    TYPEWRITER("typewriter", "Typewriter");

    companion object {
        fun fromStorage(value: String): DictationMode =
            entries.firstOrNull { it.storageValue == value } ?: DICTATE
    }
}

enum class ProviderProtocol(val label: String) {
    OPENAI_COMPATIBLE("OpenAI-Compatible"),
    WHISPERFLOW_WS("WhisperFlow Streaming (WS)"),
    SARVAM_AI("Sarvam AI"),
    ANTHROPIC("Anthropic Claude"),
    GEMINI("Google Gemini"),
    DEEPGRAM("Deepgram"),
    ELEVENLABS("ElevenLabs Scribe"),
    CUSTOM_ASR("Custom ASR Endpoint");

    companion object {
        fun fromName(name: String): ProviderProtocol =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OPENAI_COMPATIBLE
    }
}

enum class ProviderPreset(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultSttModel: String,
    val defaultLlmModel: String,
    val defaultFallbackModel: String,
    val requiresApiKey: Boolean,
    val supportsStt: Boolean,
    val supportsLlm: Boolean = true,
    val protocol: ProviderProtocol = ProviderProtocol.OPENAI_COMPATIBLE,
    val helperHint: String
) {
    GROQ(
        id = "preset_groq",
        displayName = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        defaultSttModel = "whisper-large-v3",
        defaultLlmModel = "openai/gpt-oss-20b",
        defaultFallbackModel = "qwen/qwen3.8-27b",
        requiresApiKey = true,
        supportsStt = true,
        helperHint = "Free tier available at console.groq.com. Fast Whisper STT + Llama/GPT-OSS cleanup."
    ),
    FREE_LLM_API(
        id = "preset_freellmapi",
        displayName = "FreeLLMAPI",
        defaultBaseUrl = "http://127.0.0.1:31415/v1",
        defaultSttModel = "",
        defaultLlmModel = "auto:fast",
        defaultFallbackModel = "auto:reliable",
        requiresApiKey = false,
        supportsStt = false,
        helperHint = "Use 127.0.0.1:31415/v1 if running locally on phone/Termux, or your PC's LAN IP like http://192.168.x.x:31415/v1."
    ),
    WHISPERFLOW(
        id = "preset_whisperflow",
        displayName = "WhisperFlow Streaming",
        defaultBaseUrl = "ws://127.0.0.1:8181/ws",
        defaultSttModel = "tiny.en.pt",
        defaultLlmModel = "",
        defaultFallbackModel = "",
        requiresApiKey = false,
        supportsStt = true,
        supportsLlm = false,
        protocol = ProviderProtocol.WHISPERFLOW_WS,
        helperHint = "Real-time sub-500ms WebSocket streaming server. Use ws://127.0.0.1:8181/ws or LAN IP ws://192.168.x.x:8181/ws."
    ),
    SARVAM_AI(
        id = "preset_sarvam",
        displayName = "Sarvam AI",
        defaultBaseUrl = "https://api.sarvam.ai",
        defaultSttModel = "saaras:v4",
        defaultLlmModel = "",
        defaultFallbackModel = "",
        requiresApiKey = true,
        supportsStt = true,
        supportsLlm = false,
        protocol = ProviderProtocol.SARVAM_AI,
        helperHint = "Saaras v4 / v3 speech-to-text tuned for Indian languages, Hindi, Hinglish, and code-mixed speech."
    ),
    ANTHROPIC(
        id = "preset_anthropic",
        displayName = "Anthropic (Claude)",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        defaultSttModel = "",
        defaultLlmModel = "claude-sonnet-4-6",
        defaultFallbackModel = "claude-haiku-4-5",
        requiresApiKey = true,
        supportsStt = false,
        supportsLlm = true,
        protocol = ProviderProtocol.ANTHROPIC,
        helperHint = "Native Anthropic /v1/messages API for cleanup, Edit Mode, Translation, and Voice Assistant."
    ),
    GEMINI(
        id = "preset_gemini",
        displayName = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultSttModel = "",
        defaultLlmModel = "gemini-2.5-flash",
        defaultFallbackModel = "gemini-2.5-flash-lite",
        requiresApiKey = true,
        supportsStt = false,
        supportsLlm = true,
        protocol = ProviderProtocol.GEMINI,
        helperHint = "Native Gemini API using your Google AI Studio key."
    ),
    DEEPGRAM(
        id = "preset_deepgram",
        displayName = "Deepgram",
        defaultBaseUrl = "https://api.deepgram.com/v1",
        defaultSttModel = "nova-3",
        defaultLlmModel = "",
        defaultFallbackModel = "",
        requiresApiKey = true,
        supportsStt = true,
        supportsLlm = false,
        protocol = ProviderProtocol.DEEPGRAM,
        helperHint = "Deepgram Nova-3 high-accuracy cloud speech-to-text."
    ),
    ELEVENLABS(
        id = "preset_elevenlabs",
        displayName = "ElevenLabs Scribe",
        defaultBaseUrl = "https://api.elevenlabs.io/v1",
        defaultSttModel = "scribe_v3",
        defaultLlmModel = "",
        defaultFallbackModel = "",
        requiresApiKey = true,
        supportsStt = true,
        supportsLlm = false,
        protocol = ProviderProtocol.ELEVENLABS,
        helperHint = "ElevenLabs Scribe v3 multilingual speech-to-text."
    ),
    OPENAI(
        id = "preset_openai",
        displayName = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultSttModel = "whisper-1",
        defaultLlmModel = "gpt-4o-mini",
        defaultFallbackModel = "gpt-4o",
        requiresApiKey = true,
        supportsStt = true,
        helperHint = "Official OpenAI API for Whisper / GPT-4o Transcribe & Chat models."
    ),
    OPENROUTER(
        id = "preset_openrouter",
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultSttModel = "",
        defaultLlmModel = "openai/gpt-4o-mini",
        defaultFallbackModel = "meta-llama/llama-3.3-70b-instruct",
        requiresApiKey = true,
        supportsStt = false,
        helperHint = "Access hundreds of chat models for cleanup & Edit Mode. Pair with Groq or On-Device STT."
    ),
    TOGETHER(
        id = "preset_together",
        displayName = "Together AI",
        defaultBaseUrl = "https://api.together.xyz/v1",
        defaultSttModel = "",
        defaultLlmModel = "meta-llama/Llama-3.3-70B-Instruct-Turbo",
        defaultFallbackModel = "",
        requiresApiKey = true,
        supportsStt = false,
        helperHint = "Fast open-weights inference for cleanup and Edit Mode."
    ),
    FIREWORKS(
        id = "preset_fireworks",
        displayName = "Fireworks AI",
        defaultBaseUrl = "https://api.fireworks.ai/inference/v1",
        defaultSttModel = "whisper-v3",
        defaultLlmModel = "accounts/fireworks/models/llama-v3p3-70b-instruct",
        defaultFallbackModel = "",
        requiresApiKey = true,
        supportsStt = true,
        helperHint = "Low-latency Whisper & Llama endpoints."
    ),
    DEEPINFRA(
        id = "preset_deepinfra",
        displayName = "DeepInfra",
        defaultBaseUrl = "https://api.deepinfra.com/v1/openai",
        defaultSttModel = "openai/whisper-large-v3",
        defaultLlmModel = "meta-llama/Llama-3.3-70B-Instruct",
        defaultFallbackModel = "",
        requiresApiKey = true,
        supportsStt = true,
        helperHint = "OpenAI-compatible serverless Whisper & LLM inference."
    ),
    OLLAMA(
        id = "preset_ollama",
        displayName = "Ollama",
        defaultBaseUrl = "http://127.0.0.1:11434/v1",
        defaultSttModel = "",
        defaultLlmModel = "llama3.2",
        defaultFallbackModel = "",
        requiresApiKey = false,
        supportsStt = false,
        helperHint = "Local or LAN Ollama server (e.g. http://192.168.1.10:11434/v1). Pair with On-Device STT for 100% offline."
    ),
    LM_STUDIO(
        id = "preset_lmstudio",
        displayName = "LM Studio",
        defaultBaseUrl = "http://127.0.0.1:1234/v1",
        defaultSttModel = "",
        defaultLlmModel = "local-model",
        defaultFallbackModel = "",
        requiresApiKey = false,
        supportsStt = false,
        helperHint = "Local/LAN LM Studio server on port 1234."
    ),
    VLLM(
        id = "preset_vllm",
        displayName = "vLLM",
        defaultBaseUrl = "http://127.0.0.1:8000/v1",
        defaultSttModel = "",
        defaultLlmModel = "default",
        defaultFallbackModel = "",
        requiresApiKey = false,
        supportsStt = false,
        helperHint = "Self-hosted vLLM OpenAI-compatible server."
    ),
    CUSTOM_ASR(
        id = "preset_custom_asr",
        displayName = "Custom ASR Adapter",
        defaultBaseUrl = "http://127.0.0.1:8765/transcribe",
        defaultSttModel = "default",
        defaultLlmModel = "",
        defaultFallbackModel = "",
        requiresApiKey = false,
        supportsStt = true,
        supportsLlm = false,
        protocol = ProviderProtocol.CUSTOM_ASR,
        helperHint = "Connect any non-OpenAI HTTP multipart ASR server by mapping audio field and response JSON path (e.g. data.text)."
    ),
    WHISPER_SERVER(
        id = "preset_whisper_server",
        displayName = "whisper.cpp Server",
        defaultBaseUrl = "http://127.0.0.1:8080/inference",
        defaultSttModel = "default",
        defaultLlmModel = "",
        defaultFallbackModel = "",
        requiresApiKey = false,
        supportsStt = true,
        supportsLlm = false,
        protocol = ProviderProtocol.CUSTOM_ASR,
        helperHint = "Connect to local/LAN whisper.cpp examples/server (`http://127.0.0.1:8080/inference`)."
    ),
    CUSTOM(
        id = "preset_custom",
        displayName = "Custom OpenAI-Compatible",
        defaultBaseUrl = "https://",
        defaultSttModel = "",
        defaultLlmModel = "",
        defaultFallbackModel = "",
        requiresApiKey = false,
        supportsStt = true,
        helperHint = "Any OpenAI-compatible /v1 endpoint with optional Bearer API key."
    );

    companion object {
        fun fromId(id: String): ProviderPreset =
            entries.firstOrNull { it.id == id } ?: CUSTOM
    }
}

@Serializable
data class CustomAsrConfig(
    val authHeader: String = "Authorization",
    val authPrefix: String = "Bearer ",
    val audioField: String = "file",
    val responsePath: String = "text"
)

data class LocalModelInfo(
    val id: String,
    val engine: String,
    val label: String
)

object LocalModelCatalog {
    val entries: List<LocalModelInfo> = listOf(
        LocalModelInfo("tiny.en.pt", "WhisperFlow", "WhisperFlow Tiny English (72 MB)"),
        LocalModelInfo("base.en.pt", "WhisperFlow", "WhisperFlow Base English (138 MB)"),
        LocalModelInfo("ggml-base.en-q5_1.bin", "whisper.cpp", "whisper.cpp Base English Q5 (56 MB)"),
        LocalModelInfo("ggml-small.en-q5_1.bin", "whisper.cpp", "whisper.cpp Small English Q5 (181 MB)"),
        LocalModelInfo("parakeet-tdt-0.6b-v3", "sherpa-onnx", "NVIDIA Parakeet TDT 0.6B v3"),
        LocalModelInfo("llama3.2", "Ollama", "Ollama Llama 3.2 (Local LLM)")
    )
}

@Serializable
data class MeetingSegment(
    val id: String,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val speaker: String = "Speaker 1",
    val text: String = ""
)

enum class ThemePreference(val label: String) {
    SYSTEM("System"),
    LIGHT("Light Paper"),
    DARK("Dark Ink")
}

enum class SttEngineMode(val label: String) {
    API_PROVIDER("API Speech-to-Text"),
    ANDROID_ON_DEVICE("Android On-Device Speech"),
    OFFLINE_WHISPER_CPP("Offline whisper.cpp (Zero API)")
}

enum class OverlayTriggerMode(val label: String) {
    HOLD_OR_TAP("Hold or Tap"),
    TAP_ONLY("Tap to Toggle"),
    HOLD_ONLY("Hold to Talk")
}

enum class OverlayVisibilityMode(val label: String) {
    AUTO_ON_TEXT_FOCUS("Only when typing"),
    ALWAYS_VISIBLE("Always on screen")
}

/**
 * 8 Smart Dictation Modes surfaced across Home, Voice Keyboard, and Floating Mic.
 */
enum class SmartDictationMode(
    val id: String,
    val label: String,
    val shortBadge: String,
    val description: String,
    val skipsLlm: Boolean = false
) {
    TURBO("turbo", "Turbo", "⚡ Turbo", "Instant STT + <5ms local polish (zero LLM delay)", skipsLlm = true),
    CHAT_HINGLISH("chat_hinglish", "Chat / Hinglish", "💬 Chat", "Casual tone + smooth Roman Hinglish for messaging"),
    CLEAN("clean", "Clean", "✨ Clean", "Balanced grammar, punctuation & context-aware cleanup"),
    PROFESSIONAL("professional", "Professional", "👔 Pro", "Crisp, polite emails & formal structure"),
    BULLETS("bullets", "Bullets", "📝 Bullets", "Structured Markdown bullet points & action items"),
    CODE("code", "Code & Prompt", "💻 Code", "Preserves camelCase, snake_case, paths & CLI flags"),
    TRANSLATE("translate", "Translate", "🌍 Translate", "Speak in any language & output in target language"),
    ASSISTANT("assistant", "Assistant", "🤖 Ask", "Spoken instruction or question answered directly");

    companion object {
        fun fromId(id: String?): SmartDictationMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CLEAN

        fun defaultForPackage(pkg: String?): SmartDictationMode {
            val low = pkg?.lowercase().orEmpty()
            return when {
                low.contains("whatsapp") || low.contains("telegram") ||
                    low.contains("instagram") || low.contains("messaging") ||
                    low.contains("sms") || low.contains("discord") -> CHAT_HINGLISH
                low.contains("gmail") || low.contains("outlook") ||
                    low.contains("mail") || low.contains("slack") ||
                    low.contains("teams") -> PROFESSIONAL
                low.contains("keep") || low.contains("notes") ||
                    low.contains("notion") || low.contains("obsidian") -> BULLETS
                low.contains("termux") || low.contains("github") ||
                    low.contains("vscode") || low.contains("studio") -> CODE
                else -> CLEAN
            }
        }
    }
}

data class LanguageOption(val code: String, val name: String)

object NotypeLanguages {
    val options: List<LanguageOption> = listOf(
        LanguageOption("", "Auto-detect"),
        LanguageOption("en", "English"),
        LanguageOption("hi", "Hindi"),
        LanguageOption("hinglish", "Hinglish (Roman Hindi)"),
        LanguageOption("af", "Afrikaans"),
        LanguageOption("sq", "Albanian"),
        LanguageOption("am", "Amharic"),
        LanguageOption("ar", "Arabic"),
        LanguageOption("hy", "Armenian"),
        LanguageOption("as", "Assamese"),
        LanguageOption("az", "Azerbaijani"),
        LanguageOption("eu", "Basque"),
        LanguageOption("be", "Belarusian"),
        LanguageOption("bn", "Bengali"),
        LanguageOption("brx", "Bodo"),
        LanguageOption("bs", "Bosnian"),
        LanguageOption("bg", "Bulgarian"),
        LanguageOption("my", "Burmese"),
        LanguageOption("ca", "Catalan"),
        LanguageOption("zh-CN", "Chinese (Simplified)"),
        LanguageOption("zh-TW", "Chinese (Traditional)"),
        LanguageOption("hr", "Croatian"),
        LanguageOption("cs", "Czech"),
        LanguageOption("da", "Danish"),
        LanguageOption("doi", "Dogri"),
        LanguageOption("nl", "Dutch"),
        LanguageOption("en", "English"),
        LanguageOption("en-GB", "English (UK)"),
        LanguageOption("en-US", "English (US)"),
        LanguageOption("et", "Estonian"),
        LanguageOption("fi", "Finnish"),
        LanguageOption("fr", "French"),
        LanguageOption("gl", "Galician"),
        LanguageOption("ka", "Georgian"),
        LanguageOption("de", "German"),
        LanguageOption("el", "Greek"),
        LanguageOption("gu", "Gujarati"),
        LanguageOption("ht", "Haitian Creole"),
        LanguageOption("ha", "Hausa"),
        LanguageOption("he", "Hebrew"),
        LanguageOption("hi", "Hindi"),
        LanguageOption("hu", "Hungarian"),
        LanguageOption("is", "Icelandic"),
        LanguageOption("id", "Indonesian"),
        LanguageOption("ga", "Irish"),
        LanguageOption("it", "Italian"),
        LanguageOption("ja", "Japanese"),
        LanguageOption("jv", "Javanese"),
        LanguageOption("kn", "Kannada"),
        LanguageOption("ks", "Kashmiri"),
        LanguageOption("kk", "Kazakh"),
        LanguageOption("km", "Khmer"),
        LanguageOption("kok", "Konkani"),
        LanguageOption("ko", "Korean"),
        LanguageOption("ku", "Kurdish"),
        LanguageOption("ky", "Kyrgyz"),
        LanguageOption("lo", "Lao"),
        LanguageOption("la", "Latin"),
        LanguageOption("lv", "Latvian"),
        LanguageOption("lt", "Lithuanian"),
        LanguageOption("lb", "Luxembourgish"),
        LanguageOption("mk", "Macedonian"),
        LanguageOption("mai", "Maithili"),
        LanguageOption("mg", "Malagasy"),
        LanguageOption("ms", "Malay"),
        LanguageOption("ml", "Malayalam"),
        LanguageOption("mt", "Maltese"),
        LanguageOption("mni", "Manipuri"),
        LanguageOption("mi", "Maori"),
        LanguageOption("mr", "Marathi"),
        LanguageOption("mn", "Mongolian"),
        LanguageOption("ne", "Nepali"),
        LanguageOption("no", "Norwegian"),
        LanguageOption("oc", "Occitan"),
        LanguageOption("od", "Odia"),
        LanguageOption("ps", "Pashto"),
        LanguageOption("fa", "Persian"),
        LanguageOption("pl", "Polish"),
        LanguageOption("pt", "Portuguese"),
        LanguageOption("pa", "Punjabi"),
        LanguageOption("ro", "Romanian"),
        LanguageOption("ru", "Russian"),
        LanguageOption("sa", "Sanskrit"),
        LanguageOption("sat", "Santali"),
        LanguageOption("sr", "Serbian"),
        LanguageOption("sd", "Sindhi"),
        LanguageOption("si", "Sinhala"),
        LanguageOption("sk", "Slovak"),
        LanguageOption("sl", "Slovenian"),
        LanguageOption("so", "Somali"),
        LanguageOption("es", "Spanish"),
        LanguageOption("su", "Sundanese"),
        LanguageOption("sw", "Swahili"),
        LanguageOption("sv", "Swedish"),
        LanguageOption("tl", "Tagalog"),
        LanguageOption("tg", "Tajik"),
        LanguageOption("ta", "Tamil"),
        LanguageOption("tt", "Tatar"),
        LanguageOption("te", "Telugu"),
        LanguageOption("th", "Thai"),
        LanguageOption("bo", "Tibetan"),
        LanguageOption("tr", "Turkish"),
        LanguageOption("tk", "Turkmen"),
        LanguageOption("uk", "Ukrainian"),
        LanguageOption("ur", "Urdu"),
        LanguageOption("uz", "Uzbek"),
        LanguageOption("vi", "Vietnamese"),
        LanguageOption("cy", "Welsh"),
        LanguageOption("yi", "Yiddish"),
        LanguageOption("yo", "Yoruba"),
        LanguageOption("ba", "Bashkir"),
        LanguageOption("br", "Breton"),
        LanguageOption("yue", "Cantonese"),
        LanguageOption("fo", "Faroese"),
        LanguageOption("haw", "Hawaiian"),
        LanguageOption("ln", "Lingala"),
        LanguageOption("nn", "Norwegian Nynorsk")
    )

    fun nameForCode(code: String): String {
        val normalized = code.trim().lowercase()
        if (normalized.isEmpty()) return ""
        return options.firstOrNull { it.code.lowercase() == normalized }?.name ?: ""
    }
}

data class AppSettings(
    val onboardingCompleted: Boolean = false,
    val activeSttProviderId: String = ProviderPreset.GROQ.id,
    val activeLlmProviderId: String = ProviderPreset.GROQ.id,
    val splitProvidersEnabled: Boolean = false,
    val sttEngineMode: SttEngineMode = SttEngineMode.API_PROVIDER,
    val preserveExactWording: Boolean = false,
    val translationMode: Boolean = false,
    val contextAwareCleanup: Boolean = true,
    val assistantAttachContext: Boolean = false,
    val originalFieldInsertionEnabled: Boolean = false,
    val copyToClipboardFallback: Boolean = true,
    val floatingOverlayEnabled: Boolean = false,
    val overlayTriggerMode: OverlayTriggerMode = OverlayTriggerMode.HOLD_OR_TAP,
    val overlayVisibilityMode: OverlayVisibilityMode = OverlayVisibilityMode.AUTO_ON_TEXT_FOCUS,
    val showNotchIndicator: Boolean = true,
    val vadTrimSilence: Boolean = true,
    val autoEndpointEnabled: Boolean = false,
    val sarvamMode: String = "codemix",
    val transcriptionLanguage: String = "",
    val outputLanguage: String = "",
    val customVocabulary: String = "",
    val customCleanupPrompt: String = "",
    val smartFormatting: Boolean = true,
    val romanScriptHindi: Boolean = false,
    val instructionExecutionGuard: Boolean = true,
    val pressEnterVoiceCommand: Boolean = false,
    val voiceProfileEnabled: Boolean = false,
    val learnFromCorrectionsEnabled: Boolean = false,
    val retainAudioInRunLog: Boolean = false,
    val typewriterSoundEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val showAllModelsInPicker: Boolean = false,
    val requestTimeoutSeconds: Int = 30,
    val offlineModelId: String = "tiny.en-q5_1",
    val offlineVadEnabled: Boolean = true,
    val offlineVadThreshold: Float = 0.50f,
    val offlineHybridLlm: Boolean = false,
    val offlineTdrzEnabled: Boolean = false,
    val offlineIdleUnloadSeconds: Int = 300,
    val interleavedBatching: Boolean = true,
    val activeSmartMode: SmartDictationMode = SmartDictationMode.CLEAN,
    val hideMicWhileTypingManually: Boolean = false,
    val perAppAutoModeEnabled: Boolean = true,
    val perAppModeMapJson: String = "{}",
    val spokenCommandsEnabled: Boolean = true
)

@Serializable
data class VoiceProfileData(
    val sinceIso: String = "",
    val spokenWords: Long = 0L,
    val dictations: Long = 0L,
    val totalSeconds: Double = 0.0,
    val hourlyHistogram: List<Int> = List(24) { 0 },
    val topWords: Map<String, Int> = emptyMap(),
    val detectedNames: Map<String, Int> = emptyMap(),
    val learnedCorrections: List<LearnedCorrection> = emptyList()
)

@Serializable
data class LearnedCorrection(
    val heard: String,
    val meant: String,
    val dateIso: String
)
