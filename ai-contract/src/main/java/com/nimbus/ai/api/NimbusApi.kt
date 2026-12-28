package com.nimbus.ai.api

/** Fixed names and numbers of the client contract: docs/API.md. */
object NimbusApi {
    const val VERSION = 2
    const val PACKAGE = "com.nimbus.ai.runtime"
    const val ACTION_SERVE = "com.nimbus.ai.action.SERVE"
    /** Wakes a frozen Nimbus AI: bind it if [ACTION_SERVE] does not connect in half a second. It gives no interface. */
    const val ACTION_WAKE = "com.nimbus.ai.action.WAKE"
    const val ACTION_ALLOW_APP = "com.nimbus.ai.action.ALLOW_APP"

    /** Extras of the Allow screen and of its result. */
    const val EXTRA_PERMISSIONS = "permissions"
    const val EXTRA_REASON = "reason"
    const val EXTRA_GRANTED = "granted"
    const val EXTRA_CODE = "code"
    const val REFUSED = "REFUSED"
    const val MAX_REASON_CHARACTERS = 200

    /** SHA-256 of the certificate that signs each release of Nimbus AI. */
    const val CERTIFICATE_SHA256 = "6b8360fc0d6159882b48774fec82db680eaf9a5ce2164d7a31f031dc9a0a573a"

    const val MAX_REQUEST_BYTES = 1_048_576
    const val MAX_EVENT_CHARACTERS = 32_768
    const val MAX_ATTACHMENTS = 4
    const val MAX_EMBEDDING_ATTACHMENTS = 16

    /** Events without an ack after which the server waits. */
    const val EVENT_WINDOW = 64
    const val MIN_TIMEOUT_MS = 5_000L
    const val MAX_TIMEOUT_MS = 600_000L
}

/** What the person can allow an app. The list can grow. */
object NimbusPermission {
    const val CHAT = "CHAT"
    const val IMAGES = "IMAGES"
    const val AUDIO = "AUDIO"
    const val EMBEDDINGS = "EMBEDDINGS"
    val ALL: List<String> = listOf(CHAT, IMAGES, AUDIO, EMBEDDINGS)
}

/** Final and progress events. A client ignores a type that it does not know. */
object NimbusEventType {
    const val QUEUED = "queued"
    const val LOADING = "loading"
    const val STARTED = "started"
    const val REASONING_DELTA = "reasoning_delta"
    const val TEXT_DELTA = "text_delta"
    const val TOOL_CALL = "tool_call"
    const val EMBEDDING = "embedding"
    const val COMPLETED = "completed"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}

/** Error codes. The last five come from the SDK, the others from the server. */
object NimbusErrorCode {
    const val ACCESS_REQUIRED = "ACCESS_REQUIRED"
    const val PERMISSION_MISSING = "PERMISSION_MISSING"
    const val INVALID_REQUEST = "INVALID_REQUEST"
    const val UNSUPPORTED_OPTION = "UNSUPPORTED_OPTION"
    const val UNSUPPORTED_INPUT = "UNSUPPORTED_INPUT"
    const val UNSUPPORTED_CLIENT = "UNSUPPORTED_CLIENT"
    const val INPUT_TOO_LARGE = "INPUT_TOO_LARGE"
    const val CONTEXT_EXCEEDED = "CONTEXT_EXCEEDED"
    const val NO_MODEL = "NO_MODEL"
    const val MODEL_LOAD_FAILED = "MODEL_LOAD_FAILED"
    const val NOT_ENOUGH_MEMORY = "NOT_ENOUGH_MEMORY"
    const val TOO_HOT = "TOO_HOT"
    const val BUSY = "BUSY"
    const val TIMEOUT = "TIMEOUT"
    const val ENGINE_FAILED = "ENGINE_FAILED"
    const val INTERNAL = "INTERNAL"

    const val NOT_INSTALLED = "NOT_INSTALLED"
    const val UNTRUSTED_SERVER = "UNTRUSTED_SERVER"
    const val API_NOT_SUPPORTED = "API_NOT_SUPPORTED"
    const val CANNOT_START = "CANNOT_START"
    const val SERVER_STOPPED = "SERVER_STOPPED"

    /** Every code of this version. The list can grow. */
    val ALL: List<String> = listOf(
        ACCESS_REQUIRED, PERMISSION_MISSING, INVALID_REQUEST, UNSUPPORTED_OPTION, UNSUPPORTED_INPUT, UNSUPPORTED_CLIENT, INPUT_TOO_LARGE, CONTEXT_EXCEEDED,
        NO_MODEL, MODEL_LOAD_FAILED, NOT_ENOUGH_MEMORY, TOO_HOT, BUSY, TIMEOUT, ENGINE_FAILED, INTERNAL,
        NOT_INSTALLED, UNTRUSTED_SERVER, API_NOT_SUPPORTED, CANNOT_START, SERVER_STOPPED
    )

    private val retryable = setOf(NOT_ENOUGH_MEMORY, TOO_HOT, BUSY, TIMEOUT, ENGINE_FAILED, CANNOT_START, SERVER_STOPPED)
    fun isRetryable(code: String) = code in retryable
}
