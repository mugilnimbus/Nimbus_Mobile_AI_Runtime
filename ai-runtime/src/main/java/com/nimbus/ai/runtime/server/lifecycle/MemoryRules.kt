package com.nimbus.ai.runtime.server.lifecycle

import android.content.ComponentCallbacks2
import android.os.PowerManager
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.models.InstalledModel
import com.nimbus.ai.runtime.models.isEmbedding
import com.nimbus.ai.runtime.server.requests.ServerFailure

/**
 * Whether a trim level means real memory pressure. UI_HIDDEN (20) only says Nimbus AI's screen closed, and
 * BACKGROUND (40) that the process joined the cached list; neither asks for memory, and unloading on them
 * dropped a model the person had just loaded as soon as they switched to another app.
 */
@Suppress("DEPRECATION")
internal fun trimReleasesEngine(level: Int): Boolean = when (level) {
    ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> true
    else -> level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
}

/** Why an idle engine must unload now, or null when it may stay. [limitMinutes] 0 means no time limit. */
internal fun idleUnloadReason(idleMilliseconds: Long, limitMinutes: Int, shortOfMemory: Boolean, appsGoneMilliseconds: Long? = null): String? = when {
    shortOfMemory -> "The phone is short of memory"
    limitMinutes > 0 && minOf(appsGoneMilliseconds ?: 0, idleMilliseconds) >= APPS_GONE_UNLOAD_MS -> "No app is connected"
    limitMinutes > 0 && idleMilliseconds >= limitMinutes * 60_000L -> "No requests for $limitMinutes min"
    else -> null
}

private const val APPS_GONE_UNLOAD_MS = 60_000L

/**
 * Whether an idle model must give its memory back. Android's own low-memory flag can come after Android already
 * stopped apps, so a clear fall since the model became idle also counts: another app is taking the memory.
 */
internal fun phoneNeedsMemory(availableBytes: Long, mostAvailableWhileIdle: Long, lowMemoryFlag: Boolean): Boolean =
    lowMemoryFlag || mostAvailableWhileIdle - availableBytes >= MEMORY_FALL_BYTES

private const val MEMORY_FALL_BYTES = 1_000_000_000L

/** The memory of Gemma 4 E4B on the GPU, measured in this app with a full context of this length. */
internal fun e4bMemory(contextTokens: Int): Long = when {
    contextTokens > 8_192 -> 7_950_000_000L
    contextTokens > 4_096 -> 5_380_000_000L
    else -> 4_350_000_000L
}

/**
 * The memory that must be free before a model loads. E2B was measured without its image and audio parts, so its value is a minimum.
 * For an imported model, the ratio of E4B to its file size counts. The search model is small and has no value: only Android's own
 * low-memory flag refuses it.
 */
internal fun memoryNeed(model: InstalledModel, contextTokens: Int): Long = when {
    model.isEmbedding -> 0L
    model.id == "gemma-4-e4b-it" -> e4bMemory(contextTokens)
    model.id == "gemma-4-e2b-it" -> 2_560_000_000L
    else -> model.bytes / 10 * 16
}

internal fun memoryAllowsLoad(availableBytes: Long, shortOfMemory: Boolean, neededBytes: Long): Boolean =
    !shortOfMemory && availableBytes >= neededBytes

/** A request refusal for the phone's thermal state, or null when it may run. */
internal fun thermalRefusal(status: Int): ServerFailure? =
    if (status >= PowerManager.THERMAL_STATUS_SEVERE) {
        ServerFailure(NimbusErrorCode.TOO_HOT, "The phone is too hot to run the model. Try again when it has cooled down", retryAfterMs = 60_000)
    } else null
