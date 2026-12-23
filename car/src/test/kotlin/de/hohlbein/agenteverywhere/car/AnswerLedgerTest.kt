package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class MapLedgerStore(var keys: String? = null) : AnswerLedgerStore {
    override fun read(): String? = keys

    override fun write(keys: String) {
        this.keys = keys
    }
}

class AnswerLedgerTest {
    @Test
    fun sameKeyIsRememberedOnlyOnce() {
        val ledger = AnswerLedger(MapLedgerStore())
        assertTrue(ledger.remember("answer-a"))
        assertFalse(ledger.remember("answer-a"))
        assertTrue(ledger.remember("answer-b"))
        assertFalse(ledger.remember("answer-a"))
    }

    @Test
    fun rememberedKeysSurviveANewLedger() {
        val store = MapLedgerStore()
        assertTrue(AnswerLedger(store).remember("answer-a"))
        assertFalse(AnswerLedger(store).remember("answer-a"))
        assertTrue(AnswerLedger(store).remember("answer-b"))
    }

    @Test
    fun oldestKeyIsEvictedAfterTheLimit() {
        val ledger = AnswerLedger(MapLedgerStore(), max = 64)
        for (index in 0 until 64) assertTrue(ledger.remember("k$index"))
        assertFalse(ledger.remember("k63"))

        assertTrue(ledger.remember("k64"))
        assertFalse(ledger.remember("k64"))
        assertFalse(ledger.remember("k63"))
        // k0 was the oldest and was evicted, so it counts as new again.
        assertTrue(ledger.remember("k0"))
    }

    @Test
    fun answerKeyIsStableAndTellsAnswersApart() {
        val answer = Message("assistant", "Done.", 200L)
        assertEquals(
            answerNotificationKey("s1", answer),
            answerNotificationKey("s1", answer.copy()),
        )
        assertNotEquals(
            answerNotificationKey("s1", answer),
            answerNotificationKey("s1", answer.copy(text = "Done!")),
        )
        assertNotEquals(
            answerNotificationKey("s1", answer),
            answerNotificationKey("s1", answer.copy(time = 201L)),
        )
        assertNotEquals(
            answerNotificationKey("s1", answer),
            answerNotificationKey("s2", answer),
        )
    }
}
