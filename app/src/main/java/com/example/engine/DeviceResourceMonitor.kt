package com.example.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.StatFs
import com.sae.llama.LlamaLoadMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

data class DeviceResourceSnapshot(
    val deviceModel: String,
    val socInfo: String,
    val cpuCores: Int,
    val cpuUsagePercent: Int?,
    val physicalTotalBytes: Long,
    val physicalAvailableBytes: Long,
    val lowMemoryThresholdBytes: Long,
    val isLowMemory: Boolean,
    val virtualSwapTotalBytes: Long,
    val appRssBytes: Long,
    val nativeHeapBytes: Long,
    val storageAvailableBytes: Long,
    val storageTotalBytes: Long
)

enum class MemoryRiskLevel {
    SAFE,
    CAUTION,
    DANGER
}

data class MemoryLoadAssessment(
    val riskLevel: MemoryRiskLevel,
    val estimatedRamBytes: Long,
    val message: String
)

class DeviceResourceMonitor(private val context: Context) {

    private var prevCpuTotal: Long = 0L
    private var prevCpuIdle: Long = 0L

    suspend fun snapshot(): DeviceResourceSnapshot = withContext(Dispatchers.IO) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val procMem = readProcMemInfo()
        val physicalTotal = procMem["MemTotal"] ?: memInfo.totalMem
        val physicalAvail = procMem["MemAvailable"] ?: memInfo.availMem
        val swapTotal = procMem["SwapTotal"] ?: 0L

        val statFs = StatFs(context.filesDir.absolutePath)
        val availStorage = statFs.availableBytes
        val totalStorage = statFs.totalBytes

        val appRss = readSelfRssBytes()
        val nativeHeap = Debug.getNativeHeapAllocatedSize()
        val cpuPct = sampleCpuUsagePercent()

        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".trim()
        } else {
            Build.HARDWARE
        }

        DeviceResourceSnapshot(
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            socInfo = soc.ifBlank { Build.HARDWARE },
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            cpuUsagePercent = cpuPct,
            physicalTotalBytes = physicalTotal,
            physicalAvailableBytes = physicalAvail,
            lowMemoryThresholdBytes = memInfo.threshold,
            isLowMemory = memInfo.lowMemory,
            virtualSwapTotalBytes = swapTotal,
            appRssBytes = appRss,
            nativeHeapBytes = nativeHeap,
            storageAvailableBytes = availStorage,
            storageTotalBytes = totalStorage
        )
    }

    fun assessModelLoadRisk(
        snap: DeviceResourceSnapshot,
        modelSizeBytes: Long,
        contextSize: Int,
        loadMode: LlamaLoadMode
    ): MemoryLoadAssessment {
        // Estimate KV cache + compute buffer + model working set
        val kvEstimateBytes = (contextSize.toLong() * 140_000L).coerceAtLeast(64L * 1024 * 1024)
        val activeWeightFootprint = when (loadMode) {
            LlamaLoadMode.NO_MMAP, LlamaLoadMode.MMAP_MLOCK -> modelSizeBytes
            LlamaLoadMode.MMAP, LlamaLoadMode.AUTO -> (modelSizeBytes * 0.72).toLong()
        }
        val estimatedTotal = activeWeightFootprint + kvEstimateBytes + 120L * 1024 * 1024
        val androidHeadroom = snap.lowMemoryThresholdBytes.coerceAtLeast(350L * 1024 * 1024)
        val usablePhysical = (snap.physicalAvailableBytes - androidHeadroom).coerceAtLeast(0L)

        return when {
            snap.isLowMemory || snap.physicalAvailableBytes < 450L * 1024 * 1024 -> {
                MemoryLoadAssessment(
                    riskLevel = MemoryRiskLevel.DANGER,
                    estimatedRamBytes = estimatedTotal,
                    message = "Device is currently in low-memory state (${formatBytes(snap.physicalAvailableBytes)} physical free). Loading may trigger Android LMKD termination."
                )
            }
            estimatedTotal > snap.physicalAvailableBytes -> {
                MemoryLoadAssessment(
                    riskLevel = MemoryRiskLevel.DANGER,
                    estimatedRamBytes = estimatedTotal,
                    message = "Estimated footprint (${formatBytes(estimatedTotal)}) exceeds available physical RAM (${formatBytes(snap.physicalAvailableBytes)}). High risk of process kill; reduce context size or pick a smaller quant."
                )
            }
            estimatedTotal > usablePhysical -> {
                MemoryLoadAssessment(
                    riskLevel = MemoryRiskLevel.CAUTION,
                    estimatedRamBytes = estimatedTotal,
                    message = "Tight physical RAM headroom (${formatBytes(snap.physicalAvailableBytes)} free vs ~${formatBytes(estimatedTotal)} needed). Close background apps and keep mmap enabled."
                )
            }
            else -> {
                MemoryLoadAssessment(
                    riskLevel = MemoryRiskLevel.SAFE,
                    estimatedRamBytes = estimatedTotal,
                    message = "Physical RAM headroom looks healthy (~${formatBytes(estimatedTotal)} est. / ${formatBytes(snap.physicalAvailableBytes)} free)."
                )
            }
        }
    }

    private fun readProcMemInfo(): Map<String, Long> {
        val result = mutableMapOf<String, Long>()
        runCatching {
            File("/proc/meminfo").bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val parts = line.split(":")
                    if (parts.size == 2) {
                        val key = parts[0].trim()
                        val kbStr = parts[1].trim().split(Regex("\\s+")).firstOrNull()
                        val kb = kbStr?.toLongOrNull()
                        if (kb != null) {
                            result[key] = kb * 1024L
                        }
                    }
                }
            }
        }
        return result
    }

    private fun readSelfRssBytes(): Long {
        return runCatching {
            val line = File("/proc/self/statm").readText().trim()
            val parts = line.split(Regex("\\s+"))
            val rssPages = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            rssPages * 4096L
        }.getOrDefault(0L)
    }

    private fun sampleCpuUsagePercent(): Int? {
        return runCatching {
            RandomAccessFile("/proc/stat", "r").use { raf ->
                val line = raf.readLine() ?: return null
                if (!line.startsWith("cpu ")) return null
                val toks = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
                if (toks.size < 4) return null
                val idle = toks[3] + (toks.getOrNull(4) ?: 0L)
                val total = toks.sum()
                val diffTotal = total - prevCpuTotal
                val diffIdle = idle - prevCpuIdle
                prevCpuTotal = total
                prevCpuIdle = idle
                if (diffTotal <= 0L) null
                else (((diffTotal - diffIdle).toDouble() / diffTotal.toDouble()) * 100.0)
                    .toInt()
                    .coerceIn(0, 100)
            }
        }.getOrNull()
    }

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 B"
            val kb = 1024.0
            val mb = kb * 1024.0
            val gb = mb * 1024.0
            return when {
                bytes >= gb -> String.format("%.2f GB", bytes / gb)
                bytes >= mb -> String.format("%.1f MB", bytes / mb)
                bytes >= kb -> String.format("%.0f KB", bytes / kb)
                else -> "$bytes B"
            }
        }
    }
}
