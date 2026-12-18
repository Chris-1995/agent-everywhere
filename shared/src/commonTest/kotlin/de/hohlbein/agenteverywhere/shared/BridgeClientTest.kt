package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BridgeClientTest {
    @Test
    fun onlyHttpResponsesCountAsBridgeReachable() {
        assertFalse(BridgeResponseException(502, "model unavailable").isBridgeUnreachable())
        assertTrue(IllegalStateException("timeout").isBridgeUnreachable())
        assertTrue(RuntimeException("no route").isBridgeUnreachable())
    }
}
