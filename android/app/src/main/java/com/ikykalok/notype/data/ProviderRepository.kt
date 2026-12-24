package com.ikykalok.notype.data

import kotlinx.coroutines.flow.Flow
import java.util.UUID

class ProviderRepository(
    private val providerDao: ApiProviderDao,
    private val editPresetDao: EditPresetDao,
    private val keyStore: EncryptedKeyStore
) {
    val providers: Flow<List<ApiProviderEntity>> = providerDao.observeAll()
    val editPresets: Flow<List<EditPresetEntity>> = editPresetDao.observeAll()

    suspend fun ensureSeeded() {
        val now = System.currentTimeMillis()
        val builtInProviders = listOf(ProviderPreset.GROQ, ProviderPreset.FREE_LLM_API).mapIndexed { idx, preset ->
            ApiProviderEntity(
                id = preset.id,
                name = preset.displayName,
                presetId = preset.id,
                baseUrl = preset.defaultBaseUrl,
                sttModel = preset.defaultSttModel,
                llmModel = preset.defaultLlmModel,
                fallbackLlmModel = preset.defaultFallbackModel,
                supportsStt = preset.supportsStt,
                requiresApiKey = preset.requiresApiKey,
                isBuiltIn = true,
                sortOrder = idx,
                updatedAtMillis = now
            )
        }
        providerDao.insertAllIgnore(builtInProviders)

        val builtInPresets = listOf(
            EditPresetEntity("edit_shorter", "Shorter", "Make this concise and shorter while keeping all key meaning.", true, 0),
            EditPresetEntity("edit_friendlier", "Friendlier", "Rewrite in a warm, friendly, conversational tone.", true, 1),
            EditPresetEntity("edit_formal", "Formal", "Rewrite in a clear, polished, professional tone.", true, 2),
            EditPresetEntity("edit_bullets", "Bullets", "Convert this into a clean, concise bulleted list.", true, 3),
            EditPresetEntity("edit_emoji", "Add Emoji", "Keep the text natural and add a few fitting emojis.", true, 4),
            EditPresetEntity("edit_translate", "Translate", "Translate this to natural English (or Spanish if already English).", true, 5),
            EditPresetEntity("edit_post", "Make a Post", "Rewrite as an engaging, clear social media post.", true, 6),
            EditPresetEntity("edit_hype", "More Hype", "Rewrite with energetic, enthusiastic momentum without sounding fake.", true, 7)
        )
        editPresetDao.insertAllIgnore(builtInPresets)
    }

    suspend fun getProvider(id: String): ApiProviderEntity? = providerDao.getById(id)

    suspend fun getAllProviders(): List<ApiProviderEntity> = providerDao.getAll()

    suspend fun saveProvider(
        existingId: String?,
        name: String,
        presetId: String,
        baseUrl: String,
        apiKey: String?,
        sttModel: String,
        llmModel: String,
        fallbackLlmModel: String,
        supportsStt: Boolean,
        requiresApiKey: Boolean,
        protocol: ProviderProtocol = ProviderPreset.fromId(presetId).protocol,
        customAsrConfigJson: String = ""
    ): ApiProviderEntity {
        val existing = existingId?.let { providerDao.getById(it) }
        val id = existing?.id ?: "custom_${UUID.randomUUID()}"
        val entity = ApiProviderEntity(
            id = id,
            name = name.trim().ifEmpty { ProviderPreset.fromId(presetId).displayName },
            presetId = presetId,
            baseUrl = normalizeBaseUrl(baseUrl, protocol),
            sttModel = sttModel.trim(),
            llmModel = llmModel.trim(),
            fallbackLlmModel = fallbackLlmModel.trim(),
            supportsStt = supportsStt,
            requiresApiKey = requiresApiKey,
            isBuiltIn = existing?.isBuiltIn ?: false,
            sortOrder = existing?.sortOrder ?: 100,
            updatedAtMillis = System.currentTimeMillis(),
            protocol = protocol.name,
            customAsrConfigJson = customAsrConfigJson.trim()
        )
        providerDao.upsert(entity)
        if (apiKey != null) {
            keyStore.setApiKey(id, apiKey)
        }
        return entity
    }

    suspend fun deleteProvider(id: String) {
        val existing = providerDao.getById(id) ?: return
        if (!existing.isBuiltIn) {
            providerDao.deleteById(id)
            keyStore.deleteApiKey(id)
        }
    }

    suspend fun saveCustomEditPreset(label: String, instruction: String) {
        val cleanLabel = label.trim()
        val cleanInstruction = instruction.trim()
        if (cleanLabel.isEmpty() || cleanInstruction.isEmpty()) return
        editPresetDao.upsert(
            EditPresetEntity(
                id = "custom_edit_${UUID.randomUUID()}",
                label = cleanLabel,
                instruction = cleanInstruction,
                isBuiltIn = false,
                sortOrder = 100
            )
        )
    }

    suspend fun deleteCustomEditPreset(id: String) {
        editPresetDao.deleteCustomById(id)
    }

    companion object {
        fun normalizeBaseUrl(raw: String, protocol: ProviderProtocol = ProviderProtocol.OPENAI_COMPATIBLE): String {
            var trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            if (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true) &&
                !trimmed.startsWith("ws://", ignoreCase = true) &&
                !trimmed.startsWith("wss://", ignoreCase = true)
            ) {
                trimmed = if (protocol == ProviderProtocol.WHISPERFLOW_WS) "ws://$trimmed" else "https://$trimmed"
            }
            return trimmed
        }
    }
}
