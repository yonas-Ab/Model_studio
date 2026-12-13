package com.example.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.sae.llama.EmbeddingNormalizeMode
import com.sae.llama.LlamaFlashAttnMode
import com.sae.llama.LlamaLoadMode
import com.sae.llama.LlamaPoolingType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.saePrefsDataStore by preferencesDataStore(name = "sae_runtime_prefs")

enum class PerformancePreset(
    val label: String,
    val description: String,
    val threads: Int,
    val contextSize: Int,
    val batchSize: Int,
    val ubatchSize: Int
) {
    SAFE_GO(
        label = "Safe Go (4GB Guard)",
        description = "Ultra-conservative 1024 ctx, 2 A75 threads, 128 batch for tight RAM",
        threads = 2,
        contextSize = 1024,
        batchSize = 128,
        ubatchSize = 128
    ),
    BALANCED_T606(
        label = "Balanced T606 (Default)",
        description = "Tuned for Unisoc T606: 2048 ctx, 2 performance threads, 256 batch, mmap",
        threads = 2,
        contextSize = 2048,
        batchSize = 256,
        ubatchSize = 256
    ),
    MAX_THROUGHPUT(
        label = "High Throughput",
        description = "4 threads (2xA75 + 2xA55), 2048 ctx, 512 batch; higher heat/RAM",
        threads = 4,
        contextSize = 2048,
        batchSize = 512,
        ubatchSize = 256
    )
}

data class RuntimePreferences(
    val threads: Int = 2,
    val contextSize: Int = 2048,
    val batchSize: Int = 256,
    val ubatchSize: Int = 256,
    val loadMode: LlamaLoadMode = LlamaLoadMode.MMAP,
    val flashAttn: LlamaFlashAttnMode = LlamaFlashAttnMode.AUTO,
    val preset: PerformancePreset = PerformancePreset.BALANCED_T606,
    val lowMemGuardEnabled: Boolean = true,
    val autoUnloadEmbedding: Boolean = true,
    val foregroundServiceEnabled: Boolean = true,
    val embeddingPooling: LlamaPoolingType = LlamaPoolingType.UNSPECIFIED,
    val embeddingNormalize: EmbeddingNormalizeMode = EmbeddingNormalizeMode.L2,
    val serverPort: Int = 1515,
    val lanAccessEnabled: Boolean = false,
    val apiAuthEnabled: Boolean = true,
    val lastChatModelId: String? = null,
    val lastEmbeddingModelId: String? = null,
    val defaultSystemPrompt: String = "You are a helpful, accurate, and concise local AI assistant."
)

class AppPreferencesStore(private val context: Context) {

    private object Keys {
        val THREADS = intPreferencesKey("threads")
        val CONTEXT_SIZE = intPreferencesKey("context_size")
        val BATCH_SIZE = intPreferencesKey("batch_size")
        val UBATCH_SIZE = intPreferencesKey("ubatch_size")
        val LOAD_MODE = intPreferencesKey("load_mode")
        val FLASH_ATTN = intPreferencesKey("flash_attn")
        val PRESET = stringPreferencesKey("preset")
        val LOW_MEM_GUARD = booleanPreferencesKey("low_mem_guard")
        val AUTO_UNLOAD_EMBD = booleanPreferencesKey("auto_unload_embd")
        val FOREGROUND_SERVICE = booleanPreferencesKey("foreground_service")
        val EMB_POOLING = intPreferencesKey("emb_pooling")
        val EMB_NORMALIZE = intPreferencesKey("emb_normalize")
        val SERVER_PORT = intPreferencesKey("server_port")
        val LAN_ACCESS = booleanPreferencesKey("lan_access")
        val API_AUTH = booleanPreferencesKey("api_auth")
        val LAST_CHAT_MODEL = stringPreferencesKey("last_chat_model")
        val LAST_EMB_MODEL = stringPreferencesKey("last_emb_model")
        val DEFAULT_SYS_PROMPT = stringPreferencesKey("default_sys_prompt")
    }

    val preferences: Flow<RuntimePreferences> = context.saePrefsDataStore.data.map { p ->
        val presetName = p[Keys.PRESET] ?: PerformancePreset.BALANCED_T606.name
        val preset = PerformancePreset.entries.firstOrNull { it.name == presetName }
            ?: PerformancePreset.BALANCED_T606
        RuntimePreferences(
            threads = p[Keys.THREADS] ?: 2,
            contextSize = p[Keys.CONTEXT_SIZE] ?: 2048,
            batchSize = p[Keys.BATCH_SIZE] ?: 256,
            ubatchSize = p[Keys.UBATCH_SIZE] ?: 256,
            loadMode = LlamaLoadMode.entries.firstOrNull { it.nativeCode == (p[Keys.LOAD_MODE] ?: 1) }
                ?: LlamaLoadMode.MMAP,
            flashAttn = LlamaFlashAttnMode.entries.firstOrNull { it.nativeCode == (p[Keys.FLASH_ATTN] ?: -1) }
                ?: LlamaFlashAttnMode.AUTO,
            preset = preset,
            lowMemGuardEnabled = p[Keys.LOW_MEM_GUARD] ?: true,
            autoUnloadEmbedding = p[Keys.AUTO_UNLOAD_EMBD] ?: true,
            foregroundServiceEnabled = p[Keys.FOREGROUND_SERVICE] ?: true,
            embeddingPooling = LlamaPoolingType.fromNative(p[Keys.EMB_POOLING] ?: -1),
            embeddingNormalize = EmbeddingNormalizeMode.entries.firstOrNull {
                it.nativeCode == (p[Keys.EMB_NORMALIZE] ?: 2)
            } ?: EmbeddingNormalizeMode.L2,
            serverPort = p[Keys.SERVER_PORT] ?: 1515,
            lanAccessEnabled = p[Keys.LAN_ACCESS] ?: false,
            apiAuthEnabled = p[Keys.API_AUTH] ?: true,
            lastChatModelId = p[Keys.LAST_CHAT_MODEL],
            lastEmbeddingModelId = p[Keys.LAST_EMB_MODEL],
            defaultSystemPrompt = p[Keys.DEFAULT_SYS_PROMPT]
                ?: "You are a helpful, accurate, and concise local AI assistant."
        )
    }

    suspend fun current(): RuntimePreferences = preferences.first()

    suspend fun applyPreset(preset: PerformancePreset, maxSafeCores: Int) {
        context.saePrefsDataStore.edit { p ->
            p[Keys.PRESET] = preset.name
            p[Keys.THREADS] = preset.threads.coerceAtMost(maxSafeCores.coerceAtLeast(1))
            p[Keys.CONTEXT_SIZE] = preset.contextSize
            p[Keys.BATCH_SIZE] = preset.batchSize
            p[Keys.UBATCH_SIZE] = preset.ubatchSize
        }
    }

    suspend fun updateEngineTuning(
        threads: Int,
        contextSize: Int,
        batchSize: Int,
        ubatchSize: Int,
        loadMode: LlamaLoadMode,
        flashAttn: LlamaFlashAttnMode
    ) {
        context.saePrefsDataStore.edit { p ->
            p[Keys.THREADS] = threads.coerceIn(1, 8)
            p[Keys.CONTEXT_SIZE] = contextSize.coerceIn(256, 16384)
            p[Keys.BATCH_SIZE] = batchSize.coerceIn(32, 1024)
            p[Keys.UBATCH_SIZE] = ubatchSize.coerceIn(32, batchSize.coerceIn(32, 1024))
            p[Keys.LOAD_MODE] = loadMode.nativeCode
            p[Keys.FLASH_ATTN] = flashAttn.nativeCode
        }
    }

    suspend fun updateGuards(
        lowMemGuard: Boolean,
        autoUnloadEmbedding: Boolean,
        foregroundService: Boolean
    ) {
        context.saePrefsDataStore.edit { p ->
            p[Keys.LOW_MEM_GUARD] = lowMemGuard
            p[Keys.AUTO_UNLOAD_EMBD] = autoUnloadEmbedding
            p[Keys.FOREGROUND_SERVICE] = foregroundService
        }
    }

    suspend fun updateEmbeddingOptions(
        pooling: LlamaPoolingType,
        normalize: EmbeddingNormalizeMode
    ) {
        context.saePrefsDataStore.edit { p ->
            p[Keys.EMB_POOLING] = pooling.nativeCode
            p[Keys.EMB_NORMALIZE] = normalize.nativeCode
        }
    }

    suspend fun updateServerConfig(
        port: Int,
        lanAccess: Boolean,
        authEnabled: Boolean
    ) {
        context.saePrefsDataStore.edit { p ->
            p[Keys.SERVER_PORT] = port.coerceIn(1024, 65535)
            p[Keys.LAN_ACCESS] = lanAccess
            p[Keys.API_AUTH] = authEnabled
        }
    }

    suspend fun setLastChatModelId(id: String?) {
        context.saePrefsDataStore.edit { p ->
            if (id == null) p.remove(Keys.LAST_CHAT_MODEL) else p[Keys.LAST_CHAT_MODEL] = id
        }
    }

    suspend fun setLastEmbeddingModelId(id: String?) {
        context.saePrefsDataStore.edit { p ->
            if (id == null) p.remove(Keys.LAST_EMB_MODEL) else p[Keys.LAST_EMB_MODEL] = id
        }
    }

    suspend fun setDefaultSystemPrompt(prompt: String) {
        context.saePrefsDataStore.edit { p ->
            p[Keys.DEFAULT_SYS_PROMPT] = prompt
        }
    }
}
