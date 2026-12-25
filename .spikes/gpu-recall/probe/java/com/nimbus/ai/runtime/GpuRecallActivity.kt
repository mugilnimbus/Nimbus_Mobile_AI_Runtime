package com.nimbus.ai.runtime

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.Content
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Asks for single facts from a list of [entries] lines; one engine setting per start. */
@OptIn(ExperimentalApi::class)
class GpuRecallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val app = applicationContext
        val id = intent.getStringExtra("model") ?: "gemma-4-e2b-it"
        val chip = intent.getStringExtra("chip") ?: "gpu"
        val type = intent.getStringExtra("type")
        val mtp = intent.getBooleanExtra("mtp", true)
        val context = intent.getIntExtra("context", 4096)
        val entries = intent.getIntExtra("entries", 151)
        val questions = intent.getIntExtra("questions", 12)
        val name = "$id $chip ${type ?: "default"} mtp=$mtp context=$context entries=$entries"
        if (chip == "app") { throughTheApp(id, context, entries, questions); return }
        CoroutineScope(Dispatchers.Default).launch {
            runCatching {
                val store = RuntimeModelStore(app)
                val file = store.fileFor(store.installed().single { it.id == id })
                ExperimentalFlags.enableSpeculativeDecoding = mtp
                ExperimentalFlags.enableBenchmark = true
                // Each precision has its own cache, so a stored GPU program cannot hide the setting.
                val cache = File(app.cacheDir, "recall-$chip-${type ?: "default"}").apply { mkdirs() }
                val started = System.currentTimeMillis()
                val engine = Engine(EngineConfig(file.absolutePath, if (chip == "cpu") Backend.CPU() else Backend.GPU(), null, null, context, null, cache.absolutePath,
                    type?.let(ActivationDataType::valueOf))).also(Engine::initialize)
                Log.i("GpuRecall", "[$name] loaded in ${System.currentTimeMillis() - started} ms")
                val notes = (1..entries).joinToString("\n") { "Entry $it: paid ${it * 3} euros for item number $it at shop ${it % 7}." }
                var right = 0
                val asked = (1..questions).map { it * entries / (questions + 1) }
                for (entry in asked) {
                    val chat = engine.createConversation(ConversationConfig(samplerConfig = SamplerConfig(1, 1.0, 0.0, 1), maxOutputToken = 8))
                    val text = StringBuilder()
                    chat.sendMessageAsync(Message.user("$notes\n\nHow much was paid in entry $entry? Answer with the number only.")).collect { r ->
                        r.contents.contents.filterIsInstance<Content.Text>().forEach { text.append(it.text) }
                    }
                    val info = chat.getBenchmarkInfo()
                    val ok = text.filter(Char::isDigit).toString() == "${entry * 3}"
                    if (ok) right++
                    Log.i("GpuRecall", "  $entry: want ${entry * 3}, got ${text.trim()} (${info.lastPrefillTokenCount} tokens, read %.0f, write %.0f tok/s)".format(info.lastPrefillTokensPerSecond, info.lastDecodeTokensPerSecond))
                    chat.close()
                }
                Log.i("GpuRecall", "[$name] RESULT $right of $questions")
                engine.close()
            }.onFailure { Log.i("GpuRecall", "[$name] RESULT failed: $it") }
        }
    }

    /** The same questions through the app's own engine, then one picture. */
    private fun throughTheApp(id: String, context: Int, entries: Int, questions: Int) {
        val app = applicationContext
        val name = "$id app context=$context entries=$entries"
        CoroutineScope(Dispatchers.Default).launch {
            val engine = LiteRtTextEngine(app)
            runCatching {
                val store = RuntimeModelStore(app)
                val model = store.installed().single { it.id == id }
                val events = object : EngineEvents {
                    override fun log(message: String) { Log.i("GpuRecall", message) }
                    override fun loaded(backend: String, milliseconds: Long, note: String) { Log.i("GpuRecall", "[$name] loaded on $backend in $milliseconds ms") }
                }
                val profile = EngineProfile(setOf(ModelCapability.TEXT, ModelCapability.VISION), context, 1, true)
                val settings = RuntimeSettings(temperature = 0.0, topK = 1, maxOutputTokens = 12, contextTokens = context)
                var session = 0L
                suspend fun ask(text: String, files: List<ChatAttachment> = emptyList()) = RuntimeSessionKey(1, "probe${++session}").let { key ->
                    engine.generate(EngineRequest(key, model, store.fileFor(model), profile, settings, "", emptyList(), emptyList(), 0,
                        RuntimeHistoryMessage("user", text), files, null), events) {}.also { engine.forget(key) }
                }
                val notes = (1..entries).joinToString("\n") { "Entry $it: paid ${it * 3} euros for item number $it at shop ${it % 7}." }
                var right = 0
                for (entry in (1..questions).map { it * entries / (questions + 1) }) {
                    val r = ask("$notes\n\nHow much was paid in entry $entry? Answer with the number only.")
                    if (r.text.filter(Char::isDigit) == "${entry * 3}") right++
                    Log.i("GpuRecall", "  $entry: want ${entry * 3}, got ${r.text.trim()} (${r.promptTokens} tokens, read %.0f, write %.0f tok/s)".format(r.prefillTokensPerSecond, r.decodeTokensPerSecond))
                }
                val picture = File(app.cacheDir, "recall.png")
                val bitmap = android.graphics.Bitmap.createBitmap(640, 320, android.graphics.Bitmap.Config.ARGB_8888)
                android.graphics.Canvas(bitmap).apply { drawColor(-1); drawText("TOTAL 47.30", 40f, 190f, android.graphics.Paint().apply { textSize = 100f }) }
                picture.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                val seen = ask("What amount is written in the picture? Answer with the number only.", listOf(ChatAttachment(picture.absolutePath, picture.name, ModelCapability.VISION))).text.trim()
                picture.delete()
                Log.i("GpuRecall", "[$name] RESULT $right of $questions, picture 47.30 read as $seen")
            }.onFailure { Log.i("GpuRecall", "[$name] RESULT failed: $it") }
            engine.release()
        }
    }
}
