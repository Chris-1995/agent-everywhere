package de.hohlbein.agenteverywhere.car

import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session
import org.junit.Assert.assertEquals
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
    fun showsHintInsteadOfLoadingWhenEmptyOrFailed() {
        val empty = buildSessionListTemplate(emptyList())
        assertEquals(
            "No sessions",
            (empty.singleList!!.items.single() as Row).title.toString(),
        )
        val failed = buildSessionListTemplate(emptyList(), error = "Could not reach the bridge")
        assertEquals(
            "Could not reach the bridge",
            (failed.singleList!!.items.single() as Row).title.toString(),
        )
    }
}
