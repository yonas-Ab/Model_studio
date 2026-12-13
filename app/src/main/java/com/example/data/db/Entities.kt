package com.example.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "models")
data class ModelEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val category: String = "General",
    val isEmbedding: Boolean = false,
    val architecture: String = "unknown",
    val quantization: String = "unknown",
    val contextLength: Int = 0,
    val embeddingLength: Int = 0,
    val parameterCountLabel: String = "",
    val chatTemplatePresent: Boolean = false,
    val chatTemplatePreview: String = "",
    val status: String = "READY",
    val sourceType: String = "SAF_IMPORT",
    val sourceUrl: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long = 0L
)

@Entity(tableName = "lora_adapters")
data class LoraAdapterEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val architecture: String = "unknown",
    val adapterType: String = "unknown",
    val associatedBaseModelId: String? = null,
    val enabled: Boolean = false,
    val scale: Float = 1.0f,
    val compatibilityNote: String = "",
    val isCompatibleFormat: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "model_presets")
data class ModelConfigPresetEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val baseModelId: String,
    val loraConfigJson: String,
    val contextSize: Int = 2048,
    val threads: Int = 2,
    val batchSize: Int = 256,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f,
    val templateMode: String = "auto",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val modelId: String? = null,
    val systemPrompt: String = "You are a helpful, concise local AI assistant.",
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1.1f,
    val maxTokens: Int = 512,
    val templateMode: String = "auto",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("conversationId")]
)
data class MessageEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val conversationId: String,
    val role: String,
    val content: String,
    val promptTokens: Int = 0,
    val generatedTokens: Int = 0,
    val promptSpeedTps: Double = 0.0,
    val generationSpeedTps: Double = 0.0,
    val finishReason: String = "",
    val modelNameUsed: String = "",
    val adapterSummary: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "downloads")
data class DownloadRecordEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String,
    val fileName: String,
    val partFilePath: String,
    val destFilePath: String,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
    val status: String = "QUEUED",
    val category: String = "General",
    val isEmbedding: Boolean = false,
    val errorMessage: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "server_logs")
data class ServerLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val method: String,
    val path: String,
    val statusCode: Int,
    val durationMs: Long,
    val isError: Boolean,
    val summary: String
)
