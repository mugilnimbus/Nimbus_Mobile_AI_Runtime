package com.nimbus.ai.runtime

import android.content.Context
import android.net.LocalServerSocket
import android.util.Base64
import com.nimbus.ai.contract.InferenceProtocol
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * OpenAI-compatible HTTP endpoint for apps on this phone. It listens on 127.0.0.1 only,
 * and on an Android LocalSocket where the caller's UID is also checked.
 * See docs/project/ENDPOINT_DESIGN.md.
 */
class LocalEndpointServer(private val context: Context, private val engine: RuntimeEngine, val port: Int = DEFAULT_PORT) {
    private val tokens = EndpointTokenStore(context)
    private val limiter = RequestRateLimiter()
    // A fixed number of workers and a short queue: extra connections are closed, not queued without limit.
    private val workers = ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(QUEUED_CONNECTIONS))
    private val inFlight = ConcurrentHashMap<String, AtomicInteger>()
    private val running = AtomicBoolean(false)
    private val responses = ResponsesApi(context, engine, this)
    private var tcp: ServerSocket? = null
    private var local: LocalServerSocket? = null

    /** Opens both listeners, or neither: if one cannot open, the other is closed and the error is thrown. */
    fun start() {
        if (!running.compareAndSet(false, true)) return
        try {
            File(context.cacheDir, ATTACHMENT_DIRECTORY).deleteRecursively()
            val server = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1")).also { tcp = it }
            val socketServer = LocalServerSocket(LOCAL_SOCKET_NAME).also { local = it }
            Thread({
                while (running.get()) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    dispatch(socket) {
                        socket.soTimeout = READ_TIMEOUT_MILLIS
                        handle(socket.getInputStream(), socket.getOutputStream(), peerUid = null)
                    }
                }
            }, "endpoint-tcp").start()
            Thread({
                while (running.get()) {
                    val socket = runCatching { socketServer.accept() }.getOrNull() ?: break
                    dispatch(socket) {
                        socket.soTimeout = READ_TIMEOUT_MILLIS
                        handle(socket.inputStream, socket.outputStream, peerUid = runCatching { socket.peerCredentials.uid }.getOrDefault(-1))
                    }
                }
            }, "endpoint-local").start()
        } catch (error: Throwable) {
            stop()
            throw error
        }
    }

    private fun dispatch(socket: java.io.Closeable, work: () -> Unit) {
        try {
            workers.execute { serveCaller(socket, work) }
        } catch (_: RejectedExecutionException) {
            runCatching { socket.close() }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { tcp?.close() }
        runCatching { local?.close() }
        tcp = null
        local = null
    }

    private class HttpRequest(val method: String, val path: String, val headers: Map<String, String>, var body: ByteArray = ByteArray(0))

    internal class HttpError(val status: Int, val type: String, val code: String, message: String) : Exception(message)

    private fun handle(input: InputStream, output: OutputStream, peerUid: Int?) {
        val response = Response(output)
        try {
            val stream = BufferedInputStream(input)
            val request = readHead(stream)
            if (peerUid == null && !loopbackRequestAllowed(request.headers["host"], request.headers["origin"], port)) {
                throw HttpError(403, "permission_error", "browser_or_foreign_host", "Requests from browsers or other hosts are refused")
            }
            if (peerUid != null && request.headers["origin"] != null) {
                throw HttpError(403, "permission_error", "browser_request", "Requests from browsers are refused")
            }
            val token = request.headers["authorization"]?.removePrefix("Bearer ")?.trim()
                ?: throw HttpError(401, "authentication_error", "missing_token", "Send Authorization: Bearer <token>")
            val grant = tokens.verify(token) ?: throw HttpError(401, "authentication_error", "invalid_token", "The token is invalid, expired, or revoked")
            if (peerUid != null && peerUid != grant.uid) throw HttpError(403, "permission_error", "wrong_app", "This token belongs to another app")
            if (countsTowardRateLimit(request.method) && !limiter.allow(grant.packageName, grant.requestsPerMinute, System.currentTimeMillis())) {
                // Closing with unread data resets the connection, and the app would never see this answer.
                discardBody(stream, request.headers)
                throw HttpError(429, "rate_limit_error", "rate_limited", "Too many requests from this app; retry in a minute")
            }
            // The body is read only after the caller is known, so an unknown caller cannot make the runtime hold a large body.
            request.body = readBody(stream, request.headers)
            val running = inFlight.computeIfAbsent(grant.packageName) { AtomicInteger() }
            if (running.incrementAndGet() > MAX_CONCURRENT_PER_APP) {
                running.decrementAndGet()
                throw HttpError(429, "rate_limit_error", "too_many_concurrent", "This app already has $MAX_CONCURRENT_PER_APP requests running")
            }
            try {
                route(request, grant, response)
            } finally {
                running.decrementAndGet()
            }
        } catch (error: HttpError) {
            response.json(error.status, errorBody(error.type, error.code, error.message))
        } catch (error: RuntimeSessionException) {
            val (status, type) = statusFor(error.code)
            response.json(status, errorBody(type, error.code.lowercase(), error.message))
        } catch (_: IOException) {
            // The client went away.
        } catch (error: Throwable) {
            response.json(500, errorBody("server_error", "internal_error", "The runtime could not complete the request"))
        }
    }

    private fun route(request: HttpRequest, grant: EndpointGrant, response: Response) {
        val path = request.path.substringBefore('?')
        val sessionPath = Regex("^/v1/nimbus/sessions/([0-9a-fA-F-]{36})(/messages)?$").find(path)
        when {
            request.method == "GET" && path == "/v1/models" -> response.json(200, models().also { requireScope(grant, EndpointScope.CHAT) })
            request.method == "GET" && path == "/v1/nimbus/status" -> response.json(200, status(grant).also { requireScope(grant, EndpointScope.CHAT) })
            request.method == "POST" && path == "/v1/chat/completions" -> chatCompletions(request.json(), grant, response)
            request.method == "POST" && path == "/v1/responses" -> responses.create(request.json(), grant, response)
            request.method == "DELETE" && path.startsWith("/v1/responses/") -> responses.delete(path.removePrefix("/v1/responses/"), grant, response)
            request.method == "POST" && path == "/v1/embeddings" -> embeddings(request.json(), grant, response)
            request.method == "POST" && path == "/v1/nimbus/sessions" -> openNimbusSession(request.json(), grant, response)
            sessionPath != null && request.method == "POST" && sessionPath.groupValues[2] == "/messages" ->
                sendToSession(sessionPath.groupValues[1], request.json(), grant, response)
            sessionPath != null && request.method == "DELETE" && sessionPath.groupValues[2].isEmpty() -> {
                requireScope(grant, EndpointScope.SESSIONS)
                runBlocking { engine.closeSession(RuntimeSessionKey(grant.uid, sessionPath.groupValues[1])) }
                response.json(200, JSONObject().put("id", sessionPath.groupValues[1]).put("object", "nimbus.session").put("deleted", true))
            }
            else -> throw HttpError(404, "invalid_request_error", "not_found", "No route for ${request.method} $path")
        }
    }

    /** OpenAI-compatible embeddings. Vectors are normalized, so a dot product is the cosine similarity. */
    private fun embeddings(body: JSONObject, grant: EndpointGrant, response: Response) {
        requireScope(grant, EndpointScope.EMBEDDINGS)
        val texts = runCatching { embeddingInputs(body.opt("input")) }.getOrElse {
            throw HttpError(400, "invalid_request_error", "invalid_input", it.message ?: "Invalid input")
        }
        val dimensions = if (body.has("dimensions")) body.optInt("dimensions", -1).also {
            if (it !in RuntimeEmbeddings.SUPPORTED_DIMENSIONS) {
                throw HttpError(400, "invalid_request_error", "invalid_dimensions", "dimensions must be one of ${RuntimeEmbeddings.SUPPORTED_DIMENSIONS.sorted()}")
            }
        } else null
        val base64 = when (val format = body.optString("encoding_format", "float")) {
            "float" -> false
            "base64" -> true
            else -> throw HttpError(400, "invalid_request_error", "invalid_encoding_format", "encoding_format must be float or base64, not $format")
        }
        val result = runBlocking { RuntimeCoordinator.get(context).embeddings.embed(texts, dimensions, body.optString("model").takeIf { it.isNotBlank() }) }
        response.json(200, JSONObject()
            .put("object", "list")
            .put("model", result.modelId)
            .put("data", JSONArray(result.vectors.mapIndexed { index, vector ->
                JSONObject().put("object", "embedding").put("index", index)
                    .put("embedding", if (base64) embeddingBase64(vector) else JSONArray(vector.map { it.toDouble() }))
            }))
            .put("usage", JSONObject().put("prompt_tokens", result.estimatedTokens).put("total_tokens", result.estimatedTokens)))
    }

    /** The one chat model that answers now, and any embedding model. Apps cannot choose between them. */
    private fun models(): JSONObject {
        val store = RuntimeModelStore(context)
        val installed = store.installed()
        val listed = listOfNotNull(engine.servingModel(store, installed)) + installed.filter { it.isEmbedding }
        return JSONObject().put("object", "list").put("data", JSONArray(listed.map { model ->
            JSONObject().put("id", model.id).put("object", "model").put("owned_by", "nimbus-runtime")
                .put("capabilities", JSONArray(model.capabilities.map { it.name.lowercase() }))
        }))
    }

    /** Shows only this app's own sessions, not other apps' activity. */
    private fun status(grant: EndpointGrant): JSONObject = engine.metrics.value.let { metrics ->
        servingStatus(context).put("phase", metrics.phase.name).put("openSessions", engine.openSessionCount(grant.uid))
    }

    /** Stateless chat: a temporary session holds the earlier turns and is closed after the answer. */
    private fun chatCompletions(body: JSONObject, grant: EndpointGrant, response: Response) {
        requireScope(grant, EndpointScope.CHAT)
        val messages = body.optJSONArray("messages") ?: throw HttpError(400, "invalid_request_error", "missing_messages", "messages is required")
        val parsed = parseChatMessages(messages)
        val files = mutableListOf<File>()
        try {
            val last = userContent(parsed.last, grant, files)
            val sessionId = UUID.randomUUID().toString()
            val key = RuntimeSessionKey(grant.uid, sessionId)
            engine.openSession(buildSessionConfig(context, grant.uid, sessionConfig(sessionId, body, grant, parsed.system, last.capabilities)))
            try {
                engine.seedHistory(key, parsed.history)
                respond(key, body, last, response)
            } finally {
                runBlocking { engine.closeSession(key) }
            }
        } finally {
            files.forEach { it.delete() }
        }
    }

    private fun openNimbusSession(body: JSONObject, grant: EndpointGrant, response: Response) {
        requireScope(grant, EndpointScope.SESSIONS)
        val capabilities = buildSet {
            add(ModelCapability.TEXT)
            if (EndpointScope.VISION in grant.scopes) add(ModelCapability.VISION)
            if (EndpointScope.AUDIO in grant.scopes) add(ModelCapability.AUDIO)
        }.filterTo(mutableSetOf()) { requested ->
            val names = body.optJSONArray("capabilities") ?: return@filterTo true
            (0 until names.length()).any { names.optString(it).equals(requested.name, true) } || requested == ModelCapability.TEXT
        }
        val sessionId = UUID.randomUUID().toString()
        val status = engine.openSession(buildSessionConfig(context, grant.uid, sessionConfig(sessionId, body, grant, body.optString("system"), capabilities)))
        response.json(200, JSONObject().put("id", status.sessionId).put("object", "nimbus.session").put("capabilities", JSONArray(capabilities.map { it.name.lowercase() })))
    }

    private fun sendToSession(sessionId: String, body: JSONObject, grant: EndpointGrant, response: Response) {
        requireScope(grant, EndpointScope.SESSIONS)
        val files = mutableListOf<File>()
        try {
            val content = userContent(ChatTurn("user", body.opt("content")), grant, files)
            respond(RuntimeSessionKey(grant.uid, sessionId), body, content, response)
        } finally {
            files.forEach { it.delete() }
        }
    }

    private fun respond(key: RuntimeSessionKey, body: JSONObject, content: UserContent, response: Response) {
        val id = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(24)
        val created = System.currentTimeMillis() / 1000
        val message = RuntimeSessionMessage(UUID.randomUUID().toString(), InferenceProtocol.ROLE_USER, content.text, null, content.attachments)
        if (body.optBoolean("stream", false)) {
            response.startEvents()
            val result = runBlocking {
                engine.sendSessionMessage(key, message) { delta ->
                    response.event(chunk(id, created, JSONObject().put("content", delta), null))
                }
            }
            response.event(chunk(id, created, JSONObject(), finishReason(result)).put("model", result.modelId).put("usage", usage(result)))
            response.done()
        } else {
            val result = runBlocking { engine.sendSessionMessage(key, message) }
            response.json(200, JSONObject()
                .put("id", id).put("object", "chat.completion").put("created", created).put("model", result.modelId)
                .put("choices", JSONArray().put(JSONObject().put("index", 0)
                    .put("message", JSONObject().put("role", "assistant").put("content", result.text)).put("finish_reason", finishReason(result))))
                .put("usage", usage(result))
                .put("nimbus", JSONObject().put("backend", result.backend).put("generation_ms", result.generationMilliseconds)))
        }
    }

    private fun finishReason(result: RuntimeGenerationResult) = if (result.cutOff) "length" else "stop"

    private fun usage(result: RuntimeGenerationResult) = JSONObject()
        .put("prompt_tokens", result.promptTokens).put("completion_tokens", result.outputTokens).put("total_tokens", result.promptTokens + result.outputTokens)

    private fun chunk(id: String, created: Long, delta: JSONObject, finish: String?) = JSONObject()
        .put("id", id).put("object", "chat.completion.chunk").put("created", created)
        .put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta).put("finish_reason", finish ?: JSONObject.NULL)))

    private fun sessionConfig(sessionId: String, body: JSONObject, grant: EndpointGrant, system: String?, capabilities: Set<ModelCapability>) = JSONObject()
        .put(InferenceProtocol.FIELD_SESSION_ID, sessionId)
        .put(InferenceProtocol.FIELD_CLIENT_NAME, grant.appLabel.ifBlank { grant.packageName }.take(120))
        .put(InferenceProtocol.FIELD_SYSTEM_PROMPT, system?.takeIf { it.isNotBlank() } ?: DEFAULT_SYSTEM_PROMPT)
        .put(InferenceProtocol.FIELD_CAPABILITIES, JSONArray(capabilities.map { it.name }))
        .apply {
            (body.opt("max_completion_tokens") ?: body.opt("max_tokens"))?.let { put(InferenceProtocol.FIELD_MAX_OUTPUT_TOKENS, (it as? Number)?.toInt() ?: 0) }
            if (body.has("temperature")) put(InferenceProtocol.FIELD_TEMPERATURE, body.optDouble("temperature"))
            if (body.has("top_p")) put(InferenceProtocol.FIELD_TOP_P, body.optDouble("top_p"))
            if (body.has("seed")) put(InferenceProtocol.FIELD_SEED, body.optInt("seed"))
        }

    internal class ChatTurn(val role: String, val content: Any?)
    private class ParsedChat(val system: String, val history: List<Pair<String, String>>, val last: ChatTurn)
    internal class UserContent(val text: String, val attachments: List<ChatAttachment>, val capabilities: Set<ModelCapability>)

    private fun parseChatMessages(messages: JSONArray): ParsedChat {
        val turns = (0 until messages.length()).map { index ->
            val item = messages.optJSONObject(index) ?: throw HttpError(400, "invalid_request_error", "invalid_message", "Each message must be an object")
            ChatTurn(item.optString("role"), item.opt("content"))
        }
        val system = turns.filter { it.role == "system" || it.role == "developer" }.joinToString("\n") { textOf(it.content) }
        val dialog = turns.filter { it.role == "user" || it.role == "assistant" }
        val last = dialog.lastOrNull()?.takeIf { it.role == "user" }
            ?: throw HttpError(400, "invalid_request_error", "last_message_not_user", "The last message must have role user")
        val history = dialog.dropLast(1).map { (if (it.role == "assistant") RUNTIME_HISTORY_MODEL_ROLE else "user") to textOf(it.content) }
        if (history.size > MAX_HISTORY_TURNS || history.sumOf { it.second.length } > MAX_HISTORY_CHARACTERS) {
            throw HttpError(400, "invalid_request_error", "history_too_long", "Send at most $MAX_HISTORY_TURNS earlier turns and $MAX_HISTORY_CHARACTERS characters; use /v1/nimbus/sessions for long conversations")
        }
        return ParsedChat(system, history, last)
    }

    internal fun textOf(content: Any?): String = when (content) {
        is String -> content
        is JSONArray -> (0 until content.length()).mapNotNull { content.optJSONObject(it) }
            .filter { it.optString("type") in setOf("text", "input_text", "output_text") }.joinToString("\n") { it.optString("text") }
        else -> ""
    }

    /** Text plus image and audio parts. Only inline data is accepted; the runtime never fetches URLs. */
    internal fun userContent(turn: ChatTurn, grant: EndpointGrant, files: MutableList<File>): UserContent {
        val attachments = mutableListOf<ChatAttachment>()
        val capabilities = mutableSetOf(ModelCapability.TEXT)
        val limits = RuntimeSettingsStore(context).load()
        (turn.content as? JSONArray)?.let { parts ->
            val count = (0 until parts.length()).count { parts.optJSONObject(it)?.optString("type") in setOf("image_url", "input_image", "input_audio") }
            if (count > limits.maxImages) throw HttpError(400, "invalid_request_error", "too_many_attachments", "Send at most ${limits.maxImages} images or audio clips per message")
            for (index in 0 until parts.length()) {
                val part = parts.optJSONObject(index) ?: continue
                when (part.optString("type")) {
                    "image_url", "input_image" -> {
                        requireScope(grant, EndpointScope.VISION)
                        // Chat Completions nests the URL; the Responses API puts it on the part.
                        val url = part.optJSONObject("image_url")?.optString("url") ?: part.optString("image_url")
                        if (!url.startsWith("data:image/")) throw HttpError(400, "invalid_request_error", "image_not_inline", "Send images as data:image/...;base64 URLs")
                        attachments += ChatAttachment(writeTemp(url.substringAfter("base64,"), ".image", files, limits.maxAttachmentMegabytes).absolutePath, "image-$index", ModelCapability.VISION)
                        capabilities += ModelCapability.VISION
                    }
                    "input_audio" -> {
                        requireScope(grant, EndpointScope.AUDIO)
                        val data = part.optJSONObject("input_audio")?.optString("data").orEmpty()
                        attachments += ChatAttachment(writeTemp(data, ".audio", files, limits.maxAttachmentMegabytes).absolutePath, "audio-$index", ModelCapability.AUDIO)
                        capabilities += ModelCapability.AUDIO
                    }
                }
            }
        }
        val text = textOf(turn.content).ifBlank { if (attachments.isEmpty()) "" else "Respond to the attached input." }
        if (text.isBlank()) throw HttpError(400, "invalid_request_error", "empty_message", "The user message has no content")
        if (text.length > MAX_MESSAGE_CHARACTERS) throw HttpError(400, "invalid_request_error", "message_too_long", "The message is longer than $MAX_MESSAGE_CHARACTERS characters")
        return UserContent(text, attachments, capabilities)
    }

    private fun writeTemp(base64: String, suffix: String, files: MutableList<File>, limitMegabytes: Int): File {
        // Base64 holds 3 bytes in 4 characters; check the size before decoding.
        if (base64.length / 4L * 3 > limitMegabytes * 1_048_576L) {
            throw HttpError(413, "invalid_request_error", "attachment_too_large", "Attachments are limited to $limitMegabytes MB")
        }
        val bytes = runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrElse {
            throw HttpError(400, "invalid_request_error", "invalid_base64", "Attachment data is not valid base64")
        }
        val directory = File(context.cacheDir, ATTACHMENT_DIRECTORY).apply { mkdirs() }
        return File.createTempFile("http-", suffix, directory).also { it.writeBytes(bytes); files += it }
    }

    internal fun requireScope(grant: EndpointGrant, scope: EndpointScope) {
        if (scope !in grant.scopes) throw HttpError(403, "permission_error", "missing_scope", "This app was not allowed to: ${scope.label.lowercase()}")
    }

    private fun HttpRequest.json(): JSONObject = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrElse {
        throw HttpError(400, "invalid_request_error", "invalid_json", "The request body is not a JSON object")
    }

    private fun readHead(input: BufferedInputStream): HttpRequest {
        fun line(): String {
            val bytes = java.io.ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1 || b == '\n'.code) break
                if (b != '\r'.code) bytes.write(b)
                if (bytes.size() > MAX_HEADER_LINE) throw HttpError(431, "invalid_request_error", "header_too_large", "Header line too long")
            }
            return bytes.toString(Charsets.ISO_8859_1.name())
        }
        val start = line().split(' ')
        if (start.size < 3) throw HttpError(400, "invalid_request_error", "bad_request", "Malformed request line")
        val headers = HashMap<String, String>()
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            if (headers.size > 64) throw HttpError(431, "invalid_request_error", "too_many_headers", "Too many headers")
            headers[header.substringBefore(':').trim().lowercase()] = header.substringAfter(':', "").trim()
        }
        return HttpRequest(start[0].uppercase(), start[1], headers)
    }

    private fun discardBody(input: BufferedInputStream, headers: Map<String, String>) {
        var left = (headers["content-length"]?.toLongOrNull() ?: 0L).coerceAtMost(MAX_BODY_BYTES)
        val buffer = ByteArray(16 * 1024)
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) return
            left -= n
        }
    }

    private fun readBody(input: BufferedInputStream, headers: Map<String, String>): ByteArray {
        val length = headers["content-length"]?.toLongOrNull() ?: 0L
        if (length < 0 || length > MAX_BODY_BYTES) throw HttpError(413, "invalid_request_error", "body_too_large", "The request body is larger than ${MAX_BODY_BYTES / 1_048_576} MB")
        val body = ByteArray(length.toInt())
        var read = 0
        while (read < body.size) {
            val n = input.read(body, read, body.size - read)
            if (n < 0) throw IOException("Body ended early")
            read += n
        }
        return body
    }

    internal class Response(private val output: OutputStream) {
        private var started = false

        fun json(status: Int, body: JSONObject) {
            if (started) return event(JSONObject().put("type", "error").put("error", body.optJSONObject("error"))).also { done() }
            started = true
            val bytes = body.toString().toByteArray()
            output.write("HTTP/1.1 $status ${reason(status)}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
            output.write(bytes)
            output.flush()
        }

        fun startEvents() {
            started = true
            output.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
            output.flush()
        }

        fun event(data: JSONObject) {
            output.write("data: $data\n\n".toByteArray())
            output.flush()
        }

        fun done() {
            output.write("data: [DONE]\n\n".toByteArray())
            output.flush()
        }

        private fun reason(status: Int) = when (status) {
            200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"
            413 -> "Payload Too Large"; 429 -> "Too Many Requests"; 431 -> "Request Header Fields Too Large"
            501 -> "Not Implemented"; 503 -> "Service Unavailable"; else -> "Error"
        }
    }

    companion object {
        const val DEFAULT_PORT = BuildConfig.ENDPOINT_PORT
        const val LOCAL_SOCKET_NAME = BuildConfig.ENDPOINT_SOCKET
        private const val MAX_HEADER_LINE = 8_192
        private const val WORKERS = 4
        private const val QUEUED_CONNECTIONS = 8
        private const val MAX_CONCURRENT_PER_APP = 2
        private const val READ_TIMEOUT_MILLIS = 15_000
        private const val MAX_HISTORY_TURNS = 200
        private const val MAX_HISTORY_CHARACTERS = 200_000
        private const val ATTACHMENT_DIRECTORY = "endpoint_attachments"
        private const val MAX_BODY_BYTES = 24L * 1_048_576
        private const val DEFAULT_SYSTEM_PROMPT = "You are a helpful, accurate, private on-device assistant."
    }
}

/**
 * Serves one connection and closes it. The caller can leave at any moment, also while its error answer is written;
 * that ends this connection and nothing else.
 */
internal fun serveCaller(socket: java.io.Closeable, work: () -> Unit) {
    try {
        socket.use { work() }
    } catch (_: IOException) {
        // The caller went away.
    }
}

internal fun errorBody(type: String, code: String, message: String?) =
    JSONObject().put("error", JSONObject().put("type", type).put("code", code).put("message", message ?: "Request failed"))

/** HTTP status and OpenAI error type for a runtime error code. */
internal fun statusFor(code: String): Pair<Int, String> = when (code) {
    "SESSION_NOT_FOUND" -> 404 to "invalid_request_error"
    "SESSION_LIMIT", "QUEUE_FULL", "SESSION_BUSY" -> 429 to "rate_limit_error"
    "TOO_HOT", "MODEL_NOT_READY", "OUT_OF_MEMORY", "NOT_ENOUGH_MEMORY", "REQUEST_TIMEOUT" -> 503 to "server_error"
    "UNKNOWN_APP" -> 403 to "permission_error"
    else -> if (code.startsWith("INVALID") || code == "UNSUPPORTED_CAPABILITY" || code == "ATTACHMENT_TOO_LARGE") 400 to "invalid_request_error" else 500 to "server_error"
}
