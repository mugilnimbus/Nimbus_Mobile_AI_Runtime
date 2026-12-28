package com.nimbus.ai.runtime.server.settings

import android.content.Context
import com.nimbus.ai.runtime.control.ServerSettings
import com.nimbus.ai.runtime.models.RuntimeBackend

/** The settings record. Only the server process uses it: Android does not keep one settings file right for two processes. */
internal class SettingsStore(private val context: Context) {
    private val record = context.getSharedPreferences("server_settings", Context.MODE_PRIVATE)

    @Volatile var current: ServerSettings = read()
        private set

    /** Throws an [IllegalArgumentException] if [value] is not allowed. */
    @Synchronized fun set(key: String, value: Any?) {
        val changed = current.with(key, value)
        write(changed)
        current = changed
    }

    private fun read(): ServerSettings {
        if (record.all.isEmpty()) {
            // The first start after an update from 1.x. The old file stays, so going back to 1.3 is possible.
            return settingsFrom1x(context.getSharedPreferences("runtime_settings_v2", Context.MODE_PRIVATE).all).also(::write)
        }
        return record.all.entries.fold(ServerSettings()) { settings, (key, value) -> runCatching { settings.with(key, value) }.getOrDefault(settings) }
    }

    private fun write(settings: ServerSettings) {
        record.edit().apply {
            settings.toMap().forEach { (key, value) ->
                when (value) { is Int -> putInt(key, value); is Boolean -> putBoolean(key, value); else -> putString(key, value.toString()) }
            }
        }.apply()
    }
}

/** The settings that 2.0 keeps, from the file of 1.x. The client now sends the others with each request. */
internal fun settingsFrom1x(old: Map<String, Any?>): ServerSettings {
    val defaults = ServerSettings()
    val context = (old["context"] as? Int)?.takeUnless { it == 16_384 && (old["context_default_version"] as? Int ?: 0) < 1 }
    val idle = (old["idle_unload_minutes"] as? Int)?.takeUnless { it == 10 && (old["idle_default_version"] as? Int ?: 0) < 1 }
    return ServerSettings(
        contextTokens = if (context == null) defaults.contextTokens else ServerSettings.CONTEXT_CHOICES.firstOrNull { it >= context } ?: ServerSettings.CONTEXT_CHOICES.last(),
        idleMinutes = if (old["keep_warm"] == false) 1 else (idle ?: defaults.idleMinutes).coerceIn(0, ServerSettings.MAX_IDLE_MINUTES),
        backend = RuntimeBackend.entries.firstOrNull { it.name == old["backend"] } ?: defaults.backend,
        mtp = old["mtp"] as? Boolean ?: defaults.mtp,
        tryItInstructions = (old["system_prompt"] as? String)?.take(ServerSettings.MAX_INSTRUCTIONS) ?: defaults.tryItInstructions
    )
}
