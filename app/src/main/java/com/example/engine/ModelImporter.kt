package com.example.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import com.example.data.db.LoraAdapterEntity
import com.example.data.db.ModelEntity
import com.example.data.db.SaeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.util.UUID

sealed class ImportResult {
    data class ModelImported(val model: ModelEntity) : ImportResult()
    data class LoraImported(val adapter: LoraAdapterEntity) : ImportResult()
    data class Failed(val reason: String) : ImportResult()
}

class ModelImporter(
    private val context: Context,
    private val repository: SaeRepository
) {
    suspend fun importGgufFromUri(
        uri: Uri,
        forceAsLora: Boolean = false,
        forceAsEmbedding: Boolean? = null,
        onProgress: (Float) -> Unit = {}
    ): ImportResult = withContext(Dispatchers.IO) {
        onProgress(0.15f)

        // Request persistent read access so the pointer remains valid across app restarts/reboots.
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }

        val (displayName, reportedSize) = queryUriMeta(uri)
        val fallbackName = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null }
        val rawName = displayName ?: fallbackName ?: "model_${System.currentTimeMillis()}.gguf"
        val safeFileName = sanitizeFileName(rawName)

        if (displayName != null && !safeFileName.endsWith(".gguf", ignoreCase = true)) {
            return@withContext ImportResult.Failed("Only GGUF files (.gguf) are supported in this release.")
        }

        // Verify the document provider supplies a seekable local file descriptor for zero-copy mmap.
        val fdSizeBytes = try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val seekSize = runCatching {
                    val end = Os.lseek(pfd.fileDescriptor, 0L, OsConstants.SEEK_END)
                    Os.lseek(pfd.fileDescriptor, 0L, OsConstants.SEEK_SET)
                    end
                }.getOrElse { -1L }
                when {
                    seekSize >= 24L -> seekSize
                    pfd.statSize >= 24L -> pfd.statSize
                    seekSize == -1L -> return@withContext ImportResult.Failed(
                        "Selected file is not directly seekable (cloud/virtual stream). Download it to device storage first."
                    )
                    else -> seekSize
                }
            } ?: return@withContext ImportResult.Failed("Unable to open selected document descriptor.")
        } catch (t: Throwable) {
            return@withContext ImportResult.Failed("Pointer access failed: ${t.message ?: "permission error"}")
        }

        val resolvedSize = when {
            fdSizeBytes > 0L -> fdSizeBytes
            reportedSize > 0L -> reportedSize
            else -> 0L
        }

        onProgress(0.55f)

        val inspection = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                GgufMetadataParser.inspectStream(
                    input = BufferedInputStream(input, 65536),
                    fileName = safeFileName,
                    fileSizeBytes = resolvedSize
                )
            } ?: return@withContext ImportResult.Failed("Unable to open selected document stream.")
        } catch (t: Throwable) {
            return@withContext ImportResult.Failed("Failed to read GGUF metadata: ${t.message ?: "I/O error"}")
        }

        if (!inspection.isValidGguf) {
            return@withContext ImportResult.Failed("Invalid or incomplete GGUF file: ${inspection.error}")
        }

        onProgress(0.85f)
        val pointerPath = uri.toString()

        if (forceAsLora || inspection.isLoraAdapter) {
            val models = repository.getAllModelsOnce()
            val matchingBase = models.firstOrNull {
                !it.isEmbedding &&
                    inspection.architecture != "unknown" &&
                    it.architecture.equals(inspection.architecture, ignoreCase = true)
            }
            val existingLora = repository.getAllLorasOnce().firstOrNull { it.filePath == pointerPath }
            val adapter = LoraAdapterEntity(
                id = existingLora?.id ?: UUID.randomUUID().toString(),
                name = inspection.modelName,
                fileName = safeFileName,
                filePath = pointerPath,
                sizeBytes = resolvedSize,
                architecture = inspection.architecture,
                adapterType = inspection.adapterType.ifBlank { "lora" },
                associatedBaseModelId = existingLora?.associatedBaseModelId ?: matchingBase?.id,
                enabled = existingLora?.enabled ?: false,
                scale = existingLora?.scale ?: 1.0f,
                isCompatibleFormat = inspection.isLoraAdapter || inspection.adapterType.equals("lora", true),
                compatibilityNote = if (inspection.isLoraAdapter) {
                    "Linked GGUF LoRA (${inspection.architecture}). Verified on base model load."
                } else {
                    "Linked as LoRA; verify base model architecture compatibility."
                }
            )
            repository.upsertLora(adapter)
            onProgress(1.0f)
            return@withContext ImportResult.LoraImported(adapter)
        }

        val isEmb = forceAsEmbedding ?: inspection.isLikelyEmbedding
        val existingModel = repository.getAllModelsOnce().firstOrNull { it.filePath == pointerPath }
        val category = existingModel?.category ?: if (isEmb) "Embedding" else "General"
        val model = ModelEntity(
            id = existingModel?.id ?: UUID.randomUUID().toString(),
            name = inspection.modelName,
            fileName = safeFileName,
            filePath = pointerPath,
            sizeBytes = resolvedSize,
            category = category,
            isEmbedding = isEmb,
            architecture = inspection.architecture,
            quantization = inspection.quantization,
            contextLength = inspection.contextLength,
            embeddingLength = inspection.embeddingLength,
            parameterCountLabel = inspection.parameterCountLabel,
            chatTemplatePresent = inspection.hasChatTemplate,
            chatTemplatePreview = inspection.chatTemplatePreview,
            status = "READY",
            sourceType = "SAF_POINTER",
            lastUsedAt = existingModel?.lastUsedAt ?: 0L
        )
        repository.upsertModel(model)
        onProgress(1.0f)
        ImportResult.ModelImported(model)
    }

    private fun queryUriMeta(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun sanitizeFileName(raw: String): String {
        return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }
}
