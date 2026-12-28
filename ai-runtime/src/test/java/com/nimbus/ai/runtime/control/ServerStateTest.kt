package com.nimbus.ai.runtime.control

import com.nimbus.ai.runtime.models.DownloadState
import com.nimbus.ai.runtime.models.InstalledModel
import com.nimbus.ai.runtime.models.ModelCapability
import com.nimbus.ai.runtime.models.RuntimeBackend
import com.nimbus.ai.runtime.server.control.RecentRequests
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The screen must read exactly what the server wrote. */
class ServerStateTest {
    private fun model(id: String) = InstalledModel(id, "Model $id", "$id.litertlm", 3_486_040_064, "ab", setOf(ModelCapability.TEXT, ModelCapability.VISION), 32_768, "Apache-2.0", "source")
    private fun sent(state: ServerState) = ServerState.of(JSONObject(state.toJson().toString()))

    @Test
    fun anEmptyStateSurvivesTheTrip() = assertEquals(ServerState(), sent(ServerState()))

    @Test
    fun everyFieldSurvivesTheTrip() {
        val state = ServerState(
            models = listOf(model("a"), model("b").copy(accelerates = "a")), defaultId = "a",
            engine = EngineState("a", true, "GPU", 6_800, "Model b", "No app is connected"), searchLoaded = true,
            download = DownloadState("b", 7, 5_000_000_000, 6_000_000_000, 2, 0), fileWork = "Checking",
            running = OpenRequest("app.one", 1_790_000_000_000), waiting = listOf(OpenRequest("app.two", 2)),
            recent = listOf(RecentRequest("app.one", 3, 4, "stop", 57, 14, 71, 900.5, 21.25), RecentRequest("app.two", 5, 6, "TIMEOUT")),
            settings = ServerSettings(4_096, 0, RuntimeBackend.CPU, false, false, "Be brief \"please\""),
            damaged = setOf("b"), apps = listOf(AppGrant("app.one", 10_123, "ab", setOf("CHAT", "IMAGES"))), gpuBlocked = true, contextMemory = mapOf(4_096 to 4_350_000_000L, 8_192 to 5_380_000_000L), problem = Problem(3, "BUSY", "Wait")
        )
        assertEquals(state, sent(state))
    }

    @Test
    fun aModelLoadedByHandAnswersInPlaceOfTheDefault() {
        val state = ServerState(models = listOf(model("a"), model("b")), defaultId = "a", engine = EngineState(loadedId = "b", loadedByHand = true))
        assertEquals("b", state.serving?.id)
        assertEquals("an app's load follows the default", "a", state.copy(engine = state.engine.copy(loadedByHand = false)).serving?.id)
        assertNull(ServerState().serving)
    }

    @Test
    fun aSettingOutsideItsRangeIsRefused() {
        val settings = ServerSettings()
        assertEquals(16_384, settings.with(ServerSettings.CONTEXT_TOKENS, 16_384).contextTokens)
        listOf(ServerSettings.CONTEXT_TOKENS to 5_000, ServerSettings.IDLE_MINUTES to 241, ServerSettings.IDLE_MINUTES to -1, ServerSettings.IDLE_MINUTES to "5",
            ServerSettings.BACKEND to "NPU", ServerSettings.MTP to "yes", ServerSettings.ROLLING to "yes", ServerSettings.TRY_IT_INSTRUCTIONS to "x".repeat(4_001), "other" to 1).forEach { (key, value) ->
            assertThrows("$key = $value".take(60), IllegalArgumentException::class.java) { settings.with(key, value) }
        }
    }

    @Test
    fun onlyTheLast50RequestsAreKept() {
        var stored = "broken"
        val recent = RecentRequests(stored) { stored = it }
        repeat(60) { recent.add(RecentRequest("app", it.toLong(), 1, "stop")) }
        assertEquals(50, recent.list().size)
        assertEquals("newest first", 59L, recent.list().first().endedAt)
        assertEquals("after a new start of the server", recent.list(), RecentRequests(stored) {}.list())
    }
}
