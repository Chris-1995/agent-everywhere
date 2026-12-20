package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class MessageSenderLabelTest {
    @Test
    fun userTurnsStayMe() {
        assertEquals("Me", messageSenderLabel("user", null, SessionKind.GENERAL))
    }

    @Test
    fun factorySessionsLabelAssistantTurnsAsFactory() {
        assertEquals("Factory", messageSenderLabel("assistant", "general", SessionKind.FACTORY))
        assertEquals("Factory", messageSenderLabel("assistant", null, SessionKind.FACTORY))
    }

    @Test
    fun messageAgentIsUsedWhenTheSessionKindDoesNotNameIt() {
        assertEquals("Factory", messageSenderLabel("assistant", "factory", SessionKind.GENERAL))
        assertEquals("Explore", messageSenderLabel("assistant", "explore", SessionKind.GENERAL))
        assertEquals("Agent", messageSenderLabel("assistant", "general", SessionKind.GENERAL))
        assertEquals("Agent", messageSenderLabel("assistant", null, SessionKind.GENERAL))
    }
}
