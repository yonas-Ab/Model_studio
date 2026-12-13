package com.example

import com.example.engine.GgufMetadataParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class GgufMetadataParserTest {

    private fun buildGgufHeader(kvs: List<Pair<String, Any>>): ByteArray {
        val baos = ByteArrayOutputStream()
        fun writeInt(v: Int) {
            baos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        fun writeLong(v: Long) {
            baos.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        }
        fun writeStr(s: String) {
            val bytes = s.toByteArray(StandardCharsets.UTF_8)
            writeLong(bytes.size.toLong())
            baos.write(bytes)
        }

        writeInt(0x46554747) // GGUF
        writeInt(3)          // version 3
        writeLong(100L)      // tensor count
        writeLong(kvs.size.toLong())

        for ((k, v) in kvs) {
            writeStr(k)
            when (v) {
                is String -> {
                    writeInt(8)
                    writeStr(v)
                }
                is Int -> {
                    writeInt(4)
                    writeInt(v)
                }
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun parsesChatGgufMetadataCorrectly() {
        val bytes = buildGgufHeader(
            listOf(
                "general.architecture" to "qwen2",
                "general.name" to "Qwen2.5-0.5B-Instruct",
                "general.file_type" to 15, // Q4_K_M
                "qwen2.context_length" to 32768,
                "tokenizer.chat_template" to "{% for m in messages %}{{ m.content }}{% endfor %}"
            )
        )
        val res = GgufMetadataParser.inspectStream(
            BufferedInputStream(ByteArrayInputStream(bytes)),
            "qwen2.5-0.5b.gguf",
            390_000_000L
        )
        assertTrue(res.isValidGguf)
        assertEquals("qwen2", res.architecture)
        assertEquals("Qwen2.5-0.5B-Instruct", res.modelName)
        assertEquals("Q4_K_M", res.quantization)
        assertEquals(32768, res.contextLength)
        assertTrue(res.hasChatTemplate)
        assertFalse(res.isLikelyEmbedding)
        assertFalse(res.isLoraAdapter)
    }

    @Test
    fun parsesLoraAndEmbeddingDetection() {
        val loraBytes = buildGgufHeader(
            listOf(
                "general.architecture" to "llama",
                "general.type" to "adapter",
                "adapter.type" to "lora"
            )
        )
        val loraRes = GgufMetadataParser.inspectStream(
            BufferedInputStream(ByteArrayInputStream(loraBytes)),
            "my-lora.gguf",
            12_000_000L
        )
        assertTrue(loraRes.isValidGguf)
        assertTrue(loraRes.isLoraAdapter)
        assertEquals("llama", loraRes.architecture)

        val embBytes = buildGgufHeader(
            listOf(
                "general.architecture" to "nomic-bert",
                "nomic-bert.embedding_length" to 768,
                "general.file_type" to 7 // Q8_0
            )
        )
        val embRes = GgufMetadataParser.inspectStream(
            BufferedInputStream(ByteArrayInputStream(embBytes)),
            "nomic-embed-text-v1.5.Q8_0.gguf",
            140_000_000L
        )
        assertTrue(embRes.isValidGguf)
        assertTrue(embRes.isLikelyEmbedding)
        assertEquals(768, embRes.embeddingLength)
    }

    @Test
    fun rejectsNonGgufMagic() {
        val bad = "NOT_GGUF_PAYLOAD_1234567890".toByteArray()
        val res = GgufMetadataParser.inspectStream(
            BufferedInputStream(ByteArrayInputStream(bad)),
            "bad.gguf",
            bad.size.toLong()
        )
        assertFalse(res.isValidGguf)
    }
}
