package com.nimbus.ai.runtime

import android.app.Activity
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class NpuProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        val name = intent.getStringExtra("engine") ?: "nimbus"
        val context = intent.getIntExtra("context", 8192)
        val end = System.currentTimeMillis() + 1000L * intent.getIntExtra("seconds", 80)
        val store = RuntimeModelStore(app)
        val pack = store.installed().single { it.isNpuPack }
        val other = intent.getStringExtra("model")?.let { File(app.getExternalFilesDir(null), it) }
        val draft = { _: InstalledModel -> if (other == null) store.companionFor(pack) else null }
        val engine: TextEngine = when (name) { "geniex" -> GenieXTextEngine(app, draft); "gpu" -> LiteRtTextEngine(app); else -> NpuTextEngine(app, draft) }
        // "gpu" runs an installed LiteRT-LM model by id, such as gemma-4-e4b-it.
        val gpuModel = if (name == "gpu") store.installed().single { it.id == intent.getStringExtra("model") } else null
        val events = object : EngineEvents {
            override fun log(message: String) = Unit
            override fun loaded(backend: String, milliseconds: Long, note: String) { Log.i("NpuDevice", "[$name] loaded in $milliseconds ms") }
        }
        CoroutineScope(Dispatchers.Default).launch {
            var n = 0
            runCatching {
                while (System.currentTimeMillis() < end) {
                    val r = engine.generate(EngineRequest(RuntimeSessionKey(1, "probe"), gpuModel ?: pack, gpuModel?.let(store::fileFor) ?: other ?: store.fileFor(pack), EngineProfile(setOf(ModelCapability.TEXT), context, 1, true),
                        RuntimeSettings(temperature = 0.0, maxOutputTokens = 200, contextTokens = context), "", emptyList(), emptyList(), 0,
                        RuntimeHistoryMessage("user", "Tell story ${++n} about a lighthouse keeper."), emptyList(), null), events) {}
                    Log.i("NpuDevice", "[$name] answer $n: ${r.outputTokens} tokens, %.1f tok/s".format(r.decodeTokensPerSecond))
                }
            }.onFailure { Log.i("NpuDevice", "[$name] failed: $it") }
            engine.release()
            Log.i("NpuDevice", "[$name] finished")
        }
    }
}
