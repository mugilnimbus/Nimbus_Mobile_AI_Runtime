package com.nimbus.ai.bench

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.SharedMemory
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.TextView
import com.nimbus.ai.contract.IInferenceCallback
import com.nimbus.ai.contract.IInferenceService
import com.nimbus.ai.contract.InferenceProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Runs acceptance checks against Nimbus AI, step by step, and writes one line of JSON for each step to the log (tag CHECK).
 *
 * adb push steps.json /sdcard/Android/data/<app>/files/ && adb shell am start -n <app>/com.nimbus.ai.bench.CheckActivity --es steps steps.json
 */
class CheckActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val bound = LinkedBlockingQueue<IInferenceService>(1)
    private val sessions = mutableMapOf<String, String>()
    private val held = mutableListOf<Pair<SharedMemory, ByteBuffer>>()
    private var service: IInferenceService? = null
    private var lastEnding = 0L
    private lateinit var status: TextView

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { bound.clear(); bound.offer(IInferenceService.Stub.asInterface(binder)) }
        override fun onServiceDisconnected(name: ComponentName) { Log.i(TAG, JSONObject().put("op", "server died").toString()) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status = TextView(this).apply { textSize = 18f; setPadding(48, 160, 48, 48); text = "Nimbus AI checks" }
        setContentView(status)
        getExternalFilesDir(null)
        take(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }

    override fun onDestroy() {
        worker.shutdownNow()
        release()
        if (service != null) runCatching { unbindService(connection) }
        super.onDestroy()
    }

    private fun take(intent: Intent) {
        val name = intent.getStringExtra("steps") ?: return
        worker.execute {
            val steps = JSONArray(File(getExternalFilesDir(null), File(name).name).readText())
            for (index in 0 until steps.length()) {
                val step = steps.getJSONObject(index)
                runOnUiThread { status.text = "Nimbus AI checks\n\n${step.optString("label", step.getString("op"))}" }
                val began = SystemClock.elapsedRealtime()
                val result = JSONObject().put("op", step.getString("op")).put("label", step.optString("label"))
                runCatching { run(step, result) }.onFailure { result.put("failed", it.toString()) }
                Log.i(TAG, result.put("ms", SystemClock.elapsedRealtime() - began).toString())
            }
            Log.i(TAG, JSONObject().put("op", "done").put("steps", name).toString())
        }
    }

    private fun run(step: JSONObject, result: JSONObject) {
        when (step.getString("op")) {
            "bind" -> {
                bound.clear()
                val request = Intent("com.nimbus.ai.action.INFERENCE").setPackage(BuildConfig.RUNTIME)
                check(bindService(request, connection, Context.BIND_AUTO_CREATE)) { "bind refused" }
                service = bound.poll(30, TimeUnit.SECONDS) ?: error("not bound within 30 s")
            }
            "unbind" -> { unbindService(connection); service = null; sessions.clear() }
            "status" -> result.put("loaded", loaded()).put("model", JSONObject(service!!.statusJson).optString("modelId"))
            "open" -> sessions[step.getString("chat")] = open(step)
            "send" -> send(step, result)
            "wait" -> Thread.sleep(step.getLong("ms"))
            // Polls until the model has left memory. The time counts from the last ending of a request.
            "unloaded" -> {
                val end = SystemClock.elapsedRealtime() + step.getLong("withinMs")
                while (loaded() && SystemClock.elapsedRealtime() < end) Thread.sleep(500)
                result.put("unloaded", !loaded()).put("secondsAfterEnding", (SystemClock.elapsedRealtime() - lastEnding) / 1000.0)
            }
            "fill" -> fill(step, result)
            "free" -> release()
            else -> error("unknown op")
        }
    }

    private fun loaded() = JSONObject(service!!.statusJson).optBoolean("loaded")

    private fun open(step: JSONObject): String {
        val id = UUID.randomUUID().toString()
        val config = JSONObject()
            .put(InferenceProtocol.FIELD_PROTOCOL_VERSION, InferenceProtocol.VERSION)
            .put(InferenceProtocol.FIELD_SESSION_ID, id)
            .put(InferenceProtocol.FIELD_CLIENT_NAME, "Nimbus Bench")
            .put(InferenceProtocol.FIELD_SYSTEM_PROMPT, "You are a helpful assistant. Answer in one short sentence unless you are asked for more.")
            .put(InferenceProtocol.FIELD_CAPABILITIES, JSONArray(step.optString("capabilities", "TEXT").split(',')))
            .put(InferenceProtocol.FIELD_MAX_OUTPUT_TOKENS, step.optInt("max", 128))
            .put(InferenceProtocol.FIELD_TEMPERATURE, 0.0)
        val reply = JSONObject(service!!.openSession(config.toString()))
        check(!reply.has(InferenceProtocol.FIELD_ERROR_CODE)) { reply.toString() }
        return id
    }

    private fun send(step: JSONObject, result: JSONObject) {
        val session = sessions.getValue(step.getString("chat"))
        val id = UUID.randomUUID().toString()
        val request = JSONObject()
            .put(InferenceProtocol.FIELD_PROTOCOL_VERSION, InferenceProtocol.VERSION)
            .put(InferenceProtocol.FIELD_REQUEST_ID, id)
            .put(InferenceProtocol.FIELD_ROLE, InferenceProtocol.ROLE_USER)
            .put(InferenceProtocol.FIELD_CONTENT, step.getString("text"))
        step.optString("image").takeIf { it.isNotEmpty() }?.let { name ->
            val inputs = File(cacheDir, "inputs").apply { mkdirs() }
            if (name == "chart.png") BenchInputs.writeImage(inputs) else File(inputs, name).writeText("This is not a picture.")
            val uri = Uri.parse("content://$packageName.files/$name")
            grantUriPermission(BuildConfig.RUNTIME, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            request.put(InferenceProtocol.FIELD_ATTACHMENTS, JSONArray().put(JSONObject()
                .put(InferenceProtocol.FIELD_ATTACHMENT_URI, uri.toString())
                .put(InferenceProtocol.FIELD_ATTACHMENT_NAME, name)
                .put(InferenceProtocol.FIELD_ATTACHMENT_CAPABILITY, "VISION")))
        }
        val cancelAfter = step.optInt("cancelAfterDeltas", 0)
        val done = CountDownLatch(1)
        var deltas = 0
        val target = service!!
        target.sendMessage(session, request.toString(), object : IInferenceCallback.Stub() {
            override fun onEvent(eventJson: String) {
                val event = JSONObject(eventJson)
                when (val type = event.optString(InferenceProtocol.FIELD_EVENT)) {
                    InferenceProtocol.EVENT_DELTA -> if (++deltas == cancelAfter) target.cancelSessionRequest(session, id)
                    InferenceProtocol.EVENT_COMPLETED, InferenceProtocol.EVENT_ERROR, InferenceProtocol.EVENT_CANCELLED -> {
                        lastEnding = SystemClock.elapsedRealtime()
                        result.put("event", type).put("deltas", deltas)
                        listOf(InferenceProtocol.FIELD_FINISH_REASON, InferenceProtocol.FIELD_ERROR_CODE, InferenceProtocol.FIELD_ERROR_MESSAGE,
                            InferenceProtocol.FIELD_PROMPT_TOKENS, InferenceProtocol.FIELD_OUTPUT_TOKENS, InferenceProtocol.FIELD_BACKEND)
                            .forEach { key -> if (event.has(key)) result.put(key, event.get(key)) }
                        result.put("text", event.optString(InferenceProtocol.FIELD_TEXT).take(300))
                        done.countDown()
                    }
                }
            }
        })
        check(done.await(180, TimeUnit.SECONDS)) { "no ending within 180 s" }
    }

    /**
     * Takes memory in small steps until Android reports low memory, or until less than "untilFree" bytes are free.
     * "maxBytes" limits it. Random bytes, because Android compresses memory that repeats.
     */
    private fun fill(step: JSONObject, result: JSONObject) {
        val untilFree = step.optLong("untilFree", 0)
        val limit = step.getLong("maxBytes")
        val block = Random(1).nextBytes(BLOCK)
        var taken = 0L
        result.put("freeBefore", memory().availMem).put("threshold", memory().threshold)
        while (taken < limit && !memory().lowMemory && (untilFree == 0L || memory().availMem >= untilFree)) {
            val piece = SharedMemory.create("check", PIECE)
            val view = piece.mapReadWrite()
            held += piece to view
            repeat(PIECE / BLOCK) { view.put(block) }
            taken += PIECE
            Thread.sleep(40)
        }
        val now = memory()
        result.put("taken", taken).put("freeAfter", now.availMem).put("low", now.lowMemory)
    }

    private fun release() { held.forEach { (piece, view) -> SharedMemory.unmap(view); piece.close() }; held.clear() }

    private fun memory() = ActivityManager.MemoryInfo().also(getSystemService(ActivityManager::class.java)::getMemoryInfo)

    private companion object {
        const val TAG = "CHECK"
        const val BLOCK = 1 shl 20
        const val PIECE = 64 shl 20
    }
}
