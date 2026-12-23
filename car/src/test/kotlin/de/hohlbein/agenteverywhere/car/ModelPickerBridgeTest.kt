package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DecisionCard
import de.hohlbein.agenteverywhere.shared.InMemoryModelRecentsStore
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.ModelInfo
import de.hohlbein.agenteverywhere.shared.ModelPickerFlow
import de.hohlbein.agenteverywhere.shared.ModelRef
import de.hohlbein.agenteverywhere.shared.Reply
import de.hohlbein.agenteverywhere.shared.Session
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private class ModelBridgeFake : BridgeClient {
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

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = "ses_new"

    override fun history(sessionId: String, limit: Int): List<Message> = emptyList()

    override fun say(sessionId: String, text: String): Reply =
        Reply("", Message("user", text), 0)

    override fun card(sessionId: String): DecisionCard? = null

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? = null

    override fun deleteSession(sessionId: String): Boolean = true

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
