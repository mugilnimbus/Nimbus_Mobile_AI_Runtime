package com.nimbus.ai.bench

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Fixed, synthetic inputs. The same seed gives the same bytes on every run. */
object BenchInputs {
    const val SYSTEM_PROMPT =
        "You are a private on-device assistant inside a finance app. Answer in two short sentences. " +
            "Use only numbers that appear in the data you are given. Copy money strings exactly."

    /** A synthetic tool result of about 1,000 tokens, shaped like a Finance query_activity result. */
    fun financeToolTurn(): String {
        val random = Random(42)
        val categories = listOf("Food", "Transport", "Housing", "Bills", "Shopping", "Health", "Fun", "Travel")
        val entries = JSONArray()
        repeat(28) { index ->
            entries.put(
                JSONObject()
                    .put("date", "2026-11-%02d".format(1 + index))
                    .put("type", if (index % 7 == 0) "PERSONAL_INCOME" else "PERSONAL_EXPENSE")
                    .put("title", "Synthetic entry ${index + 1}")
                    .put("category", categories[random.nextInt(categories.size)])
                    .put("account", if (random.nextBoolean()) "Bank" else "Cash")
                    .put("amount", "INR %d.%02d".format(50 + random.nextInt(4_000), random.nextInt(100)))
            )
        }
        val result = JSONObject()
            .put("status", "OK").put("tool", "query_activity").put("readOnly", true)
            .put("data", JSONObject().put("range", JSONObject().put("start", "2026-11-01").put("endInclusive", "2026-11-28")).put("entries", entries))
        return "Tool result: $result\nQuestion: What did I spend on Food in this range, and which Food entry was the largest?"
    }

    const val CHAT_PROMPT = "Explain in about 300 words how compound interest works, with one worked example in rupees."

    val FOLLOW_UP_PROMPTS = listOf(
        "I earn 60,000 rupees a month. Suggest a simple monthly budget.",
        "Now make the savings part larger by 5,000 rupees. What changes?",
        "Summarise the final budget as a short list."
    )

    const val IMAGE_PROMPT = "Describe this chart in two sentences. Which bar is the tallest?"
    const val AUDIO_PROMPT = "Describe this audio clip in one sentence."

    /** A synthetic 1,024 x 768 bar chart as PNG. */
    fun writeImage(directory: File): File {
        val bitmap = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val heights = listOf(220, 410, 160, 560, 330, 280)
        val labels = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun")
        heights.forEachIndexed { index, height ->
            paint.color = Color.rgb(40 + index * 30, 90, 200 - index * 20)
            val left = 80f + index * 150f
            canvas.drawRect(left, 680f - height, left + 100f, 680f, paint)
            paint.color = Color.BLACK
            paint.textSize = 32f
            canvas.drawText(labels[index], left + 20f, 730f, paint)
        }
        paint.textSize = 40f
        canvas.drawText("Synthetic monthly spending", 300f, 60f, paint)
        return File(directory, "chart.png").also { file -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    /** A synthetic 10 s, 16 kHz, mono, 16-bit WAV: three rising tones. */
    fun writeAudio(directory: File): File {
        val rate = 16_000
        val samples = rate * 10
        val data = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val frequency = 300.0 + 200.0 * (i * 3 / samples)
            data.putShort((sin(2 * PI * frequency * i / rate) * 8_000).toInt().toShort())
        }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples * 2)
        }
        return File(directory, "tones.wav").also { file -> file.outputStream().use { it.write(header.array()); it.write(data.array()) } }
    }

    /** A reply schema shaped like a finance app's: a tool call, a final answer or a question back. */
    val REPLY_SCHEMA: String = run {
        fun reply(type: String, properties: String, required: String) =
            """{"type":"object","properties":{"type":{"const":"$type"},$properties},"required":["type",$required],"additionalProperties":false}"""
        """{"anyOf":[""" +
            reply("tool_call", """"id":{"type":"string"},"name":{"enum":["add_expense","list_entries","spending_summary"]},"arguments":{"type":"object"}""", """"id","name","arguments"""") + "," +
            reply("final", """"message":{"type":"string"}""", """"message"""") + "," +
            reply("clarification", """"message":{"type":"string"}""", """"message"""") + "]}"
    }
}
