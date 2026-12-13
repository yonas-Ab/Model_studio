package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.SaeStudioApplication
import com.example.data.db.ConversationEntity
import com.example.data.db.DownloadRecordEntity
import com.example.data.db.LoraAdapterEntity
import com.example.data.db.MessageEntity
import com.example.data.db.ModelConfigPresetEntity
import com.example.data.db.ModelEntity
import com.example.data.db.ServerLogEntity
import com.example.data.prefs.PerformancePreset
import com.example.data.prefs.RuntimePreferences
import com.example.engine.DeviceResourceSnapshot
import com.example.engine.HuggingFaceFileItem
import com.example.engine.ImportResult
import com.example.engine.LoadModelOutcome
import com.example.engine.MemoryLoadAssessment
import com.example.engine.RuntimeStatus
import com.example.security.ApiKeyStatus
import com.example.server.ServerState
import com.example.service.SaeRuntimeService
import com.sae.llama.ChatTurnInput
import com.sae.llama.EmbeddingNormalizeMode
import com.sae.llama.LlamaFlashAttnMode
import com.sae.llama.LlamaLoadMode
import com.sae.llama.LlamaPoolingType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

data class PendingLoadWarning(
    val model: ModelEntity,
    val assessment: MemoryLoadAssessment,
    val templateOverride: String
)

data class EmbeddingPlaygroundState(
    val isComputing: Boolean = false,
    val textA: String = "Local AI inference on Android ARM64 devices.",
    val textB: String = "Running quantized GGUF models directly on mobile phones.",
    val dims: Int = 0,
    val tokensA: Long = 0L,
    val tokensB: Long = 0L,
    val latencyMs: Long = 0L,
    val previewA: List<Float> = emptyList(),
    val cosineSimilarity: Float? = null,
    val error: String = ""
)

@Serializable
data class SavedLoraConfigItem(
    val adapterId: String,
    val name: String,
    val scale: Float
)

@OptIn(ExperimentalCoroutinesApi::class)
class SaeViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as SaeStudioApplication
    private val repo = app.repository
    private val prefsStore = app.prefsStore
    private val coordinator = app.coordinator
    private val importer = app.modelImporter
    private val downloadManager = app.downloadManager
    private val httpServer = app.httpServer
    private val apiKeyManager = app.apiKeyManager
    private val resourceMonitor = app.resourceMonitor
    private val json = Json { ignoreUnknownKeys = true }

    val allModels: StateFlow<List<ModelEntity>> = repo.allModels
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val chatModels: StateFlow<List<ModelEntity>> = repo.chatModels
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val embeddingModels: StateFlow<List<ModelEntity>> = repo.embeddingModels
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allLoras: StateFlow<List<LoraAdapterEntity>> = repo.allLoras
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allPresets: StateFlow<List<ModelConfigPresetEntity>> = repo.allPresets
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val conversations: StateFlow<List<ConversationEntity>> = repo.conversations
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloads: StateFlow<List<DownloadRecordEntity>> = repo.downloads
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val serverLogs: StateFlow<List<ServerLogEntity>> = repo.serverLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val preferences: StateFlow<RuntimePreferences> = prefsStore.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RuntimePreferences())

    val runtimeStatus: StateFlow<RuntimeStatus> = coordinator.status
    val serverState: StateFlow<ServerState> = httpServer.state
    val apiKeyStatus: StateFlow<ApiKeyStatus> = apiKeyManager.status

    val deviceResources: StateFlow<DeviceResourceSnapshot?> = flow {
        while (true) {
            emit(resourceMonitor.snapshot())
            delay(2500L)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    val activeMessages: StateFlow<List<MessageEntity>> = _activeConversationId
        .flatMapLatest { cid ->
            if (cid == null) flowOf(emptyList()) else repo.observeMessages(cid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _streamingAssistantText = MutableStateFlow("")
    val streamingAssistantText: StateFlow<String> = _streamingAssistantText.asStateFlow()

    private val _importProgress = MutableStateFlow<Float?>(null)
    val importProgress: StateFlow<Float?> = _importProgress.asStateFlow()

    private val _pendingLoadWarning = MutableStateFlow<PendingLoadWarning?>(null)
    val pendingLoadWarning: StateFlow<PendingLoadWarning?> = _pendingLoadWarning.asStateFlow()

    private val _hfFiles = MutableStateFlow<List<HuggingFaceFileItem>>(emptyList())
    val hfFiles: StateFlow<List<HuggingFaceFileItem>> = _hfFiles.asStateFlow()

    private val _hfLoading = MutableStateFlow(false)
    val hfLoading: StateFlow<Boolean> = _hfLoading.asStateFlow()

    private val _embeddingPlayground = MutableStateFlow(EmbeddingPlaygroundState())
    val embeddingPlayground: StateFlow<EmbeddingPlaygroundState> = _embeddingPlayground.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    init {
        viewModelScope.launch {
            repo.conversations.collect { list ->
                if (_activeConversationId.value == null && list.isNotEmpty()) {
                    _activeConversationId.value = list.first().id
                }
            }
        }
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun postBanner(msg: String) {
        _bannerMessage.value = msg
    }

    // --- Model Library & Import ---
    fun importModelFromUri(uri: Uri, forceAsLora: Boolean = false, forceAsEmbedding: Boolean? = null) {
        viewModelScope.launch {
            _importProgress.value = 0f
            val res = importer.importGgufFromUri(uri, forceAsLora, forceAsEmbedding) { p ->
                _importProgress.value = p
            }
            _importProgress.value = null
            when (res) {
                is ImportResult.ModelImported ->
                    _bannerMessage.value = "Imported ${res.model.name} (${res.model.quantization})"
                is ImportResult.LoraImported ->
                    _bannerMessage.value = "Imported LoRA ${res.adapter.name}"
                is ImportResult.Failed ->
                    _bannerMessage.value = res.reason
            }
        }
    }

    fun updateModelMetadata(modelId: String, name: String, category: String, isEmbedding: Boolean) {
        viewModelScope.launch {
            repo.updateModelMetadata(modelId, name.trim(), category, isEmbedding)
            _bannerMessage.value = "Updated model metadata"
        }
    }

    fun deleteModel(model: ModelEntity) {
        viewModelScope.launch {
            if (runtimeStatus.value.activeChatModel?.id == model.id) {
                coordinator.unloadChatModel()
            }
            if (runtimeStatus.value.activeEmbeddingModel?.id == model.id) {
                coordinator.unloadEmbeddingModel()
            }
            repo.deleteModelAndFile(model)
            _bannerMessage.value = "Deleted ${model.name}"
        }
    }

    fun loadChatModel(model: ModelEntity, force: Boolean = false, templateOverride: String = "auto") {
        viewModelScope.launch {
            when (val outcome = coordinator.loadChatModel(model, force, templateOverride)) {
                is LoadModelOutcome.Loaded -> {
                    _pendingLoadWarning.value = null
                    _bannerMessage.value = "Loaded ${outcome.model.name}"
                    val cid = _activeConversationId.value
                    if (cid != null) {
                        val conv = repo.getConversation(cid)
                        if (conv != null && conv.modelId != outcome.model.id) {
                            repo.upsertConversation(conv.copy(modelId = outcome.model.id))
                        }
                    }
                }
                is LoadModelOutcome.RequiresConfirmation -> {
                    _pendingLoadWarning.value = PendingLoadWarning(model, outcome.assessment, templateOverride)
                }
                is LoadModelOutcome.Failed -> {
                    _pendingLoadWarning.value = null
                    _bannerMessage.value = outcome.message
                }
            }
        }
    }

    fun dismissLoadWarning() {
        _pendingLoadWarning.value = null
    }

    fun unloadChatModel() {
        viewModelScope.launch {
            coordinator.unloadChatModel()
            _bannerMessage.value = "Unloaded active chat model"
        }
    }

    // --- Hugging Face & Downloads ---
    fun inspectHuggingFaceOrUrl(input: String) {
        viewModelScope.launch {
            val repoId = downloadManager.extractHuggingFaceRepoId(input)
            if (repoId == null) {
                _hfFiles.value = emptyList()
                _bannerMessage.value = "Direct file URL detected. Tap Download Direct URL to start."
                return@launch
            }
            _hfLoading.value = true
            val res = downloadManager.listHuggingFaceGgufFiles(repoId)
            _hfLoading.value = false
            res.onSuccess { list ->
                _hfFiles.value = list
                if (list.isEmpty()) {
                    _bannerMessage.value = "No .gguf files found in $repoId"
                }
            }.onFailure { err ->
                _hfFiles.value = emptyList()
                _bannerMessage.value = err.message ?: "Failed to query Hugging Face"
            }
        }
    }

    fun startDownload(url: String, title: String?, category: String, isEmbedding: Boolean) {
        viewModelScope.launch {
            if (prefsStore.current().foregroundServiceEnabled) {
                SaeRuntimeService.ensureRunning(app)
            }
            downloadManager.enqueueDownload(url, title, category, isEmbedding)
                .onSuccess { _bannerMessage.value = "Download started" }
                .onFailure { _bannerMessage.value = it.message ?: "Failed to queue download" }
        }
    }

    fun pauseDownload(id: String) = downloadManager.pauseDownload(id)

    fun resumeDownload(id: String) {
        viewModelScope.launch {
            if (prefsStore.current().foregroundServiceEnabled) {
                SaeRuntimeService.ensureRunning(app)
            }
            downloadManager.startOrResume(id)
        }
    }

    fun cancelDownload(id: String) = downloadManager.cancelDownload(id)

    fun removeDownloadRecord(id: String) {
        viewModelScope.launch { repo.deleteDownload(id) }
    }

    // --- LoRA Adapters & Presets ---
    fun toggleLoraEnabled(adapter: LoraAdapterEntity, enabled: Boolean) {
        viewModelScope.launch {
            repo.setLoraEnabled(adapter.id, enabled)
        }
    }

    fun updateLoraScale(adapter: LoraAdapterEntity, scale: Float) {
        viewModelScope.launch {
            repo.setLoraScale(adapter.id, scale.coerceIn(0f, 2f))
        }
    }

    fun associateLoraModel(adapterId: String, baseModelId: String?) {
        viewModelScope.launch {
            repo.setLoraAssociatedModel(adapterId, baseModelId)
        }
    }

    fun applyLorasToActiveModel() {
        viewModelScope.launch {
            coordinator.syncLoraAdaptersWithActiveModel()
                .onSuccess { _bannerMessage.value = it }
                .onFailure { _bannerMessage.value = it.message ?: "LoRA activation failed" }
        }
    }

    fun deleteLora(adapter: LoraAdapterEntity) {
        viewModelScope.launch {
            repo.deleteLoraAndFile(adapter)
            if (runtimeStatus.value.activeChatModel != null) {
                coordinator.syncLoraAdaptersWithActiveModel()
            }
            _bannerMessage.value = "Removed LoRA ${adapter.name}"
        }
    }

    fun saveCurrentModelPreset(name: String) {
        viewModelScope.launch {
            val activeModel = runtimeStatus.value.activeChatModel ?: run {
                _bannerMessage.value = "Load a base model first to save a preset"
                return@launch
            }
            val prefs = prefsStore.current()
            val enabledLoras = repo.getAllLorasOnce().filter {
                it.enabled && (it.associatedBaseModelId == null || it.associatedBaseModelId == activeModel.id)
            }
            val loraItems = enabledLoras.map { SavedLoraConfigItem(it.id, it.name, it.scale) }
            val conv = _activeConversationId.value?.let { repo.getConversation(it) }
            val preset = ModelConfigPresetEntity(
                name = name.trim().ifBlank { "${activeModel.name} Config" },
                baseModelId = activeModel.id,
                loraConfigJson = json.encodeToString(loraItems),
                contextSize = prefs.contextSize,
                threads = prefs.threads,
                batchSize = prefs.batchSize,
                temperature = conv?.temperature ?: 0.7f,
                topP = conv?.topP ?: 0.9f,
                topK = conv?.topK ?: 40,
                repeatPenalty = conv?.repeatPenalty ?: 1.1f,
                templateMode = conv?.templateMode ?: "auto"
            )
            repo.upsertPreset(preset)
            _bannerMessage.value = "Saved preset '${preset.name}'"
        }
    }

    fun applyModelPreset(preset: ModelConfigPresetEntity) {
        viewModelScope.launch {
            val model = repo.getModelById(preset.baseModelId) ?: run {
                _bannerMessage.value = "Base model for preset no longer exists"
                return@launch
            }
            val savedLoras = runCatching {
                json.decodeFromString<List<SavedLoraConfigItem>>(preset.loraConfigJson)
            }.getOrDefault(emptyList())

            val allLoras = repo.getAllLorasOnce()
            val savedMap = savedLoras.associateBy { it.adapterId }
            for (l in allLoras) {
                val match = savedMap[l.id]
                repo.setLoraEnabled(l.id, match != null)
                if (match != null) {
                    repo.setLoraScale(l.id, match.scale)
                }
            }
            val prefs = prefsStore.current()
            prefsStore.updateEngineTuning(
                threads = preset.threads,
                contextSize = preset.contextSize,
                batchSize = preset.batchSize,
                ubatchSize = prefs.ubatchSize.coerceAtMost(preset.batchSize),
                loadMode = prefs.loadMode,
                flashAttn = prefs.flashAttn
            )
            loadChatModel(model, force = false, templateOverride = preset.templateMode)
        }
    }

    fun deletePreset(id: String) {
        viewModelScope.launch { repo.deletePreset(id) }
    }

    // --- Embeddings ---
    fun loadEmbeddingModel(model: ModelEntity) {
        viewModelScope.launch {
            coordinator.loadEmbeddingModel(model)
                .onSuccess { _bannerMessage.value = "Loaded embedding model ${model.name}" }
                .onFailure { _bannerMessage.value = it.message ?: "Failed to load embedding model" }
        }
    }

    fun unloadEmbeddingModel() {
        viewModelScope.launch {
            coordinator.unloadEmbeddingModel()
            _bannerMessage.value = "Unloaded embedding model"
        }
    }

    fun updateEmbeddingOptions(pooling: LlamaPoolingType, normalize: EmbeddingNormalizeMode) {
        viewModelScope.launch {
            prefsStore.updateEmbeddingOptions(pooling, normalize)
            val active = runtimeStatus.value.activeEmbeddingModel
            if (active != null) {
                coordinator.loadEmbeddingModel(active, pooling)
            }
        }
    }

    fun updatePlaygroundTexts(textA: String, textB: String) {
        _embeddingPlayground.value = _embeddingPlayground.value.copy(textA = textA, textB = textB)
    }

    fun runEmbeddingPlayground(compareSecondText: Boolean) {
        viewModelScope.launch {
            val st = _embeddingPlayground.value
            if (st.textA.isBlank()) return@launch
            _embeddingPlayground.value = st.copy(isComputing = true, error = "")

            val inputs = if (compareSecondText && st.textB.isNotBlank()) {
                listOf(st.textA, st.textB)
            } else {
                listOf(st.textA)
            }

            val t0 = System.currentTimeMillis()
            val res = coordinator.computeEmbeddings(inputs = inputs, respectAutoUnload = false)
            val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)

            res.onSuccess { (vectors, totalTokens) ->
                val vecA = vectors.firstOrNull() ?: floatArrayOf()
                val vecB = vectors.getOrNull(1)
                val cos = if (vecB != null) coordinator.cosineSimilarity(vecA, vecB) else null
                _embeddingPlayground.value = _embeddingPlayground.value.copy(
                    isComputing = false,
                    dims = vecA.size,
                    tokensA = totalTokens,
                    latencyMs = elapsed,
                    previewA = vecA.take(12).toList(),
                    cosineSimilarity = cos,
                    error = ""
                )
            }.onFailure { err ->
                _embeddingPlayground.value = _embeddingPlayground.value.copy(
                    isComputing = false,
                    error = err.message ?: "Embedding failed"
                )
            }
        }
    }

    // --- Chat Studio ---
    fun selectConversation(id: String) {
        _activeConversationId.value = id
    }

    fun createNewConversation(initialTitle: String = "New Chat") {
        viewModelScope.launch {
            val prefs = prefsStore.current()
            val conv = ConversationEntity(
                id = UUID.randomUUID().toString(),
                title = initialTitle,
                modelId = runtimeStatus.value.activeChatModel?.id ?: prefs.lastChatModelId,
                systemPrompt = prefs.defaultSystemPrompt
            )
            repo.upsertConversation(conv)
            _activeConversationId.value = conv.id
        }
    }

    fun renameConversation(id: String, title: String) {
        viewModelScope.launch {
            if (title.isNotBlank()) repo.renameConversation(id, title.trim())
        }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            repo.deleteConversation(id)
            if (_activeConversationId.value == id) {
                _activeConversationId.value = null
            }
        }
    }

    fun updateConversationSettings(
        conversation: ConversationEntity,
        systemPrompt: String,
        temperature: Float,
        topP: Float,
        topK: Int,
        minP: Float,
        repeatPenalty: Float,
        maxTokens: Int,
        templateMode: String
    ) {
        viewModelScope.launch {
            repo.upsertConversation(
                conversation.copy(
                    systemPrompt = systemPrompt,
                    temperature = temperature,
                    topP = topP,
                    topK = topK,
                    minP = minP,
                    repeatPenalty = repeatPenalty,
                    maxTokens = maxTokens,
                    templateMode = templateMode,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun sendUserMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || runtimeStatus.value.isGenerating) return

        viewModelScope.launch {
            val convId = ensureActiveConversationId(trimmed.take(36))
            val conv = repo.getConversation(convId) ?: return@launch
            val userMsg = MessageEntity(
                conversationId = convId,
                role = "user",
                content = trimmed
            )
            repo.upsertMessage(userMsg)
            if (conv.title == "New Chat") {
                repo.renameConversation(convId, trimmed.take(40))
            }
            runChatCompletionForConversation(convId)
        }
    }

    fun editAndResendUserMessage(message: MessageEntity, newContent: String) {
        val trimmed = newContent.trim()
        if (trimmed.isEmpty() || runtimeStatus.value.isGenerating) return

        viewModelScope.launch {
            repo.deleteMessagesFrom(message.conversationId, message.createdAt)
            repo.upsertMessage(
                message.copy(
                    id = UUID.randomUUID().toString(),
                    content = trimmed,
                    createdAt = System.currentTimeMillis()
                )
            )
            runChatCompletionForConversation(message.conversationId)
        }
    }

    fun regenerateLastResponse(conversationId: String) {
        if (runtimeStatus.value.isGenerating) return
        viewModelScope.launch {
            val msgs = repo.getMessagesOnce(conversationId)
            val lastAssistant = msgs.lastOrNull { it.role == "assistant" }
            if (lastAssistant != null) {
                repo.deleteMessage(lastAssistant.id)
            }
            runChatCompletionForConversation(conversationId)
        }
    }

    fun stopGeneration() {
        coordinator.stopGeneration()
    }

    private suspend fun ensureActiveConversationId(defaultTitle: String): String {
        val current = _activeConversationId.value
        if (current != null && repo.getConversation(current) != null) return current
        val prefs = prefsStore.current()
        val conv = ConversationEntity(
            id = UUID.randomUUID().toString(),
            title = defaultTitle.ifBlank { "New Chat" },
            modelId = runtimeStatus.value.activeChatModel?.id ?: prefs.lastChatModelId,
            systemPrompt = prefs.defaultSystemPrompt
        )
        repo.upsertConversation(conv)
        _activeConversationId.value = conv.id
        return conv.id
    }

    private suspend fun runChatCompletionForConversation(conversationId: String) {
        val conv = repo.getConversation(conversationId) ?: return
        val activeModel = runtimeStatus.value.activeChatModel ?: run {
            _bannerMessage.value = "Load a GGUF chat model before generating"
            return
        }

        if (prefsStore.current().foregroundServiceEnabled) {
            SaeRuntimeService.ensureRunning(app)
        }

        val history = repo.getMessagesOnce(conversationId)
        val turns = buildList {
            if (conv.systemPrompt.isNotBlank()) {
                add(ChatTurnInput("system", conv.systemPrompt))
            }
            for (m in history) {
                add(ChatTurnInput(m.role, m.content))
            }
        }

        val streamBuf = StringBuilder()
        _streamingAssistantText.value = ""

        val res = coordinator.generateChatCompletion(
            messages = turns,
            templateMode = conv.templateMode,
            temperature = conv.temperature,
            topP = conv.topP,
            topK = conv.topK,
            minP = conv.minP,
            repeatPenalty = conv.repeatPenalty,
            maxTokens = conv.maxTokens
        ) { piece ->
            streamBuf.append(piece)
            _streamingAssistantText.value = streamBuf.toString()
        }

        val finalText = streamBuf.toString().trim()

        if (finalText.isNotEmpty() || res.success) {
            val assistantMsg = MessageEntity(
                conversationId = conversationId,
                role = "assistant",
                content = finalText.ifEmpty { if (res.finishReason == "aborted") "[Generation stopped]" else "[Empty response]" },
                promptTokens = res.promptTokens,
                generatedTokens = res.generatedTokens,
                promptSpeedTps = res.promptTokensPerSec,
                generationSpeedTps = res.generationTokensPerSec,
                finishReason = res.finishReason,
                modelNameUsed = activeModel.name,
                adapterSummary = runtimeStatus.value.activeLoraSummary
            )
            repo.upsertMessage(assistantMsg)
            repo.touchConversation(conversationId)
            _streamingAssistantText.value = ""
        } else {
            _streamingAssistantText.value = ""
            _bannerMessage.value = res.error.ifBlank { "Generation failed" }
        }
    }

    // --- API Server & Auth ---
    fun toggleServer() {
        viewModelScope.launch {
            if (httpServer.state.value.isRunning) {
                httpServer.stop()
            } else {
                if (prefsStore.current().foregroundServiceEnabled) {
                    SaeRuntimeService.ensureRunning(app)
                }
                httpServer.start()
            }
        }
    }

    fun updateServerSettings(port: Int, lanAccess: Boolean, authEnabled: Boolean) {
        viewModelScope.launch {
            prefsStore.updateServerConfig(port, lanAccess, authEnabled)
            httpServer.restartIfRunning()
        }
    }

    fun getApiKeyAfterDeviceAuth(): String? = apiKeyManager.revealKeyAfterAuth()

    fun regenerateApiKey(): String {
        val key = apiKeyManager.regenerateKey()
        _bannerMessage.value = "Generated new 256-bit Keystore-backed API key"
        return key
    }

    fun revokeApiKey() {
        apiKeyManager.revokeKey()
        _bannerMessage.value = "API key revoked"
    }

    fun clearServerLogs() {
        viewModelScope.launch { repo.clearServerLogs() }
    }

    // --- Settings & Presets ---
    fun applyPerformancePreset(preset: PerformancePreset) {
        viewModelScope.launch {
            val cores = deviceResources.value?.cpuCores ?: 8
            prefsStore.applyPreset(preset, cores)
            _bannerMessage.value = "Applied ${preset.label}"
        }
    }

    fun updateEngineTuning(
        threads: Int,
        contextSize: Int,
        batchSize: Int,
        ubatchSize: Int,
        loadMode: LlamaLoadMode,
        flashAttn: LlamaFlashAttnMode
    ) {
        viewModelScope.launch {
            prefsStore.updateEngineTuning(threads, contextSize, batchSize, ubatchSize, loadMode, flashAttn)
        }
    }

    fun updateGuards(lowMemGuard: Boolean, autoUnloadEmbedding: Boolean, foregroundService: Boolean) {
        viewModelScope.launch {
            prefsStore.updateGuards(lowMemGuard, autoUnloadEmbedding, foregroundService)
        }
    }

    fun updateDefaultSystemPrompt(prompt: String) {
        viewModelScope.launch {
            prefsStore.setDefaultSystemPrompt(prompt)
        }
    }

    fun refreshDiagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            coordinator.refreshSystemDiagnostics()
        }
    }
}
