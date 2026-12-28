package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.InMemoryModelRecentsStore
import de.hohlbein.agenteverywhere.shared.ModelApi
import de.hohlbein.agenteverywhere.shared.ModelInfo
import de.hohlbein.agenteverywhere.shared.ModelPickerFlow
import de.hohlbein.agenteverywhere.shared.ModelRef
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private class ModelBridgeFake : ModelApi {
    val models = listOf(
        ModelInfo(
            id = "claude-sonnet",
            providerID = "anthropic",
            name = "Claude Sonnet",
            variants = listOf("low", "high"),
        ),
    )
    var switchedSession: String? = null
    var switchedModel: ModelRef? = null

    override fun models(): List<ModelInfo> = models

    override fun sessionModel(sessionId: String): ModelRef =
        ModelRef("claude-sonnet", "anthropic", "low")

    override fun switchModel(sessionId: String, model: ModelRef): ModelRef {
        switchedSession = sessionId
        switchedModel = model
        return model
    }
}

class ModelPickerBridgeTest {
    @Test
    fun carPickerSwitchesTheCurrentSessionThroughTheBridgeAndKeepsRecents() = runBlocking {
        val client = ModelBridgeFake()
        val recents = InMemoryModelRecentsStore()
        val flow = ModelPickerFlow(client, "ses_car", this, recents)
        var completed: Boolean? = null

        flow.load()
        withTimeout(5_000) {
            while (flow.state.loading) delay(5)
        }
        assertEquals("low", flow.state.current?.variant)

        flow.select(client.models.single(), "high") { completed = it }
        withTimeout(5_000) {
            while (flow.state.switching != null || completed == null) delay(5)
        }

        assertEquals(true, completed)
        assertEquals("ses_car", client.switchedSession)
        assertEquals(ModelRef("claude-sonnet", "anthropic", "high"), client.switchedModel)
        assertEquals(ModelRef("claude-sonnet", "anthropic", "high"), flow.state.current)
        assertEquals(1, recents.load().size)
        assertEquals(1, flow.state.recent.size)
        assertNull(flow.state.switchError)
    }
}
