package de.hohlbein.agenteverywhere.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarNotificationsTest {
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
}
