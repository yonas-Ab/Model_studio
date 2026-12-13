package com.example.engine

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.data.db.LoraAdapterEntity
import com.example.data.db.ModelEntity
import com.example.data.db.SaeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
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
    val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }
    val lorasDir: File = File(context.filesDir, "loras").apply { mkdirs() }

    suspend fun importGgufFromUri(
        uri: Uri,
        forceAsLora: Boolean = false,
        forceAsEmbedding: Boolean? = null,
        onProgress: (Float) -> Unit = {}
    ): ImportResult = withContext(Dispatchers.IO) {
        val (displayName, reportedSize) = queryUriMeta(uri)
        val safeFileName = sanitizeFileName(displayName ?: "model_${System.currentTimeMillis()}.gguf")

        if (!safeFileName.endsWith(".gguf", ignoreCase = true)) {
            return@withContext ImportResult.Failed("Only GGUF files (.gguf) are supported in this release.")
        }

        val availBytes = StatFs(context.filesDir.absolutePath).availableBytes
        val safetyBuffer = 64L * 1024L * 1024L
        if (reportedSize > 0L && availBytes < reportedSize + safetyBuffer) {
            return@withContext ImportResult.Failed(
                "Insufficient storage: need ${DeviceResourceMonitor.formatBytes(reportedSize + safetyBuffer)}, " +
                    "only ${DeviceResourceMonitor.formatBytes(availBytes)} available."
            )
        }

        val targetDir = if (forceAsLora) lorasDir else modelsDir
        val uniqueName = "${UUID.randomUUID().toString().take(8)}_$safeFileName"
        val destFile = File(targetDir, uniqueName)

        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (reportedSize > 0L) {
                            onProgress((copied.toFloat() / reportedSize.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    output.flush()
                }
            } ?: return@withContext ImportResult.Failed("Unable to open selected document stream.")
        } catch (t: Throwable) {
            destFile.delete()
            return@withContext ImportResult.Failed("Import failed: ${t.message ?: "I/O error"}")
        }

        val inspection = GgufMetadataParser.inspectFile(destFile)
        if (!inspection.isValidGguf) {
            destFile.delete()
            return@withContext ImportResult.Failed("Invalid or incomplete GGUF file: ${inspection.error}")
        }

        // If user picked a LoRA from the model screen or vice versa, route intelligently
        if (forceAsLora || inspection.isLoraAdapter) {
            val finalFile = if (destFile.parentFile != lorasDir) {
                val moved = File(lorasDir, destFile.name)
                if (destFile.renameTo(moved)) moved else destFile
            } else {
                destFile
            }
            val models = repository.getAllModelsOnce()
            val matchingBase = models.firstOrNull {
                !it.isEmbedding &&
                    inspection.architecture != "unknown" &&
                    it.architecture.equals(inspection.architecture, ignoreCase = true)
            }
            val adapter = LoraAdapterEntity(
                name = inspection.modelName,
                fileName = safeFileName,
                filePath = finalFile.absolutePath,
                sizeBytes = finalFile.length(),
                architecture = inspection.architecture,
                adapterType = inspection.adapterType.ifBlank { "lora" },
                associatedBaseModelId = matchingBase?.id,
                enabled = false,
                scale = 1.0f,
                isCompatibleFormat = inspection.isLoraAdapter || inspection.adapterType.equals("lora", true),
                compatibilityNote = if (inspection.isLoraAdapter) {
                    "GGUF LoRA adapter (${inspection.architecture}). Verified on base model load."
                } else {
                    "GGUF imported as LoRA; verify base model architecture compatibility."
                }
            )
            repository.upsertLora(adapter)
            return@withContext ImportResult.LoraImported(adapter)
        }

        val isEmb = forceAsEmbedding ?: inspection.isLikelyEmbedding
        val category = if (isEmb) "Embedding" else "General"
        val model = ModelEntity(
            name = inspection.modelName,
            fileName = safeFileName,
            filePath = destFile.absolutePath,
            sizeBytes = destFile.length(),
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
            sourceType = "SAF_IMPORT"
        )
        repository.upsertModel(model)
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
