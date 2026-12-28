package com.nimbus.ai.runtime.server.access

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.server.queue.Lane
import com.nimbus.ai.runtime.server.requests.Caller
import com.nimbus.ai.runtime.server.requests.ServerFailure
import org.json.JSONArray
import org.json.JSONObject

/**
 * Remembers which app was being answered, so a crash of the engine can be counted after the restart. An app whose
 * requests crash the engine again and again is paused, and the other apps go on. It holds no content.
 */
internal class CrashMarks(private val context: Context) {
    private val preferences = context.getSharedPreferences("crash_marks", Context.MODE_PRIVATE)
    private var crashes: List<Crash> = emptyList()

    init {
        val now = System.currentTimeMillis()
        crashes = runCatching {
            JSONArray(preferences.getString(CRASHES, "[]")).let { list -> (0 until list.length()).map { Crash.of(list.getJSONObject(it)) } }
        }.getOrDefault(emptyList())
        // With work in both lanes nothing tells which one crashed the process, so both count.
        val marks = Lane.entries.mapNotNull { lane -> runCatching { preferences.getString(running(lane), null)?.let { Crash.of(JSONObject(it)) } }.getOrNull() }
        marks.filter { engineCrashed(it.at) }.forEach { crashes = withCrash(crashes, it, now) }
        preferences.edit().apply { Lane.entries.forEach { remove(running(it)) } }.putString(CRASHES, JSONArray(crashes.map { it.toJson() }).toString()).commit()
    }

    /** Before the engine starts with a request. It waits for the disk, because the next step can end the process. */
    fun started(caller: Caller, requestId: String, lane: Lane) {
        preferences.edit().putString(running(lane), Crash(caller.packageName, requestId, System.currentTimeMillis()).toJson().toString()).commit()
    }

    fun ended(lane: Lane) = preferences.edit().remove(running(lane)).apply()

    /** Throws BUSY while the app is paused. */
    fun requireNotPaused(caller: Caller) {
        val left = pauseLeft(crashes, caller.packageName, System.currentTimeMillis())
        if (left > 0) throw ServerFailure(NimbusErrorCode.BUSY, "Two requests of this app stopped the engine, so it is paused", retryAfterMs = left)
    }

    private fun engineCrashed(since: Long): Boolean {
        val exit = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 16)
                .firstOrNull { it.processName == Application.getProcessName() }
        }.getOrNull() ?: return false
        return exit.timestamp >= since && isNativeCrash(exit.reason, exit.status)
    }

    private companion object {
        const val CRASHES = "crashes"
        fun running(lane: Lane) = "running_${lane.name.lowercase()}"
    }
}

/** A crash, or while it runs a request that could become one. [repeated] is true after the SDK's own repeat crashed too. */
internal data class Crash(val app: String, val requestId: String, val at: Long, val repeated: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("app", app).put("request", requestId).put("at", at).put("repeated", repeated)

    companion object {
        fun of(json: JSONObject) = Crash(json.getString("app"), json.getString("request"), json.getLong("at"), json.optBoolean("repeated"))
    }
}

/** The recent crashes with one more. The SDK sends a request once more with the same ID, and that repeat counts once. */
internal fun withCrash(crashes: List<Crash>, crash: Crash, now: Long): List<Crash> {
    // A time in the future means that the clock was changed.
    val recent = crashes.filter { now - it.at in 0..(CRASH_WINDOW_MS + PAUSE_MS) }
    val first = recent.firstOrNull { it.app == crash.app && it.requestId == crash.requestId && !it.repeated } ?: return recent + crash.copy(at = now)
    return recent - first + first.copy(repeated = true)
}

/** How long the app must still wait. The pause starts with the second crash inside the window. */
internal fun pauseLeft(crashes: List<Crash>, app: String, now: Long): Long {
    val times = crashes.filter { it.app == app && it.at <= now }.map { it.at }.sorted()
    val second = times.zipWithNext().lastOrNull { (one, two) -> two - one <= CRASH_WINDOW_MS }?.second ?: return 0
    return (second + PAUSE_MS - now).coerceAtLeast(0)
}

/** A fault in native code. An end by Android or by the person says nothing about the request. */
internal fun isNativeCrash(reason: Int, status: Int): Boolean =
    reason == ApplicationExitInfo.REASON_CRASH_NATIVE || (reason == ApplicationExitInfo.REASON_SIGNALED && status != SIGKILL)

private const val SIGKILL = 9
private const val CRASH_WINDOW_MS = 10 * 60_000L
private const val PAUSE_MS = 10 * 60_000L
