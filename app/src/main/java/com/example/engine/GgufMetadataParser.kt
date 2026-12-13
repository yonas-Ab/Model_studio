package com.example.engine

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

data class GgufInspectionResult(
    val isValidGguf: Boolean,
    val formatVersion: Int = 0,
    val architecture: String = "unknown",
    val modelName: String = "",
    val generalType: String = "model",
    val adapterType: String = "",
    val quantization: String = "unknown",
    val contextLength: Int = 0,
    val embeddingLength: Int = 0,
    val parameterCountLabel: String = "",
    val hasChatTemplate: Boolean = false,
    val chatTemplatePreview: String = "",
    val isLikelyEmbedding: Boolean = false,
    val isLoraAdapter: Boolean = false,
    val error: String = ""
)

object GgufMetadataParser {

    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian

    fun inspectFile(file: File): GgufInspectionResult {
        if (!file.exists() || file.length() < 24L) {
            return GgufInspectionResult(isValidGguf = false, error = "File missing or too small to be GGUF")
        }
        return runCatching {
            file.inputStream().use { raw ->
                inspectStream(BufferedInputStream(raw, 65536), file.name, file.length())
            }
        }.getOrElse { t ->
            GgufInspectionResult(isValidGguf = false, error = t.message ?: "Failed to parse GGUF header")
        }
    }

    fun inspectStream(input: BufferedInputStream, fileName: String, fileSizeBytes: Long): GgufInspectionResult {
        val magic = readIntLE(input)
        if (magic != GGUF_MAGIC) {
            return GgufInspectionResult(isValidGguf = false, error = "Invalid GGUF magic header (not a GGUF file)")
        }
        val version = readIntLE(input)
        if (version !in 2..3) {
            return GgufInspectionResult(isValidGguf = false, formatVersion = version, error = "Unsupported GGUF version: $version")
        }

        val tensorCount = readLongLE(input)
        val kvCount = readLongLE(input)
        if (kvCount < 0 || kvCount > 50_000 || tensorCount < 0) {
            return GgufInspectionResult(isValidGguf = false, formatVersion = version, error = "Corrupted GGUF header counts")
        }

        var arch = ""
        var name = ""
        var generalType = "model"
        var adapterType = ""
        var fileTypeInt = -1
        var contextLen = 0
        var embeddingLen = 0
        var chatTemplate = ""
        var paramSizeLabel = ""

        val safeKvLimit = kvCount.coerceAtMost(4096L).toInt()
        for (i in 0 until safeKvLimit) {
            val key = readGgufString(input)
            val valType = readIntLE(input)
            when {
                key == "general.architecture" && valType == 8 -> arch = readGgufString(input)
                key == "general.name" && valType == 8 -> name = readGgufString(input)
                key == "general.type" && valType == 8 -> generalType = readGgufString(input)
                key == "adapter.type" && valType == 8 -> adapterType = readGgufString(input)
                key == "general.size_label" && valType == 8 -> paramSizeLabel = readGgufString(input)
                key == "general.file_type" && (valType == 4 || valType == 5) -> {
                    fileTypeInt = readIntLE(input)
                }
                key == "tokenizer.chat_template" && valType == 8 -> {
                    chatTemplate = readGgufString(input)
                }
                key.endsWith(".context_length") && (valType == 4 || valType == 5) -> {
                    contextLen = readIntLE(input)
                }
                key.endsWith(".embedding_length") && (valType == 4 || valType == 5) -> {
                    embeddingLen = readIntLE(input)
                }
                else -> skipGgufValue(input, valType)
            }
        }

        val lowerName = fileName.lowercase()
        val lowerArch = arch.lowercase()
        val quant = fileTypeToLabel(fileTypeInt).takeIf { it != "unknown" }
            ?: inferQuantFromFileName(fileName)

        val isLora = generalType.equals("adapter", ignoreCase = true) ||
            adapterType.equals("lora", ignoreCase = true) ||
            lowerName.contains("lora")

        val isEmbedding = !isLora && (
            lowerArch.contains("bert") ||
                lowerArch.contains("nomic") ||
                lowerArch.contains("snowflake") ||
                lowerName.contains("embed") ||
                lowerName.contains("bge-") ||
                lowerName.contains("e5-") ||
                lowerName.contains("minilm") ||
                lowerName.contains("gte-")
            )

        val cleanName = name.ifBlank {
            fileName.removeSuffix(".gguf").removeSuffix(".GGUF")
        }

        val finalParamLabel = paramSizeLabel.ifBlank {
            inferSizeHint(fileSizeBytes)
        }

        return GgufInspectionResult(
            isValidGguf = true,
            formatVersion = version,
            architecture = arch.ifBlank { "unknown" },
            modelName = cleanName,
            generalType = generalType,
            adapterType = adapterType,
            quantization = quant,
            contextLength = contextLen,
            embeddingLength = embeddingLen,
            parameterCountLabel = finalParamLabel,
            hasChatTemplate = chatTemplate.isNotBlank(),
            chatTemplatePreview = chatTemplate.take(180),
            isLikelyEmbedding = isEmbedding,
            isLoraAdapter = isLora
        )
    }

    private fun skipGgufValue(input: InputStream, valType: Int) {
        when (valType) {
            0, 1, 7 -> skipExact(input, 1) // UINT8, INT8, BOOL
            2, 3 -> skipExact(input, 2) // UINT16, INT16
            4, 5, 6 -> skipExact(input, 4) // UINT32, INT32, FLOAT32
            10, 11, 12 -> skipExact(input, 8) // UINT64, INT64, FLOAT64
            8 -> { // STRING
                val len = readLongLE(input)
                if (len < 0 || len > 32_000_000L) throw IllegalStateException("Invalid GGUF string length")
                skipExact(input, len)
            }
            9 -> { // ARRAY
                val elemType = readIntLE(input)
                val count = readLongLE(input)
                if (count < 0 || count > 5_000_000L) throw IllegalStateException("Invalid GGUF array count")
                when (elemType) {
                    0, 1, 7 -> skipExact(input, count)
                    2, 3 -> skipExact(input, count * 2L)
                    4, 5, 6 -> skipExact(input, count * 4L)
                    10, 11, 12 -> skipExact(input, count * 8L)
                    else -> {
                        for (j in 0 until count) {
                            skipGgufValue(input, elemType)
                        }
                    }
                }
            }
            else -> throw IllegalStateException("Unknown GGUF metadata type: $valType")
        }
    }

    private fun readGgufString(input: InputStream): String {
        val len = readLongLE(input)
        if (len < 0 || len > 2_000_000L) throw IllegalStateException("Invalid GGUF string length: $len")
        if (len == 0L) return ""
        val bytes = readExact(input, len.toInt())
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun readIntLE(input: InputStream): Int {
        val b = readExact(input, 4)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private fun readLongLE(input: InputStream): Long {
        val b = readExact(input, 8)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n < 0) throw EOFException("Unexpected EOF in GGUF header")
            offset += n
        }
        return buf
    }

    private fun skipExact(input: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) throw EOFException("Unexpected EOF skipping GGUF metadata")
                remaining -= 1L
            }
        }
    }

    private fun fileTypeToLabel(ft: Int): String = when (ft) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q5_0"
        9 -> "Q5_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        21 -> "Q2_K_S"
        22 -> "IQ3_XS"
        23 -> "IQ3_XXS"
        24 -> "IQ1_S"
        25 -> "IQ4_NL"
        26 -> "IQ3_S"
        27 -> "IQ3_M"
        28 -> "IQ2_S"
        29 -> "IQ2_M"
        30 -> "IQ4_XS"
        31 -> "IQ1_M"
        32 -> "BF16"
        else -> "unknown"
    }

    private fun inferQuantFromFileName(name: String): String {
        val regex = Regex("(IQ[1-4]_[A-Z]+|Q[2-8]_[0-9A-Z_]+|BF16|F16|F32)", RegexOption.IGNORE_CASE)
        return regex.find(name)?.value?.uppercase() ?: "unknown"
    }

    private fun inferSizeHint(sizeBytes: Long): String {
        val gb = sizeBytes / (1024.0 * 1024.0 * 1024.0)
        return when {
            gb >= 1.5 -> "~3B"
            gb >= 0.7 -> "~1.5B"
            gb >= 0.25 -> "~0.5B"
            else -> "Small"
        }
    }
}
