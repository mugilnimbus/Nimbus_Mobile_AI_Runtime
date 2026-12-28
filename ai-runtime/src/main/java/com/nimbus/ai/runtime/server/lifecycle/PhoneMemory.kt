package com.nimbus.ai.runtime.server.lifecycle

import android.app.ActivityManager
import android.content.Context
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.models.InstalledModel
import com.nimbus.ai.runtime.server.requests.ServerFailure
import kotlinx.coroutines.delay

/** The free memory of the phone, and the check before every load. */
internal class PhoneMemory(private val context: Context) {
    fun read(): ActivityManager.MemoryInfo? = runCatching {
        ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
    }.getOrNull()

    /** Throws NOT_ENOUGH_MEMORY if [model] does not fit. The memory of a model that just left can take a moment to come back. */
    suspend fun requireRoom(model: InstalledModel, contextTokens: Int) {
        repeat(CHECKS) { attempt ->
            val memory = read() ?: return
            if (memoryAllowsLoad(memory.availMem, memory.lowMemory, memoryNeed(model, contextTokens))) return
            if (attempt < CHECKS - 1) delay(500)
        }
        throw ServerFailure(NimbusErrorCode.NOT_ENOUGH_MEMORY, "The phone has too little free memory for ${model.name}. Close other apps")
    }

    private companion object { const val CHECKS = 4 }
}
