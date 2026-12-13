package com.example.data.db

import kotlinx.coroutines.flow.Flow
import java.io.File

class SaeRepository(private val db: SaeDatabase) {
    private val modelDao = db.modelDao()
    private val loraDao = db.loraDao()
    private val presetDao = db.presetDao()
    private val conversationDao = db.conversationDao()
    private val messageDao = db.messageDao()
    private val downloadDao = db.downloadDao()
    private val serverLogDao = db.serverLogDao()

    val allModels: Flow<List<ModelEntity>> = modelDao.observeAllModels()
    val chatModels: Flow<List<ModelEntity>> = modelDao.observeChatModels()
    val embeddingModels: Flow<List<ModelEntity>> = modelDao.observeEmbeddingModels()
    val allLoras: Flow<List<LoraAdapterEntity>> = loraDao.observeAll()
    val allPresets: Flow<List<ModelConfigPresetEntity>> = presetDao.observeAll()
    val conversations: Flow<List<ConversationEntity>> = conversationDao.observeAll()
    val downloads: Flow<List<DownloadRecordEntity>> = downloadDao.observeAll()
    val serverLogs: Flow<List<ServerLogEntity>> = serverLogDao.observeRecent()

    suspend fun verifyModelFilesOnDisk() {
        val models = modelDao.getAllOnce()
        for (model in models) {
            val exists = File(model.filePath).let { it.exists() && it.length() > 0L }
            val desiredStatus = if (exists) "READY" else "MISSING_FILE"
            if (model.status != desiredStatus && model.status != "INVALID") {
                modelDao.updateStatus(model.id, desiredStatus)
            }
        }
    }

    suspend fun getAllModelsOnce(): List<ModelEntity> = modelDao.getAllOnce()
    suspend fun getModelById(id: String): ModelEntity? = modelDao.getById(id)
    suspend fun upsertModel(model: ModelEntity) = modelDao.upsert(model)
    suspend fun updateModelMetadata(id: String, name: String, category: String, isEmbedding: Boolean) =
        modelDao.updateMetadata(id, name, category, isEmbedding)

    suspend fun markModelUsed(id: String) = modelDao.markUsed(id)

    suspend fun deleteModelAndFile(model: ModelEntity) {
        runCatching { File(model.filePath).delete() }
        modelDao.deleteById(model.id)
    }

    suspend fun getAllLorasOnce(): List<LoraAdapterEntity> = loraDao.getAllOnce()
    suspend fun upsertLora(adapter: LoraAdapterEntity) = loraDao.upsert(adapter)
    suspend fun setLoraEnabled(id: String, enabled: Boolean) = loraDao.setEnabled(id, enabled)
    suspend fun setLoraScale(id: String, scale: Float) = loraDao.setScale(id, scale)
    suspend fun setLoraAssociatedModel(id: String, modelId: String?) = loraDao.setAssociatedModel(id, modelId)

    suspend fun deleteLoraAndFile(adapter: LoraAdapterEntity) {
        runCatching { File(adapter.filePath).delete() }
        loraDao.deleteById(adapter.id)
    }

    suspend fun upsertPreset(preset: ModelConfigPresetEntity) = presetDao.upsert(preset)
    suspend fun deletePreset(id: String) = presetDao.deleteById(id)

    suspend fun getConversation(id: String): ConversationEntity? = conversationDao.getById(id)
    suspend fun upsertConversation(conversation: ConversationEntity) = conversationDao.upsert(conversation)
    suspend fun renameConversation(id: String, title: String) = conversationDao.rename(id, title)
    suspend fun deleteConversation(id: String) = conversationDao.deleteById(id)

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        messageDao.observeForConversation(conversationId)

    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity> =
        messageDao.getForConversationOnce(conversationId)

    suspend fun upsertMessage(message: MessageEntity) = messageDao.upsert(message)
    suspend fun deleteMessage(id: String) = messageDao.deleteById(id)
    suspend fun deleteMessagesFrom(conversationId: String, fromCreatedAt: Long) =
        messageDao.deleteFromTimestamp(conversationId, fromCreatedAt)

    suspend fun getDownloadById(id: String): DownloadRecordEntity? = downloadDao.getById(id)
    suspend fun getAllDownloadsOnce(): List<DownloadRecordEntity> = downloadDao.getAllOnce()
    suspend fun upsertDownload(record: DownloadRecordEntity) = downloadDao.upsert(record)
    suspend fun deleteDownload(id: String) = downloadDao.deleteById(id)

    suspend fun logServerEvent(
        method: String,
        path: String,
        statusCode: Int,
        durationMs: Long,
        isError: Boolean,
        summary: String
    ) {
        serverLogDao.insert(
            ServerLogEntity(
                method = method,
                path = path,
                statusCode = statusCode,
                durationMs = durationMs,
                isError = isError,
                summary = summary
            )
        )
        serverLogDao.trimOldLogs()
    }

    suspend fun clearServerLogs() = serverLogDao.clearAll()
}
