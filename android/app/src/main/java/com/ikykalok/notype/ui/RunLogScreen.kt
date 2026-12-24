package com.ikykalok.notype.ui

import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.data.DictationMode
import com.ikykalok.notype.data.RunLogEntity
import com.ikykalok.notype.service.NotypeAccessibilityService
import com.ikykalok.notype.ui.theme.NotypeColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunLogScreen(viewModel: MainViewModel) {
    val logs by viewModel.runLogs.collectAsState()
    var search by remember { mutableStateOf("") }
    var selectedRun by remember { mutableStateOf<RunLogEntity?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val filtered = remember(logs, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) logs
        else logs.filter {
            it.cleanedTranscript.lowercase().contains(q) ||
                it.rawTranscript.lowercase().contains(q) ||
                (it.targetAppName?.lowercase()?.contains(q) == true) ||
                it.providerName.lowercase().contains(q)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Run Log", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                Text("${logs.size} / 500 local runs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (logs.isNotEmpty()) {
                OutlinedButton(onClick = { showClearConfirm = true }) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp), tint = NotypeColors.Red)
                    Spacer(Modifier.width(4.dp))
                    Text("Clear All", color = NotypeColors.Red)
                }
            }
        }

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search transcripts, apps, or providers...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (logs.isEmpty()) "Your dictations will appear here locally." else "No matching runs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filtered, key = { it.id }) { item ->
                    RunLogCard(
                        item = item,
                        onInspect = { selectedRun = item },
                        onCopy = { viewModel.copyText(item.cleanedTranscript.ifBlank { item.rawTranscript }) },
                        onPasteAgain = {
                            val text = item.cleanedTranscript.ifBlank { item.rawTranscript }
                            viewModel.container.updateLastTranscript(text)
                            val a11y = NotypeAccessibilityService.instance
                            val outcome = a11y?.insertText(text, useOriginalField = false, snapshot = null)
                            if (outcome != NotypeAccessibilityService.InsertionOutcome.INSERTED) {
                                viewModel.copyText(text)
                            }
                        }
                    )
                }
            }
        }
    }

    if (selectedRun != null) {
        RunDetailSheet(
            item = selectedRun!!,
            onCopy = { viewModel.copyText(it) },
            onDelete = {
                viewModel.deleteRunLog(selectedRun!!)
                selectedRun = null
            },
            onDismiss = { selectedRun = null }
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear all Run Log entries?") },
            text = { Text("This permanently deletes all local dictation history and any retained audio clips.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clearAllRunLogs()
                    showClearConfirm = false
                }) {
                    Text("Clear All", color = NotypeColors.Red)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun RunLogCard(
    item: RunLogEntity,
    onInspect: () -> Unit,
    onCopy: () -> Unit,
    onPasteAgain: () -> Unit
) {
    val modeEnum = DictationMode.fromStorage(item.mode)
    val dateStr = remember(item.timestampMillis) {
        SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(item.timestampMillis))
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .clickable(onClick = onInspect)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(modeEnum.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    if (!item.targetAppName.isNullOrBlank()) {
                        Text(item.targetAppName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(dateStr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Text(
                text = item.cleanedTranscript.ifBlank { item.rawTranscript.ifBlank { "(Empty)" } },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${item.providerName} · ${item.llmModel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row {
                    IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = onPasteAgain, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ContentPaste, contentDescription = "Paste Again", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RunDetailSheet(
    item: RunLogEntity,
    onCopy: (String) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var isPlaying by remember { mutableStateOf(false) }
    val playerHolder = remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(item.id) {
        onDispose {
            runCatching { playerHolder.value?.release() }
            playerHolder.value = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Run Details", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = NotypeColors.Red)
                }
            }

            Text(
                "Status: ${item.statusMessage}\nSTT: ${item.sttModel} · LLM: ${item.providerName} (${item.llmModel})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!item.audioFilePath.isNullOrBlank() && File(item.audioFilePath).exists()) {
                OutlinedButton(
                    onClick = {
                        if (isPlaying) {
                            runCatching { playerHolder.value?.stop(); playerHolder.value?.release() }
                            playerHolder.value = null
                            isPlaying = false
                        } else {
                            runCatching {
                                val mp = MediaPlayer().apply {
                                    setDataSource(item.audioFilePath)
                                    prepare()
                                    setOnCompletionListener {
                                        isPlaying = false
                                        release()
                                        playerHolder.value = null
                                    }
                                    start()
                                }
                                playerHolder.value = mp
                                isPlaying = true
                            }
                        }
                    }
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (isPlaying) "Stop Audio" else "Play Retained Clip")
                }
            }

            HorizontalDivider()

            if (!item.selectedText.isNullOrBlank()) {
                Text("Selected Text (Edit Input)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(item.selectedText, style = MaterialTheme.typography.bodySmall)
            }

            Text("Raw Transcript", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(item.rawTranscript.ifBlank { "(Empty)" }, style = MaterialTheme.typography.bodyMedium)

            Text("Cleaned Output", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(item.cleanedTranscript.ifBlank { "(Empty)" }, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)

            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onCopy(item.rawTranscript) }, modifier = Modifier.weight(1f)) {
                    Text("Copy Raw")
                }
                OutlinedButton(
                    onClick = { onCopy(item.cleanedTranscript.ifBlank { item.rawTranscript }) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Copy Cleaned")
                }
            }
        }
    }
}
