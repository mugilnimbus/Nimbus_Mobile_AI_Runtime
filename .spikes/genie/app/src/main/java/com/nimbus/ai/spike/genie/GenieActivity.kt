package com.nimbus.ai.spike.genie

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.TextView
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.ModelManagerWrapper
import com.geniex.sdk.bean.ChatMessage
import com.geniex.sdk.bean.ToolCall
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.HubSource
import com.geniex.sdk.bean.LlmCreateInput
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.ModelConfig
import com.geniex.sdk.bean.ModelPullInput
import com.geniex.sdk.bean.SamplerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * GenieX on the phone. One action per start; results go to files/results/<label>.json and a "GenieSpike" log line.
 *
 * --es action list                                        AI Hub models for SM8750 and the models already pulled
 * --es action pull  --es model <name> [--es hub aihub|local --es localPath <file>] [--es precision Q4_0]
 * --es action bench --es model <name> [--es unit npu|hybrid|gpu|cpu] [--ei runs 3] [--ei promptRepeat 12] [--ei ctx 4096]
 *   [--es spec draft-mtp --es draft <gguf>] [--ei hexMm 3 --ei hexFa 3 --ei hexFwht -1]
 */
class GenieActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status = TextView(this).apply { textSize = 14f; setPadding(48, 96, 48, 48); text = "Running" }
        setContentView(status)
        val action = intent.getStringExtra("action") ?: "list"
        val label = intent.getStringExtra("label") ?: action
        CoroutineScope(Dispatchers.IO).launch {
            val result = runCatching {
                if (intent.hasExtra("hexMm")) {
                    // Must run before init registers the llama.cpp plugin. -1 inherit, 0 off, 1 HVX, 2 FP16 HMX, 3 W8A8 HMX.
                    GenieXSdk.getInstance().setLlamaCppHexagonConfig(intent.getIntExtra("hexMm", -1), intent.getIntExtra("hexFwht", -1), intent.getIntExtra("hexFa", -1))
                }
                GenieXSdk.getInstance().init(this@GenieActivity)
                ModelManagerWrapper.init(File(filesDir, "geniex").apply { mkdirs() }.absolutePath).getOrThrow()
                when (action) {
                    "list" -> list()
                    "pull" -> pull()
                    "tools" -> tools()
                    else -> bench()
                }
            }.getOrElse { JSONObject().put("error", it.stackTraceToString().take(4000)) }.put("label", label).put("action", action)
            File(filesDir, "results").apply { mkdirs() }.resolve("$label.json").writeText(result.toString(2))
            Log.i("GenieSpike", "DONE $label ${result.toString().take(3500)}")
            runOnUiThread { status.text = result.toString(2) }
        }
    }

    private fun show(text: String) = runOnUiThread { status.text = text }

    private suspend fun list(): JSONObject {
        val chipset = runCatching { ModelManagerWrapper.detectChipset() }.getOrNull()
        val chipsets = ModelManagerWrapper.listChipsets().map { it.toString() }
        val hub = runCatching { ModelManagerWrapper.listHubModels(chipset).map { "${it.name} (${it.model_type})" } }.getOrElse { listOf(it.toString()) }
        return JSONObject().put("detectedChipset", chipset).put("chipsets", JSONArray(chipsets)).put("pulled", JSONArray(ModelManagerWrapper.list())).put("hubModels", JSONArray(hub))
    }

    private suspend fun pull(): JSONObject {
        val model = intent.getStringExtra("model")!!
        val aihub = intent.getStringExtra("hub") == "aihub"
        val input = ModelPullInput(
            model_name = model,
            precision = intent.getStringExtra("precision"),
            hub = when (intent.getStringExtra("hub")) { "aihub" -> HubSource.AIHUB; "local" -> HubSource.LOCALFS; else -> HubSource.AUTO },
            local_path = intent.getStringExtra("localPath"),
            hf_token = intent.getStringExtra("hfToken"),
            chipset = if (aihub) ModelManagerWrapper.detectChipset() else null,
            display_name = if (aihub) intent.getStringExtra("display") ?: model else null
        )
        val started = SystemClock.elapsedRealtime()
        var last = 0L
        var error: String? = null
        ModelManagerWrapper.pullFlow(input).collect { event ->
            when (event) {
                is ModelManagerWrapper.PullEvent.Progress -> {
                    val now = SystemClock.elapsedRealtime()
                    if (now - last > 5_000) {
                        last = now
                        val line = event.files.joinToString { it.toString() }
                        Log.i("GenieSpike", "PROGRESS $line".take(600)); show(line)
                    }
                }
                is ModelManagerWrapper.PullEvent.Error -> error = "${event.code} ${event.message}"
                else -> Unit
            }
        }
        error?.let { error(it) }
        return JSONObject().put("pulled", model).put("seconds", (SystemClock.elapsedRealtime() - started) / 1000)
            .put("paths", ModelManagerWrapper.getPaths(model).toString())
    }

    /** Native tool calls: what the chat template writes, the grammar it returns, and the raw reply. */
    private suspend fun tools(): JSONObject {
        val model = intent.getStringExtra("model")!!
        val paths = ModelManagerWrapper.getPaths(model) ?: error("Model not pulled: $model")
        val llm = LlmWrapper.builder().llmCreateInput(
            LlmCreateInput(model_path = paths.model_path, tokenizer_path = paths.tokenizer_path,
                config = ModelConfig(nCtx = 4_096), runtime_id = paths.runtime_id, compute_unit = intent.getStringExtra("unit") ?: "npu")
        ).build().getOrThrow()
        val tools = """[{"type":"function","function":{"name":"add_expense","description":"Prepare an expense card for the user to save.","parameters":{"type":"object","properties":{"amount":{"type":"number"},"category":{"type":"string"},"account":{"type":"string"},"note":{"type":"string"}},"required":["amount","account"]}}},{"type":"function","function":{"name":"spending_summary","description":"Total spending for a period.","parameters":{"type":"object","properties":{"period":{"type":"string","enum":["today","this_month"]}},"required":["period"]}}}]"""
        val out = JSONObject()
        val useGrammar = intent.getBooleanExtra("grammar", true)
        suspend fun turn(name: String, messages: Array<ChatMessage>) {
            val t = llm.applyChatTemplate(messages, tools, false).getOrThrow()
            val text = StringBuilder()
            llm.generateStreamFlow(prompt = t.formattedText, config = GenerationConfig(maxTokens = 160,
                samplerConfig = SamplerConfig(temperature = 0f, chatTemplateGrammar = if (useGrammar) t.chatTemplateGrammar else null))).collect { r ->
                when (r) { is LlmStreamResult.Token -> text.append(r.text); is LlmStreamResult.Error -> throw r.throwable; else -> Unit }
            }
            out.put(name, JSONObject().put("promptTail", t.formattedText.takeLast(1500)).put("promptHead", t.formattedText.take(1800))
                .put("grammar", t.chatTemplateGrammar?.toString()?.take(2500) ?: JSONObject.NULL).put("reply", text.toString()))
            llm.reset()
        }
        val system = ChatMessage("system", "You are a finance assistant. Use the tools when they help.")
        turn("call", arrayOf(system, ChatMessage("user", "I paid 4 euros for coffee from my Bank account.")))
        turn("query", arrayOf(system, ChatMessage("user", "How much did I spend this month?")))
        turn("plain", arrayOf(system, ChatMessage("user", "What is compound interest? One sentence.")))
        turn("result", arrayOf(system, ChatMessage("user", "How much did I spend this month?"),
            ChatMessage("assistant", "", listOf(ToolCall("call_1", "spending_summary", """{"period":"this_month"}"""))),
            ChatMessage("tool", """{"total":"312.40 EUR","entries":17}""", emptyList(), "call_1", "spending_summary")))
        llm.close()
        return out
    }

    private suspend fun bench(): JSONObject {
        val model = intent.getStringExtra("model")!!
        val paths = ModelManagerWrapper.getPaths(model) ?: error("Model not pulled: $model")
        val unit = intent.getStringExtra("unit")
        val runs = intent.getIntExtra("runs", 3)
        val repeat = intent.getIntExtra("promptRepeat", 12)
        val loadStart = SystemClock.elapsedRealtime()
        val llm = LlmWrapper.builder().llmCreateInput(
            LlmCreateInput(
                model_path = paths.model_path,
                tokenizer_path = paths.tokenizer_path,
                config = ModelConfig(
                    nCtx = intent.getIntExtra("ctx", 4_096),
                    spec_type = intent.getStringExtra("spec") ?: "",
                    spec_draft_model = intent.getStringExtra("draft") ?: "",
                    spec_n_max = intent.getIntExtra("specMax", 0)
                ),
                runtime_id = paths.runtime_id,
                compute_unit = unit
            )
        ).build().getOrThrow()
        val loadMs = SystemClock.elapsedRealtime() - loadStart
        val question = buildString {
            append("Read these notes and then write a short summary of the household budget in five bullet points.\n")
            repeat(repeat) { i -> append("Note ${i + 1}: groceries cost 84 euros, rent was 950 euros, the electricity bill came to 63 euros, and 40 euros went to savings this week.\n") }
        }
        val prompt = llm.applyChatTemplate(arrayOf(ChatMessage("system", "You are a concise assistant."), ChatMessage("user", question)), null, false).getOrThrow().formattedText
        val samples = JSONArray()
        var sampleText = ""
        val noReset = intent.getBooleanExtra("noReset", false)
        var history = arrayOf(ChatMessage("system", "You are a concise assistant."), ChatMessage("user", question))
        for (run in 0..runs) {
            if (!noReset) llm.reset()
            val runPrompt = if (noReset) llm.applyChatTemplate(history, null, false).getOrThrow().formattedText else prompt
            val text = StringBuilder()
            val started = SystemClock.elapsedRealtime()
            var first = -1L
            var profile: JSONObject? = null
            llm.generateStreamFlow(prompt = runPrompt, config = GenerationConfig(maxTokens = 128, samplerConfig = SamplerConfig(temperature = 0f))).collect { r ->
                when (r) {
                    is LlmStreamResult.Token -> { if (first < 0) first = SystemClock.elapsedRealtime() - started; text.append(r.text) }
                    is LlmStreamResult.Completed -> profile = JSONObject(r.profile.let { p ->
                        mapOf("ttftMs" to p.ttftMs, "draftTotal" to p.draftNTotal, "draftAccepted" to p.draftNAccepted, "promptTokens" to p.promptTokens, "generatedTokens" to p.generatedTokens, "totalPromptTokens" to p.totalPromptTokens,
                            "prefillTokPerS" to p.prefillSpeed, "decodeTokPerS" to p.decodingSpeed, "stop" to p.stopReason)
                    })
                    is LlmStreamResult.Error -> throw r.throwable
                }
            }
            if (noReset) history = history + ChatMessage("assistant", text.toString()) + ChatMessage("user", "Now give one more saving tip, run $run.")
            if (run == 0 && !noReset) continue
            sampleText = text.toString()
            samples.put((profile ?: JSONObject()).put("wallFirstTokenMs", first).put("wallTotalMs", SystemClock.elapsedRealtime() - started))
        }
        llm.close()
        return JSONObject().put("model", model).put("runtime", paths.runtime_id).put("unit", unit ?: "default")
            .put("loadMs", loadMs).put("samples", samples).put("answer", sampleText.take(600))
    }
}
