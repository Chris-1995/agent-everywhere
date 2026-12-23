package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class MemorySeenStore(var seen: AnswerSeen = AnswerSeen()) : AnswerSeenStore {
    override fun load(): AnswerSeen = seen

    override fun save(seen: AnswerSeen) {
        this.seen = seen
    }
}

private fun session(id: String, vararg messages: Message): Session =
    Session(id = id, title = "Title $id", messages = messages.toList())

private fun answer(text: String, time: Long, role: String = "assistant"): Message =
    Message(role = role, text = text, time = time)

class AnswerWatcherTest {
    @Test
    fun firstPollRemembersAnswersWithoutReportingThem() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)

        val fresh = watcher.poll(
            listOf(
                session("ses_one", answer("Old answer", 1)),
                session("ses_two", answer("Older answer", 2)),
            ),
        )

        assertTrue(fresh.isEmpty())
        assertEquals(
            mapOf(
                "ses_one" to answerFingerprint(answer("Old answer", 1)),
                "ses_two" to answerFingerprint(answer("Older answer", 2)),
            ),
            store.seen.answers,
        )
    }

    @Test
    fun changedAnswerIsReportedOnce() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(listOf(session("ses_one", answer("Old answer", 1))))

        val first = watcher.poll(
            listOf(
                session(
                    "ses_one",
                    answer("Old answer", 1),
                    answer("Question", 2, role = "user"),
                    answer("New answer", 3),
                ),
            ),
        )
        val second = watcher.poll(
            listOf(
                session(
                    "ses_one",
                    answer("Old answer", 1),
                    answer("Question", 2, role = "user"),
                    answer("New answer", 3),
                ),
            ),
        )

        assertEquals(listOf("ses_one"), first.map { it.id })
        assertEquals("New answer", first.single().messages.last().text)
        assertTrue(second.isEmpty())
    }

    @Test
    fun reusedTimestampWithNewTextIsStillANewAnswer() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(listOf(session("ses_one", answer("First", 7))))

        val fresh = watcher.poll(listOf(session("ses_one", answer("Second", 7))))

        assertEquals(listOf("ses_one"), fresh.map { it.id })
    }

    @Test
    fun aNewSessionWithAnOldAnswerStaysSilent() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(listOf(session("ses_one", answer("Old answer", 1))))

        val fresh = watcher.poll(
            listOf(
                session("ses_one", answer("Old answer", 1)),
                session("ses_scrolled_into_view", answer("Ancient answer", 2)),
            ),
        )

        assertTrue(fresh.isEmpty())
    }

    @Test
    fun sessionsAreIndependent() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(
            listOf(
                session("ses_one", answer("One", 1)),
                session("ses_two", answer("Two", 2)),
            ),
        )

        val fresh = watcher.poll(
            listOf(
                session("ses_one", answer("One", 1)),
                session("ses_two", answer("Two", 2), answer("Two again", 3)),
            ),
        )

        assertEquals(listOf("ses_two"), fresh.map { it.id })
    }

    @Test
    fun sessionsWithoutAnAssistantMessageAreRememberedWithoutReporting() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)

        assertTrue(
            watcher.poll(
                listOf(
                    session("ses_empty"),
                    session("ses_user_only", answer("Just me", 1, role = "user")),
                    session("ses_blank", answer("   ", 2)),
                ),
            ).isEmpty(),
        )
        assertEquals(
            mapOf(
                "ses_empty" to UNANSWERED_SESSION,
                "ses_user_only" to UNANSWERED_SESSION,
                "ses_blank" to UNANSWERED_SESSION,
            ),
            store.seen.answers,
        )
    }

    @Test
    fun theFirstAnswerOfAKnownUnansweredSessionIsReported() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(listOf(session("ses_one")))

        val fresh = watcher.poll(listOf(session("ses_one", answer("First answer", 3))))

        assertEquals(listOf("ses_one"), fresh.map { it.id })
        assertEquals(answerFingerprint(answer("First answer", 3)), store.seen.answers["ses_one"])
    }

    @Test
    fun pendingIsOnlyAskedForSessionsThatNeedIt() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(
            listOf(
                session("ses_unchanged", answer("Same", 1)),
                session("ses_changed", answer("Old", 2)),
            ),
        )

        val asked = mutableListOf<String>()
        watcher.poll(
            listOf(
                session("ses_unchanged", answer("Same", 1)),
                session("ses_changed", answer("Old", 2), answer("New", 3)),
                session("ses_no_answer", answer("Just me", 4, role = "user")),
                session("ses_new", answer("First sighting", 5)),
            ),
        ) { id -> asked += id; false }

        assertEquals(listOf("ses_changed", "ses_new"), asked)
    }

    @Test
    fun aPendingTurnIsNeitherReportedNorRecorded() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(listOf(session("ses_one", answer("Old answer", 1))))

        val pending = watcher.poll(
            listOf(session("ses_one", answer("Old answer", 1), answer("Half an answer", 2))),
        ) { it == "ses_one" }

        assertTrue(pending.isEmpty())
        assertEquals(
            answerFingerprint(answer("Old answer", 1)),
            store.seen.answers["ses_one"],
        )

        val finished = watcher.poll(
            listOf(
                session(
                    "ses_one",
                    answer("Old answer", 1),
                    answer("Half an answer", 2),
                    answer("The finished answer", 3),
                ),
            ),
        )

        assertEquals(listOf("ses_one"), finished.map { it.id })
        assertEquals("The finished answer", finished.single().messages.last().text)
    }

    @Test
    fun aFailingPendingCheckSkipsOnlyThatSession() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(
            listOf(
                session("ses_failed", answer("Old answer", 1)),
                session("ses_two", answer("Two", 2)),
            ),
        )

        val fresh = watcher.poll(
            listOf(
                session("ses_failed", answer("Newer answer", 3)),
                session("ses_two", answer("Two", 2), answer("Two again", 4)),
            ),
        ) { id -> if (id == "ses_failed") error("HTTP 502") else false }

        assertEquals(listOf("ses_two"), fresh.map { it.id })
        assertEquals(
            answerFingerprint(answer("Old answer", 1)),
            store.seen.answers["ses_failed"],
        )
    }

    @Test
    fun anUndeliveredAnswerIsReportedAgainOnTheNextPoll() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        watcher.poll(listOf(session("ses_one", answer("Old answer", 1))))

        val undelivered = watcher.pollAndDeliver(
            listOf(session("ses_one", answer("Old answer", 1), answer("New answer", 2))),
            deliver = { false },
        )

        assertTrue(undelivered.isEmpty())
        assertEquals(
            answerFingerprint(answer("Old answer", 1)),
            store.seen.answers["ses_one"],
        )

        val delivered = watcher.poll(
            listOf(session("ses_one", answer("Old answer", 1), answer("New answer", 2))),
        )

        assertEquals(listOf("ses_one"), delivered.map { it.id })
    }

    @Test
    fun markHandledDoesNotReplaceANewerAnswer() {
        val newer = answer("Newer answer", 20)
        val store = MemorySeenStore(AnswerSeen(mapOf("ses_one" to answerFingerprint(newer))))
        val watcher = AnswerWatcher(store)

        watcher.markHandled("ses_one", answerFingerprint(answer("Older answer", 10)))

        assertEquals(answerFingerprint(newer), store.seen.answers["ses_one"])
    }

    @Test
    fun markHandledRecordsAnAnswerTheStoreDoesNotKnowYet() {
        val store = MemorySeenStore()
        val watcher = AnswerWatcher(store)
        val handled = answer("Handled", 5)

        watcher.markHandled("ses_one", answerFingerprint(handled))

        assertEquals(answerFingerprint(handled), store.seen.answers["ses_one"])
        assertTrue(watcher.poll(listOf(session("ses_one", handled))).isEmpty())
    }

    @Test
    fun theSeenMapForgetsTheOldestSessionsBeyondItsCap() {
        val all = (1..250).associate { i ->
            "ses_$i" to answerFingerprint(answer("Answer $i", i.toLong()))
        }
        val store = MemorySeenStore(AnswerSeen(all))

        AnswerWatcher(store).poll(emptyList())

        assertEquals(200, store.seen.answers.size)
        assertTrue(store.seen.answers.containsKey("ses_250"))
        assertFalse(store.seen.answers.containsKey("ses_1"))
    }
}
