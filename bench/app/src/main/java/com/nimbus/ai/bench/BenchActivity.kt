package com.nimbus.ai.bench

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.TextView
import android.net.Uri
import com.nimbus.ai.contract.IInferenceCallback
import com.nimbus.ai.contract.IInferenceService
import com.nimbus.ai.contract.InferenceProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Runs benchmark workloads against Nimbus AI through its public contract.
 *
 * Start it with:
 * adb shell am start -n com.nimbus.ai.bench/.BenchActivity --es label base --es workloads finance,chat --ei runs 5 --ei warmup 1
 * Optional: --ez mtp true|false, --ei context 4096. Results go to files/results/<label>.json.
 */
class BenchActivity : Activity() {
    private val bound = LinkedBlockingQueue<IInferenceService>(1)
    private lateinit var status: TextView

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { bound.offer(IInferenceService.Stub.asInterface(binder)) }
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status = TextView(this).apply { textSize = 16f; setPadding(48, 96, 48, 48) }
        setContentView(status)
        if (intent.hasExtra("requestAccess")) {
            // Walks the runtime's consent flow like any third-party app would.
            val request = Intent("com.nimbus.ai.action.REQUEST_ACCESS").setPackage(RUNTIME)
                .putExtra("scopes", intent.getStringExtra("requestAccess")!!.split(',').toTypedArray())
                .putExtra("reason", "Benchmark the local endpoint")
            @Suppress("DEPRECATION") startActivityForResult(request, ACCESS_REQUEST)
            return
        }
        val plan = Plan(
            label = intent.getStringExtra("label") ?: "run",
            workloads = (intent.getStringExtra("workloads") ?: "finance").split(',').map { it.trim() }.filter { it.isNotEmpty() },
            runs = intent.getIntExtra("runs", 5),
            warmup = intent.getIntExtra("warmup", 1),
            mtp = if (intent.hasExtra("mtp")) intent.getBooleanExtra("mtp", true) else null,
            context = intent.getIntExtra("context", 4_096),
            seconds = intent.getIntExtra("seconds", 300)
        )
        val intentToBind = Intent("com.nimbus.ai.action.INFERENCE").setPackage(RUNTIME)
        if (!bindService(intentToBind, connection, Context.BIND_AUTO_CREATE)) return finishWith(plan, JSONObject().put("error", "bind failed"))
        thread(name = "bench") {
            val result = runCatching { run(plan) }.getOrElse { JSONObject().put("error", it.toString()) }
            finishWith(plan, result)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != ACCESS_REQUEST) return
        val token = data?.getStringExtra("token")
        File(filesDir, "token.txt").writeText(token ?: "")
        show(if (token != null) "Access granted" else "Access refused: ${data?.getStringExtra("error")}")
    }

    private fun show(text: String) {
        Log.i(TAG, text)
        runOnUiThread { status.text = text }
    }

    private fun finishWith(plan: Plan, result: JSONObject) {
        val directory = File(filesDir, "results").apply { mkdirs() }
        File(directory, "${plan.label}.json").writeText(result.toString(2))
        File(directory, "${plan.label}.done").writeText("done")
        show("Finished ${plan.label}")
        runCatching { unbindService(connection) }
    }

    private fun run(plan: Plan): JSONObject {
        val service = bound.poll(30, TimeUnit.SECONDS) ?: error("The runtime did not bind within 30 s")
        val inputs = File(cacheDir, "inputs").apply { mkdirs() }
        val image = BenchInputs.writeImage(inputs)
        val audio = BenchInputs.writeAudio(inputs)
        val output = JSONObject()
            .put("label", plan.label)
            .put("device", JSONObject().put("model", Build.MODEL).put("soc", Build.SOC_MODEL).put("android", Build.VERSION.RELEASE))
            .put("plan", JSONObject().put("runs", plan.runs).put("warmup", plan.warmup).put("mtp", plan.mtp ?: JSONObject.NULL).put("context", plan.context).put("seconds", plan.seconds))
            .put("runtimeBefore", JSONObject(service.statusJson))
        val workloads = JSONObject()
        plan.workloads.forEach { name ->
            val samples = JSONArray()
            repeat(plan.warmup + plan.runs) { index ->
                show("${plan.label}: $name ${index + 1}/${plan.warmup + plan.runs}")
                val sample = when (name) {
                    "finance", "cold" -> single(service, plan, setOf("TEXT"), BenchInputs.financeToolTurn(), 128, null)
                    "schema" -> single(service, plan, setOf("TEXT"), BenchInputs.financeToolTurn(), 160, null, BenchInputs.REPLY_SCHEMA)
                    "chat" -> single(service, plan, setOf("TEXT"), BenchInputs.CHAT_PROMPT, 400, null)
                    "followup" -> followUp(service, plan)
                    "image" -> single(service, plan, setOf("TEXT", "VISION"), BenchInputs.IMAGE_PROMPT, 128, Attachment(image, "VISION", "image/png"))
                    "audio" -> single(service, plan, setOf("TEXT", "AUDIO"), BenchInputs.AUDIO_PROMPT, 128, Attachment(audio, "AUDIO", "audio/wav"))
                    "idle" -> drain { Thread.sleep(plan.seconds * 1000L); JSONObject() }
                    "idleloaded" -> { single(service, plan, setOf("TEXT"), BenchInputs.CHAT_PROMPT, 32, null); drain { Thread.sleep(plan.seconds * 1000L); JSONObject() } }
                    "sustained" -> drain { sustained(service, plan) }
                    else -> error("Unknown workload $name")
                }
                if (index >= plan.warmup) samples.put(sample.put("run", index - plan.warmup + 1))
            }
            workloads.put(name, samples)
        }
        return output.put("workloads", workloads).put("runtimeAfter", JSONObject(service.statusJson))
    }

    private data class Plan(val label: String, val workloads: List<String>, val runs: Int, val warmup: Int, val mtp: Boolean?, val context: Int, val seconds: Int)
    private data class Attachment(val file: File, val capability: String, val mime: String)

    private fun openSession(service: IInferenceService, plan: Plan, capabilities: Set<String>, maxOutput: Int, schema: String? = null): String {
        val id = UUID.randomUUID().toString()
        val config = JSONObject()
            .put(InferenceProtocol.FIELD_PROTOCOL_VERSION, InferenceProtocol.VERSION)
            .put(InferenceProtocol.FIELD_SESSION_ID, id)
            .put(InferenceProtocol.FIELD_CLIENT_NAME, "Nimbus Bench")
            .put(InferenceProtocol.FIELD_SYSTEM_PROMPT, BenchInputs.SYSTEM_PROMPT)
            .put(InferenceProtocol.FIELD_CAPABILITIES, JSONArray(capabilities.toList()))
            .put(InferenceProtocol.FIELD_CONTEXT_TOKENS, plan.context)
            .put(InferenceProtocol.FIELD_MAX_OUTPUT_TOKENS, maxOutput)
            .put(InferenceProtocol.FIELD_TEMPERATURE, 0.0)
            .put(InferenceProtocol.FIELD_SEED, 7)
        plan.mtp?.let { config.put(InferenceProtocol.FIELD_ENABLE_MTP, it) }
        schema?.let { config.put(InferenceProtocol.FIELD_RESPONSE_SCHEMA, it) }
        val reply = JSONObject(service.openSession(config.toString()))
        if (reply.has(InferenceProtocol.FIELD_ERROR_CODE)) error("openSession: $reply")
        return id
    }

    private fun single(service: IInferenceService, plan: Plan, capabilities: Set<String>, prompt: String, maxOutput: Int, attachment: Attachment?, schema: String? = null): JSONObject {
        val session = openSession(service, plan, capabilities, maxOutput, schema)
        try {
            return measure(service, session, prompt, attachment)
        } finally {
            runCatching { service.closeSession(session) }
        }
    }

    private fun followUp(service: IInferenceService, plan: Plan): JSONObject {
        val session = openSession(service, plan, setOf("TEXT"), 160)
        try {
            BenchInputs.FOLLOW_UP_PROMPTS.dropLast(1).forEach { send(service, session, it, null) }
            return measure(service, session, BenchInputs.FOLLOW_UP_PROMPTS.last(), null)
        } finally {
            runCatching { service.closeSession(session) }
        }
    }

    private fun measure(service: IInferenceService, session: String, prompt: String, attachment: Attachment?): JSONObject {
        val battery = getSystemService(BatteryManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        val currents = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val sampling = java.util.concurrent.atomic.AtomicBoolean(true)
        val sampler = thread(name = "battery") {
            while (sampling.get()) {
                currents += battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                Thread.sleep(250)
            }
        }
        val chargeBefore = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val thermalBefore = power.currentThermalStatus
        val outcome = send(service, session, prompt, attachment)
        sampling.set(false)
        sampler.join()
        val chargeAfter = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val plugged = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return outcome
            .put("chargeCounterDeltaMicroAh", chargeAfter - chargeBefore)
            .put("currentSamplesMicroA", JSONArray(currents))
            .put("plugged", (plugged?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
            .put("batteryTempTenthsC", plugged?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0)
            .put("thermalStatusBefore", thermalBefore)
            .put("thermalStatusAfter", power.currentThermalStatus)
    }

    /**
     * Samples battery current every second while [work] runs, for the battery drain workloads:
     * idle (runtime bound, model not loaded), idleloaded (model loaded, no requests) and sustained (answers back to back).
     */
    private fun drain(work: () -> JSONObject): JSONObject {
        val battery = getSystemService(BatteryManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        val currents = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val temps = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val sampling = java.util.concurrent.atomic.AtomicBoolean(true)
        val sampler = thread(name = "drain") {
            while (sampling.get()) {
                currents += battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                temps += registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
                Thread.sleep(1000)
            }
        }
        val chargeBefore = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val percentBefore = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val thermalBefore = power.currentThermalStatus
        val start = SystemClock.elapsedRealtime()
        val result = work()
        val durationMs = SystemClock.elapsedRealtime() - start
        sampling.set(false)
        sampler.join()
        val chargeAfter = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val plugged = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return result
            .put("durationMs", durationMs)
            .put("currentSamplesMicroA", JSONArray(currents))
            .put("batteryTempSamplesTenthsC", JSONArray(temps))
            .put("chargeCounterBeforeMicroAh", chargeBefore)
            .put("chargeCounterDeltaMicroAh", chargeAfter - chargeBefore)
            .put("percentBefore", percentBefore)
            .put("percentAfter", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("plugged", (plugged?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
            .put("batteryTempTenthsC", temps.maxOrNull() ?: 0)
            .put("thermalStatusBefore", thermalBefore)
            .put("thermalStatusAfter", power.currentThermalStatus)
    }

    /** Chat answers back to back for plan.seconds; records each answer's speed to show any slowdown from heat. */
    private fun sustained(service: IInferenceService, plan: Plan): JSONObject {
        val end = SystemClock.elapsedRealtime() + plan.seconds * 1000L
        val answers = JSONArray()
        var outputTokens = 0
        while (SystemClock.elapsedRealtime() < end) {
            show("${plan.label}: sustained answer ${answers.length() + 1}")
            val session = openSession(service, plan, setOf("TEXT"), 400)
            try {
                val one = send(service, session, BenchInputs.CHAT_PROMPT, null)
                outputTokens += one.optInt("outputTokens")
                answers.put(JSONObject().put("decodeTokensPerSecond", one.optDouble("decodeTokensPerSecond")).put("outputTokens", one.optInt("outputTokens"))
                    .put("thermalStatus", getSystemService(PowerManager::class.java).currentThermalStatus))
            } finally {
                runCatching { service.closeSession(session) }
            }
        }
        return JSONObject().put("answers", answers).put("outputTokens", outputTokens)
    }

    /** Sends one user message and times it from the client side. */
    private fun send(service: IInferenceService, session: String, prompt: String, attachment: Attachment?): JSONObject {
        val request = JSONObject()
            .put(InferenceProtocol.FIELD_PROTOCOL_VERSION, InferenceProtocol.VERSION)
            .put(InferenceProtocol.FIELD_REQUEST_ID, UUID.randomUUID().toString())
            .put(InferenceProtocol.FIELD_ROLE, InferenceProtocol.ROLE_USER)
            .put(InferenceProtocol.FIELD_CONTENT, prompt)
        attachment?.let {
            val uri = Uri.parse("content://com.nimbus.ai.bench.files/${it.file.name}")
            grantUriPermission(RUNTIME, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            request.put(
                InferenceProtocol.FIELD_ATTACHMENTS,
                JSONArray().put(
                    JSONObject().put(InferenceProtocol.FIELD_ATTACHMENT_URI, uri.toString())
                        .put(InferenceProtocol.FIELD_ATTACHMENT_NAME, it.file.name)
                        .put(InferenceProtocol.FIELD_ATTACHMENT_CAPABILITY, it.capability)
                )
            )
        }
        val done = CountDownLatch(1)
        var firstDelta = 0L
        var deltas = 0
        var final: JSONObject? = null
        val start = SystemClock.elapsedRealtimeNanos()
        service.sendMessage(session, request.toString(), object : IInferenceCallback.Stub() {
            override fun onEvent(eventJson: String) {
                val event = JSONObject(eventJson)
                when (event.optString(InferenceProtocol.FIELD_EVENT)) {
                    InferenceProtocol.EVENT_DELTA -> { if (deltas++ == 0) firstDelta = SystemClock.elapsedRealtimeNanos() }
                    InferenceProtocol.EVENT_COMPLETED, InferenceProtocol.EVENT_ERROR, InferenceProtocol.EVENT_CANCELLED -> { final = event; done.countDown() }
                }
            }
        })
        if (!done.await(300, TimeUnit.SECONDS)) error("No answer within 300 s")
        val end = SystemClock.elapsedRealtimeNanos()
        val event = final!!
        if (event.optString(InferenceProtocol.FIELD_EVENT) != InferenceProtocol.EVENT_COMPLETED) error("Request failed: $event")
        val promptTokens = event.optInt(InferenceProtocol.FIELD_PROMPT_TOKENS)
        val outputTokens = event.optInt(InferenceProtocol.FIELD_OUTPUT_TOKENS)
        val ttftMs = if (firstDelta == 0L) (end - start) / 1e6 else (firstDelta - start) / 1e6
        val decodeMs = if (firstDelta == 0L) 0.0 else (end - firstDelta) / 1e6
        return JSONObject()
            .put("totalMs", (end - start) / 1e6)
            .put("timeToFirstTokenMs", ttftMs)
            .put("decodeMs", decodeMs)
            .put("promptTokens", promptTokens)
            .put("outputTokens", outputTokens)
            .put("deltaEvents", deltas)
            .put("decodeTokensPerSecond", if (decodeMs > 0 && outputTokens > 1) (outputTokens - 1) / (decodeMs / 1000) else 0.0)
            .put("backend", event.optString(InferenceProtocol.FIELD_BACKEND))
            .put("runtimeGenerationMs", event.optLong(InferenceProtocol.FIELD_GENERATION_MILLISECONDS))
            .put("answer", event.optString(InferenceProtocol.FIELD_TEXT).take(300))
    }

    companion object {
        private const val TAG = "NimbusBench"
        private const val RUNTIME = "com.nimbus.ai.runtime"
        private const val ACCESS_REQUEST = 7
    }
}
