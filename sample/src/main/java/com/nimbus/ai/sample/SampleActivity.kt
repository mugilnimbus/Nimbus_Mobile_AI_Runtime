package com.nimbus.ai.sample

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.nimbus.ai.sdk.AccessRequest
import com.nimbus.ai.sdk.Attachment
import com.nimbus.ai.sdk.Availability
import com.nimbus.ai.sdk.EmbeddingInput
import com.nimbus.ai.sdk.NimbusAccessContract
import com.nimbus.ai.sdk.NimbusClient
import com.nimbus.ai.sdk.NimbusEvent
import com.nimbus.ai.sdk.NimbusRequest
import com.nimbus.ai.sdk.NimbusTarget
import com.nimbus.ai.sdk.NimbusException
import com.nimbus.ai.sdk.Permission
import com.nimbus.ai.sdk.Priority
import com.nimbus.ai.sdk.Tool
import com.nimbus.ai.sdk.Turn
import com.nimbus.ai.sdk.video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** A chat in about a hundred lines: the app keeps the conversation and sends all of it with each question. */
class SampleActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val target by lazy { if (BuildConfig.USE_DEV) NimbusTarget.dev(BuildConfig.DEV_CERTIFICATE.ifEmpty(::ownCertificate)) else NimbusTarget.Release }
    private val askAccess by lazy {
        activityResultRegistry.register("access", this, NimbusAccessContract(target)) { granted ->
            log("granted", granted.toString())
            showAvailability()
        }
    }
    private lateinit var nimbus: NimbusClient
    private lateinit var output: TextView
    private lateinit var question: EditText
    private var conversation = listOf<Turn>()
    private var answer: Job? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        nimbus = NimbusClient(this, target)
        askAccess
        question = EditText(this).apply { hint = "Ask something" }
        output = TextView(this).apply { textSize = 16f; setTextIsSelectable(true) }
        val send = Button(this).apply { text = "Send"; setOnClickListener { ask(question.text.toString()) } }
        val stop = Button(this).apply { text = "Stop"; setOnClickListener { answer?.cancel() } }
        val access = Button(this).apply { text = "Ask for access"; setOnClickListener { askAccess.launch(AccessRequest(reason = "Answers your questions in this sample")) } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(32, 32, 32, 32)
            addView(question, MATCH_PARENT, WRAP_CONTENT)
            addView(LinearLayout(context).apply { addView(send); addView(stop); addView(access) })
            addView(ScrollView(context).apply { addView(output) }, MATCH_PARENT, MATCH_PARENT)
        })
        showAvailability()
        if (BuildConfig.DEBUG) runTest(intent)
    }

    private fun showAvailability() {
        scope.launch {
            val availability = nimbus.availability()
            output.text = if (availability == Availability.READY) "${nimbus.status().modelName} is ready" else "Nimbus AI: $availability"
            log("availability", availability.name)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (BuildConfig.DEBUG) runTest(intent)
    }

    override fun onDestroy() {
        scope.cancel()
        nimbus.close()
        super.onDestroy()
    }

    private fun ask(text: String, attachments: List<Attachment> = emptyList(), request: (List<Turn>) -> NimbusRequest = { NimbusRequest(it, "Answer briefly.", conversationKey = "chat") }) {
        if (text.isBlank() || answer?.isActive == true) return
        val asked = if (conversation.lastOrNull() is Turn.ToolResult) conversation else conversation + Turn.User(text, attachments)
        answer = scope.launch {
            val written = StringBuilder()
            val reasoning = StringBuilder()
            val calls = mutableListOf<Turn>()
            val started = SystemClock.elapsedRealtime()
            fun time() = SystemClock.elapsedRealtime() - started
            try {
                nimbus.respond(request(asked)).collect { event ->
                    when (event) {
                        is NimbusEvent.TextDelta -> {
                            if (written.isEmpty()) log("first", "${time()} ms")
                            written.append(event.text)
                            output.text = written
                        }
                        is NimbusEvent.ReasoningDelta -> { if (reasoning.isEmpty()) log("thinking", "${time()} ms"); reasoning.append(event.text) }
                        is NimbusEvent.ToolCall -> {
                            log("event", "${time()} ms $event")
                            calls += Turn.ToolCall(event.callId, event.name, event.arguments)
                        }
                        is NimbusEvent.Completed -> {
                            conversation = asked + listOfNotNull(written.takeIf { it.isNotEmpty() }?.let { Turn.Assistant(it.toString()) }) + calls
                            if (reasoning.isNotEmpty()) log("reasoning", reasoning.toString())
                            output.text = "$written\n\n${event.finishReason} · ${event.usage}"
                            log("answer", written.toString())
                            log("completed", "${time()} ms $event")
                        }
                        is NimbusEvent.Failed -> { output.append("\n\n${event.error.code}: ${event.error.message}"); log("failed", "${time()} ms ${event.error}") }
                        else -> log("event", "${time()} ms $event")
                    }
                }
            } catch (cancelled: CancellationException) {
                log("stopped", "${time()} ms after ${written.length} characters")
                throw cancelled
            }
        }
    }

    /** The phone tests start this screen with an intent and read the log. */
    private fun runTest(intent: Intent) {
        intent.getStringExtra("allow")?.let { names ->
            return askAccess.launch(AccessRequest(names.split(",").map(Permission::valueOf).toSet(), intent.getStringExtra("reason")))
        }
        intent.getStringExtra("together")?.let { return sendTogether(it.split(",")) }
        intent.getIntExtra("vectors", 0).takeIf { it > 0 }?.let { return makeVectors(it, intent.getIntExtra("words", 8), intent.getIntExtra("dimensions", 768)) }
        intent.getStringExtra("suite")?.let { return runSuite(it) }
        intent.getStringExtra("embed")?.let { return runEmbeddings(it) }
        val text = intent.getStringExtra("ask") ?: return
        if (intent.getBooleanExtra("new", false)) conversation = emptyList()
        // Answers every open tool call at once.
        intent.getStringExtra("result")?.let { result -> conversation += conversation.takeLastWhile { it is Turn.ToolCall }.map { Turn.ToolResult((it as Turn.ToolCall).callId, result) } }
        val files = intent.getStringExtra("files")?.split(",").orEmpty().map(::attachment)
        val tokens = intent.getIntExtra("tokens", 1_024)
        val timeout = intent.getIntExtra("timeout", 240_000).toLong()
        val tools = if (intent.getBooleanExtra("tool", false)) listOf(Tool("find_entry", "Finds an expense by its amount",
            """{"type":"object","properties":{"amount":{"type":"number"}},"required":["amount"]}""")) else emptyList()
        val schema = intent.getStringExtra("schema")
        val key = intent.getStringExtra("key")
        val seed = if (key == null) 1 else null
        val reasoning = intent.getIntExtra("reasoning", 0)
        ask(text + " word".repeat(intent.getIntExtra("words", 0)), files) {
            NimbusRequest(it, "Answer briefly.", tools = tools, responseSchema = schema, maxOutputTokens = tokens, temperature = 0.0, seed = seed,
                reasoningTokens = reasoning, conversationKey = key, timeoutMs = timeout)
        }
        intent.getIntExtra("stopAfter", 0).takeIf { it > 0 }?.let { ms -> scope.launch { delay(ms.toLong()); answer?.cancel() } }
    }

    /** Sends several requests at the same moment. The name says the kind: `person1`, `background1` or `vectors1`. */
    private fun sendTogether(names: List<String>) = names.forEach { name ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (name.startsWith("vectors")) {
                val result = runCatching { nimbus.embed(List(64) { EmbeddingInput("Text $it of $name") }) }
                log("together", "$name ${result.fold({ "completed" }, { it.message })}")
            } else nimbus.respond(NimbusRequest(listOf(Turn.User("Write 60 words about the sea.")), maxOutputTokens = 100, temperature = 0.0,
                priority = if (name.startsWith("background")) Priority.BACKGROUND else Priority.INTERACTIVE)).collect { event ->
                if (event !is NimbusEvent.TextDelta) log("together", "$name ${event.toString().take(70)}")
            }
        }
    }

    /** Runs the cases of `bench/quality.py` one after the other, and writes what came back into a file. */
    private fun runSuite(name: String): Unit = scope.launch {
        val results = JSONArray()
        val chats = mutableMapOf<String, List<Turn>>()
        val cases = JSONArray(File(filesDir, name).readText())
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val key = case.optString("chat").ifEmpty { null }
            fun array(field: String) = case.optJSONArray(field) ?: JSONArray()
            val files = array("files").let { list -> List(list.length()) { Attachment.image(File(filesDir, list.getString(it)).readBytes()) } }
            val turns = chats[key].orEmpty() + Turn.User(case.getString("ask"), files)
            val tools = array("tools").let { list -> List(list.length()) { list.getJSONObject(it) } }.map { Tool(it.getString("name"), it.getString("description"), it.getJSONObject("parameters").toString()) }
            val text = StringBuilder()
            val calls = JSONArray()
            val result = JSONObject().put("id", case.getString("id"))
            val started = SystemClock.elapsedRealtime()
            nimbus.respond(NimbusRequest(turns, case.optString("instructions").ifEmpty { null }, tools, responseSchema = case.optJSONObject("schema")?.toString(),
                maxOutputTokens = case.optInt("tokens", 256), temperature = 0.0, seed = if (key == null) 1 else null, conversationKey = key)).collect { event ->
                when (event) {
                    is NimbusEvent.TextDelta -> { if (text.isEmpty()) result.put("firstMs", SystemClock.elapsedRealtime() - started); text.append(event.text) }
                    is NimbusEvent.ToolCall -> calls.put(JSONObject().put("name", event.name).put("arguments", event.arguments))
                    is NimbusEvent.Completed -> result.put("ending", event.finishReason.name).put("inputTokens", event.usage.inputTokens).put("cachedTokens", event.usage.cachedInputTokens)
                        .put("contextUsed", event.usage.contextUsedTokens).put("leftOut", event.usage.leftOutTurns)
                    is NimbusEvent.Failed -> result.put("ending", event.error.code).put("message", event.error.message)
                    else -> Unit
                }
            }
            if (key != null) chats[key] = turns + Turn.Assistant(text.toString())
            results.put(result.put("text", text.toString()).put("calls", calls).put("ms", SystemClock.elapsedRealtime() - started))
            output.text = "${index + 1} of ${cases.length()}"
        }
        File(filesDir, "results.json").writeText(results.toString())
        log("suite", "completed: ${results.length()}")
    }.let { }

    /** Makes the vectors for `bench/embeddings.py`, and writes them into a file with the time of each job. */
    private fun runEmbeddings(name: String): Unit = scope.launch {
        val jobs = JSONArray(File(filesDir, name).readText())
        val results = JSONArray()
        for (index in 0 until jobs.length()) {
            val job = jobs.getJSONObject(index)
            val vectors = JSONArray()
            val started = SystemClock.elapsedRealtime()
            val error = try {
                val inputs = job.getJSONArray("inputs").let { list -> List(list.length()) { input(list.getJSONObject(it)) } }
                inputs.chunked(job.optInt("each", if (inputs.any { it.attachments.isNotEmpty() }) 1 else 64)).forEach { part ->
                    nimbus.embed(part, job.getInt("size")).vectors.forEach { vector -> vectors.put(JSONArray(vector.map { it.toDouble() })) }
                }
                null
            } catch (refused: NimbusException) {
                refused.error.toString()
            }
            results.put(JSONObject().put("name", job.getString("name")).put("ms", SystemClock.elapsedRealtime() - started).put("vectors", vectors).put("error", error))
            output.text = "${index + 1} of ${jobs.length()}"
        }
        File(filesDir, "vectors.json").writeText(results.toString())
        log("embed", "completed: ${results.length()}")
    }.let { }

    /** A job names its text, its files, or one video. */
    private suspend fun input(item: JSONObject): EmbeddingInput {
        val text = item.optString("text")
        item.optString("video").ifEmpty { null }?.let { return EmbeddingInput.video(this, Uri.fromFile(File(filesDir, it)), text) }
        val files = item.optJSONArray("files") ?: JSONArray()
        return EmbeddingInput(text, List(files.length()) { attachment(files.getString(it)) })
    }

    private fun attachment(name: String) = File(filesDir, name).readBytes().let { if (name.endsWith(".wav")) Attachment.audio(it) else Attachment.image(it) }

    /** The last text differs from the first only in its last word. */
    private fun makeVectors(count: Int, words: Int, dimensions: Int): Unit = scope.launch {
        val texts = List(count) { index -> List(words) { "word${(it * 7 + index) % 97}" }.joinToString(" ") }.dropLast(1)
        val started = SystemClock.elapsedRealtime()
        try {
            val first = texts.firstOrNull() ?: "search"
            val result = nimbus.embed((texts + "$first elephant").map { EmbeddingInput(it) }, dimensions)
            val vectors = result.vectors
            fun likeness(a: FloatArray, b: FloatArray) = a.indices.sumOf { (a[it] * b[it]).toDouble() }
            log("vectors", "${SystemClock.elapsedRealtime() - started} ms ${vectors.size} of ${vectors.first().size} numbers, ${result.embeddingModelId}, " +
                "length ${likeness(vectors.first(), vectors.first())}, first and last ${likeness(vectors.first(), vectors.last())}")
        } catch (refused: NimbusException) {
            log("vectors", "${SystemClock.elapsedRealtime() - started} ms ${refused.error}")
        }
    }.let { }

    private fun log(name: String, value: String) { if (BuildConfig.DEBUG) Log.i("SAMPLE", "$name: $value") }

    /** Nimbus AI Dev from the same computer has the same debug key as this app. */
    private fun ownCertificate(): String {
        val signature = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first()
        return MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
