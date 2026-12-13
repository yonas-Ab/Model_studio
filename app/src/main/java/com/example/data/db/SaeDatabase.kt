package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ModelEntity::class,
        LoraAdapterEntity::class,
        ModelConfigPresetEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        DownloadRecordEntity::class,
        ServerLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class SaeDatabase : RoomDatabase() {
    abstract fun modelDao(): ModelDao
    abstract fun loraDao(): LoraDao
    abstract fun presetDao(): PresetDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun downloadDao(): DownloadDao
    abstract fun serverLogDao(): ServerLogDao

    companion object {
        @Volatile
        private var INSTANCE: SaeDatabase? = null

        fun getInstance(context: Context): SaeDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SaeDatabase::class.java,
                    "sae_model_studio.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
