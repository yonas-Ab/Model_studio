package com.example.engine

import android.content.Context
import com.example.data.db.LoraAdapterEntity
import com.example.data.db.ModelEntity
import com.example.data.db.SaeRepository
import com.example.data.prefs.AppPreferencesStore
import com.example.data.prefs.RuntimePreferences
import com.sae.llama.ChatTurnInput
import com.sae.llama.EmbeddingNormalizeMode
import com.sae.llama.LlamaEngine
import com.sae.llama.LlamaPoolingType
import com.sae.llama.NativeGenerationResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.sqrt

enum class ModelLoadPhase {
    UNLOADED,
    LOADING,
    LOADED,
    ERROR
}

data class RuntimeStatus(
    val chatModelPhase: ModelLoadPhase = ModelLoadPhase.UNLOADED,
    val activeChatModel: ModelEntity? = null,
    val actualContextSize: Int = 0,
    val activeBackends: String = "CPU",
    val activeLoraCount: Int = 0,
    val activeLoraSummary: String = "None",
    val loraCompatibilityWarning: String = "",
    val embeddingPhase: ModelLoadPhase = ModelLoadPhase.UNLOADED,
    val activeEmbeddingModel: ModelEntity? = null,
    val embeddingDimensions: Int = 0,
    val embeddingPooling: LlamaPoolingType = LlamaPoolingType.UNSPECIFIED,
    val isGenerating: Boolean = false,
    val activeInferenceRequests: Int = 0,
    val lastPromptSpeedTps: Double = 0.0,
    val lastGenerationSpeedTps: Double = 0.0,
    val lastError: String = "",
    val systemDiagnostics: String = ""
)

sealed class LoadModelOutcome {
    data class Loaded(val model: ModelEntity) : LoadModelOutcome()
    data class RequiresConfirmation(val assessment: MemoryLoadAssessment) : LoadModelOutcome()
    data class Failed(val message: String) : LoadModelOutcome()
}

class InferenceCoordinator(
    private val appContext: Context,
    private val llamaEngine: LlamaEngine,
    private val repository: SaeRepository,
    private val prefsStore: AppPreferencesStore,
    private val resourceMonitor: DeviceResourceMonitor
) {
    private val chatMutex = Mutex()
    private val embMutex = Mutex()

    private val _status = MutableStateFlow(RuntimeStatus())
    val status: StateFlow<RuntimeStatus> = _status.asStateFlow()

    suspend fun refreshSystemDiagnostics() {
        val ok = llamaEngine.initialize()
        val info = if (ok) llamaEngine.getSystemInfo() else "Native engine failed to initialize"
        val backends = if (ok) llamaEngine.getLoadedBackends() else "Unavailable"
        _status.update {
            it.copy(
                activeBackends = backends,
                systemDiagnostics = info
            )
        }
    }

    suspend fun loadChatModel(
        model: ModelEntity,
        forceDespiteMemoryWarning: Boolean = false,
        templateOverride: String = "auto"
    ): LoadModelOutcome = chatMutex.withLock {
        if (model.isEmbedding) {
            return@withLock LoadModelOutcome.Failed("Selected model is an embedding model. Load it in Embeddings instead.")
        }
        if (!ModelFileAccess.isAccessible(appContext, model.filePath)) {
            return@withLock LoadModelOutcome.Failed("Model file missing or pointer access expired: ${model.fileName}")
        }

        val prefs = prefsStore.current()
        val snap = resourceMonitor.snapshot()
        val assessment = resourceMonitor.assessModelLoadRisk(
            snap = snap,
            modelSizeBytes = model.sizeBytes,
            contextSize = prefs.contextSize,
            loadMode = prefs.loadMode
        )

        if (prefs.lowMemGuardEnabled &&
            !forceDespiteMemoryWarning &&
            assessment.riskLevel == MemoryRiskLevel.DANGER
        ) {
            return@withLock LoadModelOutcome.RequiresConfirmation(assessment)
        }

        _status.update {
            it.copy(
                chatModelPhase = ModelLoadPhase.LOADING,
                lastError = ""
            )
        }

        val res = llamaEngine.loadChatModel(
            path = model.filePath,
            nCtx = prefs.contextSize,
            nBatch = prefs.batchSize,
            nUbatch = prefs.ubatchSize,
            nThreads = prefs.threads,
            loadMode = prefs.loadMode,
            flashAttn = prefs.flashAttn,
            chatTemplateOverride = templateOverride
        )

        if (!res.success) {
            _status.update {
                it.copy(
                    chatModelPhase = ModelLoadPhase.ERROR,
                    activeChatModel = null,
                    actualContextSize = 0,
                    activeLoraCount = 0,
                    activeLoraSummary = "None",
                    lastError = res.error
                )
            }
            return@withLock LoadModelOutcome.Failed(res.error)
        }

        repository.markModelUsed(model.id)
        prefsStore.setLastChatModelId(model.id)

        _status.update {
            it.copy(
                chatModelPhase = ModelLoadPhase.LOADED,
                activeChatModel = model,
                actualContextSize = res.nCtxActual,
                activeBackends = res.backends,
                activeLoraCount = 0,
                activeLoraSummary = "None",
                loraCompatibilityWarning = "",
                lastError = ""
            )
        }

        // Attempt to apply enabled LoRAs associated with this model
        applyEnabledLorasLocked(model)

        LoadModelOutcome.Loaded(model)
    }

    suspend fun unloadChatModel() = chatMutex.withLock {
        llamaEngine.requestStop()
        llamaEngine.unloadChatModel()
        _status.update {
            it.copy(
                chatModelPhase = ModelLoadPhase.UNLOADED,
                activeChatModel = null,
                actualContextSize = 0,
                activeLoraCount = 0,
                activeLoraSummary = "None",
                loraCompatibilityWarning = "",
                isGenerating = false
            )
        }
    }

    suspend fun syncLoraAdaptersWithActiveModel(): Result<String> = chatMutex.withLock {
        val active = _status.value.activeChatModel
            ?: return@withLock Result.failure(IllegalStateException("Load a base chat model first to activate LoRA adapters."))
        applyEnabledLorasLocked(active)
    }

    private suspend fun applyEnabledLorasLocked(baseModel: ModelEntity): Result<String> {
        val allLoras = repository.getAllLorasOnce()
        val selected = allLoras.filter {
            it.enabled && (it.associatedBaseModelId == null || it.associatedBaseModelId == baseModel.id)
        }
        if (selected.isEmpty()) {
            llamaEngine.clearLoraAdapters()
            _status.update {
                it.copy(
                    activeLoraCount = 0,
                    activeLoraSummary = "None",
                    loraCompatibilityWarning = ""
                )
            }
            return Result.success("No LoRA adapters enabled.")
        }

        val incompatibleArch = selected.filter {
            it.architecture != "unknown" &&
                baseModel.architecture != "unknown" &&
                !it.architecture.equals(baseModel.architecture, ignoreCase = true)
        }
        if (incompatibleArch.isNotEmpty()) {
            val names = incompatibleArch.joinToString { "${it.name} (${it.architecture})" }
            val msg = "Architecture mismatch with ${baseModel.architecture}: $names. Disabled from runtime activation."
            _status.update { it.copy(loraCompatibilityWarning = msg) }
            val validOnly = selected.filterNot { it in incompatibleArch }
            if (validOnly.isEmpty()) {
                llamaEngine.clearLoraAdapters()
                return Result.failure(IllegalStateException(msg))
            }
            return activateNativeLoras(validOnly, msg)
        }

        return activateNativeLoras(selected, "")
    }

    private suspend fun activateNativeLoras(
        adapters: List<LoraAdapterEntity>,
        existingWarning: String
    ): Result<String> {
        val pairs = adapters.map { it.filePath to it.scale }
        val res = llamaEngine.applyLoraAdapters(pairs)
        return if (res.success) {
            val summary = adapters.joinToString(", ") { "${it.name} (${String.format("%.2f", it.scale)})" }
            _status.update {
                it.copy(
                    activeLoraCount = res.appliedCount,
                    activeLoraSummary = summary,
                    loraCompatibilityWarning = existingWarning
                )
            }
            Result.success("Activated ${res.appliedCount} LoRA adapter(s)")
        } else {
            _status.update {
                it.copy(
                    activeLoraCount = 0,
                    activeLoraSummary = "None",
                    loraCompatibilityWarning = res.error
                )
            }
            Result.failure(IllegalStateException(res.error))
        }
    }

    fun stopGeneration() {
        llamaEngine.requestStop()
    }

    suspend fun generateChatCompletion(
        messages: List<ChatTurnInput>,
        templateMode: String,
        temperature: Float,
        topP: Float,
        topK: Int,
        minP: Float,
        repeatPenalty: Float,
        maxTokens: Int,
        stopSequences: List<String> = emptyList(),
        onToken: (String) -> Unit
    ): NativeGenerationResult = chatMutex.withLock {
        if (_status.value.chatModelPhase != ModelLoadPhase.LOADED || _status.value.activeChatModel == null) {
            return@withLock NativeGenerationResult(
                success = false,
                finishReason = "error",
                promptTokens = 0,
                generatedTokens = 0,
                promptEvalMs = 0L,
                generationMs = 0L,
                error = "No conversational model is currently loaded."
            )
        }

        _status.update {
            it.copy(
                isGenerating = true,
                activeInferenceRequests = it.activeInferenceRequests + 1,
                lastError = ""
            )
        }

        return@withLock try {
            val result = llamaEngine.generateChatCompletion(
                messages = messages,
                templateMode = templateMode,
                temp = temperature,
                topP = topP,
                topK = topK,
                minP = minP,
                repeatPenalty = repeatPenalty,
                repeatLastN = 64,
                maxTokens = maxTokens,
                stopSequences = stopSequences,
                onToken = onToken
            )
            _status.update {
                it.copy(
                    lastPromptSpeedTps = if (result.promptTokens > 0) result.promptTokensPerSec else it.lastPromptSpeedTps,
                    lastGenerationSpeedTps = if (result.generatedTokens > 0) result.generationTokensPerSec else it.lastGenerationSpeedTps,
                    lastError = if (!result.success) result.error else ""
                )
            }
            result
        } finally {
            _status.update {
                it.copy(
                    isGenerating = false,
                    activeInferenceRequests = (it.activeInferenceRequests - 1).coerceAtLeast(0)
                )
            }
        }
    }

    suspend fun ensureChatModelForApi(requestedModelName: String?): ModelEntity? {
        val current = _status.value.activeChatModel
        if (current != null && _status.value.chatModelPhase == ModelLoadPhase.LOADED) {
            return current
        }
        val candidates = repository.getAllModelsOnce().filter { !it.isEmbedding && it.status == "READY" }
        val target = candidates.firstOrNull {
            !requestedModelName.isNullOrBlank() &&
                (it.name.equals(requestedModelName, ignoreCase = true) ||
                    it.id == requestedModelName ||
                    it.fileName.equals(requestedModelName, ignoreCase = true))
        } ?: candidates.firstOrNull { it.id == prefsStore.current().lastChatModelId }
            ?: candidates.firstOrNull()
            ?: return null

        val outcome = loadChatModel(target, forceDespiteMemoryWarning = false)
        return when (outcome) {
            is LoadModelOutcome.Loaded -> outcome.model
            else -> null
        }
    }

    suspend fun loadEmbeddingModel(
        model: ModelEntity,
        pooling: LlamaPoolingType? = null
    ): Result<Unit> = embMutex.withLock {
        if (!ModelFileAccess.isAccessible(appContext, model.filePath)) {
            return@withLock Result.failure(IllegalStateException("Embedding model file missing or pointer access expired: ${model.fileName}"))
        }

        val prefs = prefsStore.current()
        val snap = resourceMonitor.snapshot()
        val embCtx = model.contextLength.takeIf { it in 128..2048 } ?: 512
        val assessment = resourceMonitor.assessModelLoadRisk(
            snap = snap,
            modelSizeBytes = model.sizeBytes,
            contextSize = embCtx,
            loadMode = prefs.loadMode
        )

        if (prefs.lowMemGuardEnabled && assessment.riskLevel == MemoryRiskLevel.DANGER) {
            val chatNote = if (_status.value.activeChatModel != null) {
                " An active chat model (${_status.value.activeChatModel?.name}) is using RAM; unload it first to avoid OOM without replacing it silently."
            } else ""
            return@withLock Result.failure(IllegalStateException(assessment.message + chatNote))
        }

        _status.update { it.copy(embeddingPhase = ModelLoadPhase.LOADING) }

        val targetPooling = pooling ?: prefs.embeddingPooling
        val res = llamaEngine.loadEmbeddingModel(
            path = model.filePath,
            nCtx = embCtx,
            nThreads = prefs.threads,
            poolingType = targetPooling,
            loadMode = prefs.loadMode
        )
        if (!res.success) {
            _status.update {
                it.copy(
                    embeddingPhase = ModelLoadPhase.ERROR,
                    activeEmbeddingModel = null,
                    embeddingDimensions = 0,
                    lastError = res.error
                )
            }
            return@withLock Result.failure(IllegalStateException(res.error))
        }

        prefsStore.setLastEmbeddingModelId(model.id)
        repository.markModelUsed(model.id)

        _status.update {
            it.copy(
                embeddingPhase = ModelLoadPhase.LOADED,
                activeEmbeddingModel = model,
                embeddingDimensions = res.dimensions,
                embeddingPooling = res.poolingType,
                lastError = ""
            )
        }
        Result.success(Unit)
    }

    suspend fun unloadEmbeddingModel() = embMutex.withLock {
        llamaEngine.unloadEmbeddingModel()
        _status.update {
            it.copy(
                embeddingPhase = ModelLoadPhase.UNLOADED,
                activeEmbeddingModel = null,
                embeddingDimensions = 0
            )
        }
    }

    suspend fun computeEmbeddings(
        inputs: List<String>,
        normalizeMode: EmbeddingNormalizeMode? = null,
        requestedModelIdOrName: String? = null,
        respectAutoUnload: Boolean = false
    ): Result<Pair<List<FloatArray>, Long>> = embMutex.withLock {
        val prefs = prefsStore.current()
        val norm = normalizeMode ?: prefs.embeddingNormalize

        var loadedOnDemand = false
        if (_status.value.embeddingPhase != ModelLoadPhase.LOADED || _status.value.activeEmbeddingModel == null) {
            val embModels = repository.getAllModelsOnce().filter { it.isEmbedding && it.status == "READY" }
            val chosen = embModels.firstOrNull {
                !requestedModelIdOrName.isNullOrBlank() &&
                    (it.id == requestedModelIdOrName ||
                        it.name.equals(requestedModelIdOrName, ignoreCase = true) ||
                        it.fileName.equals(requestedModelIdOrName, ignoreCase = true))
            } ?: embModels.firstOrNull { it.id == prefs.lastEmbeddingModelId }
                ?: embModels.firstOrNull()
                ?: return@withLock Result.failure(IllegalStateException("No embedding GGUF model imported."))

            // Perform inline load without deadlocking embMutex
            val loadRes = loadEmbeddingModelInternal(chosen, prefs)
            if (loadRes.isFailure) {
                return@withLock Result.failure(loadRes.exceptionOrNull()!!)
            }
            loadedOnDemand = true
        }

        _status.update { it.copy(activeInferenceRequests = it.activeInferenceRequests + 1) }
        return@withLock try {
            val vectors = mutableListOf<FloatArray>()
            var totalTokens = 0L
            for (text in inputs) {
                val res = llamaEngine.computeEmbedding(text, norm)
                if (!res.success) {
                    return@withLock Result.failure(IllegalStateException(res.error))
                }
                vectors.add(res.vector)
                totalTokens += res.tokenCount
            }
            Result.success(vectors to totalTokens)
        } finally {
            _status.update { it.copy(activeInferenceRequests = (it.activeInferenceRequests - 1).coerceAtLeast(0)) }
            if (respectAutoUnload && loadedOnDemand && prefs.autoUnloadEmbedding) {
                llamaEngine.unloadEmbeddingModel()
                _status.update {
                    it.copy(
                        embeddingPhase = ModelLoadPhase.UNLOADED,
                        activeEmbeddingModel = null,
                        embeddingDimensions = 0
                    )
                }
            }
        }
    }

    private suspend fun loadEmbeddingModelInternal(
        model: ModelEntity,
        prefs: RuntimePreferences
    ): Result<Unit> {
        val snap = resourceMonitor.snapshot()
        val embCtx = model.contextLength.takeIf { it in 128..2048 } ?: 512
        val assessment = resourceMonitor.assessModelLoadRisk(snap, model.sizeBytes, embCtx, prefs.loadMode)
        if (prefs.lowMemGuardEnabled && assessment.riskLevel == MemoryRiskLevel.DANGER) {
            return Result.failure(IllegalStateException(assessment.message))
        }
        val res = llamaEngine.loadEmbeddingModel(
            path = model.filePath,
            nCtx = embCtx,
            nThreads = prefs.threads,
            poolingType = prefs.embeddingPooling,
            loadMode = prefs.loadMode
        )
        if (!res.success) {
            return Result.failure(IllegalStateException(res.error))
        }
        _status.update {
            it.copy(
                embeddingPhase = ModelLoadPhase.LOADED,
                activeEmbeddingModel = model,
                embeddingDimensions = res.dimensions,
                embeddingPooling = res.poolingType
            )
        }
        return Result.success(Unit)
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 0.0) (dot / denom).toFloat() else 0f
    }
}
