package com.example.server

import com.example.data.db.SaeRepository
import com.example.data.prefs.AppPreferencesStore
import com.example.engine.InferenceCoordinator
import com.example.security.ApiKeyManager
import com.sae.llama.ChatTurnInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID

data class ServerState(
    val isRunning: Boolean = false,
    val port: Int = 1515,
    val bindAddress: String = "127.0.0.1",
    val lanEnabled: Boolean = false,
    val lanIpAddress: String? = null,
    val authEnabled: Boolean = true,
    val lastError: String = ""
) {
    val displayBaseUrl: String
        get() = if (lanEnabled && !lanIpAddress.isNullOrBlank()) {
            "http://$lanIpAddress:$port/v1"
        } else {
            "http://127.0.0.1:$port/v1"
        }
}

class SaeHttpServer(
    private val coordinator: InferenceCoordinator,
    private val repository: SaeRepository,
    private val prefsStore: AppPreferencesStore,
    private val apiKeyManager: ApiKeyManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val _state = MutableStateFlow(ServerState())
    val state: StateFlow<ServerState> = _state.asStateFlow()

    suspend fun start() {
        if (_state.value.isRunning) return
        val prefs = prefsStore.current()
        val port = prefs.serverPort
        val bindHost = if (prefs.lanAccessEnabled) "0.0.0.0" else "127.0.0.1"
        val lanIp = if (prefs.lanAccessEnabled) detectLocalIpv4Address() else null

        try {
            val socket = ServerSocket(port, 32, InetAddress.getByName(bindHost))
            serverSocket = socket
            _state.value = ServerState(
                isRunning = true,
                port = port,
                bindAddress = bindHost,
                lanEnabled = prefs.lanAccessEnabled,
                lanIpAddress = lanIp,
                authEnabled = prefs.apiAuthEnabled,
                lastError = ""
            )
            repository.logServerEvent("SYS", "/server/start", 200, 0L, false, "Started on $bindHost:$port")

            acceptJob = scope.launch {
                while (!socket.isClosed) {
                    try {
                        val client = socket.accept()
                        launch { handleClient(client) }
                    } catch (_: Throwable) {
                        if (socket.isClosed) break
                    }
                }
            }
        } catch (t: Throwable) {
            _state.value = _state.value.copy(
                isRunning = false,
                lastError = t.message ?: "Failed to bind $bindHost:$port"
            )
            repository.logServerEvent("SYS", "/server/start", 500, 0L, true, t.message ?: "Bind failed")
        }
    }

    suspend fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        acceptJob = null
        val prev = _state.value
        _state.value = prev.copy(isRunning = false)
        if (prev.isRunning) {
            repository.logServerEvent("SYS", "/server/stop", 200, 0L, false, "Server stopped")
        }
    }

    suspend fun restartIfRunning() {
        if (_state.value.isRunning) {
            stop()
            start()
        } else {
            val prefs = prefsStore.current()
            _state.value = _state.value.copy(
                port = prefs.serverPort,
                bindAddress = if (prefs.lanAccessEnabled) "0.0.0.0" else "127.0.0.1",
                lanEnabled = prefs.lanAccessEnabled,
                lanIpAddress = if (prefs.lanAccessEnabled) detectLocalIpv4Address() else null,
                authEnabled = prefs.apiAuthEnabled
            )
        }
    }

    private suspend fun handleClient(socket: Socket) {
        val startMs = System.currentTimeMillis()
        var method = "UNKNOWN"
        var path = "/"
        try {
            socket.soTimeout = 120_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            val requestLine = readLineCrlf(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeJsonResponse(output, 400, errorJson("Malformed HTTP request line", "invalid_request_error"))
                return
            }
            method = parts[0].uppercase()
            path = parts[1].substringBefore("?")

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLineCrlf(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            if (method == "OPTIONS") {
                writeCorsPreflight(output)
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 8 * 1024 * 1024) ?: 0
            val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
            val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)

            // Check Bearer authentication when enabled
            val prefs = prefsStore.current()
            if (prefs.apiAuthEnabled && path != "/health") {
                val authHeader = headers["authorization"]
                if (!apiKeyManager.verifyBearerHeader(authHeader)) {
                    writeJsonResponse(
                        output,
                        401,
                        errorJson("Invalid or missing Bearer API key", "authentication_error")
                    )
                    logRequest(method, path, 401, startMs, true, "Rejected unauthenticated request")
                    return
                }
            }

            when {
                method == "GET" && path == "/health" -> {
                    val rt = coordinator.status.value
                    val payload = buildJsonObject {
                        put("status", "ok")
                        put("engine", "llama.cpp")
                        put("active_model", rt.activeChatModel?.name ?: "none")
                        put("model_phase", rt.chatModelPhase.name)
                        put("embedding_model", rt.activeEmbeddingModel?.name ?: "none")
                    }.toString()
                    writeJsonResponse(output, 200, payload)
                    logRequest(method, path, 200, startMs, false, "Health check")
                }

                method == "GET" && (path == "/v1/models" || path == "/models") -> {
                    val models = repository.getAllModelsOnce().filter { it.status == "READY" }
                    val rt = coordinator.status.value
                    val payload = buildJsonObject {
                        put("object", "list")
                        put("data", buildJsonArray {
                            for (m in models) {
                                add(buildJsonObject {
                                    put("id", m.name)
                                    put("object", "model")
                                    put("created", m.createdAt / 1000L)
                                    put("owned_by", "sae-model-studio")
                                    put("sae_model_id", m.id)
                                    put("sae_architecture", m.architecture)
                                    put("sae_quantization", m.quantization)
                                    put("sae_is_embedding", m.isEmbedding)
                                    put("sae_loaded", rt.activeChatModel?.id == m.id || rt.activeEmbeddingModel?.id == m.id)
                                })
                            }
                        })
                    }.toString()
                    writeJsonResponse(output, 200, payload)
                    logRequest(method, path, 200, startMs, false, "Listed ${models.size} models")
                }

                method == "POST" && (path == "/v1/chat/completions" || path == "/chat/completions") -> {
                    handleChatCompletions(bodyStr, output, startMs)
                }

                method == "POST" && (path == "/v1/embeddings" || path == "/embeddings") -> {
                    handleEmbeddings(bodyStr, output, startMs)
                }

                else -> {
                    writeJsonResponse(output, 404, errorJson("Endpoint not found: $method $path", "not_found"))
                    logRequest(method, path, 404, startMs, true, "Not found")
                }
            }
        } catch (t: Throwable) {
            logRequest(method, path, 500, startMs, true, t.message ?: "Internal server error")
        } finally {
            runCatching { socket.close() }
        }
    }

    private suspend fun handleChatCompletions(
        bodyStr: String,
        output: BufferedOutputStream,
        startMs: Long
    ) {
        val reqObj = runCatching { json.parseToJsonElement(bodyStr).jsonObject }.getOrElse {
            writeJsonResponse(output, 400, errorJson("Invalid JSON request body", "invalid_request_error"))
            logRequest("POST", "/v1/chat/completions", 400, startMs, true, "Malformed JSON")
            return
        }

        val requestedModel = reqObj["model"]?.jsonPrimitive?.content
        val stream = reqObj["stream"]?.jsonPrimitive?.booleanOrNull ?: false
        val temperature = reqObj["temperature"]?.jsonPrimitive?.floatOrNull ?: 0.7f
        val topP = reqObj["top_p"]?.jsonPrimitive?.floatOrNull ?: 0.9f
        val topK = reqObj["top_k"]?.jsonPrimitive?.intOrNull ?: 40
        val minP = reqObj["min_p"]?.jsonPrimitive?.floatOrNull ?: 0.05f
        val repeatPenalty = reqObj["repeat_penalty"]?.jsonPrimitive?.floatOrNull ?: 1.1f
        val maxTokens = reqObj["max_tokens"]?.jsonPrimitive?.intOrNull ?: 512

        val stopSeqs = when (val stopEl = reqObj["stop"]) {
            is JsonPrimitive -> listOf(stopEl.content)
            is JsonArray -> stopEl.mapNotNull { (it as? JsonPrimitive)?.content }
            else -> emptyList()
        }

        val messagesArr = reqObj["messages"]?.jsonArray ?: run {
            writeJsonResponse(output, 400, errorJson("Missing 'messages' array", "invalid_request_error"))
            logRequest("POST", "/v1/chat/completions", 400, startMs, true, "Missing messages")
            return
        }

        val turns = messagesArr.mapNotNull { elem ->
            val obj = elem.jsonObject
            val role = obj["role"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val contentEl = obj["content"]
            val content = when (contentEl) {
                is JsonPrimitive -> contentEl.content
                is JsonArray -> contentEl.joinToString("\n") { part ->
                    part.jsonObject["text"]?.jsonPrimitive?.content.orEmpty()
                }
                else -> ""
            }
            ChatTurnInput(role = role, content = content)
        }

        val activeModel = coordinator.ensureChatModelForApi(requestedModel) ?: run {
            writeJsonResponse(
                output,
                503,
                errorJson(
                    "No chat model loaded or available for auto-load. Import and load a GGUF model in Sae Model Studio.",
                    "service_unavailable"
                )
            )
            logRequest("POST", "/v1/chat/completions", 503, startMs, true, "No active model")
            return
        }

        val completionId = "chatcmpl-${UUID.randomUUID().toString().replace("-", "").take(18)}"
        val createdSec = System.currentTimeMillis() / 1000L

        if (stream) {
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/event-stream; charset=utf-8\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Connection: close\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("\r\n")
            }
            output.write(header.toByteArray(StandardCharsets.UTF_8))
            output.flush()

            var clientDisconnected = false
            val genRes = coordinator.generateChatCompletion(
                messages = turns,
                templateMode = "auto",
                temperature = temperature,
                topP = topP,
                topK = topK,
                minP = minP,
                repeatPenalty = repeatPenalty,
                maxTokens = maxTokens,
                stopSequences = stopSeqs
            ) { piece ->
                if (clientDisconnected) return@generateChatCompletion
                val chunkJson = buildJsonObject {
                    put("id", completionId)
                    put("object", "chat.completion.chunk")
                    put("created", createdSec)
                    put("model", activeModel.name)
                    put("choices", buildJsonArray {
                        add(buildJsonObject {
                            put("index", 0)
                            put("delta", buildJsonObject { put("content", piece) })
                            put("finish_reason", null as String?)
                        })
                    })
                }.toString()
                try {
                    output.write("data: $chunkJson\n\n".toByteArray(StandardCharsets.UTF_8))
                    output.flush()
                } catch (_: Throwable) {
                    clientDisconnected = true
                    coordinator.stopGeneration()
                }
            }

            if (!clientDisconnected) {
                val finalChunk = buildJsonObject {
                    put("id", completionId)
                    put("object", "chat.completion.chunk")
                    put("created", createdSec)
                    put("model", activeModel.name)
                    put("choices", buildJsonArray {
                        add(buildJsonObject {
                            put("index", 0)
                            put("delta", JsonObject(emptyMap()))
                            put("finish_reason", genRes.finishReason)
                        })
                    })
                }.toString()
                runCatching {
                    output.write("data: $finalChunk\n\n".toByteArray(StandardCharsets.UTF_8))
                    output.write("data: [DONE]\n\n".toByteArray(StandardCharsets.UTF_8))
                    output.flush()
                }
            }
            logRequest(
                "POST",
                "/v1/chat/completions",
                if (genRes.success) 200 else 500,
                startMs,
                !genRes.success,
                "stream=${genRes.generatedTokens} tok @ ${String.format("%.1f", genRes.generationTokensPerSec)} t/s"
            )
        } else {
            val sb = StringBuilder()
            val genRes = coordinator.generateChatCompletion(
                messages = turns,
                templateMode = "auto",
                temperature = temperature,
                topP = topP,
                topK = topK,
                minP = minP,
                repeatPenalty = repeatPenalty,
                maxTokens = maxTokens,
                stopSequences = stopSeqs
            ) { piece ->
                sb.append(piece)
            }

            if (!genRes.success) {
                writeJsonResponse(output, 500, errorJson(genRes.error, "inference_error"))
                logRequest("POST", "/v1/chat/completions", 500, startMs, true, genRes.error)
                return
            }

            val payload = buildJsonObject {
                put("id", completionId)
                put("object", "chat.completion")
                put("created", createdSec)
                put("model", activeModel.name)
                put("choices", buildJsonArray {
                    add(buildJsonObject {
                        put("index", 0)
                        put("message", buildJsonObject {
                            put("role", "assistant")
                            put("content", sb.toString())
                        })
                        put("finish_reason", genRes.finishReason)
                    })
                })
                put("usage", buildJsonObject {
                    put("prompt_tokens", genRes.promptTokens)
                    put("completion_tokens", genRes.generatedTokens)
                    put("total_tokens", genRes.promptTokens + genRes.generatedTokens)
                })
            }.toString()
            writeJsonResponse(output, 200, payload)
            logRequest(
                "POST",
                "/v1/chat/completions",
                200,
                startMs,
                false,
                "${genRes.generatedTokens} tok @ ${String.format("%.1f", genRes.generationTokensPerSec)} t/s"
            )
        }
    }

    private suspend fun handleEmbeddings(
        bodyStr: String,
        output: BufferedOutputStream,
        startMs: Long
    ) {
        val reqObj = runCatching { json.parseToJsonElement(bodyStr).jsonObject }.getOrElse {
            writeJsonResponse(output, 400, errorJson("Invalid JSON request body", "invalid_request_error"))
            logRequest("POST", "/v1/embeddings", 400, startMs, true, "Malformed JSON")
            return
        }

        val requestedModel = reqObj["model"]?.jsonPrimitive?.content
        val inputTexts: List<String> = when (val inputEl = reqObj["input"]) {
            is JsonPrimitive -> listOf(inputEl.content)
            is JsonArray -> inputEl.mapNotNull { (it as? JsonPrimitive)?.content }
            else -> emptyList()
        }

        if (inputTexts.isEmpty()) {
            writeJsonResponse(output, 400, errorJson("Missing 'input' text or array", "invalid_request_error"))
            logRequest("POST", "/v1/embeddings", 400, startMs, true, "Missing input")
            return
        }

        val res = coordinator.computeEmbeddings(
            inputs = inputTexts,
            requestedModelIdOrName = requestedModel,
            respectAutoUnload = true
        )

        if (res.isFailure) {
            val msg = res.exceptionOrNull()?.message ?: "Embedding generation failed"
            writeJsonResponse(output, 503, errorJson(msg, "embedding_error"))
            logRequest("POST", "/v1/embeddings", 503, startMs, true, msg)
            return
        }

        val (vectors, totalTokens) = res.getOrThrow()
        val modelLabel = coordinator.status.value.activeEmbeddingModel?.name
            ?: requestedModel
            ?: "local-embedding-gguf"

        val payload = buildJsonObject {
            put("object", "list")
            put("data", buildJsonArray {
                vectors.forEachIndexed { idx, vec ->
                    add(buildJsonObject {
                        put("object", "embedding")
                        put("index", idx)
                        put("embedding", buildJsonArray {
                            for (v in vec) add(JsonPrimitive(v))
                        })
                    })
                }
            })
            put("model", modelLabel)
            put("usage", buildJsonObject {
                put("prompt_tokens", totalTokens)
                put("total_tokens", totalTokens)
            })
        }.toString()

        writeJsonResponse(output, 200, payload)
        logRequest(
            "POST",
            "/v1/embeddings",
            200,
            startMs,
            false,
            "${vectors.size} vector(s), dim=${vectors.firstOrNull()?.size ?: 0}"
        )
    }

    private suspend fun logRequest(
        method: String,
        path: String,
        status: Int,
        startMs: Long,
        isError: Boolean,
        summary: String
    ) {
        val dur = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        runCatching {
            repository.logServerEvent(method, path, status, dur, isError, summary)
        }
    }

    private fun errorJson(message: String, type: String): String = buildJsonObject {
        put("error", buildJsonObject {
            put("message", message)
            put("type", type)
        })
    }.toString()

    private fun writeCorsPreflight(output: BufferedOutputStream) {
        val resp = buildString {
            append("HTTP/1.1 204 No Content\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Authorization, Content-Type\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(resp.toByteArray(StandardCharsets.UTF_8))
        output.flush()
    }

    private fun writeJsonResponse(output: BufferedOutputStream, statusCode: Int, body: String) {
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            503 -> "Service Unavailable"
            else -> "Internal Server Error"
        }
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.UTF_8))
        output.write(bodyBytes)
        output.flush()
    }

    private fun readLineCrlf(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) {
                return if (baos.size() == 0) null else String(baos.toByteArray(), StandardCharsets.UTF_8)
            }
            if (b == '\n'.code) {
                val arr = baos.toByteArray()
                val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                return String(arr, 0, len, StandardCharsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun readExactBytes(input: BufferedInputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = input.read(buf, off, count - off)
            if (n <= 0) break
            off += n
        }
        return if (off == count) buf else buf.copyOf(off)
    }

    fun detectLocalIpv4Address(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return@runCatching addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }
}
