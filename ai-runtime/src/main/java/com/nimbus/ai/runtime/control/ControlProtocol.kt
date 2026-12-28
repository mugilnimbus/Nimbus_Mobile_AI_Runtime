package com.nimbus.ai.runtime.control

import com.nimbus.ai.runtime.DownloadState
import com.nimbus.ai.runtime.InstalledModel
import com.nimbus.ai.runtime.ModelCapability
import com.nimbus.ai.runtime.RuntimeBackend
import com.nimbus.ai.runtime.servingModel
import org.json.JSONArray
import org.json.JSONObject

/*
 * What the screen and the server process say to each other: commands one way, the whole state the other way.
 * Both sides are the same app version, so the format can change with each release.
 */

internal object ControlAction {
    const val LOAD_MODEL = "load_model"
    const val UNLOAD_MODEL = "unload_model"
    const val UNLOAD_SEARCH = "unload_search"
    const val SET_DEFAULT_MODEL = "set_default_model"
    const val DELETE_MODEL = "delete_model"
    const val DOWNLOAD_MODEL = "download_model"
    const val CANCEL_DOWNLOAD = "cancel_download"
    const val IMPORT_MODEL = "import_model"
    const val SET_SETTING = "set_setting"
    const val RETRY_GPU = "retry_gpu"
    const val GRANT = "grant"
    const val REVOKE = "revoke"
}

/** The settings of the server. Everything else about an answer comes from the client. */
internal data class ServerSettings(
    /** 16K takes 7 GB with Gemma 4 E4B on the GPU, and 8K takes 4.5 GB. */
    val contextTokens: Int = 8_192,
    /** Unload after this many minutes without a request; 0 means never. */
    val idleMinutes: Int = 5,
    val backend: RuntimeBackend = RuntimeBackend.AUTO,
    val mtp: Boolean = true,
    /** Leave out the oldest turns of a chat that is too long, for every app. */
    val rolling: Boolean = true,
    val tryItInstructions: String = "You are a helpful, accurate, private on-device assistant."
) {
    fun toMap(): Map<String, Any> = linkedMapOf(
        CONTEXT_TOKENS to contextTokens, IDLE_MINUTES to idleMinutes, BACKEND to backend.name, MTP to mtp, ROLLING to rolling, TRY_IT_INSTRUCTIONS to tryItInstructions
    )

    /** These settings with [key] changed. Throws an [IllegalArgumentException] for an unknown key or value. */
    fun with(key: String, value: Any?): ServerSettings = when (key) {
        CONTEXT_TOKENS -> copy(contextTokens = whole(value).also { require(it in CONTEXT_CHOICES) { "The context must be one of $CONTEXT_CHOICES" } })
        IDLE_MINUTES -> copy(idleMinutes = whole(value).also { require(it in 0..MAX_IDLE_MINUTES) { "The idle time must be 0 to $MAX_IDLE_MINUTES minutes" } })
        BACKEND -> copy(backend = requireNotNull(RuntimeBackend.entries.firstOrNull { it.name == value }) { "Unknown backend" })
        MTP -> copy(mtp = requireNotNull(value as? Boolean) { "$MTP must be true or false" })
        ROLLING -> copy(rolling = requireNotNull(value as? Boolean) { "$ROLLING must be true or false" })
        TRY_IT_INSTRUCTIONS -> copy(tryItInstructions = requireNotNull(value as? String) { "The instruction must be text" }.also {
            require(it.length <= MAX_INSTRUCTIONS) { "The instruction has more than $MAX_INSTRUCTIONS characters" }
        })
        else -> throw IllegalArgumentException("Unknown setting")
    }

    private fun whole(value: Any?): Int = requireNotNull(value as? Int) { "The value must be a whole number" }

    companion object {
        const val CONTEXT_TOKENS = "context_tokens"
        const val IDLE_MINUTES = "idle_minutes"
        const val BACKEND = "backend"
        const val MTP = "mtp"
        const val ROLLING = "rolling_context"
        const val TRY_IT_INSTRUCTIONS = "try_it_instructions"
        val CONTEXT_CHOICES = listOf(4_096, 8_192, 16_384)
        val IDLE_CHOICES = listOf(2, 5, 30, 0)
        const val MAX_IDLE_MINUTES = 240
        const val MAX_INSTRUCTIONS = 4_000
    }
}

/** What happens with the model in memory. */
internal data class EngineState(
    val loadedId: String? = null,
    /** The person loaded it, so it answers in place of the default model until it leaves. */
    val loadedByHand: Boolean = false,
    val backend: String? = null,
    val loadMs: Long = 0,
    /** The model that is being loaded now. */
    val loadingName: String? = null,
    val lastUnload: String? = null
)

/** A request that waits or runs. [app] is a package name. */
internal data class OpenRequest(val app: String, val arrivedAt: Long)

/** A request that ended. [ending] is a finish reason or an error code. It never holds any content. */
internal data class RecentRequest(
    val app: String,
    val endedAt: Long,
    val durationMs: Long,
    val ending: String,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val contextUsedTokens: Int? = null,
    val readPerSecond: Double = 0.0,
    val writtenPerSecond: Double = 0.0
)

/** One refused or failed command. [id] tells two equal problems apart. */
internal data class Problem(val id: Int, val code: String, val message: String)

internal data class ServerState(
    val models: List<InstalledModel> = emptyList(),
    val defaultId: String? = null,
    val engine: EngineState = EngineState(),
    /** The search model is in memory. */
    val searchLoaded: Boolean = false,
    val download: DownloadState? = null,
    /** Slow work on a model file, such as a check or an import, in words for the person. */
    val fileWork: String? = null,
    val running: OpenRequest? = null,
    val waiting: List<OpenRequest> = emptyList(),
    /** Newest first. */
    val recent: List<RecentRequest> = emptyList(),
    val settings: ServerSettings = ServerSettings(),
    /** The models whose file is not the one that was installed. */
    val damaged: Set<String> = emptySet(),
    /** The apps that the person allowed and that are still installed. */
    val apps: List<AppGrant> = emptyList(),
    /** The GPU crashed the server on this phone, so AUTO uses the CPU. */
    val gpuBlocked: Boolean = false,
    val problem: Problem? = null
) {
    /** The model that answers the next request. */
    val serving: InstalledModel?
        get() = servingModel(engine.loadedId.takeIf { engine.loadedByHand }, models.firstOrNull { it.id == defaultId }, models)

    fun toJson(): JSONObject = JSONObject()
        .put("models", JSONArray(models.map { it.toJson() })).putOpt("default", defaultId)
        .put("engine", JSONObject().putOpt("loaded", engine.loadedId).put("by_hand", engine.loadedByHand).putOpt("backend", engine.backend)
            .put("load_ms", engine.loadMs).putOpt("loading", engine.loadingName).putOpt("last_unload", engine.lastUnload))
        .put("search_loaded", searchLoaded)
        .putOpt("download", download?.let {
            JSONObject().put("model", it.modelId).put("id", it.downloadId).put("bytes", it.downloadedBytes).put("total", it.totalBytes)
                .put("status", it.status).put("reason", it.reason)
        })
        .putOpt("file_work", fileWork)
        .putOpt("running", running?.let(::open)).put("waiting", JSONArray(waiting.map(::open)))
        .put("recent", JSONArray(recent.map { it.toJson() }))
        .put("settings", JSONObject(settings.toMap())).put("damaged", JSONArray(damaged.toList())).put("gpu_blocked", gpuBlocked)
        .put("apps", JSONArray(apps.map { it.toJson() }))
        .putOpt("problem", problem?.let { JSONObject().put("id", it.id).put("code", it.code).put("message", it.message) })

    private fun open(request: OpenRequest) = JSONObject().put("app", request.app).put("arrived", request.arrivedAt)

    companion object {
        fun of(json: JSONObject): ServerState {
            val engine = json.getJSONObject("engine")
            val settings = json.getJSONObject("settings")
            return ServerState(
                models = json.getJSONArray("models").objects().map(::installedModel),
                defaultId = json.text("default"),
                engine = EngineState(engine.text("loaded"), engine.getBoolean("by_hand"), engine.text("backend"), engine.getLong("load_ms"), engine.text("loading"), engine.text("last_unload")),
                searchLoaded = json.getBoolean("search_loaded"),
                download = json.optJSONObject("download")?.let {
                    DownloadState(it.getString("model"), it.getLong("id"), it.getLong("bytes"), it.getLong("total"), it.getInt("status"), it.getInt("reason"))
                },
                fileWork = json.text("file_work"),
                running = json.optJSONObject("running")?.let(::open),
                waiting = json.getJSONArray("waiting").objects().map(::open),
                recent = json.getJSONArray("recent").objects().map(::recentRequest),
                settings = settings.keys().asSequence().fold(ServerSettings()) { read, key -> read.with(key, settings.get(key)) },
                damaged = json.getJSONArray("damaged").let { list -> (0 until list.length()).map(list::getString).toSet() },
                apps = json.getJSONArray("apps").objects().map(AppGrant::of),
                gpuBlocked = json.getBoolean("gpu_blocked"),
                problem = json.optJSONObject("problem")?.let { Problem(it.getInt("id"), it.getString("code"), it.getString("message")) }
            )
        }

        private fun open(json: JSONObject) = OpenRequest(json.getString("app"), json.getLong("arrived"))
        private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
        private fun JSONObject.text(name: String) = if (isNull(name)) null else getString(name)
    }
}

internal fun RecentRequest.toJson(): JSONObject = JSONObject().put("app", app).put("ended", endedAt).put("ms", durationMs).put("ending", ending).putOpt("input", inputTokens)
    .putOpt("output", outputTokens).putOpt("context", contextUsedTokens).put("read", readPerSecond).put("written", writtenPerSecond)

internal fun recentRequest(json: JSONObject): RecentRequest {
    fun number(name: String) = if (json.isNull(name)) null else json.getInt(name)
    return RecentRequest(json.getString("app"), json.getLong("ended"), json.getLong("ms"), json.getString("ending"), number("input"), number("output"), number("context"),
        json.getDouble("read"), json.getDouble("written"))
}

/** Also the format of the model list that the server stores, so its names stay as in 1.x. */
internal fun InstalledModel.toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("file", fileName)
    .put("bytes", bytes).put("sha", sha256).put("context", contextWindow).put("license", license).put("source", source)
    .put("accelerates", accelerates ?: "").put("capabilities", JSONArray(capabilities.map(ModelCapability::name)))

internal fun installedModel(item: JSONObject): InstalledModel {
    val names = item.getJSONArray("capabilities")
    return InstalledModel(
        item.getString("id"), item.getString("name"), item.getString("file"), item.getLong("bytes"), item.optString("sha"),
        (0 until names.length()).mapNotNull { runCatching { ModelCapability.valueOf(names.getString(it)) }.getOrNull() }.toSet(),
        item.optInt("context", 4096), item.optString("license", "Unknown"), item.optString("source", "Unknown"),
        item.optString("accelerates").takeIf { it.isNotBlank() }
    )
}
