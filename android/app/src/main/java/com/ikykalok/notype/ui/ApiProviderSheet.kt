package com.ikykalok.notype.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.data.ApiProviderEntity
import com.ikykalok.notype.data.CustomAsrConfig
import com.ikykalok.notype.data.LocalModelCatalog
import com.ikykalok.notype.data.ProviderPreset
import com.ikykalok.notype.data.ProviderProtocol
import com.ikykalok.notype.network.ModelDiscoveryService
import com.ikykalok.notype.ui.theme.NotypeColors
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ApiProviderSheet(
    viewModel: MainViewModel,
    editingProvider: ApiProviderEntity?,
    initialPreset: ProviderPreset? = null,
    activateForSttByDefault: Boolean = true,
    activateForLlmByDefault: Boolean = true,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val settings by viewModel.settings.collectAsState()
    val discovered by viewModel.discoveredModels.collectAsState()
    val testResult by viewModel.connectionTestResult.collectAsState()
    val isTesting by viewModel.isTestingConnection.collectAsState()

    val startingPreset = remember(editingProvider, initialPreset) {
        editingProvider?.let { ProviderPreset.fromId(it.presetId) } ?: initialPreset ?: ProviderPreset.GROQ
    }

    var selectedPreset by remember { mutableStateOf(startingPreset) }
    var selectedProtocol by remember {
        mutableStateOf(editingProvider?.let { ProviderProtocol.fromName(it.protocol) } ?: startingPreset.protocol)
    }
    var name by remember { mutableStateOf(editingProvider?.name ?: startingPreset.displayName) }
    var baseUrl by remember { mutableStateOf(editingProvider?.baseUrl ?: startingPreset.defaultBaseUrl) }
    var apiKey by remember {
        mutableStateOf(editingProvider?.let { viewModel.getApiKey(it.id) } ?: "")
    }
    var sttModel by remember { mutableStateOf(editingProvider?.sttModel ?: startingPreset.defaultSttModel) }
    var llmModel by remember { mutableStateOf(editingProvider?.llmModel ?: startingPreset.defaultLlmModel) }
    var fallbackModel by remember {
        mutableStateOf(editingProvider?.fallbackLlmModel ?: startingPreset.defaultFallbackModel)
    }
    val initialCustomAsr = remember(editingProvider) {
        editingProvider?.customAsrConfigJson?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { Json.decodeFromString<CustomAsrConfig>(raw) }.getOrNull()
        } ?: CustomAsrConfig()
    }
    var customAuthHeader by remember { mutableStateOf(initialCustomAsr.authHeader) }
    var customAuthPrefix by remember { mutableStateOf(initialCustomAsr.authPrefix) }
    var customAudioField by remember { mutableStateOf(initialCustomAsr.audioField) }
    var customResponsePath by remember { mutableStateOf(initialCustomAsr.responsePath) }
    var supportsStt by remember { mutableStateOf(editingProvider?.supportsStt ?: startingPreset.supportsStt) }
    var showApiKey by remember { mutableStateOf(false) }
    var showAllModels by remember { mutableStateOf(settings.showAllModelsInPicker) }
    var activateStt by remember { mutableStateOf(activateForSttByDefault && supportsStt) }
    var activateLlm by remember { mutableStateOf(activateForLlmByDefault) }

    LaunchedEffect(Unit) {
        viewModel.clearConnectionTestState()
    }

    fun applyPreset(preset: ProviderPreset) {
        selectedPreset = preset
        selectedProtocol = preset.protocol
        if (editingProvider == null) {
            name = preset.displayName
        }
        baseUrl = preset.defaultBaseUrl
        sttModel = preset.defaultSttModel
        llmModel = preset.defaultLlmModel
        fallbackModel = preset.defaultFallbackModel
        supportsStt = preset.supportsStt
        activateStt = activateForSttByDefault && preset.supportsStt
        activateLlm = preset.supportsLlm
        viewModel.clearConnectionTestState()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (editingProvider == null) "Add API Provider" else "Edit ${editingProvider.name}",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                if (editingProvider != null && !editingProvider.isBuiltIn) {
                    IconButton(onClick = {
                        viewModel.deleteProvider(editingProvider.id)
                        onDismiss()
                    }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete provider", tint = NotypeColors.Red)
                    }
                }
            }

            if (editingProvider == null) {
                Text("1-Tap Provider Presets", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProviderPreset.entries.forEach { preset ->
                        val selected = selectedPreset == preset
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surface
                                )
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .clickable { applyPreset(preset) }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = preset.displayName,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            Text(
                text = selectedPreset.helperHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Provider Name") },
                placeholder = { Text("e.g. My FreeLLMAPI") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("Base URL") },
                placeholder = { Text("http://127.0.0.1:31415/v1") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = {
                    Text(if (selectedPreset.requiresApiKey) "API Key" else "API Key (Optional for local servers)")
                },
                singleLine = true,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showApiKey = !showApiKey }) {
                        Icon(
                            imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Toggle key visibility"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        viewModel.testAndFetchModels(baseUrl, apiKey, selectedPreset.id, showAllModels, selectedProtocol)
                    },
                    enabled = !isTesting,
                    modifier = Modifier.weight(1f)
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("Fetch Models & Test")
                }
            }

            if (testResult != null) {
                val ok = testResult!!.success
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (ok) MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                            else NotypeColors.Red.copy(alpha = 0.12f)
                        )
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.Error,
                        contentDescription = null,
                        tint = if (ok) MaterialTheme.colorScheme.primary else NotypeColors.Red,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = testResult!!.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Text("Protocol", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProviderProtocol.entries.forEach { proto ->
                    val selected = selectedProtocol == proto
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surface
                            )
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            .clickable { selectedProtocol = proto }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = proto.label,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            if (selectedProtocol == ProviderProtocol.CUSTOM_ASR) {
                OutlinedTextField(
                    value = customAuthHeader,
                    onValueChange = { customAuthHeader = it },
                    label = { Text("Auth Header Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customAuthPrefix,
                    onValueChange = { customAuthPrefix = it },
                    label = { Text("Auth Prefix (e.g. 'Bearer ')") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customAudioField,
                    onValueChange = { customAudioField = it },
                    label = { Text("Audio Multipart Field Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customResponsePath,
                    onValueChange = { customResponsePath = it },
                    label = { Text("Response JSON Path (e.g. text or data.transcript)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Models & Routing", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Show all models", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(6.dp))
                    Switch(
                        checked = showAllModels,
                        onCheckedChange = { checked ->
                            showAllModels = checked
                            viewModel.updateSettings { it.copy(showAllModelsInPicker = checked) }
                            val raw = testResult?.rawModels ?: emptyList()
                            if (raw.isNotEmpty() || selectedPreset == ProviderPreset.FREE_LLM_API) {
                                viewModel.testAndFetchModels(baseUrl, apiKey, selectedPreset.id, checked, selectedProtocol)
                            }
                        }
                    )
                }
            }

            val llmOptions = remember(discovered, selectedPreset) {
                val routers = discovered?.routerModels ?: if (selectedPreset == ProviderPreset.FREE_LLM_API) {
                    ModelDiscoveryService.pinnedFreeLlmRouters
                } else {
                    emptyList()
                }
                val chats = discovered?.chatModels ?: emptyList()
                routers to chats
            }

            ModelPickerField(
                label = "LLM Cleanup & Edit Model",
                value = llmModel,
                onValueChange = { llmModel = it },
                routerModels = llmOptions.first,
                standardModels = llmOptions.second
            )

            ModelPickerField(
                label = "Fallback LLM Model (Optional)",
                value = fallbackModel,
                onValueChange = { fallbackModel = it },
                routerModels = llmOptions.first,
                standardModels = llmOptions.second
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Supports Speech-to-Text (/audio/transcriptions)", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = supportsStt,
                    onCheckedChange = {
                        supportsStt = it
                        if (!it) activateStt = false
                    }
                )
            }

            if (supportsStt) {
                val defaultSttList = when (selectedProtocol) {
                    ProviderProtocol.SARVAM_AI -> listOf("saaras:v4", "saaras:v3")
                    ProviderProtocol.DEEPGRAM -> listOf("nova-3", "nova-3-medical")
                    ProviderProtocol.ELEVENLABS -> listOf("scribe_v3", "scribe_v2")
                    ProviderProtocol.WHISPERFLOW_WS -> LocalModelCatalog.entries.filter { it.engine == "WhisperFlow" }.map { it.id }
                    else -> listOf("whisper-large-v3", "whisper-large-v3-turbo", "whisper-1")
                }
                ModelPickerField(
                    label = "STT Whisper / Streaming Model",
                    value = sttModel,
                    onValueChange = { sttModel = it },
                    routerModels = emptyList(),
                    standardModels = discovered?.sttModels.orEmpty().ifEmpty { defaultSttList }
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (supportsStt) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = activateStt, onCheckedChange = { activateStt = it })
                        Spacer(Modifier.width(6.dp))
                        Text("Use for Speech-to-Text", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = activateLlm, onCheckedChange = { activateLlm = it })
                    Spacer(Modifier.width(6.dp))
                    Text("Use for LLM Cleanup", style = MaterialTheme.typography.bodySmall)
                }
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    val customJson = if (selectedProtocol == ProviderProtocol.CUSTOM_ASR) {
                        Json.encodeToString(
                            CustomAsrConfig(
                                authHeader = customAuthHeader.trim().ifEmpty { "Authorization" },
                                authPrefix = customAuthPrefix,
                                audioField = customAudioField.trim().ifEmpty { "file" },
                                responsePath = customResponsePath.trim().ifEmpty { "text" }
                            )
                        )
                    } else ""
                    viewModel.saveProvider(
                        existingId = editingProvider?.id,
                        name = name,
                        presetId = selectedPreset.id,
                        baseUrl = baseUrl,
                        apiKey = apiKey,
                        sttModel = sttModel,
                        llmModel = llmModel,
                        fallbackLlmModel = fallbackModel,
                        supportsStt = supportsStt,
                        requiresApiKey = selectedPreset.requiresApiKey,
                        activateAsStt = activateStt,
                        activateAsLlm = activateLlm,
                        protocol = selectedProtocol,
                        customAsrConfigJson = customJson,
                        onSaved = { onDismiss() }
                    )
                },
                enabled = baseUrl.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save Provider")
            }
        }
    }
}

@Composable
private fun ModelPickerField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    routerModels: List<String>,
    standardModels: List<String>
) {
    var expanded by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }

    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            singleLine = true,
            trailingIcon = {
                if (routerModels.isNotEmpty() || standardModels.isNotEmpty()) {
                    IconButton(onClick = { expanded = true }) {
                        Icon(Icons.Default.ArrowDropDown, contentDescription = "Pick model")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.fillMaxWidth(0.86f)
        ) {
            if (routerModels.size + standardModels.size > 6) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = { Text("Filter models...") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
            val query = filter.trim().lowercase()
            val filteredRouters = routerModels.filter { query.isEmpty() || it.lowercase().contains(query) }
            val filteredStandard = standardModels.filter { query.isEmpty() || it.lowercase().contains(query) }

            if (filteredRouters.isNotEmpty()) {
                Text(
                    text = "Smart Routers",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                )
                filteredRouters.forEach { modelId ->
                    DropdownMenuItem(
                        text = { Text(modelId, fontWeight = FontWeight.SemiBold) },
                        onClick = {
                            onValueChange(modelId)
                            expanded = false
                        }
                    )
                }
                Text("Protocol", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProviderProtocol.entries.forEach { proto ->
                    val selected = selectedProtocol == proto
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surface
                            )
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            .clickable { selectedProtocol = proto }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = proto.label,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            if (selectedProtocol == ProviderProtocol.CUSTOM_ASR) {
                OutlinedTextField(
                    value = customAuthHeader,
                    onValueChange = { customAuthHeader = it },
                    label = { Text("Auth Header Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customAuthPrefix,
                    onValueChange = { customAuthPrefix = it },
                    label = { Text("Auth Prefix (e.g. 'Bearer ')") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customAudioField,
                    onValueChange = { customAudioField = it },
                    label = { Text("Audio Multipart Field Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customResponsePath,
                    onValueChange = { customResponsePath = it },
                    label = { Text("Response JSON Path (e.g. text or data.transcript)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            HorizontalDivider()
            }

            filteredStandard.take(60).forEach { modelId ->
                DropdownMenuItem(
                    text = { Text(modelId) },
                    onClick = {
                        onValueChange(modelId)
                        expanded = false
                    }
                )
            }
        }
    }
}
