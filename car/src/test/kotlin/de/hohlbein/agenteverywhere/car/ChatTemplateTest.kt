package de.hohlbein.agenteverywhere.car

import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Action
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTemplateTest {
    @Test
    fun loadingAndLoadedBlankTitleBuildWithoutHeaderTitle() {
        val loading = buildChatTemplate(
            sessionId = "ses_new",
            title = "",
            messages = emptyList(),
            loading = true,
        )
        assertTrue(loading.isLoading)
        assertNull(loading.header!!.title)

        val loaded = buildChatTemplate(
            sessionId = "ses_new",
            title = "",
            messages = listOf(Message("user", "Hello")),
        )
        assertFalse(loaded.isLoading)
        assertNull(loaded.header!!.title)
    }

    @Test
    fun chatHeaderShowsABackButton() {
        val loaded = buildChatTemplate("ses_one", "Nightly run", listOf(Message("user", "Hello")))
        assertEquals(Action.BACK, loaded.header!!.startHeaderAction)

        val loading = buildChatTemplate("ses_one", "Nightly run", emptyList(), loading = true)
        assertEquals(Action.BACK, loading.header!!.startHeaderAction)
    }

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
    fun mapsRolesToSenderNames() {
        assertEquals("Me", senderNameFor("user"))
        assertEquals("Agent", senderNameFor("assistant"))
    }

    @Test
    fun showsLatestTenTurnsWithSenderAndText() {
        val messages = (1..12).map { index ->
            Message(if (index % 2 == 0) "assistant" else "user", "turn $index", index * 1000L)
        }

        val template = buildChatTemplate("ses_one", "Nightly run", messages)
        assertFalse(template.isLoading)
        val item = template.singleList!!.items.single() as ConversationItem

        assertEquals("ses_one", item.id)
        assertEquals((3..12).map { "turn $it" },
            item.messages.map { it.body.toString() })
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
        assertEquals(
            listOf("What was in the nightly run?", "Any failures?", "No failures."),
            item.messages.map { it.body.toString() },
        )
    }

    @Test
    fun emptySessionStillOffersConversationItem() {
        val empty = buildChatTemplate("ses_one", "Nightly run", emptyList())
        val item = empty.singleList!!.items.single() as ConversationItem
        assertEquals("No messages yet", item.messages.single().body.toString())
    }

    @Test
    fun showsErrorInsteadOfEmptyScreen() {
        val failed = buildChatTemplate("ses_one", "Nightly run", emptyList(), error = "Bridge down")
        val items = failed.singleList!!.items
        assertTrue(items.first() is ConversationItem)
        assertEquals("Bridge down", (items.last() as Row).title.toString())
    }

    @Test
    fun replyTextIsPassedThroughUnchanged() {
        val received = mutableListOf<String>()
        val callback = chatCallback { received += it }

        callback.onTextReply("  Any failures? ")

        assertEquals(listOf("  Any failures? "), received)
    }
}
