package com.ikykalok.notype

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import com.ikykalok.notype.audio.AndroidSpeechRecognizerFallback
import com.ikykalok.notype.audio.WavAudioRecorder
import com.ikykalok.notype.data.CrashDiagnostics
import com.ikykalok.notype.data.EncryptedKeyStore
import com.ikykalok.notype.data.NotypeDatabase
import com.ikykalok.notype.data.ProviderRepository
import com.ikykalok.notype.data.SettingsRepository
import com.ikykalok.notype.data.VoiceProfileRepository
import com.ikykalok.notype.network.OpenAiCompatibleClient
import com.ikykalok.notype.network.WhisperFlowClient
import com.ikykalok.notype.offline.OfflineModelManager
import com.ikykalok.notype.offline.OfflineWhisperEngine
import com.ikykalok.notype.pipeline.DictationCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class NotypeApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CrashDiagnostics.install(this)
        createNotificationChannels()
        container = AppContainer(this)
        // Warm DB, Keystore, Preferences, and Offline Model directory on IO so cold launch has zero Main-Thread blocking I/O.
        container.appScope.launch {
            runCatching {
                val settings = container.settingsRepository.current
                container.keyStore
                container.providerRepository.ensureSeeded()
                container.offlineModelManager.ensureBundledVadExtracted(this@NotypeApp)
                if (settings.sttEngineMode == com.ikykalok.notype.data.SttEngineMode.OFFLINE_WHISPER_CPP) {
                    container.offlineWhisperEngine.warmUp(
                        modelIdOrFilename = settings.offlineModelId,
                        idleUnloadSeconds = settings.offlineIdleUnloadSeconds
                    )
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            container.appScope.launch {
                runCatching { container.offlineWhisperEngine.unloadModel() }
            }
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                OVERLAY_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val OVERLAY_CHANNEL_ID = "notype_overlay_channel"
    }
}

class AppContainer(val context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { NotypeDatabase.getInstance(context) }
    val keyStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { EncryptedKeyStore(context) }
    val settingsRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { SettingsRepository(context) }
    val providerRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ProviderRepository(
            providerDao = database.apiProviderDao(),
            editPresetDao = database.editPresetDao(),
            keyStore = keyStore
        )
    }
    val voiceProfileRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { VoiceProfileRepository(keyStore) }
    val apiClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { OpenAiCompatibleClient() }
    val whisperFlowClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { WhisperFlowClient(apiClient.httpClient) }
    val offlineModelManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OfflineModelManager(
            modelsDir = java.io.File(context.filesDir, "models"),
            httpClient = apiClient.httpClient
        )
    }
    val offlineWhisperEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { OfflineWhisperEngine(offlineModelManager) }
    val audioRecorder by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { WavAudioRecorder(context) }
    val speechFallback by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { AndroidSpeechRecognizerFallback(context) }
    val dictationCoordinator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DictationCoordinator(
            context = context,
            settingsRepository = settingsRepository,
            providerRepository = providerRepository,
            keyStore = keyStore,
            runLogDao = database.runLogDao(),
            voiceSnippetDao = database.voiceSnippetDao(),
            voiceProfileRepository = voiceProfileRepository,
            client = apiClient,
            whisperFlowClient = whisperFlowClient,
            offlineWhisperEngine = offlineWhisperEngine
        )
    }

    private val _lastTranscript = MutableStateFlow("")
    val lastTranscript: StateFlow<String> = _lastTranscript.asStateFlow()

    fun updateLastTranscript(text: String) {
        if (text.isNotBlank()) {
            _lastTranscript.value = text
        }
    }

    fun copyToClipboard(text: String, label: String = "Notype Transcript") {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
