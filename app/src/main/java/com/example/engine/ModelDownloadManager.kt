package com.example.engine

import android.content.Context
import android.os.StatFs
import com.example.data.db.DownloadRecordEntity
import com.example.data.db.ModelEntity
import com.example.data.db.SaeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class HuggingFaceFileItem(
    val path: String,
    val sizeBytes: Long,
    val downloadUrl: String
)

class ModelDownloadManager(
    private val context: Context,
    private val repository: SaeRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val json = Json { ignoreUnknownKeys = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }
    private val partsDir: File = File(context.filesDir, "downloads_part").apply { mkdirs() }

    fun extractHuggingFaceRepoId(urlOrRepo: String): String? {
        val trimmed = urlOrRepo.trim().removeSuffix("/")
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            val parts = trimmed.split("/")
            return if (parts.size == 2 && parts.all { it.isNotBlank() }) trimmed else null
        }
        val hfPrefix = "https://huggingface.co/"
        if (!trimmed.startsWith(hfPrefix, ignoreCase = true)) return null
        val rest = trimmed.substring(hfPrefix.length)
        if (rest.contains("/resolve/") || rest.contains("/blob/")) return null
        val parts = rest.split("/").filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[0]}/${parts[1]}" else null
    }

    fun normalizeDirectUrl(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.contains("huggingface.co/") && trimmed.contains("/blob/")) {
            trimmed.replace("/blob/", "/resolve/")
        } else {
            trimmed
        }
    }

    suspend fun listHuggingFaceGgufFiles(repoId: String): Result<List<HuggingFaceFileItem>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val apiUrl = "https://huggingface.co/api/models/$repoId/tree/main?recursive=true"
                val req = Request.Builder().url(apiUrl).get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("Hugging Face API HTTP ${resp.code}: verify public repository '$repoId'")
                    }
                    val body = resp.body?.string().orEmpty()
                    val arr = json.parseToJsonElement(body).jsonArray
                    arr.mapNotNull { elem ->
                        val obj = elem.jsonObject
                        val type = obj["type"]?.jsonPrimitive?.content ?: ""
                        val path = obj["path"]?.jsonPrimitive?.content ?: ""
                        val size = obj["size"]?.jsonPrimitive?.longOrNull ?: -1L
                        if (type == "file" && path.endsWith(".gguf", ignoreCase = true)) {
                            HuggingFaceFileItem(
                                path = path,
                                sizeBytes = size,
                                downloadUrl = "https://huggingface.co/$repoId/resolve/main/$path?download=true"
                            )
                        } else {
                            null
                        }
                    }.sortedBy { it.sizeBytes }
                }
            }
        }

    suspend fun enqueueDownload(
        url: String,
        title: String? = null,
        category: String = "General",
        isEmbedding: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        val normalizedUrl = normalizeDirectUrl(url)
        val rawName = normalizedUrl.substringBefore("?").substringAfterLast("/").ifBlank {
            "model_${System.currentTimeMillis()}.gguf"
        }
        val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val id = UUID.randomUUID().toString()
        val partFile = File(partsDir, "$id.part")
        val destFile = File(modelsDir, "${id.take(8)}_$safeName")

        val record = DownloadRecordEntity(
            id = id,
            title = title ?: safeName.removeSuffix(".gguf"),
            url = normalizedUrl,
            fileName = safeName,
            partFilePath = partFile.absolutePath,
            destFilePath = destFile.absolutePath,
            status = "QUEUED",
            category = if (isEmbedding) "Embedding" else category,
            isEmbedding = isEmbedding
        )
        repository.upsertDownload(record)
        startOrResume(id)
        Result.success(id)
    }

    fun startOrResume(downloadId: String) {
        if (activeJobs[downloadId]?.isActive == true) return
        val job = scope.launch {
            runDownload(downloadId)
        }
        activeJobs[downloadId] = job
    }

    fun pauseDownload(downloadId: String) {
        activeJobs[downloadId]?.cancel()
        activeJobs.remove(downloadId)
        scope.launch {
            val rec = repository.getDownloadById(downloadId) ?: return@launch
            if (rec.status == "DOWNLOADING" || rec.status == "QUEUED") {
                val partLen = File(rec.partFilePath).let { if (it.exists()) it.length() else rec.bytesDownloaded }
                repository.upsertDownload(
                    rec.copy(
                        bytesDownloaded = partLen,
                        status = "PAUSED",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun cancelDownload(downloadId: String) {
        activeJobs[downloadId]?.cancel()
        activeJobs.remove(downloadId)
        scope.launch {
            val rec = repository.getDownloadById(downloadId) ?: return@launch
            runCatching { File(rec.partFilePath).delete() }
            repository.upsertDownload(
                rec.copy(
                    status = "CANCELED",
                    bytesDownloaded = 0L,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun hasActiveDownloads(): Boolean = activeJobs.values.any { it.isActive }

    private suspend fun runDownload(downloadId: String) {
        val initial = repository.getDownloadById(downloadId) ?: return
        val partFile = File(initial.partFilePath)
        partFile.parentFile?.mkdirs()

        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        repository.upsertDownload(
            initial.copy(
                status = "DOWNLOADING",
                bytesDownloaded = existingBytes,
                errorMessage = "",
                updatedAt = System.currentTimeMillis()
            )
        )

        try {
            val reqBuilder = Request.Builder().url(initial.url).get()
            if (existingBytes > 0L) {
                reqBuilder.addHeader("Range", "bytes=$existingBytes-")
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 416 && existingBytes > 0L) {
                    // Already fully downloaded
                    finalizeDownload(initial, partFile)
                    return
                }
                if (!resp.isSuccessful) {
                    repository.upsertDownload(
                        initial.copy(
                            status = "FAILED",
                            errorMessage = "HTTP ${resp.code} ${resp.message}",
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    return
                }

                val isPartial = resp.code == 206
                val contentLen = resp.body?.contentLength() ?: -1L
                val totalBytes = when {
                    isPartial && contentLen > 0L -> existingBytes + contentLen
                    !isPartial && contentLen > 0L -> contentLen
                    else -> initial.totalBytes
                }

                val remainingBytes = if (totalBytes > 0L) (totalBytes - existingBytes).coerceAtLeast(0L) else -1L
                val availStorage = StatFs(context.filesDir.absolutePath).availableBytes
                val safetyBuffer = 64L * 1024L * 1024L
                if (remainingBytes > 0L && availStorage < remainingBytes + safetyBuffer) {
                    repository.upsertDownload(
                        initial.copy(
                            status = "FAILED",
                            totalBytes = totalBytes,
                            errorMessage = "Insufficient storage: need ${DeviceResourceMonitor.formatBytes(remainingBytes + safetyBuffer)}, free ${DeviceResourceMonitor.formatBytes(availStorage)}.",
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    return
                }

                val bodyStream = resp.body?.byteStream() ?: error("Empty response stream")
                val appendMode = isPartial && existingBytes > 0L
                var downloaded = if (appendMode) existingBytes else 0L

                repository.upsertDownload(
                    initial.copy(
                        status = "DOWNLOADING",
                        bytesDownloaded = downloaded,
                        totalBytes = totalBytes,
                        updatedAt = System.currentTimeMillis()
                    )
                )

                FileOutputStream(partFile, appendMode).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var lastDbUpdate = System.currentTimeMillis()
                    while (true) {
                        val n = bodyStream.read(buffer)
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastDbUpdate >= 450L) {
                            lastDbUpdate = now
                            repository.upsertDownload(
                                initial.copy(
                                    status = "DOWNLOADING",
                                    bytesDownloaded = downloaded,
                                    totalBytes = totalBytes,
                                    updatedAt = now
                                )
                            )
                        }
                    }
                    out.flush()
                }
            }

            finalizeDownload(initial, partFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val partLen = if (partFile.exists()) partFile.length() else existingBytes
            repository.upsertDownload(
                initial.copy(
                    status = "FAILED",
                    bytesDownloaded = partLen,
                    errorMessage = t.message ?: "Download error",
                    updatedAt = System.currentTimeMillis()
                )
            )
        } finally {
            activeJobs.remove(downloadId)
        }
    }

    private suspend fun finalizeDownload(record: DownloadRecordEntity, partFile: File) {
        val inspection = GgufMetadataParser.inspectFile(partFile)
        if (!inspection.isValidGguf) {
            partFile.delete()
            repository.upsertDownload(
                record.copy(
                    status = "FAILED",
                    bytesDownloaded = 0L,
                    errorMessage = "Downloaded file failed GGUF validation: ${inspection.error}",
                    updatedAt = System.currentTimeMillis()
                )
            )
            return
        }

        val destFile = File(record.destFilePath)
        destFile.parentFile?.mkdirs()
        if (!partFile.renameTo(destFile)) {
            partFile.copyTo(destFile, overwrite = true)
            partFile.delete()
        }

        val isEmb = record.isEmbedding || inspection.isLikelyEmbedding
        val model = ModelEntity(
            name = record.title.ifBlank { inspection.modelName },
            fileName = record.fileName,
            filePath = destFile.absolutePath,
            sizeBytes = destFile.length(),
            category = if (isEmb) "Embedding" else record.category,
            isEmbedding = isEmb,
            architecture = inspection.architecture,
            quantization = inspection.quantization,
            contextLength = inspection.contextLength,
            embeddingLength = inspection.embeddingLength,
            parameterCountLabel = inspection.parameterCountLabel,
            chatTemplatePresent = inspection.hasChatTemplate,
            chatTemplatePreview = inspection.chatTemplatePreview,
            status = "READY",
            sourceType = if (record.url.contains("huggingface.co", true)) "HUGGING_FACE" else "DIRECT_URL",
            sourceUrl = record.url
        )
        repository.upsertModel(model)
        repository.upsertDownload(
            record.copy(
                status = "COMPLETED",
                bytesDownloaded = destFile.length(),
                totalBytes = destFile.length(),
                updatedAt = System.currentTimeMillis()
            )
        )
    }
}
