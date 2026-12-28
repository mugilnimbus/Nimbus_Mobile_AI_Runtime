package com.nimbus.ai.runtime.server.gpu

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import com.nimbus.ai.runtime.models.RuntimeBackend

/**
 * Remembers a GPU attempt across process death. If the runtime starts, finds an attempt that never
 * finished and Android says the process crashed, that backend crashed it and AUTO stops using it. A process
 * that Android closed for memory, an update or a force stop says nothing about the backend.
 */
internal open class BackendCrashGuard(private val context: Context, private val kind: String) {
    private val prefs = context.getSharedPreferences("runtime_${kind}_guard", Context.MODE_PRIVATE)
    private val pending = "${kind}_attempt_pending"
    private val unsafe = "${kind}_crashed_this_phone"

    /** True when this backend is known to crash this phone. A pending mark from a crashed run becomes permanent here. */
    fun consumeCrashMark(): Boolean {
        if (prefs.getBoolean(pending, false) && kind !in attemptsInThisProcess) {
            prefs.edit().apply { if (lastExitWasCrash()) putBoolean(unsafe, true) }.putBoolean(pending, false).commit()
        }
        return prefs.getBoolean(unsafe, false)
    }

    fun markAttempt() {
        attemptsInThisProcess += kind
        prefs.edit().putBoolean(pending, true).commit()
    }

    fun clearAttempt() {
        if (prefs.getBoolean(pending, false)) prefs.edit().putBoolean(pending, false).commit()
    }

    /** Lets the user try the backend again from Settings after a driver update. */
    fun reset() = prefs.edit().clear().commit()

    fun knownUnsafe() = prefs.getBoolean(unsafe, false)

    private fun lastExitWasCrash(): Boolean {
        val exit = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 16)
                // The screen and the server are two processes, and only this one used the GPU.
                .firstOrNull { it.processName == android.app.Application.getProcessName() }
        }.getOrNull() ?: return false
        return exitBlamesBackend(exit.reason, exit.status, exit.description)
    }

    private companion object {
        val attemptsInThisProcess: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    }
}

/**
 * Whether the way a process ended points at the GPU it was using: a crash, a fatal signal other than
 * Android's own kill, or a phone maker's limit on the buffers the GPU uses ("used too many dmabuf resource").
 */
internal fun exitBlamesBackend(reason: Int, status: Int, description: String?): Boolean = when (reason) {
    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR -> true
    ApplicationExitInfo.REASON_SIGNALED -> status != SIGKILL
    else -> description?.contains("dmabuf", ignoreCase = true) == true
}

private const val SIGKILL = 9

internal class GpuCrashGuard(context: Context) : BackendCrashGuard(context, "gpu")

/** The pictures of the search model. Its own mark, because the chat model can use the GPU at the same moment. */
internal class SearchGpuCrashGuard(context: Context) : BackendCrashGuard(context, "search_gpu")

/** AUTO's backend order once a GPU crash on this phone is known. */
internal fun gpuAllowedOrder(order: List<RuntimeBackend>, gpuCrashed: Boolean): List<RuntimeBackend> =
    if (gpuCrashed) order.filter { it != RuntimeBackend.GPU }.ifEmpty { listOf(RuntimeBackend.CPU) } else order
