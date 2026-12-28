package com.ikykalok.notype.pipeline

import android.content.Context
import com.ikykalok.notype.audio.SileroVadConfig
import com.ikykalok.notype.data.ApiProviderEntity
import com.ikykalok.notype.data.DictationMode
import com.ikykalok.notype.data.EncryptedKeyStore
import com.ikykalok.notype.data.NotypeLanguages
import com.ikykalok.notype.data.ProviderPreset
import com.ikykalok.notype.data.ProviderProtocol
import com.ikykalok.notype.data.ProviderRepository
import com.ikykalok.notype.data.RunLogDao
import com.ikykalok.notype.data.RunLogEntity
import com.ikykalok.notype.data.SettingsRepository
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.data.VoiceProfileRepository
import com.ikykalok.notype.data.VoiceSnippetDao
import com.ikykalok.notype.network.ChatMessage
import com.ikykalok.notype.network.LlmCooldownManager
import com.ikykalok.notype.network.OpenAiCompatibleClient
import com.ikykalok.notype.network.ProviderAdapters
import com.ikykalok.notype.network.ProviderApiException
import com.ikykalok.notype.network.WhisperFlowClient
import com.ikykalok.notype.offline.OfflineWhisperEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class DictationContextSnapshot(
    val targetPackage: String? = null,
    val targetAppName: String? = null,
    val nearbyText: String = "",
    val selectedText: String? = null
)

data class PipelineResult(
    val finalText: String,
    val rawTranscript: String,
    val mode: DictationMode,
    val statusMessage: String,
    val warning: String? = null,
    val pressEnterAfterInsert: Boolean = false,
    val usedFallbackModel: Boolean = false,
    val runLogId: String,
    val undoLastDictation: Boolean = false
)

/**
 * End-to-end dictation, translation, Voice Assistant, and Edit Mode orchestrator:
 * - Supports OpenAI-compatible, WhisperFlow WS, Sarvam AI, Deepgram, ElevenLabs, Custom ASR,
 *   Anthropic Claude, Google Gemini, FreeLLMAPI, and Android On-Device SpeechRecognizer.
 * - Applies Custom Vocabulary, Voice Snippets (with {{date}}/{{time}}/{{clipboard}} variables),
 *   <think> stripping, hallucination filtering, prompt-echo & instruction-execution guards.
 * - Persists runs to Room RunLog (500-entry cap) and opt-in VoiceProfile.
 */
class DictationCoordinator(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val providerRepository: ProviderRepository,
    private val keyStore: EncryptedKeyStore,
    private val runLogDao: RunLogDao,
    private val voiceSnippetDao: VoiceSnippetDao,
    private val voiceProfileRepository: VoiceProfileRepository,
    private val client: OpenAiCompatibleClient,
    private val whisperFlowClient: WhisperFlowClient = WhisperFlowClient(client.httpClient),
    private val offlineWhisperEngine: OfflineWhisperEngine? = null
) {

    private val pressEnterTrailingRegex = Regex(
        "(?i)(?:^|[ \\t\\r\\n,;:\\-]+)press[ \\t\\r\\n]+enter[\\s\\p{P}]*$"
    )

    fun prewarmActiveHost() {
        val settings = settingsRepository.current
        if (settings.sttEngineMode != SttEngineMode.API_PROVIDER) return
        // Fire async DNS+TLS warm-up without blocking caller
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                resolveSttProvider(settings.activeSttProviderId)?.let { client.prewarmHost(it.baseUrl) }
                if (settings.splitProvidersEnabled) {
                    resolveLlmProvider(settings.activeLlmProviderId)?.let { client.prewarmHost(it.baseUrl) }
                }
            }
        }
    }

    suspend fun transcribeWavFileOnly(wavFile: File): String = withContext(Dispatchers.IO) {
        val settings = settingsRepository.current
        if (settings.sttEngineMode == SttEngineMode.OFFLINE_WHISPER_CPP) {
            val engine = offlineWhisperEngine
                ?: throw ProviderApiException("Offline whisper.cpp engine unavailable.")
            val hint = VocabularyEngine.whisperSpellingHint(settings.customVocabulary)
            val out = engine.transcribeWavFile(
                wavFile = wavFile,
                modelIdOrFilename = settings.offlineModelId,
                language = settings.transcriptionLanguage,
                initialPrompt = hint,
                tdrzEnable = settings.offlineTdrzEnabled,
                vadConfig = if (settings.offlineVadEnabled) SileroVadConfig(threshold = settings.offlineVadThreshold) else null,
                idleUnloadSeconds = settings.offlineIdleUnloadSeconds
            )
            return@withContext out.text
        }
        val sttProvider = resolveSttProvider(settings.activeSttProviderId)
            ?: throw ProviderApiException("Select an STT-capable provider in Settings.")
        val sttKey = keyStore.getApiKey(sttProvider.id)
        val hint = VocabularyEngine.whisperSpellingHint(settings.customVocabulary)
        val vocabTerms = VocabularyEngine.uniqueTerms(settings.customVocabulary)
        transcribeWithProvider(sttProvider, sttKey, wavFile, settings, hint, vocabTerms)
    }

    suspend fun processAudioFile(
        audioFile: File,
        durationSeconds: Double,
        snapshot: DictationContextSnapshot,
        modeOverride: DictationMode? = null,
        preserveExactOverride: Boolean? = null,
        editCommandOverride: String? = null,
        smartModeOverride: com.ikykalok.notype.data.SmartDictationMode? = null
    ): PipelineResult = withContext(Dispatchers.IO) {
        val settings = settingsRepository.current
        val sttProvider = resolveSttProvider(settings.activeSttProviderId)
        val llmProvider = resolveLlmProvider(
            if (settings.splitProvidersEnabled) settings.activeLlmProviderId else settings.activeSttProviderId
        )

        val rawResponseText: String
        val sttModelLabel: String
        val effectiveLlmProvider: ApiProviderEntity?

        if (settings.sttEngineMode == SttEngineMode.OFFLINE_WHISPER_CPP) {
            val engine = offlineWhisperEngine
                ?: throw ProviderApiException("Offline whisper.cpp engine unavailable.")
            val wantTranslation = (modeOverride == DictationMode.TRANSLATE || settings.translationMode) &&
                settings.outputLanguage.isNotBlank()
            val strategy = WhisperTextNormalizers.resolveTranslationStrategy(
                sttModel = settings.offlineModelId,
                targetLanguage = settings.outputLanguage,
                llmAvailable = settings.offlineHybridLlm && llmProvider != null
            )
            val useSttTranslate = wantTranslation &&
                strategy == WhisperTextNormalizers.TranslationStrategy.STT_TRANSLATE
            val offlineLang = if (settings.transcriptionLanguage.equals("hinglish", ignoreCase = true)) {
                "auto"
            } else {
                settings.transcriptionLanguage
            }
            val hint = VocabularyEngine.whisperSpellingHint(settings.customVocabulary)
            val out = engine.transcribeWavFile(
                wavFile = audioFile,
                modelIdOrFilename = settings.offlineModelId,
                language = offlineLang,
                initialPrompt = hint,
                translate = useSttTranslate,
                tdrzEnable = settings.offlineTdrzEnabled,
                vadConfig = if (settings.offlineVadEnabled) SileroVadConfig(threshold = settings.offlineVadThreshold) else null,
                idleUnloadSeconds = settings.offlineIdleUnloadSeconds
            )
            rawResponseText = out.text
            sttModelLabel = "offline:${settings.offlineModelId}"
            effectiveLlmProvider = if (settings.offlineHybridLlm || modeOverride == DictationMode.ASSISTANT) {
                llmProvider
            } else {
                null
            }
        } else {
            if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE || sttProvider == null || !sttProvider.supportsStt) {
                throw ProviderApiException("Use Offline Mode, Android On-Device Speech, or select an STT-capable provider in Settings.")
            }
            val sttKey = keyStore.getApiKey(sttProvider.id)
            sttModelLabel = sttProvider.sttModel.ifBlank { "whisper-large-v3" }
            val hint = VocabularyEngine.whisperSpellingHint(settings.customVocabulary)
            val vocabTerms = VocabularyEngine.uniqueTerms(settings.customVocabulary)
            rawResponseText = transcribeWithProvider(sttProvider, sttKey, audioFile, settings, hint, vocabTerms)
            effectiveLlmProvider = llmProvider
        }

        val retainedAudioPath = if (settings.retainAudioInRunLog) {
            persistRetainedAudio(audioFile)
        } else {
            audioFile.delete()
            null
        }

        processTranscriptText(
            rawTranscript = rawResponseText,
            durationSeconds = durationSeconds,
            snapshot = snapshot,
            modeOverride = modeOverride,
            preserveExactOverride = preserveExactOverride,
            editCommandOverride = editCommandOverride,
            smartModeOverride = smartModeOverride,
            retainedAudioPath = retainedAudioPath,
            sttModelLabel = sttModelLabel,
            llmProvider = effectiveLlmProvider
        )
    }

    suspend fun processDirectTranscript(
        rawTranscript: String,
        durationSeconds: Double,
        snapshot: DictationContextSnapshot,
        modeOverride: DictationMode? = null,
        preserveExactOverride: Boolean? = null,
        editCommandOverride: String? = null,
        smartModeOverride: com.ikykalok.notype.data.SmartDictationMode? = null
    ): PipelineResult = withContext(Dispatchers.IO) {
        val settings = settingsRepository.current
        val llmProvider = resolveLlmProvider(
            if (settings.splitProvidersEnabled) settings.activeLlmProviderId else settings.activeSttProviderId
        )
        processTranscriptText(
            rawTranscript = rawTranscript,
            durationSeconds = durationSeconds,
            snapshot = snapshot,
            modeOverride = modeOverride,
            preserveExactOverride = preserveExactOverride,
            editCommandOverride = editCommandOverride,
            smartModeOverride = smartModeOverride,
            retainedAudioPath = null,
            sttModelLabel = "streaming/on-device",
            llmProvider = llmProvider
        )
    }

    suspend fun runEditInstructionOnText(
        selectedText: String,
        instruction: String,
        snapshot: DictationContextSnapshot
    ): PipelineResult = withContext(Dispatchers.IO) {
        val settings = settingsRepository.current
        val llmProvider = resolveLlmProvider(
            if (settings.splitProvidersEnabled) settings.activeLlmProviderId else settings.activeSttProviderId
        )
        processTranscriptText(
            rawTranscript = instruction,
            durationSeconds = 0.0,
            snapshot = snapshot.copy(selectedText = selectedText),
            modeOverride = DictationMode.EDIT_MANUAL,
            preserveExactOverride = false,
            editCommandOverride = instruction,
            retainedAudioPath = null,
            sttModelLabel = "tap-preset",
            llmProvider = llmProvider
        )
    }

    suspend fun runAiTextAction(
        sourceText: String,
        instruction: String
    ): String = withContext(Dispatchers.IO) {
        val settings = settingsRepository.current
        val llmProvider = resolveLlmProvider(
            if (settings.splitProvidersEnabled) settings.activeLlmProviderId else settings.activeSttProviderId
        ) ?: throw ProviderApiException("No LLM provider configured.")

        val apiKey = keyStore.getApiKey(llmProvider.id)
        val model = llmProvider.llmModel.ifBlank { "default" }
        val system = "You are Notype's writing & meeting assistant. Follow the instruction faithfully on the provided text and return only the final result."
        val user = "INSTRUCTION: $instruction\n\nTEXT:\n<<<\n$sourceText\n>>>"
        dispatchChat(llmProvider, apiKey, model, system, user, settings.requestTimeoutSeconds)
    }

    private suspend fun transcribeWithProvider(
        sttProvider: ApiProviderEntity,
        sttKey: String,
        audioFile: File,
        settings: com.ikykalok.notype.data.AppSettings,
        hint: String,
        vocabTerms: List<String>
    ): String {
        val protocol = ProviderProtocol.fromName(sttProvider.protocol)
        val model = sttProvider.sttModel.ifBlank { "whisper-large-v3" }
        return when (protocol) {
            ProviderProtocol.SARVAM_AI -> ProviderAdapters.transcribeSarvam(
                client = client.httpClient,
                baseUrl = sttProvider.baseUrl,
                apiKey = sttKey,
                model = model.ifBlank { "saaras:v4" },
                wavFile = audioFile,
                language = settings.transcriptionLanguage,
                sarvamMode = settings.sarvamMode,
                vocabularyTerms = vocabTerms,
                timeoutSeconds = settings.requestTimeoutSeconds
            )
            ProviderProtocol.ELEVENLABS -> ProviderAdapters.transcribeElevenLabs(
                client = client.httpClient,
                baseUrl = sttProvider.baseUrl,
                apiKey = sttKey,
                model = model.ifBlank { "scribe_v3" },
                wavFile = audioFile,
                language = settings.transcriptionLanguage,
                timeoutSeconds = settings.requestTimeoutSeconds
            )
            ProviderProtocol.DEEPGRAM -> ProviderAdapters.transcribeDeepgram(
                client = client.httpClient,
                baseUrl = sttProvider.baseUrl,
                apiKey = sttKey,
                model = model.ifBlank { "nova-3" },
                wavFile = audioFile,
                language = settings.transcriptionLanguage,
                timeoutSeconds = settings.requestTimeoutSeconds
            )
            ProviderProtocol.WHISPERFLOW_WS -> {
                val allBytes = audioFile.readBytes()
                val pcm = if (allBytes.size > 44 && allBytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray())) {
                    allBytes.copyOfRange(44, allBytes.size)
                } else {
                    allBytes
                }
                whisperFlowClient.transcribePcmChunk(
                    rawUrl = sttProvider.baseUrl,
                    pcm16kBytes = pcm,
                    modelName = model.ifBlank { "tiny.en.pt" },
                    prompt = hint,
                    apiKey = sttKey
                )
            }
            ProviderProtocol.CUSTOM_ASR -> ProviderAdapters.transcribeCustomAsr(
                client = client.httpClient,
                url = sttProvider.baseUrl,
                apiKey = sttKey,
                model = model,
                wavFile = audioFile,
                language = settings.transcriptionLanguage,
                configJson = sttProvider.customAsrConfigJson,
                timeoutSeconds = settings.requestTimeoutSeconds
            )
            else -> {
                val rawJson = client.transcribeRaw(
                    baseUrl = sttProvider.baseUrl,
                    apiKey = sttKey,
                    model = model,
                    audioFile = audioFile,
                    language = settings.transcriptionLanguage,
                    promptHint = hint,
                    timeoutSeconds = settings.requestTimeoutSeconds
                )
                HallucinationFilter.parseTranscriptionResponse(rawJson)
            }
        }
    }

    private suspend fun processTranscriptText(
        rawTranscript: String,
        durationSeconds: Double,
        snapshot: DictationContextSnapshot,
        modeOverride: DictationMode?,
        preserveExactOverride: Boolean?,
        editCommandOverride: String?,
        smartModeOverride: com.ikykalok.notype.data.SmartDictationMode? = null,
        retainedAudioPath: String?,
        sttModelLabel: String,
        llmProvider: ApiProviderEntity?
    ): PipelineResult {
        val settings = settingsRepository.current
        val selected = snapshot.selectedText?.takeIf { it.isNotBlank() }
        val resolvedSmartMode = smartModeOverride ?: PerAppModeMemory.resolveMode(
            packageName = snapshot.targetPackage,
            perAppAutoModeEnabled = settings.perAppAutoModeEnabled,
            perAppMapJson = settings.perAppModeMapJson,
            fallbackMode = settings.activeSmartMode
        )
        val mode = modeOverride ?: when {
            selected != null -> DictationMode.EDIT_AUTO
            resolvedSmartMode == com.ikykalok.notype.data.SmartDictationMode.ASSISTANT -> DictationMode.ASSISTANT
            resolvedSmartMode == com.ikykalok.notype.data.SmartDictationMode.TRANSLATE ||
                (settings.translationMode && settings.outputLanguage.isNotBlank()) -> DictationMode.TRANSLATE
            else -> DictationMode.DICTATE
        }
        val isEdit = (mode == DictationMode.EDIT_AUTO || mode == DictationMode.EDIT_MANUAL) && selected != null

        val (strippedTranscript, pressEnter) = if (!isEdit && mode != DictationMode.ASSISTANT && settings.pressEnterVoiceCommand) {
            stripTrailingPressEnter(rawTranscript)
        } else {
            rawTranscript.trim() to false
        }

        val cmdResult = if (!isEdit && mode != DictationMode.ASSISTANT) {
            SpokenCommandProcessor.apply(strippedTranscript, settings.spokenCommandsEnabled)
        } else {
            SpokenCommandProcessor.Result(strippedTranscript)
        }
        if (cmdResult.undoLastDictation) {
            return PipelineResult(
                finalText = "",
                rawTranscript = rawTranscript.trim(),
                mode = mode,
                statusMessage = "Undo last dictation",
                pressEnterAfterInsert = false,
                usedFallbackModel = false,
                runLogId = "",
                undoLastDictation = true
            )
        }

        val vocabAppliedRaw = VocabularyEngine.applyReplacements(cmdResult.text, settings.customVocabulary)
        val exact = preserveExactOverride ?: settings.preserveExactWording

        var finalText = vocabAppliedRaw
        var statusMessage = "Ready"
        var warning: String? = null
        var usedFallback = false
        val llmModelUsed = llmProvider?.llmModel?.ifBlank { "default" } ?: "none"

        if (vocabAppliedRaw.isBlank()) {
            finalText = ""
            statusMessage = "Skipped empty transcript"
        } else if (mode == DictationMode.ASSISTANT) {
            if (llmProvider == null) throw ProviderApiException("No LLM provider configured for Voice Assistant.")
            val attachCtx = settings.assistantAttachContext && snapshot.nearbyText.isNotBlank()
            val userMsg = buildString {
                append("COMMAND: ").append(vocabAppliedRaw)
                if (!selected.isNullOrBlank()) append("\n\nSELECTED_TEXT:\n").append(selected)
                if (attachCtx) append("\n\nCONTEXT:\n").append(snapshot.nearbyText)
            }
            val answer = callCleanupWithFallback(
                provider = llmProvider,
                rawForGuards = vocabAppliedRaw,
                systemPrompt = CleanupPromptBuilder.DIRECT_ASSISTANT_SYSTEM_PROMPT,
                userMessage = userMsg,
                isEdit = true,
                exactTranslation = false,
                outputLanguage = settings.outputLanguage,
                instructionGuard = false,
                timeoutSeconds = settings.requestTimeoutSeconds
            )
            finalText = answer.text
            usedFallback = answer.usedFallback
            statusMessage = "Voice Assistant succeeded"
        } else if (isEdit && selected != null) {
            val command = editCommandOverride?.trim().takeIf { !it.isNullOrBlank() } ?: vocabAppliedRaw
            if (llmProvider == null) {
                throw ProviderApiException("No LLM provider configured for Edit Mode.")
            }
            val editResult = callCleanupWithFallback(
                provider = llmProvider,
                rawForGuards = command,
                systemPrompt = CleanupPromptBuilder.buildEditSystemPrompt(
                    outputLanguage = settings.outputLanguage,
                    vocabularyTerms = VocabularyEngine.uniqueTerms(settings.customVocabulary)
                ),
                userMessage = CleanupPromptBuilder.buildEditUserMessage(
                    selectedText = selected,
                    voiceCommand = command,
                    contextSummary = if (settings.contextAwareCleanup) snapshot.nearbyText else ""
                ),
                isEdit = true,
                exactTranslation = false,
                outputLanguage = settings.outputLanguage,
                instructionGuard = false,
                timeoutSeconds = settings.requestTimeoutSeconds
            )
            finalText = editResult.text
            usedFallback = editResult.usedFallback
            statusMessage = "Edit mode succeeded"
        } else if (mode == DictationMode.TRANSLATE && settings.outputLanguage.isNotBlank() && llmProvider != null) {
            val targetLang = settings.outputLanguage.trim()
            val tr = callCleanupWithFallback(
                provider = llmProvider,
                rawForGuards = vocabAppliedRaw,
                systemPrompt = CleanupPromptBuilder.TRANSLATION_MODE_SYSTEM_PROMPT + "\nTarget language: $targetLang.",
                userMessage = "Translate and clean:\n$vocabAppliedRaw",
                isEdit = false,
                exactTranslation = false,
                outputLanguage = targetLang,
                instructionGuard = false,
                timeoutSeconds = settings.requestTimeoutSeconds
            )
            finalText = tr.text
            usedFallback = tr.usedFallback
            statusMessage = "Translated to $targetLang"
        } else if (exact) {
            val outLang = settings.outputLanguage.trim()
            if (outLang.isEmpty()) {
                finalText = vocabAppliedRaw
                statusMessage = "Preserved exact wording"
            } else if (llmProvider != null) {
                try {
                    val tr = callCleanupWithFallback(
                        provider = llmProvider,
                        rawForGuards = vocabAppliedRaw,
                        systemPrompt = CleanupPromptBuilder.verbatimTranslationSystemPrompt(outLang),
                        userMessage = CleanupPromptBuilder.buildVerbatimTranslationUserMessage(vocabAppliedRaw, outLang),
                        isEdit = false,
                        exactTranslation = true,
                        outputLanguage = outLang,
                        instructionGuard = false,
                        timeoutSeconds = settings.requestTimeoutSeconds
                    )
                    finalText = tr.text
                    usedFallback = tr.usedFallback
                    statusMessage = "Preserved wording & translated"
                } catch (e: Exception) {
                    finalText = vocabAppliedRaw
                    warning = "Translation failed; used untranslated transcript."
                    statusMessage = "Verbatim translation fallback"
                }
            }
        } else if (resolvedSmartMode.skipsLlm) {
            finalText = TurboLocalPolisher.polish(vocabAppliedRaw)
            statusMessage = "Turbo instant (<5ms)"
        } else if (llmProvider != null) {
            val vocabTerms = VocabularyEngine.uniqueTerms(settings.customVocabulary)
            val contextStr = if (settings.contextAwareCleanup) snapshot.nearbyText else ""
            val useHinglish = settings.romanScriptHindi ||
                settings.transcriptionLanguage.equals("hinglish", ignoreCase = true) ||
                resolvedSmartMode == com.ikykalok.notype.data.SmartDictationMode.CHAT_HINGLISH
            val systemPrompt = CleanupPromptBuilder.buildSmartModeSystemPrompt(
                mode = resolvedSmartMode,
                customSystemPrompt = settings.customCleanupPrompt,
                outputLanguage = settings.outputLanguage,
                dictationLanguageName = NotypeLanguages.nameForCode(settings.transcriptionLanguage),
                vocabularyTerms = vocabTerms,
                smartFormatting = settings.smartFormatting,
                romanScriptHindi = useHinglish
            )
            val userMessage = CleanupPromptBuilder.buildCleanupUserMessage(
                rawTranscript = vocabAppliedRaw,
                contextSummary = contextStr
            )
            try {
                val cleaned = callCleanupWithFallback(
                    provider = llmProvider,
                    rawForGuards = vocabAppliedRaw,
                    systemPrompt = systemPrompt,
                    userMessage = userMessage,
                    isEdit = false,
                    exactTranslation = false,
                    outputLanguage = settings.outputLanguage,
                    instructionGuard = settings.instructionExecutionGuard,
                    timeoutSeconds = settings.requestTimeoutSeconds
                )
                finalText = VocabularyEngine.applyReplacements(cleaned.text, settings.customVocabulary)
                usedFallback = cleaned.usedFallback
                statusMessage = if (usedFallback) "Cleanup succeeded (fallback model)" else "Post-processing succeeded"
            } catch (e: Exception) {
                finalText = vocabAppliedRaw
                warning = e.message ?: "Cleanup failed; used raw transcript."
                statusMessage = "Post-processing failed; raw fallback"
            }
        }

        if (!isEdit && mode != DictationMode.ASSISTANT && finalText.isNotBlank()) {
            val snippets = voiceSnippetDao.getAll()
            if (snippets.isNotEmpty()) {
                finalText = SnippetsEngine.expand(finalText, snippets)
            }
        }

        val runId = UUID.randomUUID().toString()
        val entry = RunLogEntity(
            id = runId,
            timestampMillis = System.currentTimeMillis(),
            targetPackage = snapshot.targetPackage,
            targetAppName = snapshot.targetAppName,
            mode = mode.storageValue,
            rawTranscript = rawTranscript.trim(),
            cleanedTranscript = finalText,
            selectedText = selected,
            contextSummary = if (settings.contextAwareCleanup) snapshot.nearbyText.take(600) else "",
            providerName = llmProvider?.name ?: "None",
            sttModel = sttModelLabel,
            llmModel = llmModelUsed,
            statusMessage = statusMessage,
            audioFilePath = retainedAudioPath,
            customVocabularySnapshot = settings.customVocabulary
        )
        val overflowAudio = runLogDao.insertAndTrim(entry, RunLogDao.MAX_RUN_LOG_ENTRIES)
        overflowAudio.forEach { path -> runCatching { File(path).delete() } }

        if (settings.voiceProfileEnabled && !isEdit && mode != DictationMode.ASSISTANT && finalText.isNotBlank()) {
            voiceProfileRepository.recordDictation(
                rawText = vocabAppliedRaw,
                cleanedText = finalText,
                durationSeconds = durationSeconds
            )
        }

        return PipelineResult(
            finalText = finalText,
            rawTranscript = rawTranscript.trim(),
            mode = mode,
            statusMessage = statusMessage,
            warning = warning,
            pressEnterAfterInsert = pressEnter,
            usedFallbackModel = usedFallback,
            runLogId = runId
        )
    }

    private data class LlmCallResult(
        val text: String,
        val usedFallback: Boolean
    )

    private suspend fun dispatchChat(
        provider: ApiProviderEntity,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userMessage: String,
        timeoutSeconds: Int
    ): String {
        return when (ProviderProtocol.fromName(provider.protocol)) {
            ProviderProtocol.ANTHROPIC -> ProviderAdapters.chatAnthropic(
                client = client.httpClient,
                baseUrl = provider.baseUrl,
                apiKey = apiKey,
                model = model,
                systemPrompt = systemPrompt,
                userMessage = userMessage,
                timeoutSeconds = timeoutSeconds
            )
            ProviderProtocol.GEMINI -> ProviderAdapters.chatGemini(
                client = client.httpClient,
                baseUrl = provider.baseUrl,
                apiKey = apiKey,
                model = model,
                systemPrompt = systemPrompt,
                userMessage = userMessage,
                timeoutSeconds = timeoutSeconds
            )
            else -> client.chatCompletion(
                baseUrl = provider.baseUrl,
                apiKey = apiKey,
                model = model,
                messages = listOf(
                    ChatMessage("system", systemPrompt),
                    ChatMessage("user", userMessage)
                ),
                temperature = 0.0,
                timeoutSeconds = timeoutSeconds
            )
        }
    }

    private suspend fun callCleanupWithFallback(
        provider: ApiProviderEntity,
        rawForGuards: String,
        systemPrompt: String,
        userMessage: String,
        isEdit: Boolean,
        exactTranslation: Boolean,
        outputLanguage: String,
        instructionGuard: Boolean,
        timeoutSeconds: Int
    ): LlmCallResult {
        val primary = provider.llmModel.trim().ifBlank { "default" }
        val fallback = provider.fallbackLlmModel.trim().takeIf { it.isNotEmpty() && it != primary }
        val effective = LlmCooldownManager.effectivePrimary(provider.baseUrl, primary, fallback)
            ?: throw ProviderApiException("Models are cooling down from rate limits.")

        val apiKey = keyStore.getApiKey(provider.id)
        val candidateModels = buildList {
            add(effective)
            if (effective == primary && fallback != null && !LlmCooldownManager.isCoolingDown(provider.baseUrl, fallback)) {
                add(fallback)
            }
        }

        var lastError: Exception? = null
        for ((index, model) in candidateModels.withIndex()) {
            try {
                val rawOut = dispatchChat(provider, apiKey, model, systemPrompt, userMessage, timeoutSeconds)
                if (!isEdit && TranscriptSanitizer.echoesPrompt(rawOut, rawForGuards, listOf(systemPrompt, userMessage))) {
                    throw ProviderApiException("Cleanup echoed prompt material.")
                }
                val sanitized = TranscriptSanitizer.sanitizeCleanup(
                    value = rawOut,
                    exactTranslation = exactTranslation,
                    editMode = isEdit
                )
                if (!isEdit && sanitized.isEmpty() && TranscriptSanitizer.shouldDistrustEmptyCleanup(rawForGuards)) {
                    throw ProviderApiException("Cleanup returned empty text for a substantive dictation.")
                }
                if (!isEdit && instructionGuard &&
                    TranscriptSanitizer.appearsToHaveExecutedInstruction(rawForGuards, sanitized, outputLanguage)
                ) {
                    throw ProviderApiException("Cleanup appeared to execute the dictation as an instruction.")
                }
                return LlmCallResult(text = sanitized, usedFallback = index > 0 || model != primary)
            } catch (e: ProviderApiException) {
                lastError = e
                val retryable = e.statusCode == 429 || e.statusCode == null ||
                    e.message?.contains("empty", ignoreCase = true) == true ||
                    e.message?.contains("instruction", ignoreCase = true) == true
                if (!retryable) throw e
            }
        }
        throw lastError ?: ProviderApiException("Cleanup failed.")
    }

    private suspend fun resolveSttProvider(id: String): ApiProviderEntity? {
        return providerRepository.getProvider(id)
            ?: providerRepository.getAllProviders().firstOrNull { it.supportsStt }
    }

    private suspend fun resolveLlmProvider(id: String): ApiProviderEntity? {
        return providerRepository.getProvider(id)
            ?: providerRepository.getAllProviders().firstOrNull {
                ProviderPreset.fromId(it.presetId).supportsLlm || it.llmModel.isNotBlank()
            }
    }

    private fun stripTrailingPressEnter(transcript: String): Pair<String, Boolean> {
        val match = pressEnterTrailingRegex.find(transcript) ?: return transcript.trim() to false
        val stripped = transcript.removeRange(match.range).trim()
        return stripped to true
    }

    private fun persistRetainedAudio(tempFile: File): String? {
        return runCatching {
            val dir = File(context.filesDir, "retained_audio").apply { mkdirs() }
            val dest = File(dir, tempFile.name)
            tempFile.copyTo(dest, overwrite = true)
            tempFile.delete()
            dest.absolutePath
        }.getOrNull()
    }
}
