package com.nimbus.ai.spike.npu

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.TextView
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Times one model on one backend.
 *
 * adb shell am start -n com.nimbus.ai.spike.npu/.SpikeActivity --es model /data/local/tmp/npu/model.litertlm
 *   --es backend npu|gpu|cpu --ei runs 5 --ei promptRepeat 12 --es label name
 * Result: files/results/<label>.json, and a "NpuSpike" log line.
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class SpikeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val status = TextView(this).apply { textSize = 16f; setPadding(48, 96, 48, 48); text = "Running" }
        setContentView(status)
        val model = intent.getStringExtra("model") ?: return
        val backendName = intent.getStringExtra("backend") ?: "npu"
        val runs = intent.getIntExtra("runs", 5)
        val repeat = intent.getIntExtra("promptRepeat", 12)
        val label = intent.getStringExtra("label") ?: backendName
        thread(name = "spike") {
            val result = runCatching { measure(model, backendName, runs, repeat) }
                .getOrElse { JSONObject().put("error", it.stackTraceToString().take(4000)) }
                .put("label", label).put("backend", backendName).put("model", File(model).name)
            File(filesDir, "results").apply { mkdirs() }.resolve("$label.json").writeText(result.toString(2))
            Log.i("NpuSpike", "DONE $label ${result.toString().take(3000)}")
            runOnUiThread { status.text = result.toString(2) }
        }
    }

    private fun measure(model: String, backendName: String, runs: Int, repeat: Int): JSONObject {
        ExperimentalFlags.enableBenchmark = true
        val backend = when (backendName) {
            "npu" -> Backend.NPU(applicationInfo.nativeLibraryDir)
            "gpu" -> Backend.GPU()
            else -> Backend.CPU()
        }
        val cache = File(cacheDir, "litertlm-$backendName").apply { mkdirs() }
        val loadStart = SystemClock.elapsedRealtime()
        val engine = Engine(EngineConfig(modelPath = model, backend = backend, maxNumTokens = intent.getIntExtra("context", 1_280), cacheDir = cache.absolutePath))
        engine.initialize()
        val loadMs = SystemClock.elapsedRealtime() - loadStart
        val prompt = buildString {
            append("Read these notes and then write a short summary of the household budget in five bullet points.\n")
            repeat(repeat) { i -> append("Note ${i + 1}: groceries cost 84 euros, rent was 950 euros, the electricity bill came to 63 euros, and 40 euros went to savings this week.\n") }
        }
        val samples = JSONArray()
        for (run in 0 until runs + 1) { // run 0 is the warm-up
            val conversation = engine.createConversation(
                ConversationConfig(systemInstruction = Contents.of("You are a concise assistant."), samplerConfig = SamplerConfig(1, 1.0, 0.0, 1), maxOutputToken = 128)
            )
            val started = SystemClock.elapsedRealtime()
            var first = -1L
            var chars = 0
            val done = CountDownLatch(1)
            var failure: Throwable? = null
            conversation.sendMessageStream(Message.user(prompt), object : MessageCallback {
                override fun onMessage(message: Message) {
                    if (first < 0) first = SystemClock.elapsedRealtime() - started
                    chars += message.toString().length
                }
                override fun onDone() = done.countDown()
                override fun onError(throwable: Throwable) { failure = throwable; done.countDown() }
            })
            done.await()
            failure?.let { throw it }
            val total = SystemClock.elapsedRealtime() - started
            val info = conversation.getBenchmarkInfo()
            conversation.close()
            if (run == 0) continue
            samples.put(JSONObject()
                .put("firstTokenMs", first).put("totalMs", total)
                .put("prefillTokens", info.lastPrefillTokenCount).put("decodeTokens", info.lastDecodeTokenCount)
                .put("prefillTokPerS", info.lastPrefillTokensPerSecond).put("decodeTokPerS", info.lastDecodeTokensPerSecond))
        }
        engine.close()
        return JSONObject().put("loadMs", loadMs).put("samples", samples)
    }
}
