package com.ikykalok.notype.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences("notype_settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadFromPrefs())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings
        get() = _settings.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settings.value)
        saveToPrefs(updated)
        _settings.value = updated
    }

    private fun loadFromPrefs(): AppSettings {
        val sttEngine = runCatching {
            SttEngineMode.valueOf(
                prefs.getString(KEY_STT_ENGINE, SttEngineMode.API_PROVIDER.name)
                    ?: SttEngineMode.API_PROVIDER.name
            )
        }.getOrDefault(SttEngineMode.API_PROVIDER)

        val overlayTrigger = runCatching {
            OverlayTriggerMode.valueOf(
                prefs.getString(KEY_OVERLAY_TRIGGER, OverlayTriggerMode.HOLD_OR_TAP.name)
                    ?: OverlayTriggerMode.HOLD_OR_TAP.name
            )
        }.getOrDefault(OverlayTriggerMode.HOLD_OR_TAP)

        val overlayVisibility = runCatching {
            OverlayVisibilityMode.valueOf(
                prefs.getString(KEY_OVERLAY_VISIBILITY, OverlayVisibilityMode.AUTO_ON_TEXT_FOCUS.name)
                    ?: OverlayVisibilityMode.AUTO_ON_TEXT_FOCUS.name
            )
        }.getOrDefault(OverlayVisibilityMode.AUTO_ON_TEXT_FOCUS)

        val theme = runCatching {
            ThemePreference.valueOf(
                prefs.getString(KEY_THEME, ThemePreference.SYSTEM.name)
                    ?: ThemePreference.SYSTEM.name
            )
        }.getOrDefault(ThemePreference.SYSTEM)

        return AppSettings(
            onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false),
            activeSttProviderId = prefs.getString(KEY_STT_PROVIDER_ID, ProviderPreset.GROQ.id)
                ?: ProviderPreset.GROQ.id,
            activeLlmProviderId = prefs.getString(KEY_LLM_PROVIDER_ID, ProviderPreset.GROQ.id)
                ?: ProviderPreset.GROQ.id,
            splitProvidersEnabled = prefs.getBoolean(KEY_SPLIT_PROVIDERS, false),
            sttEngineMode = sttEngine,
            preserveExactWording = prefs.getBoolean(KEY_PRESERVE_EXACT_WORDING, false),
            translationMode = prefs.getBoolean(KEY_TRANSLATION_MODE, false),
            contextAwareCleanup = prefs.getBoolean(KEY_CONTEXT_AWARE_CLEANUP, true),
            assistantAttachContext = prefs.getBoolean(KEY_ASSISTANT_ATTACH_CONTEXT, false),
            // Strictly opt-in, disabled by default (matches macOS/Windows OriginalFieldInsertionPreference)
            originalFieldInsertionEnabled = prefs.getBoolean(KEY_ORIGINAL_FIELD_INSERTION, false),
            copyToClipboardFallback = prefs.getBoolean(KEY_CLIPBOARD_FALLBACK, true),
            floatingOverlayEnabled = prefs.getBoolean(KEY_FLOATING_OVERLAY, false),
            overlayTriggerMode = overlayTrigger,
            overlayVisibilityMode = overlayVisibility,
            showNotchIndicator = prefs.getBoolean(KEY_NOTCH_INDICATOR, true),
            vadTrimSilence = prefs.getBoolean(KEY_VAD_TRIM_SILENCE, true),
            autoEndpointEnabled = prefs.getBoolean(KEY_AUTO_ENDPOINT, false),
            sarvamMode = prefs.getString(KEY_SARVAM_MODE, "codemix") ?: "codemix",
            transcriptionLanguage = prefs.getString(KEY_TRANSCRIPTION_LANGUAGE, "").orEmpty(),
            outputLanguage = prefs.getString(KEY_OUTPUT_LANGUAGE, "").orEmpty(),
            customVocabulary = prefs.getString(KEY_CUSTOM_VOCABULARY, "").orEmpty(),
            customCleanupPrompt = prefs.getString(KEY_CUSTOM_CLEANUP_PROMPT, "").orEmpty(),
            smartFormatting = prefs.getBoolean(KEY_SMART_FORMATTING, true),
            romanScriptHindi = prefs.getBoolean(KEY_ROMAN_SCRIPT_HINDI, false),
            instructionExecutionGuard = prefs.getBoolean(KEY_INSTRUCTION_GUARD, true),
            pressEnterVoiceCommand = prefs.getBoolean(KEY_PRESS_ENTER_COMMAND, false),
            // Strictly opt-in, disabled by default
            voiceProfileEnabled = prefs.getBoolean(KEY_VOICE_PROFILE, false),
            learnFromCorrectionsEnabled = prefs.getBoolean(KEY_LEARN_CORRECTIONS, false),
            retainAudioInRunLog = prefs.getBoolean(KEY_RETAIN_AUDIO, false),
            typewriterSoundEnabled = prefs.getBoolean(KEY_TYPEWRITER_SOUND, true),
            hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true),
            themePreference = theme,
            showAllModelsInPicker = prefs.getBoolean(KEY_SHOW_ALL_MODELS, false),
            requestTimeoutSeconds = prefs.getInt(KEY_REQUEST_TIMEOUT_SECONDS, 30).coerceIn(5, 180),
            offlineModelId = prefs.getString(KEY_OFFLINE_MODEL_ID, "tiny.en-q5_1") ?: "tiny.en-q5_1",
            offlineVadEnabled = prefs.getBoolean(KEY_OFFLINE_VAD_ENABLED, true),
            offlineVadThreshold = prefs.getFloat(KEY_OFFLINE_VAD_THRESHOLD, 0.50f).coerceIn(0.1f, 0.95f),
            offlineHybridLlm = prefs.getBoolean(KEY_OFFLINE_HYBRID_LLM, false),
            offlineTdrzEnabled = prefs.getBoolean(KEY_OFFLINE_TDRZ, false),
            offlineIdleUnloadSeconds = prefs.getInt(KEY_OFFLINE_IDLE_UNLOAD, 300),
            interleavedBatching = prefs.getBoolean(KEY_INTERLEAVED_BATCHING, true),
            activeSmartMode = SmartDictationMode.fromId(prefs.getString(KEY_ACTIVE_SMART_MODE, SmartDictationMode.CLEAN.id)),
            hideMicWhileTypingManually = prefs.getBoolean(KEY_HIDE_MIC_WHILE_TYPING, false),
            perAppAutoModeEnabled = prefs.getBoolean(KEY_PER_APP_AUTO_MODE, true),
            perAppModeMapJson = prefs.getString(KEY_PER_APP_MODE_MAP, "{}") ?: "{}",
            spokenCommandsEnabled = prefs.getBoolean(KEY_SPOKEN_COMMANDS, true)
        )
    }

    private fun saveToPrefs(s: AppSettings) {
        prefs.edit()
            .putBoolean(KEY_ONBOARDING_COMPLETED, s.onboardingCompleted)
            .putString(KEY_STT_PROVIDER_ID, s.activeSttProviderId)
            .putString(KEY_LLM_PROVIDER_ID, s.activeLlmProviderId)
            .putBoolean(KEY_SPLIT_PROVIDERS, s.splitProvidersEnabled)
            .putString(KEY_STT_ENGINE, s.sttEngineMode.name)
            .putBoolean(KEY_PRESERVE_EXACT_WORDING, s.preserveExactWording)
            .putBoolean(KEY_TRANSLATION_MODE, s.translationMode)
            .putBoolean(KEY_CONTEXT_AWARE_CLEANUP, s.contextAwareCleanup)
            .putBoolean(KEY_ASSISTANT_ATTACH_CONTEXT, s.assistantAttachContext)
            .putBoolean(KEY_ORIGINAL_FIELD_INSERTION, s.originalFieldInsertionEnabled)
            .putBoolean(KEY_CLIPBOARD_FALLBACK, s.copyToClipboardFallback)
            .putBoolean(KEY_FLOATING_OVERLAY, s.floatingOverlayEnabled)
            .putString(KEY_OVERLAY_TRIGGER, s.overlayTriggerMode.name)
            .putString(KEY_OVERLAY_VISIBILITY, s.overlayVisibilityMode.name)
            .putBoolean(KEY_NOTCH_INDICATOR, s.showNotchIndicator)
            .putBoolean(KEY_VAD_TRIM_SILENCE, s.vadTrimSilence)
            .putBoolean(KEY_AUTO_ENDPOINT, s.autoEndpointEnabled)
            .putString(KEY_SARVAM_MODE, s.sarvamMode)
            .putString(KEY_TRANSCRIPTION_LANGUAGE, s.transcriptionLanguage)
            .putString(KEY_OUTPUT_LANGUAGE, s.outputLanguage)
            .putString(KEY_CUSTOM_VOCABULARY, s.customVocabulary)
            .putString(KEY_CUSTOM_CLEANUP_PROMPT, s.customCleanupPrompt)
            .putBoolean(KEY_SMART_FORMATTING, s.smartFormatting)
            .putBoolean(KEY_ROMAN_SCRIPT_HINDI, s.romanScriptHindi)
            .putBoolean(KEY_INSTRUCTION_GUARD, s.instructionExecutionGuard)
            .putBoolean(KEY_PRESS_ENTER_COMMAND, s.pressEnterVoiceCommand)
            .putBoolean(KEY_VOICE_PROFILE, s.voiceProfileEnabled)
            .putBoolean(KEY_LEARN_CORRECTIONS, s.learnFromCorrectionsEnabled)
            .putBoolean(KEY_RETAIN_AUDIO, s.retainAudioInRunLog)
            .putBoolean(KEY_TYPEWRITER_SOUND, s.typewriterSoundEnabled)
            .putBoolean(KEY_HAPTICS, s.hapticsEnabled)
            .putString(KEY_THEME, s.themePreference.name)
            .putBoolean(KEY_SHOW_ALL_MODELS, s.showAllModelsInPicker)
            .putInt(KEY_REQUEST_TIMEOUT_SECONDS, s.requestTimeoutSeconds)
            .putString(KEY_OFFLINE_MODEL_ID, s.offlineModelId)
            .putBoolean(KEY_OFFLINE_VAD_ENABLED, s.offlineVadEnabled)
            .putFloat(KEY_OFFLINE_VAD_THRESHOLD, s.offlineVadThreshold)
            .putBoolean(KEY_OFFLINE_HYBRID_LLM, s.offlineHybridLlm)
            .putBoolean(KEY_OFFLINE_TDRZ, s.offlineTdrzEnabled)
            .putInt(KEY_OFFLINE_IDLE_UNLOAD, s.offlineIdleUnloadSeconds)
            .putBoolean(KEY_INTERLEAVED_BATCHING, s.interleavedBatching)
            .putString(KEY_ACTIVE_SMART_MODE, s.activeSmartMode.id)
            .putBoolean(KEY_HIDE_MIC_WHILE_TYPING, s.hideMicWhileTypingManually)
            .putBoolean(KEY_PER_APP_AUTO_MODE, s.perAppAutoModeEnabled)
            .putString(KEY_PER_APP_MODE_MAP, s.perAppModeMapJson)
            .putBoolean(KEY_SPOKEN_COMMANDS, s.spokenCommandsEnabled)
            .apply()
    }

    companion object {
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        private const val KEY_STT_PROVIDER_ID = "active_stt_provider_id"
        private const val KEY_LLM_PROVIDER_ID = "active_llm_provider_id"
        private const val KEY_SPLIT_PROVIDERS = "split_providers_enabled"
        private const val KEY_STT_ENGINE = "stt_engine_mode"
        private const val KEY_PRESERVE_EXACT_WORDING = "preserve_exact_wording"
        private const val KEY_TRANSLATION_MODE = "translation_mode"
        private const val KEY_CONTEXT_AWARE_CLEANUP = "context_aware_cleanup"
        private const val KEY_ASSISTANT_ATTACH_CONTEXT = "assistant_attach_context"
        private const val KEY_ORIGINAL_FIELD_INSERTION = "original_field_insertion_enabled"
        private const val KEY_CLIPBOARD_FALLBACK = "copy_to_clipboard_fallback"
        private const val KEY_FLOATING_OVERLAY = "floating_overlay_enabled"
        private const val KEY_OVERLAY_TRIGGER = "overlay_trigger_mode"
        private const val KEY_OVERLAY_VISIBILITY = "overlay_visibility_mode"
        private const val KEY_NOTCH_INDICATOR = "show_notch_indicator"
        private const val KEY_VAD_TRIM_SILENCE = "vad_trim_silence"
        private const val KEY_AUTO_ENDPOINT = "auto_endpoint_enabled"
        private const val KEY_SARVAM_MODE = "sarvam_mode"
        private const val KEY_TRANSCRIPTION_LANGUAGE = "transcription_language"
        private const val KEY_OUTPUT_LANGUAGE = "output_language"
        private const val KEY_CUSTOM_VOCABULARY = "custom_vocabulary"
        private const val KEY_CUSTOM_CLEANUP_PROMPT = "custom_cleanup_prompt"
        private const val KEY_SMART_FORMATTING = "smart_formatting"
        private const val KEY_ROMAN_SCRIPT_HINDI = "roman_script_hindi"
        private const val KEY_INSTRUCTION_GUARD = "instruction_execution_guard"
        private const val KEY_PRESS_ENTER_COMMAND = "press_enter_voice_command"
        private const val KEY_VOICE_PROFILE = "voice_profile_enabled"
        private const val KEY_LEARN_CORRECTIONS = "learn_from_corrections_enabled"
        private const val KEY_RETAIN_AUDIO = "retain_audio_in_run_log"
        private const val KEY_TYPEWRITER_SOUND = "typewriter_sound_enabled"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_THEME = "theme_preference"
        private const val KEY_SHOW_ALL_MODELS = "show_all_models_in_picker"
        private const val KEY_REQUEST_TIMEOUT_SECONDS = "request_timeout_seconds"
        private const val KEY_OFFLINE_MODEL_ID = "offline_model_id"
        private const val KEY_OFFLINE_VAD_ENABLED = "offline_vad_enabled"
        private const val KEY_OFFLINE_VAD_THRESHOLD = "offline_vad_threshold"
        private const val KEY_OFFLINE_HYBRID_LLM = "offline_hybrid_llm"
        private const val KEY_OFFLINE_TDRZ = "offline_tdrz_enabled"
        private const val KEY_OFFLINE_IDLE_UNLOAD = "offline_idle_unload_s"
        private const val KEY_INTERLEAVED_BATCHING = "interleaved_batching"
        private const val KEY_ACTIVE_SMART_MODE = "active_smart_mode"
        private const val KEY_HIDE_MIC_WHILE_TYPING = "hide_mic_while_typing"
        private const val KEY_PER_APP_AUTO_MODE = "per_app_auto_mode"
        private const val KEY_PER_APP_MODE_MAP = "per_app_mode_map"
        private const val KEY_SPOKEN_COMMANDS = "spoken_commands"
    }
}
