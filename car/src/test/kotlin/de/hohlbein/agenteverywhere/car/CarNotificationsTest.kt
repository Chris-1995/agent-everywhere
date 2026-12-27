package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarNotificationsTest {
    @Test
    fun answerLinesKeepOrderAndMarkTheSender() {
        val lines = answerLines(
            listOf(
                Message("user", "Any failures?", 10),
                Message("assistant", "No failures.", 11),
            ),
        )

        assertEquals(listOf("Any failures?", "No failures."), lines.map { it.text })
        assertEquals(listOf(10L, 11L), lines.map { it.time })
        assertEquals(listOf(true, false), lines.map { it.fromUser })
    }

    @Test
    fun answerLinesRenderTheAgentAsPlainText() {
        val lines = answerLines(
            listOf(
                Message("assistant", "**Done** with `bridge.py`: [PR](https://example.test/pr)", 1),
            ),
        )

        assertEquals("Done with bridge.py: PR", lines.single().text)
    }

    @Test
    fun answerLinesSkipBlankMessages() {
        val lines = answerLines(
            listOf(
                Message("assistant", "   ", 1),
                Message("assistant", "Real answer", 2),
            ),
        )

        assertEquals(1, lines.size)
        assertEquals("Real answer", lines.single().text)
    }

    @Test
    fun anOpenChatUsesTheQuietChannel() {
        assertEquals(MESSAGES_CHANNEL_ID, messageChannelId(quiet = false))
        assertEquals(OPEN_CHAT_CHANNEL_ID, messageChannelId(quiet = true))
    }

    @Test
    fun notificationIdIsStablePerSession() {
        assertEquals(notificationId("ses_one"), notificationId("ses_one"))
        assertNotEquals(notificationId("ses_one"), notificationId("ses_two"))
    }

    @Test
    fun anOpenChatStaysOpenUntilThatSessionCloses() {
        try {
            VisibleChat.opened("ses_one")
            assertTrue(VisibleChat.isOpen("ses_one"))
            assertFalse(VisibleChat.isOpen("ses_two"))

            VisibleChat.opened("ses_two")
            VisibleChat.closed("ses_one")
            assertTrue(VisibleChat.isOpen("ses_two"))

            VisibleChat.closed("ses_two")
            assertFalse(VisibleChat.isOpen("ses_two"))
        } finally {
            VisibleChat.closed("ses_one")
            VisibleChat.closed("ses_two")
        }
    }

    @Test
    fun closingOneSurfaceKeepsTheOtherChatOpen() {
        VisibleChat.carSessionId = "ses_car"
        VisibleChat.phoneSessionId = "ses_phone"
        try {
            assertTrue(VisibleChat.isOpen("ses_car"))
            VisibleChat.phoneSessionId = null
            assertTrue(VisibleChat.isOpen("ses_car"))
            assertFalse(VisibleChat.isOpen("ses_phone"))
        } finally {
            VisibleChat.carSessionId = null
            VisibleChat.phoneSessionId = null
        }
    }
}
