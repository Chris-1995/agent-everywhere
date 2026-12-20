package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DecisionCard
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Reply
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.sendReply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class ReplyRecordingClient : BridgeClient {
    val said = mutableListOf<Pair<String, String>>()

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = "ses_new"

    override fun history(sessionId: String, limit: Int): List<Message> = emptyList()

    override fun say(sessionId: String, text: String): Reply {
        said += sessionId to text
        return Reply("No failures.", Message("user", text, 2L), 3L)
    }

    override fun card(sessionId: String): DecisionCard? = null

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? = null

    override fun deleteSession(sessionId: String): Boolean = true
}

class NotificationReplyTest {
    @Test
    fun replyReachesSharedSendWithExactText() = runBlocking {
        val client = ReplyRecordingClient()

        val reply = handleNotificationReply("ses_one", "  Any failures? ") { sessionId, text ->
            sendReply(client, sessionId, text)
        }

        assertEquals(listOf("ses_one" to "  Any failures? "), client.said)
        assertEquals("No failures.", reply?.answer)
        assertEquals(3L, reply?.time)
    }

    @Test
    fun missingSessionOrTextIsIgnored() = runBlocking {
        val client = ReplyRecordingClient()
        val send: suspend (String, String) -> Reply = { sessionId, text ->
            sendReply(client, sessionId, text)
        }

        assertNull(handleNotificationReply(null, "hello", send))
        assertNull(handleNotificationReply("", "hello", send))
        assertNull(handleNotificationReply("ses_one", null, send))
        assertNull(handleNotificationReply("ses_one", "", send))
        assertTrue(client.said.isEmpty())
    }

    @Test
    fun replyPostsTheAnswerNotificationThroughTheSharedSend() = runBlocking {
        val client = ReplyRecordingClient()
        val posted = mutableListOf<Pair<String, Reply>>()

        val ok = receiveNotificationReply(
            sessionId = "ses_one",
            text = "Any failures? ",
            send = { sessionId, text -> sendReply(client, sessionId, text) },
            onReply = { sessionId, reply -> posted += sessionId to reply },
        )

        assertTrue(ok)
        assertEquals(listOf("ses_one" to "Any failures? "), client.said)
        assertEquals(1, posted.size)
        assertEquals("ses_one", posted.single().first)
        assertEquals("No failures.", posted.single().second.answer)
    }

    @Test
    fun sendFailureDoesNotCrashAndSkipsTheNotification() = runBlocking {
        var posted = false

        val ok = receiveNotificationReply(
            sessionId = "ses_one",
            text = "Any failures?",
            send = { _, _ -> throw IllegalStateException("bridge down") },
            onReply = { _, _ -> posted = true },
        )

        assertFalse(ok)
        assertFalse(posted)
    }

    @Test
    fun sendFailureReportsTheErrorMessageAndReplyText() = runBlocking {
        val failures = mutableListOf<Pair<String, String>>()

        val ok = receiveNotificationReply(
            sessionId = "ses_one",
            text = "Any failures?",
            send = { _, _ -> throw IllegalStateException("bridge down") },
            onFailure = { replyText, error -> failures += replyText to error },
        )

        assertFalse(ok)
        assertEquals(listOf("Any failures?" to "bridge down"), failures)
    }

    @Test
    fun notificationFailureDoesNotEscapeEither() = runBlocking {
        val client = ReplyRecordingClient()

        val ok = receiveNotificationReply(
            sessionId = "ses_one",
            text = "Any failures?",
            send = { sessionId, text -> sendReply(client, sessionId, text) },
            onReply = { _, _ -> throw IllegalStateException("notifications blocked") },
        )

        assertFalse(ok)
        assertEquals(listOf("ses_one" to "Any failures?"), client.said)
    }
}
