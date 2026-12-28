package com.ikykalok.notype.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.ikykalok.notype.audio.TypewriterSoundEngine
import com.ikykalok.notype.audio.TypewriterSoundKind
import com.ikykalok.notype.data.MeetingSessionEntity
import com.ikykalok.notype.data.TypewriterDraftEntity
import com.ikykalok.notype.pipeline.CleanupPromptBuilder
import com.ikykalok.notype.ui.components.NotypeWaveformBars
import com.ikykalok.notype.ui.theme.NotypeAmber
import com.ikykalok.notype.ui.theme.NotypeColors
import com.ikykalok.notype.ui.theme.SpecialEliteFontFamily

private val PaperTones = mapOf(
    "cream" to Color(0xFFECE7DC),
    "ivory" to Color(0xFFF5F2E8),
    "grey" to Color(0xFFDDDBD5),
    "kraft" to Color(0xFFD6BE9A),
    "airmail" to Color(0xFFE0E8EF)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TypewriterScreen(
    viewModel: MainViewModel,
    onRequestMicPermission: () -> Unit
) {
    val context = LocalContext.current
    val drafts by viewModel.drafts.collectAsState()
    val activeDraftId by viewModel.activeDraftId.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val status by viewModel.systemStatus.collectAsState()
    val dictationState by viewModel.dictationState.collectAsState()
    val recorderLevel by viewModel.recorderLevel.collectAsState()
    val fallbackLevel by viewModel.fallbackLevel.collectAsState()

    val currentDraft = remember(drafts, activeDraftId) {
        drafts.firstOrNull { it.id == activeDraftId } ?: drafts.firstOrNull()
    }

    LaunchedEffect(drafts.isEmpty()) {
        if (drafts.isEmpty()) {
            viewModel.createNewDraft()
        }
    }

    var titleText by remember(currentDraft?.id) { mutableStateOf(currentDraft?.title ?: "Untitled Page") }
    var bodyValue by remember(currentDraft?.id) {
        val initial = currentDraft?.content ?: ""
        mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    }
    var paperTone by remember(currentDraft?.id) { mutableStateOf(currentDraft?.paperTone ?: "cream") }
    var folderText by remember(currentDraft?.id) { mutableStateOf(currentDraft?.folder ?: "") }
    var showDraftsSheet by remember { mutableStateOf(false) }
    var workspaceMode by remember { mutableStateOf("Paper") }
    var noteActionStatus by remember { mutableStateOf<String?>(null) }
    var undoVersion by remember(currentDraft?.id) { mutableIntStateOf(0) }
    val undoStack = remember(currentDraft?.id) { TypewriterUndoStack(maxDepth = 50) }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val exportDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    val content = "# $titleText\n\n${bodyValue.text}"
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                noteActionStatus = "Exported document"
            }.onFailure {
                noteActionStatus = "Export failed: ${it.localizedMessage}"
            }
        }
    }

    val paperBg = PaperTones[paperTone] ?: PaperTones.getValue("cream")
    val inkColor = Color(0xFF1E1C1A)
    val activeLevel = if (settings.sttEngineMode == com.ikykalok.notype.data.SttEngineMode.ANDROID_ON_DEVICE) {
        fallbackLevel
    } else {
        recorderLevel
    }

    // Mute typewriter mechanical clicks while microphone is recording
    LaunchedEffect(dictationState) {
        TypewriterSoundEngine.mutedForRecording = (dictationState == DictationUiState.RECORDING)
    }

    fun persistEdits(
        nextTitle: String = titleText,
        nextBody: String = bodyValue.text,
        nextTone: String = paperTone,
        nextFolder: String = folderText
    ) {
        currentDraft?.let { viewModel.saveDraft(it, nextTitle, nextBody, nextTone, nextFolder, it.pinned) }
    }

    // Debounced auto-save + immediate save when switching drafts or leaving screen
    LaunchedEffect(currentDraft?.id, titleText, bodyValue.text, paperTone, folderText) {
        if (currentDraft == null) return@LaunchedEffect
        delay(400L)
        persistEdits()
    }
    DisposableEffect(currentDraft?.id) {
        onDispose {
            TypewriterSoundEngine.mutedForRecording = false
            persistEdits()
        }
    }

    fun updateBodyWithUndo(next: TextFieldValue) {
        if (next.text != bodyValue.text) {
            undoStack.push(bodyValue)
            undoVersion++
        }
        bodyValue = next
    }

    fun insertDictatedAtCursor(spoken: String) {
        if (spoken.isBlank()) return
        val updated = TypewriterTextHelpers.insertAtCursorOrReplace(bodyValue, spoken, smartSpace = true)
        updateBodyWithUndo(updated)
        persistEdits(nextBody = updated.text)
        TypewriterSoundEngine.play(TypewriterSoundKind.BELL, settings.typewriterSoundEnabled)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color.Transparent
    ) { innerPadding ->
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Top toolbar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = { showDraftsSheet = true }) {
                    Icon(Icons.Default.FolderOpen, contentDescription = "Drafts")
                }
                IconButton(onClick = { viewModel.createNewDraft() }) {
                    Icon(Icons.Default.Add, contentDescription = "New Page")
                }
                IconButton(onClick = {
                    viewModel.updateSettings { it.copy(typewriterSoundEnabled = !it.typewriterSoundEnabled) }
                }) {
                    Icon(
                        imageVector = if (settings.typewriterSoundEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                        contentDescription = "Typewriter Sound"
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Paper", "Meetings", "Import").forEach { tab ->
                    val active = workspaceMode == tab
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            .clickable { workspaceMode = tab }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = tab,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) Color.White else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                IconButton(onClick = { viewModel.copyText(bodyValue.text) }) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy text")
                }
                IconButton(onClick = {
                    val safeName = titleText.trim().ifEmpty { "notype-draft" }
                        .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    exportDocLauncher.launch("$safeName.md")
                }) {
                    Icon(Icons.Default.Download, contentDescription = "Save .md file")
                }
                IconButton(onClick = {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, titleText)
                        putExtra(Intent.EXTRA_TEXT, bodyValue.text)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Share Draft"))
                }) {
                    Icon(Icons.Default.Share, contentDescription = "Share")
                }
            }
        }

        if (workspaceMode == "Meetings") {
            MeetingsWorkspacePanel(viewModel = viewModel, hasMicPermission = status.hasMicPermission, onRequestMicPermission = onRequestMicPermission)
        } else if (workspaceMode == "Import") {
            AudioImportWorkspacePanel(viewModel = viewModel)
        } else {
        // Paper tone selector + Formatting bar + AI Note Actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PaperTones.forEach { (toneKey, color) ->
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(
                            width = if (paperTone == toneKey) 2.dp else 1.dp,
                            color = if (paperTone == toneKey) MaterialTheme.colorScheme.primary else NotypeColors.Line,
                            shape = CircleShape
                        )
                        .clickable {
                            paperTone = toneKey
                            persistEdits(nextTone = toneKey)
                        }
                )
            }
            Spacer(Modifier.width(8.dp))
            FormatButton(
                icon = Icons.AutoMirrored.Filled.Undo,
                label = "Undo",
                enabled = undoVersion >= 0 && undoStack.canUndo
            ) {
                undoStack.undo(bodyValue)?.let { prev ->
                    bodyValue = prev
                    undoVersion++
                    persistEdits(nextBody = prev.text)
                }
            }
            FormatButton(
                icon = Icons.AutoMirrored.Filled.Redo,
                label = "Redo",
                enabled = undoVersion >= 0 && undoStack.canRedo
            ) {
                undoStack.redo(bodyValue)?.let { next ->
                    bodyValue = next
                    undoVersion++
                    persistEdits(nextBody = next.text)
                }
            }
            FormatButton(icon = Icons.Default.Title, label = "Heading") {
                val updated = TypewriterTextHelpers.applyHeadingAtCursor(bodyValue)
                updateBodyWithUndo(updated)
                persistEdits(nextBody = updated.text)
            }
            FormatButton(icon = Icons.AutoMirrored.Filled.FormatListBulleted, label = "Bullets") {
                val updated = TypewriterTextHelpers.applyBulletAtCursor(bodyValue)
                updateBodyWithUndo(updated)
                persistEdits(nextBody = updated.text)
            }
            FormatButton(icon = Icons.Default.CheckBox, label = "Checklist") {
                val updated = TypewriterTextHelpers.applyChecklistAtCursor(bodyValue)
                updateBodyWithUndo(updated)
                persistEdits(nextBody = updated.text)
            }
            FormatButton(icon = Icons.Default.TableChart, label = "Table") {
                val updated = TypewriterTextHelpers.insertTableAtCursor(bodyValue)
                updateBodyWithUndo(updated)
                persistEdits(nextBody = updated.text)
            }
            CleanupPromptBuilder.NOTE_AI_ACTIONS.forEach { (actionLabel, instruction) ->
                FormatButton(icon = Icons.Default.AutoFixHigh, label = actionLabel) {
                    noteActionStatus = "Running $actionLabel..."
                    viewModel.runNoteAiAction(
                        sourceText = bodyValue.text,
                        instruction = instruction,
                        onError = { err -> noteActionStatus = err },
                        onResult = { result ->
                            noteActionStatus = null
                            val appended = "${bodyValue.text.trimEnd()}\n\n---\n### $actionLabel\n$result"
                            val updated = TextFieldValue(appended, TextRange(appended.length))
                            updateBodyWithUndo(updated)
                            persistEdits(nextBody = updated.text)
                        }
                    )
                }
            }
        }

        if (!noteActionStatus.isNullOrBlank()) {
            Text(
                text = noteActionStatus!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        // Special Elite Paper Desk Canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(paperBg)
                .border(1.dp, NotypeColors.Line, RoundedCornerShape(16.dp))
        ) {
            // Subtle margin rule matching macOS/Windows Typewriter
            Box(
                modifier = Modifier
                    .padding(start = 26.dp)
                    .width(1.dp)
                    .fillMaxSize()
                    .background(Color(0x66C8A7A0))
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 36.dp, end = 18.dp, top = 18.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                BasicTextField(
                    value = titleText,
                    onValueChange = { next ->
                        titleText = next
                    },
                    textStyle = TextStyle(
                        fontFamily = SpecialEliteFontFamily,
                        fontSize = 20.sp,
                        color = inkColor
                    ),
                    cursorBrush = SolidColor(NotypeColors.DeepGreen),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                BasicTextField(
                    value = bodyValue,
                    onValueChange = { next ->
                        if (settings.typewriterSoundEnabled && next.text.length != bodyValue.text.length) {
                            val kind = when {
                                next.text.length < bodyValue.text.length -> TypewriterSoundKind.BACKSPACE
                                next.text.endsWith("\n") -> TypewriterSoundKind.RETURN
                                next.text.endsWith(" ") -> TypewriterSoundKind.SPACE
                                else -> TypewriterSoundKind.KEY
                            }
                            TypewriterSoundEngine.play(kind, true)
                        }
                        if (next.text != bodyValue.text) {
                            undoStack.push(bodyValue)
                            undoVersion++
                        }
                        bodyValue = next
                    },
                    textStyle = TextStyle(
                        fontFamily = SpecialEliteFontFamily,
                        fontSize = 16.sp,
                        lineHeight = 25.sp,
                        color = inkColor
                    ),
                    cursorBrush = SolidColor(NotypeColors.DeepGreen),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 320.dp),
                    decorationBox = { inner ->
                        if (bodyValue.text.isEmpty()) {
                            Text(
                                text = "Start typing or hold the mic below to dictate onto paper...",
                                fontFamily = SpecialEliteFontFamily,
                                fontSize = 16.sp,
                                color = inkColor.copy(alpha = 0.42f)
                            )
                        }
                        inner()
                    }
                )
            }
        }

        // Bottom Typewriter Dictation Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val words = bodyValue.text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
            Text(
                text = "$words words · ${bodyValue.text.length} chars",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val hasSelection = !bodyValue.selection.collapsed
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        when (dictationState) {
                            DictationUiState.RECORDING -> NotypeColors.Red
                            DictationUiState.PROCESSING -> NotypeAmber
                            DictationUiState.IDLE -> MaterialTheme.colorScheme.primary
                        }
                    )
                    .pointerInput(status.hasMicPermission, dictationState, hasSelection) {
                        detectTapGestures(
                            onPress = {
                                if (!status.hasMicPermission) {
                                    onRequestMicPermission()
                                    return@detectTapGestures
                                }
                                if (dictationState == DictationUiState.IDLE) {
                                    viewModel.startDictation { spoken -> insertDictatedAtCursor(spoken) }
                                    tryAwaitRelease()
                                    if (viewModel.dictationState.value == DictationUiState.RECORDING) {
                                        viewModel.stopDictation { spoken -> insertDictatedAtCursor(spoken) }
                                    }
                                }
                            }
                        )
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NotypeWaveformBars(
                        state = when (dictationState) {
                            DictationUiState.RECORDING -> NotypeWaveformBars.State.RECORDING
                            DictationUiState.PROCESSING -> NotypeWaveformBars.State.PROCESSING
                            DictationUiState.IDLE -> NotypeWaveformBars.State.READY
                        },
                        level = activeLevel,
                        barColor = Color.White,
                        barWidth = 3.dp,
                        barSpacing = 2.5.dp,
                        maxBarHeight = 16.dp
                    )
                    Icon(Icons.Default.Mic, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Text(
                        text = when (dictationState) {
                            DictationUiState.RECORDING -> "Release"
                            DictationUiState.PROCESSING -> "Cleaning..."
                            DictationUiState.IDLE -> if (hasSelection) "Hold to Replace" else "Hold to Dictate"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
        }
    }
    }

    if (showDraftsSheet) {
        DraftsDrawerSheet(
            drafts = drafts,
            activeDraftId = currentDraft?.id,
            onSelect = {
                persistEdits()
                viewModel.selectOrCreateDraft(it.id)
                showDraftsSheet = false
            },
            onCreate = {
                persistEdits()
                viewModel.createNewDraft()
                showDraftsSheet = false
            },
            onTogglePin = { viewModel.toggleDraftPinned(it) },
            onDelete = { deleted ->
                viewModel.deleteDraft(deleted.id)
                coroutineScope.launch {
                    val res = snackbarHostState.showSnackbar(
                        message = "Deleted \"${deleted.title}\"",
                        actionLabel = "Undo",
                        duration = SnackbarDuration.Short
                    )
                    if (res == SnackbarResult.ActionPerformed) {
                        viewModel.restoreDraft(deleted)
                    }
                }
            },
            onDismiss = { showDraftsSheet = false }
        )
    }
}

@Composable
private fun FormatButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DraftsDrawerSheet(
    drafts: List<TypewriterDraftEntity>,
    activeDraftId: String?,
    onSelect: (TypewriterDraftEntity) -> Unit,
    onCreate: () -> Unit,
    onTogglePin: (TypewriterDraftEntity) -> Unit,
    onDelete: (TypewriterDraftEntity) -> Unit,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var selectedFolder by remember { mutableStateOf("All") }
    val folders = remember(drafts) {
        listOf("All") + drafts.map { it.folder.ifBlank { "General" } }.distinct().sorted()
    }
    val filtered = remember(drafts, search, selectedFolder) {
        val q = search.trim().lowercase()
        drafts.filter { d ->
            val folderName = d.folder.ifBlank { "General" }
            val matchesFolder = selectedFolder == "All" || folderName == selectedFolder
            val matchesQuery = q.isEmpty() || d.title.lowercase().contains(q) || d.content.lowercase().contains(q)
            matchesFolder && matchesQuery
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
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Typewriter Drafts", style = MaterialTheme.typography.headlineMedium)
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable(onClick = onCreate)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Text("New", color = Color.White, style = MaterialTheme.typography.labelLarge)
                }
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search drafts...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                folders.forEach { f ->
                    val active = selectedFolder == f
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            .clickable { selectedFolder = f }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = f,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) Color.White else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.height(320.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.id }) { draft ->
                    val isSelected = draft.id == activeDraftId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                                else MaterialTheme.colorScheme.surface
                            )
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                            .clickable { onSelect(draft) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = draft.title,
                                fontFamily = SpecialEliteFontFamily,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${if (draft.folder.isNotBlank()) "[${draft.folder}] " else ""}${draft.content.ifBlank { "Blank page" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { onTogglePin(draft) }) {
                            Icon(
                                imageVector = if (draft.pinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                contentDescription = "Pin",
                                tint = if (draft.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onDelete(draft) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = NotypeColors.Red)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeetingsWorkspacePanel(
    viewModel: MainViewModel,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit
) {
    val meetings by viewModel.meetings.collectAsState()
    val activeMeetingId by viewModel.activeMeetingId.collectAsState()
    val isRecording by viewModel.isMeetingRecording.collectAsState()
    val activeSession = remember(meetings, activeMeetingId) {
        meetings.firstOrNull { it.id == activeMeetingId } ?: meetings.firstOrNull()
    }
    var renameFrom by remember { mutableStateOf("Speaker 1") }
    var renameTo by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Meetings", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { viewModel.createMeetingSession("Meeting ${meetings.size + 1}") }) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" New")
                }
                Button(
                    onClick = {
                        if (!hasMicPermission) {
                            onRequestMicPermission()
                        } else {
                            val id = activeSession?.id ?: viewModel.createMeetingSession("Meeting ${meetings.size + 1}")
                            viewModel.toggleMeetingRecording(id)
                        }
                    }
                ) {
                    Icon(if (isRecording) Icons.Default.Stop else Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(if (isRecording) " Stop" else " Record")
                }
            }
        }

        if (meetings.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                meetings.forEach { m ->
                    val selected = m.id == activeSession?.id
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            .clickable { viewModel.selectMeeting(m.id) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(m.title, style = MaterialTheme.typography.labelSmall, color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }

        if (activeSession == null) {
            Text(
                "Tap Record to start a crash-safe meeting session with live timestamped segments and 1-tap AI summaries.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val segments = remember(activeSession.segmentsJson) { viewModel.decodeMeetingSegments(activeSession) }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(activeSession.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { viewModel.deleteMeeting(activeSession.id) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete meeting", tint = NotypeColors.Red, modifier = Modifier.size(16.dp))
                        }
                    }

                    if (segments.isEmpty()) {
                        Text("No segments captured yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        segments.forEach { seg ->
                            Text(
                                text = "[${seg.startMs / 1000}s] ${seg.speaker}: ${seg.text}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = renameFrom,
                                onValueChange = { renameFrom = it },
                                label = { Text("Speaker") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = renameTo,
                                onValueChange = { renameTo = it },
                                label = { Text("Rename to") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                viewModel.renameMeetingSpeaker(activeSession, renameFrom, renameTo)
                                renameTo = ""
                            }) { Text("Apply") }
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CleanupPromptBuilder.MEETING_AI_ACTIONS.forEach { (label, instruction) ->
                                OutlinedButton(onClick = { viewModel.runMeetingAiAction(activeSession, label, instruction) }) {
                                    Text(label, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    if (activeSession.aiSummary.isNotBlank()) {
                        Text(activeSession.aiSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        OutlinedButton(onClick = { viewModel.sendTextToTypewriter(activeSession.title, activeSession.aiSummary, "Meetings") }) {
                            Text("Save Summary to Typewriter")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioImportWorkspacePanel(viewModel: MainViewModel) {
    val context = LocalContext.current
    val importStatus by viewModel.importStatus.collectAsState()
    val segments by viewModel.importedSegments.collectAsState()

    val pickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "Imported Audio"
            viewModel.importAudioOrVideoUri(context, uri, name)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Audio & Video Import", style = MaterialTheme.typography.titleMedium)
        Text(
            "Import .mp3, .wav, .m4a, .ogg, .opus, .flac, .webm, or .mp4 files. Notype splits long files on quiet 200ms pauses and saves directly to Typewriter.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Button(
            onClick = { pickerLauncher.launch(arrayOf("audio/*", "video/*")) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Choose Audio or Video File")
        }

        if (!importStatus.isNullOrBlank()) {
            Text(importStatus!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        if (segments.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "txt" to ".TXT", "md" to ".MD", "srt" to ".SRT",
                    "vtt" to ".VTT", "tsv" to ".TSV", "ass" to ".ASS", "json" to ".JSON"
                ).forEach { (fmt, label) ->
                    OutlinedButton(onClick = {
                        val content = viewModel.exportImportedAs(fmt)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, content)
                        }
                        context.startActivity(Intent.createChooser(send, "Export $label"))
                    }) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Export $label")
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    segments.forEach { seg ->
                        Text(
                            text = "[${String.format("%.1fs", seg.startSeconds)} - ${String.format("%.1fs", seg.endSeconds)}] ${seg.text}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}
