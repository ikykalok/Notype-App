package com.ikykalok.notype.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ikykalok.notype.BuildConfig
import com.ikykalok.notype.NotypeApp
import com.ikykalok.notype.audio.AudioImportProcessor
import com.ikykalok.notype.audio.ImportedTranscriptSegment
import com.ikykalok.notype.audio.SileroVadConfig
import com.ikykalok.notype.audio.VadCutAndMerge
import com.ikykalok.notype.audio.VoiceActivityDetector
import com.ikykalok.notype.offline.ModelDownloadProgress
import com.ikykalok.notype.offline.OfflineModelCatalog
import com.ikykalok.notype.offline.OfflineModelSpec
import com.ikykalok.notype.pipeline.AlignedSegment
import com.ikykalok.notype.pipeline.WhisperTextNormalizers
import com.ikykalok.notype.data.ApiProviderEntity
import com.ikykalok.notype.data.AppSettings
import com.ikykalok.notype.data.CrashDiagnostics
import com.ikykalok.notype.data.DictationMode
import com.ikykalok.notype.data.EditPresetEntity
import com.ikykalok.notype.data.GitHubUpdateChecker
import com.ikykalok.notype.data.UpdateCheckResult
import com.ikykalok.notype.data.MeetingSegment
import com.ikykalok.notype.data.MeetingSessionEntity
import com.ikykalok.notype.data.ProviderPreset
import com.ikykalok.notype.data.ProviderProtocol
import com.ikykalok.notype.data.RunLogEntity
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.data.TypewriterDraftEntity
import com.ikykalok.notype.data.VoiceProfileData
import com.ikykalok.notype.data.VoiceSnippetEntity
import com.ikykalok.notype.network.ApiAutoDetectResult
import com.ikykalok.notype.network.ApiAutoDetector
import com.ikykalok.notype.network.ConnectionTestResult
import com.ikykalok.notype.network.ModelDiscoveryService
import com.ikykalok.notype.network.WhisperFlowClient
import com.ikykalok.notype.pipeline.DictationContextSnapshot
import com.ikykalok.notype.service.FloatingOverlayService
import com.ikykalok.notype.service.NotypeAccessibilityService
import com.ikykalok.notype.service.NotypeImeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

data class SystemStatusSnapshot(
    val hasMicPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val hasOverlayPermission: Boolean = false,
    val isImeEnabled: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val isOverlayRunning: Boolean = false,
    val isBatteryOptimizationIgnored: Boolean = true
)

enum class DictationUiState { IDLE, RECORDING, PROCESSING }

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val container = (application as NotypeApp).container
    private val settingsRepo = container.settingsRepository
    private val providerRepo = container.providerRepository
    private val runLogDao = container.database.runLogDao()
    private val draftDao = container.database.typewriterDraftDao()
    private val snippetDao = container.database.voiceSnippetDao()
    private val meetingDao = container.database.meetingSessionDao()
    private val json = Json { ignoreUnknownKeys = true }

    val settings: StateFlow<AppSettings> = settingsRepo.settings
    val providers: StateFlow<List<ApiProviderEntity>> = providerRepo.providers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val editPresets: StateFlow<List<EditPresetEntity>> = providerRepo.editPresets
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val runLogs: StateFlow<List<RunLogEntity>> = runLogDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val speedStats: StateFlow<com.ikykalok.notype.pipeline.LocalSpeedStats> = runLogs
        .map { com.ikykalok.notype.pipeline.LocalSpeedStats.fromRunLogs(it) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            com.ikykalok.notype.pipeline.LocalSpeedStats(0, 0, 0)
        )
    val drafts: StateFlow<List<TypewriterDraftEntity>> = draftDao.observeActive()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val snippets: StateFlow<List<VoiceSnippetEntity>> = snippetDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val meetings: StateFlow<List<MeetingSessionEntity>> = meetingDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val voiceProfile: StateFlow<VoiceProfileData> = container.voiceProfileRepository.profile
    val lastTranscript: StateFlow<String> = container.lastTranscript
    val recorderLevel: StateFlow<Float> = container.audioRecorder.audioLevel
    val fallbackLevel: StateFlow<Float> = container.speechFallback.audioLevel
    val downloadedOfflineModels: StateFlow<Set<String>> = container.offlineModelManager.downloadedIds
    val modelDownloadProgress: StateFlow<ModelDownloadProgress?> = container.offlineModelManager.downloadProgress
    private val _offlineActionMessage = MutableStateFlow<String?>(null)
    val offlineActionMessage: StateFlow<String?> = _offlineActionMessage.asStateFlow()

    private val _updateResult = MutableStateFlow<UpdateCheckResult?>(null)
    val updateResult: StateFlow<UpdateCheckResult?> = _updateResult.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _updateStatusMessage = MutableStateFlow<String?>(null)
    val updateStatusMessage: StateFlow<String?> = _updateStatusMessage.asStateFlow()

    private val _diagnosticsSummary = MutableStateFlow("")
    val diagnosticsSummary: StateFlow<String> = _diagnosticsSummary.asStateFlow()

    private val _autoDetectResult = MutableStateFlow<ApiAutoDetectResult?>(null)
    val autoDetectResult: StateFlow<ApiAutoDetectResult?> = _autoDetectResult.asStateFlow()

    private val _isAutoDetecting = MutableStateFlow(false)
    val isAutoDetecting: StateFlow<Boolean> = _isAutoDetecting.asStateFlow()

    @Volatile
    private var pendingStopAfterStart = false

    private val _systemStatus = MutableStateFlow(SystemStatusSnapshot())
    val systemStatus: StateFlow<SystemStatusSnapshot> = _systemStatus.asStateFlow()

    private val _dictationState = MutableStateFlow(DictationUiState.IDLE)
    val dictationState: StateFlow<DictationUiState> = _dictationState.asStateFlow()

    private val _homeMode = MutableStateFlow(DictationMode.DICTATE)
    val homeMode: StateFlow<DictationMode> = _homeMode.asStateFlow()

    private val _liveStreamingText = MutableStateFlow("")
    val liveStreamingText: StateFlow<String> = _liveStreamingText.asStateFlow()

    private val _assistantResponse = MutableStateFlow<String?>(null)
    val assistantResponse: StateFlow<String?> = _assistantResponse.asStateFlow()

    private val _homeStatusMessage = MutableStateFlow<String?>(null)
    val homeStatusMessage: StateFlow<String?> = _homeStatusMessage.asStateFlow()

    private val _activeDraftId = MutableStateFlow<String?>(null)
    val activeDraftId: StateFlow<String?> = _activeDraftId.asStateFlow()

    private val _activeMeetingId = MutableStateFlow<String?>(null)
    val activeMeetingId: StateFlow<String?> = _activeMeetingId.asStateFlow()

    private val _isMeetingRecording = MutableStateFlow(false)
    val isMeetingRecording: StateFlow<Boolean> = _isMeetingRecording.asStateFlow()

    private val _importStatus = MutableStateFlow<String?>(null)
    val importStatus: StateFlow<String?> = _importStatus.asStateFlow()

    private val _importedSegments = MutableStateFlow<List<ImportedTranscriptSegment>>(emptyList())
    val importedSegments: StateFlow<List<ImportedTranscriptSegment>> = _importedSegments.asStateFlow()

    private val _discoveredModels = MutableStateFlow<ModelDiscoveryService.DiscoveredModels?>(null)
    val discoveredModels: StateFlow<ModelDiscoveryService.DiscoveredModels?> = _discoveredModels.asStateFlow()

    private val _connectionTestResult = MutableStateFlow<ConnectionTestResult?>(null)
    val connectionTestResult: StateFlow<ConnectionTestResult?> = _connectionTestResult.asStateFlow()

    private val _isTestingConnection = MutableStateFlow(false)
    val isTestingConnection: StateFlow<Boolean> = _isTestingConnection.asStateFlow()

    private var onDeviceJob: Job? = null
    private var streamingSession: WhisperFlowClient.StreamingSession? = null
    private var streamingCollectJob: Job? = null
    private var meetingJob: Job? = null
    private var pendingDraftEntity: TypewriterDraftEntity? = null

    fun refreshSystemStatus(
        hasMic: Boolean,
        hasNotifications: Boolean
    ) {
        val ctx = getApplication<Application>()
        val hasOverlay = Settings.canDrawOverlays(ctx)
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imeId = ComponentName(ctx, NotypeImeService::class.java).flattenToShortString()
        val fullImeId = ComponentName(ctx, NotypeImeService::class.java).flattenToString()
        val isImeEnabled = imm.enabledInputMethodList.any {
            it.id == imeId || it.id == fullImeId || it.packageName == ctx.packageName
        }

        val enabledA11y = Settings.Secure.getString(
            ctx.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val a11yShort = ComponentName(ctx, NotypeAccessibilityService::class.java).flattenToShortString()
        val a11yFull = ComponentName(ctx, NotypeAccessibilityService::class.java).flattenToString()
        val isA11y = enabledA11y.contains(a11yShort, ignoreCase = true) ||
            enabledA11y.contains(a11yFull, ignoreCase = true) ||
            NotypeAccessibilityService.instance != null

        val pm = ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val isBatteryIgnored = pm.isIgnoringBatteryOptimizations(ctx.packageName)

        _systemStatus.value = SystemStatusSnapshot(
            hasMicPermission = hasMic,
            hasNotificationPermission = hasNotifications,
            hasOverlayPermission = hasOverlay,
            isImeEnabled = isImeEnabled,
            isAccessibilityEnabled = isA11y,
            isOverlayRunning = FloatingOverlayService.isRunning,
            isBatteryOptimizationIgnored = isBatteryIgnored
        )
    }

    fun setHomeMode(mode: DictationMode) {
        _homeMode.value = mode
        settingsRepo.update { it.copy(translationMode = (mode == DictationMode.TRANSLATE)) }
    }

    fun setSmartMode(mode: com.ikykalok.notype.data.SmartDictationMode) {
        _homeMode.value = when (mode) {
            com.ikykalok.notype.data.SmartDictationMode.TRANSLATE -> DictationMode.TRANSLATE
            com.ikykalok.notype.data.SmartDictationMode.ASSISTANT -> DictationMode.ASSISTANT
            else -> DictationMode.DICTATE
        }
        settingsRepo.update {
            it.copy(
                activeSmartMode = mode,
                translationMode = (mode == com.ikykalok.notype.data.SmartDictationMode.TRANSLATE)
            )
        }
    }

    fun clearAssistantResponse() {
        _assistantResponse.value = null
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsRepo.update(transform)
    }

    fun completeOnboarding() {
        settingsRepo.update { it.copy(onboardingCompleted = true) }
    }

    fun getApiKey(providerId: String): String = container.keyStore.getApiKey(providerId)

    fun saveProvider(
        existingId: String?,
        name: String,
        presetId: String,
        baseUrl: String,
        apiKey: String,
        sttModel: String,
        llmModel: String,
        fallbackLlmModel: String,
        supportsStt: Boolean,
        requiresApiKey: Boolean,
        activateAsStt: Boolean,
        activateAsLlm: Boolean,
        protocol: ProviderProtocol = ProviderPreset.fromId(presetId).protocol,
        customAsrConfigJson: String = "",
        onSaved: (ApiProviderEntity) -> Unit = {}
    ) {
        viewModelScope.launch {
            val saved = providerRepo.saveProvider(
                existingId = existingId,
                name = name,
                presetId = presetId,
                baseUrl = baseUrl,
                apiKey = apiKey,
                sttModel = sttModel,
                llmModel = llmModel,
                fallbackLlmModel = fallbackLlmModel,
                supportsStt = supportsStt,
                requiresApiKey = requiresApiKey,
                protocol = protocol,
                customAsrConfigJson = customAsrConfigJson
            )
            settingsRepo.update { current ->
                var next = current
                if (activateAsStt && saved.supportsStt) {
                    next = next.copy(activeSttProviderId = saved.id, sttEngineMode = SttEngineMode.API_PROVIDER)
                }
                if (activateAsLlm) {
                    next = next.copy(activeLlmProviderId = saved.id)
                }
                if (!current.splitProvidersEnabled && activateAsStt && activateAsLlm) {
                    next = next.copy(activeSttProviderId = saved.id, activeLlmProviderId = saved.id)
                }
                next
            }
            onSaved(saved)
        }
    }

    fun deleteProvider(id: String) {
        viewModelScope.launch {
            providerRepo.deleteProvider(id)
            settingsRepo.update { s ->
                s.copy(
                    activeSttProviderId = if (s.activeSttProviderId == id) ProviderPreset.GROQ.id else s.activeSttProviderId,
                    activeLlmProviderId = if (s.activeLlmProviderId == id) ProviderPreset.GROQ.id else s.activeLlmProviderId
                )
            }
        }
    }

    fun testAndFetchModels(
        baseUrl: String,
        apiKey: String,
        presetId: String,
        showAllModels: Boolean,
        protocol: ProviderProtocol = ProviderPreset.fromId(presetId).protocol
    ) {
        val isFreeLlm = presetId == ProviderPreset.FREE_LLM_API.id
        _isTestingConnection.value = true
        _connectionTestResult.value = null
        viewModelScope.launch {
            val result = container.apiClient.testProviderConnection(baseUrl, apiKey, protocol, isFreeLlm)
            _connectionTestResult.value = result
            if (result.success) {
                _discoveredModels.value = ModelDiscoveryService.organizeModels(
                    rawModelIds = result.rawModels,
                    isFreeLlmApi = isFreeLlm,
                    showAllModels = showAllModels
                )
            } else if (isFreeLlm) {
                _discoveredModels.value = ModelDiscoveryService.organizeModels(
                    rawModelIds = emptyList(),
                    isFreeLlmApi = true,
                    showAllModels = showAllModels
                )
            }
            _isTestingConnection.value = false
        }
    }

    fun clearConnectionTestState() {
        _connectionTestResult.value = null
        _discoveredModels.value = null
        _autoDetectResult.value = null
    }

    fun autoDetectAndConnect(
        rawKey: String,
        customUrl: String = "",
        onConnected: (ApiAutoDetectResult) -> Unit = {}
    ) {
        if (_isAutoDetecting.value) return
        _isAutoDetecting.value = true
        _autoDetectResult.value = null
        viewModelScope.launch {
            val res = ApiAutoDetector.detectAndVerify(container.apiClient, rawKey, customUrl)
            if (res.success) {
                val saved = providerRepo.saveProvider(
                    existingId = if (res.preset == ProviderPreset.CUSTOM) null else res.preset.id,
                    name = res.preset.displayName,
                    presetId = res.preset.id,
                    baseUrl = res.baseUrl,
                    apiKey = res.apiKey,
                    sttModel = res.selectedSttModel,
                    llmModel = res.selectedLlmModel,
                    fallbackLlmModel = res.selectedFallbackLlmModel,
                    supportsStt = res.supportsStt,
                    requiresApiKey = res.preset.requiresApiKey,
                    protocol = res.protocol
                )
                val hasDownloadedOffline = downloadedOfflineModels.value.any { it != "silero-vad-v6" }
                settingsRepo.update { s ->
                    if (saved.supportsStt) {
                        s.copy(
                            sttEngineMode = SttEngineMode.API_PROVIDER,
                            activeSttProviderId = saved.id,
                            activeLlmProviderId = if (res.supportsLlm) saved.id else s.activeLlmProviderId,
                            splitProvidersEnabled = !res.supportsLlm
                        )
                    } else {
                        s.copy(
                            sttEngineMode = if (hasDownloadedOffline) SttEngineMode.OFFLINE_WHISPER_CPP else SttEngineMode.ANDROID_ON_DEVICE,
                            activeLlmProviderId = saved.id,
                            offlineHybridLlm = hasDownloadedOffline,
                            splitProvidersEnabled = true
                        )
                    }
                }
                onConnected(res)
            }
            _autoDetectResult.value = res
            _isAutoDetecting.value = false
        }
    }

    fun startDictation(
        mode: DictationMode = _homeMode.value,
        useLiveTestFallback: Boolean = false,
        onResult: (String) -> Unit = {}
    ) {
        if (_dictationState.value != DictationUiState.IDLE) return
        pendingStopAfterStart = false
        container.dictationCoordinator.prewarmActiveHost()
        val currentSettings = settingsRepo.current
        _homeStatusMessage.value = null
        _liveStreamingText.value = ""

        val effectiveMode = if (mode == DictationMode.DICTATE && currentSettings.translationMode) {
            DictationMode.TRANSLATE
        } else {
            mode
        }
        val contextSnapshot = DictationContextSnapshot(
            targetAppName = "Notype",
            nearbyText = if (effectiveMode == DictationMode.ASSISTANT && currentSettings.assistantAttachContext) {
                NotypeAccessibilityService.instance?.captureContextSnapshot()?.nearbyText.orEmpty()
            } else {
                ""
            }
        )

        viewModelScope.launch {
            val sttProvider = providerRepo.getProvider(currentSettings.activeSttProviderId)
            val missingCloudKey = currentSettings.sttEngineMode == SttEngineMode.API_PROVIDER &&
                (sttProvider == null || (sttProvider.requiresApiKey && container.keyStore.getApiKey(sttProvider.id).isBlank()))
            val downloadedOffline = downloadedOfflineModels.value.firstOrNull { it != "silero-vad-v6" }
            val useFallbackOnDevice = currentSettings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE ||
                (useLiveTestFallback && missingCloudKey && downloadedOffline == null)
            val useFallbackOffline = useLiveTestFallback && missingCloudKey && downloadedOffline != null

            if (useFallbackOnDevice) {
                _dictationState.value = DictationUiState.RECORDING
                val started = System.currentTimeMillis()
                onDeviceJob = viewModelScope.launch {
                    try {
                        val spoken = container.speechFallback.listenOnce(currentSettings.transcriptionLanguage)
                        _dictationState.value = DictationUiState.PROCESSING
                        val res = container.dictationCoordinator.processDirectTranscript(
                            rawTranscript = spoken,
                            durationSeconds = (System.currentTimeMillis() - started) / 1000.0,
                            snapshot = contextSnapshot,
                            modeOverride = effectiveMode
                        )
                        val note = if (useLiveTestFallback && missingCloudKey) {
                            "Using On-Device Speech — connect an API key or download Offline Whisper anytime."
                        } else {
                            res.warning
                        }
                        handleDictationCompleted(res.finalText, note, effectiveMode, onResult)
                    } catch (e: Exception) {
                        _dictationState.value = DictationUiState.IDLE
                        _homeStatusMessage.value = e.message ?: "Speech recognition failed."
                    }
                }
                return@launch
            }

            if (useFallbackOffline && downloadedOffline != null) {
                settingsRepo.update { it.copy(sttEngineMode = SttEngineMode.OFFLINE_WHISPER_CPP, offlineModelId = downloadedOffline) }
            }

            streamingSession?.cancel()
            streamingSession = null
            streamingCollectJob?.cancel()
            streamingCollectJob = null
            container.audioRecorder.onPcmChunk = null
            container.audioRecorder.onSilenceEndpointReached = null

            if (sttProvider?.protocol == ProviderProtocol.WHISPERFLOW_WS.name &&
                settingsRepo.current.sttEngineMode == SttEngineMode.API_PROVIDER
            ) {
                val session = container.whisperFlowClient.startSession(
                    rawUrl = sttProvider.baseUrl,
                    apiKey = container.keyStore.getApiKey(sttProvider.id),
                    model = sttProvider.sttModel,
                    language = currentSettings.transcriptionLanguage,
                    prompt = currentSettings.customVocabulary
                )
                streamingSession = session
                streamingCollectJob = viewModelScope.launch {
                    session.liveText.collect { _liveStreamingText.value = it }
                }
                container.audioRecorder.onPcmChunk = { bytes -> session.sendPcm16k(bytes) }
            }

            if (currentSettings.autoEndpointEnabled) {
                container.audioRecorder.onSilenceEndpointReached = {
                    stopDictation(mode = effectiveMode, onResult = onResult)
                }
            }

            val startRes = container.audioRecorder.start(autoEndpoint = currentSettings.autoEndpointEnabled)
            if (startRes.isFailure) {
                streamingSession?.cancel()
                streamingSession = null
                streamingCollectJob?.cancel()
                container.audioRecorder.onPcmChunk = null
                container.audioRecorder.onSilenceEndpointReached = null
                _homeStatusMessage.value = startRes.exceptionOrNull()?.message ?: "Microphone unavailable."
                return@launch
            }
            _dictationState.value = DictationUiState.RECORDING
            if (pendingStopAfterStart) {
                pendingStopAfterStart = false
                stopDictation(mode = effectiveMode, onResult = onResult)
            }
        }
    }

    fun stopDictation(
        mode: DictationMode = _homeMode.value,
        onResult: (String) -> Unit = {}
    ) {
        val currentSettings = settingsRepo.current
        val effectiveMode = if (mode == DictationMode.DICTATE && currentSettings.translationMode) {
            DictationMode.TRANSLATE
        } else {
            mode
        }
        val contextSnapshot = DictationContextSnapshot(
            targetAppName = "Notype",
            nearbyText = if (effectiveMode == DictationMode.ASSISTANT && currentSettings.assistantAttachContext) {
                NotypeAccessibilityService.instance?.captureContextSnapshot()?.nearbyText.orEmpty()
            } else {
                ""
            }
        )

        if (currentSettings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE || onDeviceJob?.isActive == true) {
            _dictationState.value = DictationUiState.PROCESSING
            container.speechFallback.stopListening()
            return
        }
        if (_dictationState.value != DictationUiState.RECORDING) {
            pendingStopAfterStart = true
            return
        }
        _dictationState.value = DictationUiState.PROCESSING

        container.audioRecorder.onPcmChunk = null
        container.audioRecorder.onSilenceEndpointReached = null
        val activeStream = streamingSession
        streamingSession = null

        viewModelScope.launch {
            val recorded = container.audioRecorder.stop(trimVadSilence = currentSettings.vadTrimSilence)
            if (activeStream != null) {
                try {
                    val streamedRaw = activeStream.stopAndAwaitFinal()
                    streamingCollectJob?.cancel()
                    streamingCollectJob = null
                    _liveStreamingText.value = ""
                    val durationSec = recorded?.durationSeconds ?: 1.0
                    if (streamedRaw.isNotBlank()) {
                        val res = container.dictationCoordinator.processDirectTranscript(
                            rawTranscript = streamedRaw,
                            durationSeconds = durationSec,
                            snapshot = contextSnapshot,
                            modeOverride = effectiveMode
                        )
                        handleDictationCompleted(res.finalText, res.warning, effectiveMode, onResult)
                        return@launch
                    }
                } catch (_: Exception) {
                    activeStream.cancel()
                    streamingCollectJob?.cancel()
                    _liveStreamingText.value = ""
                }
            }

            if (recorded == null) {
                _dictationState.value = DictationUiState.IDLE
                _homeStatusMessage.value = "No speech captured."
                return@launch
            }
            try {
                val res = container.dictationCoordinator.processAudioFile(
                    audioFile = recorded.file,
                    durationSeconds = recorded.durationSeconds,
                    snapshot = contextSnapshot,
                    modeOverride = effectiveMode
                )
                handleDictationCompleted(res.finalText, res.warning, effectiveMode, onResult)
            } catch (e: Exception) {
                _dictationState.value = DictationUiState.IDLE
                _homeStatusMessage.value = e.message ?: "Dictation failed."
            }
        }
    }

    private fun handleDictationCompleted(
        text: String,
        warning: String?,
        mode: DictationMode,
        onResult: (String) -> Unit
    ) {
        _dictationState.value = DictationUiState.IDLE
        _liveStreamingText.value = ""
        if (text.isNotBlank()) {
            container.updateLastTranscript(text)
            if (mode == DictationMode.ASSISTANT) {
                _assistantResponse.value = text
            }
            _homeStatusMessage.value = warning
            onResult(text)
        } else {
            _homeStatusMessage.value = warning ?: "Nothing to transcribe."
        }
    }

    fun copyText(text: String) {
        container.copyToClipboard(text)
        _homeStatusMessage.value = "Copied to clipboard"
    }

    fun toggleFloatingOverlay(enable: Boolean) {
        val ctx = getApplication<Application>()
        if (enable) {
            FloatingOverlayService.start(ctx)
        } else {
            FloatingOverlayService.stop(ctx)
        }
        _systemStatus.value = _systemStatus.value.copy(isOverlayRunning = enable)
    }

    // Typewriter Drafts & Folders / Pinning / AI Actions
    fun selectOrCreateDraft(draftId: String?) {
        _activeDraftId.value = draftId
    }

    fun createNewDraft(
        title: String = "Untitled Page",
        content: String = "",
        folder: String = "",
        onCreated: (TypewriterDraftEntity) -> Unit = {}
    ) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val draft = TypewriterDraftEntity(
                id = UUID.randomUUID().toString(),
                title = title,
                content = content,
                folder = folder,
                pinned = false,
                createdAtMillis = now,
                updatedAtMillis = now
            )
            draftDao.upsert(draft)
            _activeDraftId.value = draft.id
            onCreated(draft)
        }
    }

    fun saveDraft(
        draft: TypewriterDraftEntity,
        newTitle: String,
        newContent: String,
        paperTone: String = draft.paperTone,
        folder: String = draft.folder,
        pinned: Boolean = draft.pinned
    ) {
        val derivedTitle = newTitle.trim().ifEmpty {
            newContent.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(40) ?: "Untitled Page"
        }
        val updated = draft.copy(
            title = derivedTitle,
            content = newContent,
            paperTone = paperTone,
            folder = folder.trim(),
            pinned = pinned,
            updatedAtMillis = System.currentTimeMillis()
        )
        pendingDraftEntity = updated
        viewModelScope.launch {
            draftDao.upsert(updated)
            pendingDraftEntity = null
        }
    }

    fun toggleDraftPinned(draft: TypewriterDraftEntity) {
        saveDraft(draft, draft.title, draft.content, draft.paperTone, draft.folder, !draft.pinned)
    }

    fun deleteDraft(id: String) {
        viewModelScope.launch {
            draftDao.softDelete(id, System.currentTimeMillis())
            if (_activeDraftId.value == id) _activeDraftId.value = null
        }
    }

    fun restoreDraft(draft: TypewriterDraftEntity) {
        viewModelScope.launch {
            draftDao.upsert(draft.copy(deletedAtMillis = null, updatedAtMillis = System.currentTimeMillis()))
            _activeDraftId.value = draft.id
        }
    }

    fun runNoteAiAction(
        sourceText: String,
        instruction: String,
        onError: (String) -> Unit = {},
        onResult: (String) -> Unit
    ) {
        if (sourceText.isBlank()) {
            onError("Write or dictate some text on the page first.")
            return
        }
        viewModelScope.launch {
            runCatching {
                container.dictationCoordinator.runAiTextAction(sourceText, instruction)
            }.onSuccess { result ->
                if (result.isNotBlank()) {
                    onResult(result)
                } else {
                    onError("AI returned an empty response.")
                }
            }.onFailure { err ->
                val msg = err.message ?: "AI action failed — configure an LLM provider in Settings."
                _homeStatusMessage.value = msg
                onError(msg)
            }
        }
    }

    fun runTypewriterSelectionEdit(
        selectedText: String,
        instruction: String,
        onError: (String) -> Unit = {},
        onResult: (String) -> Unit
    ) {
        if (selectedText.isBlank()) return
        viewModelScope.launch {
            runCatching {
                container.dictationCoordinator.runEditInstructionOnText(
                    selectedText = selectedText,
                    instruction = instruction,
                    snapshot = DictationContextSnapshot(targetAppName = "Notype Typewriter", selectedText = selectedText)
                ).finalText
            }.onSuccess { result ->
                if (result.isNotBlank()) onResult(result) else onError("No rewrite produced.")
            }.onFailure { err ->
                onError(err.message ?: "Edit failed — check your LLM provider.")
            }
        }
    }

    fun sendTextToTypewriter(title: String, text: String, folder: String = "Assistant") {
        createNewDraft(title = title, content = text, folder = folder)
        _homeStatusMessage.value = "Saved to Typewriter"
    }

    // Voice Snippets
    fun saveSnippet(trigger: String, replacement: String, existingId: String? = null) {
        val cleanTrigger = trigger.trim()
        if (cleanTrigger.isEmpty() || replacement.isBlank()) return
        viewModelScope.launch {
            snippetDao.upsert(
                VoiceSnippetEntity(
                    id = existingId ?: UUID.randomUUID().toString(),
                    trigger = cleanTrigger,
                    replacement = replacement,
                    sortOrder = 0
                )
            )
        }
    }

    fun deleteSnippet(id: String) {
        viewModelScope.launch { snippetDao.deleteById(id) }
    }

    // Meeting / Long-Session Capture
    fun selectMeeting(id: String?) {
        _activeMeetingId.value = id
    }

    fun createMeetingSession(title: String = "Meeting Notes"): String {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val entity = MeetingSessionEntity(
            id = id,
            title = title,
            folder = "Meetings",
            pinned = false,
            segmentsJson = "[]",
            aiSummary = "",
            createdAtMillis = now,
            updatedAtMillis = now
        )
        _activeMeetingId.value = id
        viewModelScope.launch { meetingDao.upsert(entity) }
        return id
    }

    fun decodeMeetingSegments(entity: MeetingSessionEntity): List<MeetingSegment> {
        return runCatching { json.decodeFromString<List<MeetingSegment>>(entity.segmentsJson) }.getOrDefault(emptyList())
    }

    fun toggleMeetingRecording(sessionId: String) {
        if (_isMeetingRecording.value) {
            stopMeetingRecording()
        } else {
            startMeetingRecording(sessionId)
        }
    }

    private fun startMeetingRecording(sessionId: String) {
        if (_isMeetingRecording.value) return
        _activeMeetingId.value = sessionId
        _isMeetingRecording.value = true
        meetingJob = viewModelScope.launch {
            var segmentStartMs = 0L
            while (isActive && _isMeetingRecording.value) {
                val res = container.audioRecorder.start(autoEndpoint = false)
                if (res.isFailure) {
                    _homeStatusMessage.value = res.exceptionOrNull()?.message ?: "Microphone unavailable."
                    _isMeetingRecording.value = false
                    break
                }
                delay(12_000L)
                if (!isActive || !_isMeetingRecording.value) break
                val recorded = container.audioRecorder.stop(trimVadSilence = true)
                if (recorded != null) {
                    val durMs = (recorded.durationSeconds * 1000.0).toLong().coerceAtLeast(500L)
                    runCatching {
                        val text = container.dictationCoordinator.transcribeWavFileOnly(recorded.file)
                        recorded.file.delete()
                        if (text.isNotBlank()) {
                            appendMeetingSegment(
                                sessionId = sessionId,
                                segment = MeetingSegment(
                                    id = UUID.randomUUID().toString(),
                                    startMs = segmentStartMs,
                                    endMs = segmentStartMs + durMs,
                                    speaker = "Speaker 1",
                                    text = text.trim()
                                )
                            )
                        }
                    }
                    segmentStartMs += durMs
                }
            }
        }
    }

    fun stopMeetingRecording() {
        if (!_isMeetingRecording.value) return
        _isMeetingRecording.value = false
        val sessionId = _activeMeetingId.value
        meetingJob?.cancel()
        meetingJob = null
        viewModelScope.launch {
            val recorded = container.audioRecorder.stop(trimVadSilence = true)
            if (recorded != null && sessionId != null) {
                runCatching {
                    val text = container.dictationCoordinator.transcribeWavFileOnly(recorded.file)
                    recorded.file.delete()
                    if (text.isNotBlank()) {
                        val existing = meetingDao.getById(sessionId)
                        val prevEnd = existing?.let { decodeMeetingSegments(it).lastOrNull()?.endMs } ?: 0L
                        val durMs = (recorded.durationSeconds * 1000.0).toLong().coerceAtLeast(500L)
                        appendMeetingSegment(
                            sessionId = sessionId,
                            segment = MeetingSegment(
                                id = UUID.randomUUID().toString(),
                                startMs = prevEnd,
                                endMs = prevEnd + durMs,
                                speaker = "Speaker 1",
                                text = text.trim()
                            )
                        )
                    }
                }
            }
        }
    }

    private suspend fun appendMeetingSegment(sessionId: String, segment: MeetingSegment) {
        val current = meetingDao.getById(sessionId) ?: return
        val updatedList = decodeMeetingSegments(current) + segment
        meetingDao.upsert(
            current.copy(
                segmentsJson = json.encodeToString(updatedList),
                updatedAtMillis = System.currentTimeMillis()
            )
        )
    }

    fun renameMeetingSpeaker(session: MeetingSessionEntity, oldSpeaker: String, newSpeaker: String) {
        val clean = newSpeaker.trim()
        if (clean.isEmpty()) return
        val updated = decodeMeetingSegments(session).map { seg ->
            if (seg.speaker == oldSpeaker) seg.copy(speaker = clean) else seg
        }
        viewModelScope.launch {
            meetingDao.upsert(
                session.copy(
                    segmentsJson = json.encodeToString(updated),
                    updatedAtMillis = System.currentTimeMillis()
                )
            )
        }
    }

    fun runMeetingAiAction(session: MeetingSessionEntity, label: String, instruction: String) {
        val transcript = decodeMeetingSegments(session).joinToString("\n") {
            "[${it.startMs / 1000}s] ${it.speaker}: ${it.text}"
        }
        if (transcript.isBlank()) return
        viewModelScope.launch {
            runCatching {
                container.dictationCoordinator.runAiTextAction(transcript, instruction)
            }.onSuccess { result ->
                meetingDao.upsert(
                    session.copy(
                        aiSummary = "## $label\n$result",
                        updatedAtMillis = System.currentTimeMillis()
                    )
                )
            }.onFailure { err ->
                _homeStatusMessage.value = err.message ?: "Meeting AI action failed."
            }
        }
    }

    fun deleteMeeting(id: String) {
        viewModelScope.launch {
            meetingDao.deleteById(id)
            if (_activeMeetingId.value == id) _activeMeetingId.value = null
        }
    }

    // Audio & Video File Import (VAD-First Cut & Merge + Interleaved Context Batching)
    fun importAudioOrVideoUri(context: Context, uri: Uri, displayName: String) {
        viewModelScope.launch {
            _importStatus.value = "Decoding $displayName..."
            _importedSegments.value = emptyList()
            try {
                val pcm = AudioImportProcessor.decodeUriToPcm16kMono(context, uri)
                if (pcm.isEmpty()) throw IllegalStateException("No audio samples decoded.")
                val vadChunks = VadCutAndMerge.cutAndMerge(
                    samples = pcm,
                    config = SileroVadConfig(
                        threshold = settingsRepo.current.offlineVadThreshold,
                        maxSpeechDurationS = 28.0
                    )
                )
                val out = mutableListOf<ImportedTranscriptSegment>()
                if (vadChunks.isNotEmpty() && settingsRepo.current.interleavedBatching) {
                    _importStatus.value = "Batch transcribing ${vadChunks.size} speech segments..."
                    val paired = VadCutAndMerge.interleavedBatchTranscribe(
                        chunks = vadChunks,
                        batchSize = 4
                    ) { chunk, _ ->
                        val wavBytes = VoiceActivityDetector.wavFromPcm16(chunk.samples)
                        val tmpFile = File(context.cacheDir, "import_vad_${UUID.randomUUID()}.wav")
                        tmpFile.writeBytes(wavBytes)
                        try {
                            container.dictationCoordinator.transcribeWavFileOnly(tmpFile)
                        } finally {
                            tmpFile.delete()
                        }
                    }
                    for ((chunk, txt) in paired) {
                        if (txt.isNotBlank()) {
                            out += ImportedTranscriptSegment(chunk.startSeconds, chunk.endSeconds, txt.trim())
                        }
                    }
                } else {
                    val chunks = VoiceActivityDetector.silenceChunk(pcm)
                    for ((idx, chunk) in chunks.withIndex()) {
                        _importStatus.value = "Transcribing chunk ${idx + 1}/${chunks.size}..."
                        val wavBytes = VoiceActivityDetector.wavFromPcm16(chunk.samples)
                        val tmpFile = withContext(Dispatchers.IO) {
                            File(context.cacheDir, "import_chunk_$idx.wav").apply { writeBytes(wavBytes) }
                        }
                        try {
                            val txt = container.dictationCoordinator.transcribeWavFileOnly(tmpFile)
                            if (txt.isNotBlank()) {
                                out += ImportedTranscriptSegment(chunk.startSeconds, chunk.endSeconds, txt.trim())
                            }
                        } finally {
                            withContext(Dispatchers.IO) { tmpFile.delete() }
                        }
                    }
                }
                _importedSegments.value = out
                val combined = out.joinToString("\n\n") { it.text }
                if (combined.isNotBlank()) {
                    createNewDraft(
                        title = displayName.substringBeforeLast('.').ifBlank { "Imported Audio" },
                        content = combined,
                        folder = "Imports"
                    )
                }
                _importStatus.value = "Imported ${out.size} segment(s) into Typewriter."
            } catch (e: Exception) {
                _importStatus.value = e.message ?: "Audio import failed."
            }
        }
    }

    fun exportImportedAs(format: String): String {
        val segs = _importedSegments.value
        val aligned = segs.map { AlignedSegment(start = it.startSeconds, end = it.endSeconds, text = it.text) }
        return when (format.lowercase()) {
            "md" -> AudioImportProcessor.exportMarkdown("Notype Import", segs)
            "srt", "vtt", "tsv", "ass", "json", "txt" -> WhisperTextNormalizers.exportSubtitles(aligned, format)
            else -> AudioImportProcessor.exportPlainText(segs)
        }
    }

    // Offline GGML Model Manager Actions (application-scoped so downloads never cancel on tab/screen change)
    fun downloadOfflineModel(spec: OfflineModelSpec) {
        container.appScope.launch {
            _offlineActionMessage.value = null
            runCatching {
                container.offlineModelManager.downloadModel(spec)
            }.onSuccess {
                settingsRepo.update { s ->
                    if (spec.tier == com.ikykalok.notype.offline.OfflineModelTier.VAD) s
                    else s.copy(
                        offlineModelId = spec.id,
                        sttEngineMode = SttEngineMode.OFFLINE_WHISPER_CPP
                    )
                }
                _offlineActionMessage.value = "Downloaded & activated ${spec.title}"
            }.onFailure { err ->
                _offlineActionMessage.value = err.message ?: "Model download failed."
            }
        }
    }

    fun cancelModelDownload() {
        container.offlineModelManager.cancelActiveDownload()
    }

    fun deleteOfflineModel(modelId: String) {
        container.offlineModelManager.deleteModel(modelId)
        _offlineActionMessage.value = "Removed model $modelId"
    }

    fun importLocalModelUri(context: Context, uri: Uri, filename: String) {
        viewModelScope.launch {
            runCatching {
                container.offlineModelManager.importLocalModelUri(context, uri, filename)
            }.onSuccess { dest ->
                val spec = OfflineModelCatalog.findByIdOrFilename(dest.name)
                settingsRepo.update { it.copy(offlineModelId = spec?.id ?: dest.name) }
                _offlineActionMessage.value = "Imported ${dest.name}"
            }.onFailure { err ->
                _offlineActionMessage.value = err.message ?: "Import failed."
            }
        }
    }

    fun unloadOfflineModel() {
        viewModelScope.launch {
            container.offlineWhisperEngine.unloadModel()
            _offlineActionMessage.value = "Offline model unloaded from memory."
        }
    }

    fun flushPendingState() {
        val draftToFlush = pendingDraftEntity
        if (draftToFlush != null) {
            pendingDraftEntity = null
            viewModelScope.launch(Dispatchers.IO) {
                draftDao.upsert(draftToFlush)
            }
        }
        if (_isMeetingRecording.value) {
            stopMeetingRecording()
        }
    }

    // Studio: Edit Presets & Run Log
    fun addEditPreset(label: String, instruction: String) {
        viewModelScope.launch {
            providerRepo.saveCustomEditPreset(label, instruction)
        }
    }

    fun deleteEditPreset(id: String) {
        viewModelScope.launch {
            providerRepo.deleteCustomEditPreset(id)
        }
    }

    fun deleteRunLog(item: RunLogEntity) {
        viewModelScope.launch {
            item.audioFilePath?.let { path -> runCatching { File(path).delete() } }
            runLogDao.deleteById(item.id)
        }
    }

    fun clearAllRunLogs() {
        viewModelScope.launch {
            runLogDao.getAllAudioPaths().forEach { path -> runCatching { File(path).delete() } }
            runLogDao.clearAll()
        }
    }

    fun clearVoiceProfile() {
        container.voiceProfileRepository.clear()
    }

    fun checkForUpdates() {
        if (_isCheckingUpdate.value) return
        _isCheckingUpdate.value = true
        _updateStatusMessage.value = null
        viewModelScope.launch {
            val res = GitHubUpdateChecker.checkLatest(container.apiClient.httpClient, BuildConfig.VERSION_NAME)
            _isCheckingUpdate.value = false
            res.onSuccess { info ->
                _updateResult.value = info
                _updateStatusMessage.value = if (info.hasUpdate) {
                    "Update available: v${info.latestVersion}"
                } else {
                    "You're on the latest version (v${BuildConfig.VERSION_NAME})."
                }
            }.onFailure { err ->
                _updateStatusMessage.value = err.message ?: "Could not check GitHub Releases."
            }
        }
    }

    fun refreshDiagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            _diagnosticsSummary.value = CrashDiagnostics.buildSummary(getApplication())
        }
    }

    fun clearCrashDiagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            CrashDiagnostics.clearCrashLog(getApplication())
            _diagnosticsSummary.value = CrashDiagnostics.buildSummary(getApplication())
        }
    }
}
