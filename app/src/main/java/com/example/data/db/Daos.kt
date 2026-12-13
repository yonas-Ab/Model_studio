package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ModelDao {
    @Query("SELECT * FROM models ORDER BY lastUsedAt DESC, createdAt DESC")
    fun observeAllModels(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models WHERE isEmbedding = 0 ORDER BY lastUsedAt DESC, createdAt DESC")
    fun observeChatModels(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models WHERE isEmbedding = 1 ORDER BY lastUsedAt DESC, createdAt DESC")
    fun observeEmbeddingModels(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models")
    suspend fun getAllOnce(): List<ModelEntity>

    @Query("SELECT * FROM models WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: ModelEntity)

    @Query("UPDATE models SET name = :name, category = :category, isEmbedding = :isEmbedding WHERE id = :id")
    suspend fun updateMetadata(id: String, name: String, category: String, isEmbedding: Boolean)

    @Query("UPDATE models SET lastUsedAt = :ts WHERE id = :id")
    suspend fun markUsed(id: String, ts: Long = System.currentTimeMillis())

    @Query("UPDATE models SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    @Query("DELETE FROM models WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface LoraDao {
    @Query("SELECT * FROM lora_adapters ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<LoraAdapterEntity>>

    @Query("SELECT * FROM lora_adapters")
    suspend fun getAllOnce(): List<LoraAdapterEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(adapter: LoraAdapterEntity)

    @Query("UPDATE lora_adapters SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE lora_adapters SET scale = :scale WHERE id = :id")
    suspend fun setScale(id: String, scale: Float)

    @Query("UPDATE lora_adapters SET associatedBaseModelId = :modelId WHERE id = :id")
    suspend fun setAssociatedModel(id: String, modelId: String?)

    @Query("DELETE FROM lora_adapters WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface PresetDao {
    @Query("SELECT * FROM model_presets ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ModelConfigPresetEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(preset: ModelConfigPresetEntity)

    @Query("DELETE FROM model_presets WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(conversation: ConversationEntity)

    @Update
    suspend fun update(conversation: ConversationEntity)

    @Query("UPDATE conversations SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun rename(id: String, title: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    fun observeForConversation(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    suspend fun getForConversationOnce(conversationId: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: MessageEntity)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId AND createdAt >= :fromCreatedAt")
    suspend fun deleteFromTimestamp(conversationId: String, fromCreatedAt: Long)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<DownloadRecordEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadRecordEntity?

    @Query("SELECT * FROM downloads")
    suspend fun getAllOnce(): List<DownloadRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: DownloadRecordEntity)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ServerLogDao {
    @Query("SELECT * FROM server_logs ORDER BY id DESC LIMIT 200")
    fun observeRecent(): Flow<List<ServerLogEntity>>

    @Insert
    suspend fun insert(log: ServerLogEntity)

    @Query("DELETE FROM server_logs")
    suspend fun clearAll()

    @Query("DELETE FROM server_logs WHERE id NOT IN (SELECT id FROM server_logs ORDER BY id DESC LIMIT 200)")
    suspend fun trimOldLogs()
}
