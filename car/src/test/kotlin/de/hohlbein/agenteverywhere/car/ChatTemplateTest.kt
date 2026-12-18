package de.hohlbein.agenteverywhere.car

import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTemplateTest {
    @Test
    fun waitingTemplateIsLoading() {
        val template = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello")),
            loading = true,
        )

        assertTrue(template.isLoading)
        assertNull(template.singleList)
    }

    @Test
    fun showsLatestFiveTurnsWithSenderAndText() {
        val messages = (1..7).map { index ->
            Message(if (index % 2 == 0) "assistant" else "user", "turn $index", index * 1000L)
        }

        val template = buildChatTemplate("ses_one", "Nightly run", messages)
        assertFalse(template.isLoading)
        val item = template.singleList!!.items.single() as ConversationItem

        assertEquals("ses_one", item.id)
        assertEquals(listOf("turn 3", "turn 4", "turn 5", "turn 6", "turn 7"),
            item.messages.map { it.body.toString() })
        assertEquals(listOf("Me", "Agent", "Me", "Agent", "Me"),
            item.messages.map { it.sender?.name.toString() })
    }

    @Test
    fun showsAnswerAfterReply() {
        val before = listOf(Message("user", "What was in the nightly run?", 1000L))
        val after = before + listOf(
            Message("user", "Any failures?", 2000L),
            Message("assistant", "No failures.", 3000L),
        )

        val waiting = buildChatTemplate("ses_one", "Nightly run", before, loading = true)
        val answered = buildChatTemplate("ses_one", "Nightly run", after)

        assertTrue(waiting.isLoading)
        assertFalse(answered.isLoading)
        val item = answered.singleList!!.items.single() as ConversationItem
        assertEquals(listOf("Me", "Me", "Agent"), item.messages.map { it.sender?.name.toString() })
        assertEquals("No failures.", item.messages.last().body.toString())
    }

    @Test
    fun showsErrorInsteadOfEmptyScreen() {
        val failed = buildChatTemplate("ses_one", "Nightly run", emptyList(), error = "Bridge down")
        assertEquals(
            "Bridge down",
            (failed.singleList!!.items.single() as Row).title.toString(),
        )
        val empty = buildChatTemplate("ses_one", "Nightly run", emptyList())
        assertEquals(
            "No messages yet",
            (empty.singleList!!.items.single() as Row).title.toString(),
        )
    }

    @Test
    fun replyTextIsPassedThroughUnchanged() {
        val received = mutableListOf<String>()
        val callback = chatCallback { received += it }

        callback.onTextReply("  Any failures? ")

        assertEquals(listOf("  Any failures? "), received)
    }
}
