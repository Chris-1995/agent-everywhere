package de.hohlbein.agenteverywhere.car

import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SessionListTemplateTest {
    @Test
    fun buildsOneConversationItemPerSession() {
        val sessions = listOf(
            Session("ses_one", "Nightly run", listOf(Message("assistant", "All done", 1000))),
            Session("ses_two", "Treadmill"),
        )

        val template = buildSessionListTemplate(sessions)
        val items = template.singleList!!.items.map { it as ConversationItem }

        assertEquals(listOf("ses_one", "ses_two"), items.map { it.id })
        assertEquals(listOf("Nightly run", "Treadmill"), items.map { it.title.toString() })
    }

    @Test
    fun emptyListShowsNoSessionsHint() {
        val empty = buildSessionListTemplate(emptyList())
        assertEquals(
            "No sessions",
            (empty.singleList!!.items.single() as Row).title.toString(),
        )
    }

    @Test
    fun reachableHttpErrorKeepsAFailureRow() {
        val failed = buildSessionListTemplate(emptyList(), error = "model unavailable")
        val titles = failed.singleList!!.items.map { (it as Row).title.toString() }

        assertEquals(listOf("model unavailable"), titles)
    }

    @Test
    fun offlineBridgeReplacesTheErrorRowWithTheStatus() {
        val status = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val failed = buildSessionListTemplate(emptyList(), status = status)
        val titles = failed.singleList!!.items.map { (it as Row).title.toString() }

        val unreachable = buildSessionListTemplate(
            emptyList(),
            error = "Could not load sessions",
            status = status,
        )
        val withError = unreachable.singleList!!.items.map { (it as Row).title.toString() }
        assertFalse(titles.contains("Could not reach the bridge"))
        assertEquals(listOf("Bridge offline"), titles)
        assertEquals(listOf("Bridge offline"), withError)
    }
}
