package com.ikykalok.notype.service

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.ikykalok.notype.AppContainer
import com.ikykalok.notype.NotypeApp
import com.ikykalok.notype.audio.AudioImportProcessor
import com.ikykalok.notype.audio.ImportedTranscriptSegment
import com.ikykalok.notype.audio.VoiceActivityDetector
import com.ikykalok.notype.data.ThemePreference
import com.ikykalok.notype.data.TypewriterDraftEntity
import com.ikykalok.notype.ui.theme.NotypeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Receives ACTION_SEND audio/video intents (e.g. WhatsApp .opus/.m4a/.ogg voice notes or .mp4 clips),
 * decodes and chunks via VAD silence boundaries, transcribes through the user's configured STT provider,
 * and allows 1-tap Copy, Save to Typewriter Drafts, or Export (.md/.srt).
 */
class AudioShareReceiverActivity : ComponentActivity() {

    private lateinit var container: AppContainer
    private var fileName by mutableStateOf("Shared audio")
    private var statusText by mutableStateOf("Decoding audio...")
    private var isProcessing by mutableStateOf(true)
    private var errorMessage by mutableStateOf<String?>(null)
    private var segments by mutableStateOf<List<ImportedTranscriptSegment>>(emptyList())
    private var fullTranscript by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as NotypeApp).container

        val sharedUri = extractSharedUri(intent)
        if (sharedUri == null) {
            finish()
            return
        }
        fileName = resolveDisplayName(sharedUri) ?: "Shared voice note"
        transcribeSharedUri(sharedUri)

        setContent {
            val settings by container.settingsRepository.settings.collectAsState()
            val darkTheme = when (settings.themePreference) {
                ThemePreference.DARK -> true
                ThemePreference.LIGHT -> false
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
            }
            NotypeTheme(darkTheme = darkTheme) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Notype Audio Import",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = fileName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { finish() }) {
                                Icon(Icons.Default.Close, contentDescription = "Close")
                            }
                        }

                        if (isProcessing) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(vertical = 12.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                Text(statusText, style = MaterialTheme.typography.bodyMedium)
                            }
                        } else if (errorMessage != null) {
                            Text(
                                text = errorMessage.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else {
                            Surface(
                                color = MaterialTheme.colorScheme.background,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = fullTranscript.ifBlank { "(No speech detected)" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        container.copyToClipboard(fullTranscript)
                                        finish()
                                    },
                                    modifier = Modifier.weight(1f),
                                    enabled = fullTranscript.isNotBlank()
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Copy")
                                }

                                Button(
                                    onClick = { saveToTypewriter() },
                                    modifier = Modifier.weight(1f),
                                    enabled = fullTranscript.isNotBlank()
                                ) {
                                    Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Typewriter")
                                }
                            }

                            if (segments.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        val srt = AudioImportProcessor.exportSrt(segments)
                                        val send = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, srt)
                                        }
                                        startActivity(Intent.createChooser(send, "Share SRT captions"))
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Share .SRT Captions")
                                }
                            }
                        }

                        Spacer(Modifier.height(2.dp))
                    }
                }
            }
        }
    }

    private fun extractSharedUri(intent: Intent?): Uri? {
        if (intent == null) return null
        val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }
        return streamUri ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri ?: intent.data
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun transcribeSharedUri(uri: Uri) {
        lifecycleScope.launch {
            isProcessing = true
            errorMessage = null
            try {
                statusText = "Decoding audio stream..."
                val pcm = AudioImportProcessor.decodeUriToPcm16kMono(this@AudioShareReceiverActivity, uri)
                if (pcm.isEmpty()) {
                    throw IllegalStateException("Audio stream is empty.")
                }
                val chunks = VoiceActivityDetector.silenceChunk(pcm)
                val outSegments = mutableListOf<ImportedTranscriptSegment>()
                for ((idx, chunk) in chunks.withIndex()) {
                    statusText = "Transcribing segment ${idx + 1} of ${chunks.size}..."
                    val wavBytes = VoiceActivityDetector.wavFromPcm16(chunk.samples)
                    val tempFile = withContext(Dispatchers.IO) {
                        File(cacheDir, "shared_chunk_${idx}.wav").apply { writeBytes(wavBytes) }
                    }
                    try {
                        val text = container.dictationCoordinator.transcribeWavFileOnly(tempFile)
                        if (text.isNotBlank()) {
                            outSegments += ImportedTranscriptSegment(
                                startSeconds = chunk.startSeconds,
                                endSeconds = chunk.endSeconds,
                                text = text.trim()
                            )
                        }
                    } finally {
                        withContext(Dispatchers.IO) { tempFile.delete() }
                    }
                }
                segments = outSegments
                fullTranscript = outSegments.joinToString("\n\n") { it.text }
                container.updateLastTranscript(fullTranscript)
            } catch (e: Exception) {
                errorMessage = e.message ?: "Could not transcribe shared file."
            } finally {
                isProcessing = false
            }
        }
    }

    private fun saveToTypewriter() {
        val text = fullTranscript.trim()
        if (text.isBlank()) return
        lifecycleScope.launch {
            val now = System.currentTimeMillis()
            val title = fileName.substringBeforeLast('.').ifBlank { "Imported Audio" }
            container.database.typewriterDraftDao().upsert(
                TypewriterDraftEntity(
                    id = UUID.randomUUID().toString(),
                    title = title,
                    content = text,
                    folder = "Imports",
                    pinned = false,
                    createdAtMillis = now,
                    updatedAtMillis = now
                )
            )
            finish()
        }
    }
}
