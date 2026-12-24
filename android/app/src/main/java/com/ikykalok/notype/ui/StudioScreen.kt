package com.ikykalok.notype.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.ui.theme.NotypeColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioScreen(viewModel: MainViewModel) {
    val settings by viewModel.settings.collectAsState()
    val presets by viewModel.editPresets.collectAsState()
    val snippets by viewModel.snippets.collectAsState()

    var vocabText by remember(settings.customVocabulary) { mutableStateOf(settings.customVocabulary) }
    var promptText by remember(settings.customCleanupPrompt) { mutableStateOf(settings.customCleanupPrompt) }
    var newSnippetTrigger by remember { mutableStateOf("") }
    var newSnippetReplacement by remember { mutableStateOf("") }
    var newPresetLabel by remember { mutableStateOf("") }
    var newPresetInstruction by remember { mutableStateOf("") }
    var savedBanner by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Studio", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
        Text(
            "Customize vocabulary spellings, Edit Mode rewrite presets, and cleanup rules.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!savedBanner.isNullOrBlank()) {
            Text(savedBanner!!, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }

        // Custom Vocabulary Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Custom Vocabulary", style = MaterialTheme.typography.titleMedium)
                Text(
                    "One term per line (e.g. Notype, FreeLLMAPI) or heard => replacement pairs (e.g. no type => Notype).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = vocabText,
                    onValueChange = { vocabText = it },
                    placeholder = { Text("Notype\nFreeLLMAPI\nno type => Notype") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        viewModel.updateSettings { it.copy(customVocabulary = vocabText) }
                        savedBanner = "Vocabulary saved"
                    },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Save Vocabulary")
                }
            }
        }

        // Voice Snippets & Text Expansions Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Voice Snippets", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Spoken trigger phrases that expand into full text. Supports {{date}}, {{time}}, and {{clipboard}}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                snippets.forEach { snippet ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(snippet.trigger, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Text(
                                snippet.replacement,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { viewModel.deleteSnippet(snippet.id) },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Delete snippet", modifier = Modifier.size(16.dp))
                        }
                    }
                }

                OutlinedTextField(
                    value = newSnippetTrigger,
                    onValueChange = { newSnippetTrigger = it },
                    label = { Text("Spoken Trigger") },
                    placeholder = { Text("e.g. insert my email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newSnippetReplacement,
                    onValueChange = { newSnippetReplacement = it },
                    label = { Text("Expanded Text") },
                    placeholder = { Text("e.g. name@example.com · {{date}}") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        viewModel.saveSnippet(newSnippetTrigger, newSnippetReplacement)
                        newSnippetTrigger = ""
                        newSnippetReplacement = ""
                        savedBanner = "Voice snippet added"
                    },
                    enabled = newSnippetTrigger.isNotBlank() && newSnippetReplacement.isNotBlank(),
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Add Snippet")
                }
            }
        }

        // Edit Mode Quick Presets Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Edit Mode Quick Presets", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Shown in the Voice Keyboard and Android's \"Notype Edit\" text-selection menu.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.forEach { preset ->
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .padding(start = 12.dp, end = if (preset.isBuiltIn) 12.dp else 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(preset.label, style = MaterialTheme.typography.labelLarge)
                            if (!preset.isBuiltIn) {
                                IconButton(
                                    onClick = { viewModel.deleteEditPreset(preset.id) },
                                    modifier = Modifier.size(18.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove preset", modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = newPresetLabel,
                    onValueChange = { newPresetLabel = it },
                    label = { Text("New Preset Name") },
                    placeholder = { Text("e.g. Executive Summary") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newPresetInstruction,
                    onValueChange = { newPresetInstruction = it },
                    label = { Text("Rewrite Instruction") },
                    placeholder = { Text("e.g. Summarize in 2 crisp executive bullets") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        viewModel.addEditPreset(newPresetLabel, newPresetInstruction)
                        newPresetLabel = ""
                        newPresetInstruction = ""
                        savedBanner = "Custom Edit preset added"
                    },
                    enabled = newPresetLabel.isNotBlank() && newPresetInstruction.isNotBlank(),
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Add Preset")
                }
            }
        }

        // Cleanup Prompt & Rules Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Custom Cleanup Prompt", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Leave blank to use Notype's built-in literal cleanup & self-correction prompt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    placeholder = { Text("Using default Notype cleanup prompt...") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    OutlinedButton(onClick = {
                        promptText = ""
                        viewModel.updateSettings { it.copy(customCleanupPrompt = "") }
                        savedBanner = "Reset to default prompt"
                    }) {
                        Text("Reset Default")
                    }
                    Button(onClick = {
                        viewModel.updateSettings { it.copy(customCleanupPrompt = promptText) }
                        savedBanner = "Cleanup prompt saved"
                    }) {
                        Text("Save Prompt")
                    }
                }

                Spacer(Modifier.height(4.dp))
                StudioSwitch(
                    title = "Smart Formatting",
                    subtitle = "Format 3+ spoken steps as numbered or bulleted lists",
                    checked = settings.smartFormatting,
                    onCheckedChange = { v -> viewModel.updateSettings { it.copy(smartFormatting = v) } }
                )
                StudioSwitch(
                    title = "Roman-Script Hindi / Hinglish",
                    subtitle = "Write Hindi words in Latin letters instead of Devanagari",
                    checked = settings.romanScriptHindi,
                    onCheckedChange = { v -> viewModel.updateSettings { it.copy(romanScriptHindi = v) } }
                )
                StudioSwitch(
                    title = "Instruction Execution Guard",
                    subtitle = "Prevent cleanup LLM from answering dictated AI prompts",
                    checked = settings.instructionExecutionGuard,
                    onCheckedChange = { v -> viewModel.updateSettings { it.copy(instructionExecutionGuard = v) } }
                )
                StudioSwitch(
                    title = "Spoken \"Press Enter\" Command",
                    subtitle = "Saying \"press enter\" at the end submits the active field",
                    checked = settings.pressEnterVoiceCommand,
                    onCheckedChange = { v -> viewModel.updateSettings { it.copy(pressEnterVoiceCommand = v) } }
                )
            }
        }
    }
}

@Composable
private fun StudioSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
