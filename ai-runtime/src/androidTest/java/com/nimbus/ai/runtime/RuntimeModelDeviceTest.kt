package com.nimbus.ai.runtime

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nimbus.ai.contract.InferenceProtocol
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RuntimeModelDeviceTest {
    @Test
    fun migratedTextModelInitializesAndGeneratesOnTargetHardware() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = RuntimeModelStore(context)
        val model = store.installed().single { it.source == "Runtime 2.x private model" }
        store.activate(model.id)

        val engine = RuntimeEngine(context)
        val key = RuntimeSessionKey(android.os.Process.myUid(), UUID.randomUUID().toString())
        try {
            engine.openSession(
                RuntimeSessionConfig(
                    key = key,
                    clientName = "Runtime physical-device test",
                    modelId = model.id,
                    capabilities = setOf(ModelCapability.TEXT),
                    systemPrompt = "Reply with a short plain-text acknowledgement.",
                    contextLimit = model.contextWindow,
                    settings = RuntimeSettings(
                        backend = RuntimeBackend.AUTO,
                        contextTokens = model.contextWindow,
                        maxOutputTokens = 64,
                        enableMtp = false,
                        keepWarm = false
                    )
                )
            )
            val (text, backend) = engine.sendSessionMessage(
                key,
                RuntimeSessionMessage(UUID.randomUUID().toString(), InferenceProtocol.ROLE_USER, "Acknowledge this test.")
            )
            assertTrue(text.isNotBlank())
            assertEquals("CPU", backend)
        } finally {
            runCatching { engine.closeSession(key) }
            engine.close()
        }
    }
}
