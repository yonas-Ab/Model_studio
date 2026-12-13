package com.sae.llama

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface TokenStreamListener {
    fun onToken(piece: String)
}

enum class LlamaLoadMode(val nativeCode: Int, val label: String) {
    AUTO(0, "Auto"),
    MMAP(1, "Memory Map (mmap)"),
    NO_MMAP(2, "Load into RAM (no mmap)"),
    MMAP_MLOCK(3, "mmap + mlock (High RAM)")
}

enum class LlamaFlashAttnMode(val nativeCode: Int, val label: String) {
    AUTO(-1, "Auto"),
    DISABLED(0, "Disabled"),
    ENABLED(1, "Enabled")
}

enum class LlamaPoolingType(val nativeCode: Int, val label: String) {
    UNSPECIFIED(-1, "Auto (from GGUF)"),
    NONE(0, "None (Last Token)"),
    MEAN(1, "Mean Pooling"),
    CLS(2, "CLS Pooling"),
    LAST(3, "Last Token Pooling");

    companion object {
        fun fromNative(code: Int): LlamaPoolingType = entries.firstOrNull { it.nativeCode == code } ?: UNSPECIFIED
    }
}

enum class EmbeddingNormalizeMode(val nativeCode: Int, val label: String) {
    NONE(-1, "None (Raw)"),
    MAX_ABS(0, "Max-Abs Int16"),
    L1(1, "L1 Norm"),
    L2(2, "L2 Euclidean (OpenAI)")
}

data class ChatTurnInput(
    val role: String,
    val content: String
)

data class NativeModelLoadResult(
    val success: Boolean,
    val error: String = "",
    val description: String = "",
    val architecture: String = "",
    val nParams: Long = 0L,
    val modelSizeBytes: Long = 0L,
    val nCtxTrain: Int = 0,
    val nCtxActual: Int = 0,
    val nEmbd: Int = 0,
    val hasExplicitChatTemplate: Boolean = false,
    val backends: String = "CPU",
    val modelName: String = ""
)

data class NativeLoraApplyResult(
    val success: Boolean,
    val appliedCount: Int = 0,
    val architectures: List<String> = emptyList(),
    val error: String = ""
)

data class NativeGenerationResult(
    val success: Boolean,
    val finishReason: String,
    val promptTokens: Int,
    val generatedTokens: Int,
    val promptEvalMs: Long,
    val generationMs: Long,
    val error: String = ""
) {
    val promptTokensPerSec: Double
        get() = if (promptEvalMs > 0) (promptTokens * 1000.0) / promptEvalMs else 0.0

    val generationTokensPerSec: Double
        get() = if (generationMs > 0) (generatedTokens * 1000.0) / generationMs else 0.0
}

data class NativeEmbeddingLoadResult(
    val success: Boolean,
    val error: String = "",
    val dimensions: Int = 0,
    val poolingType: LlamaPoolingType = LlamaPoolingType.UNSPECIFIED,
    val nCtxTrain: Int = 0,
    val nCtxActual: Int = 0,
    val modelSizeBytes: Long = 0L,
    val encoderOnly: Boolean = false
)

data class NativeEmbeddingVectorResult(
    val success: Boolean,
    val vector: FloatArray = floatArrayOf(),
    val tokenCount: Long = 0L,
    val durationMs: Long = 0L,
    val error: String = ""
)

object LlamaNative {
    @Volatile
    private var libraryLoaded = false

    @Volatile
    var loadError: String? = null
        private set

    fun ensureLoaded(context: Context): Boolean {
        if (libraryLoaded) return true
        synchronized(this) {
            if (libraryLoaded) return true
            return try {
                System.loadLibrary("sae_llama")
                nativeInit(context.applicationInfo.nativeLibraryDir)
                libraryLoaded = true
                loadError = null
                true
            } catch (t: Throwable) {
                loadError = t.message ?: "Failed to load native library sae_llama"
                false
            }
        }
    }

    external fun nativeInit(nativeLibDir: String)
    external fun nativeGetSystemInfo(): String
    external fun nativeGetLoadedBackends(): String

    external fun nativeLoadModel(
        path: String,
        nCtx: Int,
        nBatch: Int,
        nUbatch: Int,
        nThreads: Int,
        loadMode: Int,
        flashAttn: Int,
        chatTemplateOverride: String
    ): Array<String>

    external fun nativeLoadModelFd(
        fd: Int,
        displayPath: String,
        nCtx: Int,
        nBatch: Int,
        nUbatch: Int,
        nThreads: Int,
        loadMode: Int,
        flashAttn: Int,
        chatTemplateOverride: String
    ): Array<String>

    external fun nativeUnloadModel()

    external fun nativeApplyLoraAdapters(
        paths: Array<String>,
        fds: IntArray,
        scales: FloatArray
    ): Array<String>

    external fun nativeClearLoraAdapters()

    external fun nativeRequestStop()

    external fun nativeGenerateChatCompletion(
        roles: Array<String>,
        contents: Array<String>,
        templateMode: String,
        temp: Float,
        topP: Float,
        topK: Int,
        minP: Float,
        repeatPenalty: Float,
        repeatLastN: Int,
        maxTokens: Int,
        stopSequences: Array<String>,
        listener: TokenStreamListener
    ): Array<String>

    external fun nativeLoadEmbeddingModel(
        path: String,
        nCtx: Int,
        nThreads: Int,
        poolingType: Int,
        loadMode: Int
    ): Array<String>

    external fun nativeLoadEmbeddingModelFd(
        fd: Int,
        displayPath: String,
        nCtx: Int,
        nThreads: Int,
        poolingType: Int,
        loadMode: Int
    ): Array<String>

    external fun nativeComputeEmbedding(
        text: String,
        normalizeMode: Int
    ): FloatArray?

    external fun nativeGetLastEmbeddingStats(): LongArray

    external fun nativeUnloadEmbeddingModel()

    external fun nativeShutdown()
}

class LlamaEngine(private val appContext: Context) {

    suspend fun initialize(): Boolean = withContext(Dispatchers.IO) {
        LlamaNative.ensureLoaded(appContext)
    }

    suspend fun getSystemInfo(): String = withContext(Dispatchers.IO) {
        if (!LlamaNative.ensureLoaded(appContext)) {
            return@withContext "Native library unavailable: ${LlamaNative.loadError ?: "unknown error"}"
        }
        LlamaNative.nativeGetSystemInfo()
    }

    suspend fun getLoadedBackends(): String = withContext(Dispatchers.IO) {
        if (!LlamaNative.ensureLoaded(appContext)) return@withContext "Unavailable"
        LlamaNative.nativeGetLoadedBackends()
    }

    suspend fun loadChatModel(
        path: String,
        nCtx: Int,
        nBatch: Int,
        nUbatch: Int,
        nThreads: Int,
        loadMode: LlamaLoadMode,
        flashAttn: LlamaFlashAttnMode,
        chatTemplateOverride: String
    ): NativeModelLoadResult = withContext(Dispatchers.IO) {
        if (!LlamaNative.ensureLoaded(appContext)) {
            return@withContext NativeModelLoadResult(
                success = false,
                error = LlamaNative.loadError ?: "Native engine unavailable"
            )
        }
        val res = if (path.startsWith("content://", ignoreCase = true)) {
            val pfd = runCatching {
                appContext.contentResolver.openFileDescriptor(Uri.parse(path), "r")
            }.getOrNull()
                ?: return@withContext NativeModelLoadResult(
                    success = false,
                    error = "Cannot open model file pointer ($path). Re-import the GGUF file if access expired."
                )
            pfd.use { descriptor ->
                LlamaNative.nativeLoadModelFd(
                    fd = descriptor.fd,
                    displayPath = path,
                    nCtx = nCtx,
                    nBatch = nBatch,
                    nUbatch = nUbatch,
                    nThreads = nThreads,
                    loadMode = loadMode.nativeCode,
                    flashAttn = flashAttn.nativeCode,
                    chatTemplateOverride = chatTemplateOverride
                )
            }
        } else {
            LlamaNative.nativeLoadModel(
                path = path,
                nCtx = nCtx,
                nBatch = nBatch,
                nUbatch = nUbatch,
                nThreads = nThreads,
                loadMode = loadMode.nativeCode,
                flashAttn = flashAttn.nativeCode,
                chatTemplateOverride = chatTemplateOverride
            )
        }
        if (res.getOrNull(0) != "OK") {
            return@withContext NativeModelLoadResult(
                success = false,
                error = res.getOrNull(1) ?: "Unknown native load error"
            )
        }
        NativeModelLoadResult(
            success = true,
            description = res.getOrNull(1).orEmpty(),
            architecture = res.getOrNull(2).orEmpty(),
            nParams = res.getOrNull(3)?.toLongOrNull() ?: 0L,
            modelSizeBytes = res.getOrNull(4)?.toLongOrNull() ?: 0L,
            nCtxTrain = res.getOrNull(5)?.toIntOrNull() ?: 0,
            nCtxActual = res.getOrNull(6)?.toIntOrNull() ?: nCtx,
            nEmbd = res.getOrNull(7)?.toIntOrNull() ?: 0,
            hasExplicitChatTemplate = res.getOrNull(8) == "true",
            backends = res.getOrNull(9).orEmpty().ifEmpty { "CPU" },
            modelName = res.getOrNull(10).orEmpty()
        )
    }

    suspend fun unloadChatModel() = withContext(Dispatchers.IO) {
        if (LlamaNative.ensureLoaded(appContext)) {
            LlamaNative.nativeUnloadModel()
        }
    }

    suspend fun applyLoraAdapters(adapters: List<Pair<String, Float>>): NativeLoraApplyResult =
        withContext(Dispatchers.IO) {
            if (!LlamaNative.ensureLoaded(appContext)) {
                return@withContext NativeLoraApplyResult(
                    success = false,
                    error = LlamaNative.loadError ?: "Native engine unavailable"
                )
            }
            val paths = adapters.map { it.first }.toTypedArray()
            val scales = adapters.map { it.second }.toFloatArray()
            val openedPfds = mutableListOf<ParcelFileDescriptor>()
            val res = try {
                val fds = IntArray(adapters.size) { idx ->
                    val p = adapters[idx].first
                    if (p.startsWith("content://", ignoreCase = true)) {
                        val pfd = runCatching {
                            appContext.contentResolver.openFileDescriptor(Uri.parse(p), "r")
                        }.getOrNull() ?: return@withContext NativeLoraApplyResult(
                            success = false,
                            error = "Cannot open LoRA file pointer: $p"
                        )
                        openedPfds.add(pfd)
                        pfd.fd
                    } else {
                        -1
                    }
                }
                LlamaNative.nativeApplyLoraAdapters(paths, fds, scales)
            } finally {
                openedPfds.forEach { runCatching { it.close() } }
            }
            if (res.getOrNull(0) != "OK") {
                return@withContext NativeLoraApplyResult(
                    success = false,
                    error = res.getOrNull(1) ?: "LoRA activation failed"
                )
            }
            val archList = res.getOrNull(2)
                ?.split("|")
                ?.filter { it.isNotBlank() }
                .orEmpty()
            NativeLoraApplyResult(
                success = true,
                appliedCount = res.getOrNull(1)?.toIntOrNull() ?: adapters.size,
                architectures = archList
            )
        }

    suspend fun clearLoraAdapters() = withContext(Dispatchers.IO) {
        if (LlamaNative.ensureLoaded(appContext)) {
            LlamaNative.nativeClearLoraAdapters()
        }
    }

    fun requestStop() {
        if (LlamaNative.loadError == null) {
            try {
                LlamaNative.nativeRequestStop()
            } catch (_: Throwable) {
            }
        }
    }

    suspend fun generateChatCompletion(
        messages: List<ChatTurnInput>,
        templateMode: String,
        temp: Float,
        topP: Float,
        topK: Int,
        minP: Float,
        repeatPenalty: Float,
        repeatLastN: Int,
        maxTokens: Int,
        stopSequences: List<String>,
        onToken: (String) -> Unit
    ): NativeGenerationResult = withContext(Dispatchers.IO) {
        if (!LlamaNative.ensureLoaded(appContext)) {
            return@withContext NativeGenerationResult(
                success = false,
                finishReason = "error",
                promptTokens = 0,
                generatedTokens = 0,
                promptEvalMs = 0L,
                generationMs = 0L,
                error = LlamaNative.loadError ?: "Native engine unavailable"
            )
        }
        val roles = messages.map { it.role }.toTypedArray()
        val contents = messages.map { it.content }.toTypedArray()
        val listener = object : TokenStreamListener {
            override fun onToken(piece: String) {
                onToken(piece)
            }
        }
        val res = LlamaNative.nativeGenerateChatCompletion(
            roles = roles,
            contents = contents,
            templateMode = templateMode,
            temp = temp,
            topP = topP,
            topK = topK,
            minP = minP,
            repeatPenalty = repeatPenalty,
            repeatLastN = repeatLastN,
            maxTokens = maxTokens,
            stopSequences = stopSequences.toTypedArray(),
            listener = listener
        )
        val ok = res.getOrNull(0) == "OK"
        NativeGenerationResult(
            success = ok,
            finishReason = res.getOrNull(1) ?: "error",
            promptTokens = res.getOrNull(2)?.toIntOrNull() ?: 0,
            generatedTokens = res.getOrNull(3)?.toIntOrNull() ?: 0,
            promptEvalMs = res.getOrNull(4)?.toLongOrNull() ?: 0L,
            generationMs = res.getOrNull(5)?.toLongOrNull() ?: 0L,
            error = res.getOrNull(6).orEmpty()
        )
    }

    suspend fun loadEmbeddingModel(
        path: String,
        nCtx: Int,
        nThreads: Int,
        poolingType: LlamaPoolingType,
        loadMode: LlamaLoadMode
    ): NativeEmbeddingLoadResult = withContext(Dispatchers.IO) {
        if (!LlamaNative.ensureLoaded(appContext)) {
            return@withContext NativeEmbeddingLoadResult(
                success = false,
                error = LlamaNative.loadError ?: "Native engine unavailable"
            )
        }
        val res = if (path.startsWith("content://", ignoreCase = true)) {
            val pfd = runCatching {
                appContext.contentResolver.openFileDescriptor(Uri.parse(path), "r")
            }.getOrNull()
                ?: return@withContext NativeEmbeddingLoadResult(
                    success = false,
                    error = "Cannot open embedding model pointer ($path). Re-import the GGUF file if access expired."
                )
            pfd.use { descriptor ->
                LlamaNative.nativeLoadEmbeddingModelFd(
                    fd = descriptor.fd,
                    displayPath = path,
                    nCtx = nCtx,
                    nThreads = nThreads,
                    poolingType = poolingType.nativeCode,
                    loadMode = loadMode.nativeCode
                )
            }
        } else {
            LlamaNative.nativeLoadEmbeddingModel(
                path = path,
                nCtx = nCtx,
                nThreads = nThreads,
                poolingType = poolingType.nativeCode,
                loadMode = loadMode.nativeCode
            )
        }
        if (res.getOrNull(0) != "OK") {
            return@withContext NativeEmbeddingLoadResult(
                success = false,
                error = res.getOrNull(1) ?: "Failed to load embedding model"
            )
        }
        NativeEmbeddingLoadResult(
            success = true,
            dimensions = res.getOrNull(1)?.toIntOrNull() ?: 0,
            poolingType = LlamaPoolingType.fromNative(res.getOrNull(2)?.toIntOrNull() ?: -1),
            nCtxTrain = res.getOrNull(3)?.toIntOrNull() ?: 0,
            nCtxActual = res.getOrNull(4)?.toIntOrNull() ?: nCtx,
            modelSizeBytes = res.getOrNull(5)?.toLongOrNull() ?: 0L,
            encoderOnly = res.getOrNull(6) == "true"
        )
    }

    suspend fun computeEmbedding(
        text: String,
        normalizeMode: EmbeddingNormalizeMode
    ): NativeEmbeddingVectorResult = withContext(Dispatchers.IO) {
        if (!LlamaNative.ensureLoaded(appContext)) {
            return@withContext NativeEmbeddingVectorResult(
                success = false,
                error = LlamaNative.loadError ?: "Native engine unavailable"
            )
        }
        val vec = LlamaNative.nativeComputeEmbedding(text, normalizeMode.nativeCode)
            ?: return@withContext NativeEmbeddingVectorResult(
                success = false,
                error = "Embedding computation failed or no embedding model is loaded"
            )
        val stats = LlamaNative.nativeGetLastEmbeddingStats()
        NativeEmbeddingVectorResult(
            success = true,
            vector = vec,
            tokenCount = stats.getOrNull(0) ?: 0L,
            durationMs = stats.getOrNull(1) ?: 0L
        )
    }

    suspend fun unloadEmbeddingModel() = withContext(Dispatchers.IO) {
        if (LlamaNative.ensureLoaded(appContext)) {
            LlamaNative.nativeUnloadEmbeddingModel()
        }
    }
}
