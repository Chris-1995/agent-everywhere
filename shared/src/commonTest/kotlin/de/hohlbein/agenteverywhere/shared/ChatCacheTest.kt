package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class MemoryChatCacheStore(
    initial: Map<String, ChatCache> = emptyMap(),
) : ChatCacheStore {
    private val caches = initial.toMutableMap()
    var failLoad = false
    val removed = mutableListOf<String>()
    val saved = mutableListOf<Pair<String, ChatCache>>()

    override fun load(sessionId: String): ChatCache? {
        if (failLoad) throw IllegalStateException("cache corrupt")
        return caches[sessionId]
    }

    override fun save(sessionId: String, cache: ChatCache) {
        saved += sessionId to cache
        caches[sessionId] = cache
    }

    override fun remove(sessionId: String) {
        removed += sessionId
        caches.remove(sessionId)
    }

    fun contains(sessionId: String): Boolean = caches.containsKey(sessionId)
}

class ChatCacheTest {
    @Test
    fun mergeKeepsOlderPagesAndDeduplicatesTheOverlappingTail() {
        val older = Message("user", "One", 1)
        val overlapCached = Message("assistant", "Two", 2)
        val overlapFresh = Message("assistant", "Two", 2)
        val newest = Message("user", "Three", 3)

        val merged = mergeChatMessages(
            listOf(older, overlapCached),
            listOf(overlapFresh, newest),
        )

        assertEquals(listOf(older, overlapFresh, newest), merged)
    }

    @Test
    fun mergeLetsTheIncomingWindowBeTheAuthoritativeTail() {
        val old = Message("user", "One", 1)
        val changed = Message("assistant", "Updated", 2)
        val merged = mergeChatMessages(
            listOf(old, Message("assistant", "Old text", 2)),
            listOf(changed),
        )

        assertEquals(listOf(old, changed), merged)
    }

    @Test
    fun mergeReplacesTheSameBridgeIdEvenWhenTimeDiffers() {
        val older = Message("user", "One", 1, id = "m1")
        val answer = Message("assistant", "Two", 2, id = "m2")
        val changedTime = Message("user", "One", 5, id = "m1")

        val merged = mergeChatMessages(
            listOf(older, answer),
            listOf(changedTime, answer),
        )

        assertEquals(listOf(changedTime, answer), merged)
    }

    @Test
    fun mergeMigratesANoIdCacheAgainstIdBearingIncoming() {
        val cached = listOf(
            Message("user", "Hello", 1),
            Message("assistant", "Hi", 2),
        )
        val incoming = listOf(
            Message("user", "Hello", 1, id = "u1"),
            Message("assistant", "Hi", 2, id = "a1"),
            Message("user", "Next", 3, id = "u2"),
        )

        assertEquals(incoming, mergeChatMessages(cached, incoming))
    }

    @Test
    fun sameMessageFallsBackToRoleAndTimeWhenOnlyOneSideHasAnId() {
        val plain = Message("user", "Hello", 10)
        val withId = Message("user", "Hello", 10, id = "m1")

        assertTrue(sameMessage(plain, withId))
        assertTrue(sameMessage(withId, plain))
        assertFalse(sameMessage(Message("user", "Other", 10), withId))
        assertFalse(sameMessage(Message("user", "Hello", 10, id = "m2"), withId))
        assertTrue(
            sameMessage(
                Message("assistant", "Old", 10),
                Message("assistant", "New", 10, id = "a1"),
            ),
        )
    }

    @Test
    fun mergeWithEmptyIncomingKeepsTheCacheUnchanged() {
        val cached = listOf(Message("user", "One", 1))
        assertEquals(cached, mergeChatMessages(cached, emptyList()))
    }

    @Test
    fun messageIdentityUsesTheBridgeIdWhenPresent() {
        val first = Message("user", "One", 1, id = "m1")
        val moved = Message("user", "One", 99, id = "m1")
        assertEquals(messageKey(first), messageKey(moved))
        assertEquals(moved, mergeChatMessages(listOf(first), listOf(moved)).single())
    }

    @Test
    fun messageIdentityIsRoleAndTimeSoIncomingTextAndAgentReplaceTheCache() {
        val base = Message("assistant", "Text", 2, "general")
        assertEquals(messageKey(base), messageKey(base.copy(text = "Other")))
        assertEquals(messageKey(base), messageKey(base.copy(agent = "work")))
        assertTrue(messageKey(base) != messageKey(base.copy(time = 3)))
        assertTrue(messageKey(base) != messageKey(base.copy(role = "user")))
    }

    @Test
    fun mergeDoesNotDuplicateAnAnswerWhenOnlyTheBridgeAgentDiffers() {
        val cached = listOf(
            Message("user", "Question", 2),
            Message("assistant", "Answer", 3),
        )
        val incoming = listOf(
            Message("user", "Question", 2),
            Message("assistant", "Answer", 3, "general"),
        )

        assertEquals(incoming, mergeChatMessages(cached, incoming))
    }

    @Test
    fun mergeReplacesAnAssistantTurnThatContinuesAfterTheCache() {
        val question = Message("user", "Question", 1)
        val partial = Message("assistant", "Part", 2)
        val complete = Message("assistant", "Part done", 3)
        val next = Message("user", "Next", 4)

        val merged = mergeChatMessages(
            listOf(question, partial),
            listOf(complete, next),
        )

        assertEquals(listOf(question, complete, next), merged)
    }

    @Test
    fun mergeKeepsThePreviousAnswerWhenTheNextAnswerStartsWithIt() {
        val question = Message("user", "Question one", 1)
        val answer = Message("assistant", "Done.", 2)
        val nextQuestion = Message("user", "Question two", 3)
        val nextAnswer = Message("assistant", "Done. Anything else?", 4)

        val merged = mergeChatMessages(
            listOf(question, answer),
            listOf(nextQuestion, nextAnswer),
        )

        assertEquals(listOf(question, answer, nextQuestion, nextAnswer), merged)
    }

    @Test
    fun mergeInsertsOtherChannelMessagesBeforeALocallySentTurn() {
        val hello = Message("user", "Hello", 1)
        val reply = Message("assistant", "Hi", 2)
        val otherUser = Message("user", "Other device", 3)
        val otherAnswer = Message("assistant", "Other answer", 4)
        val ownUser = Message("user", "Next", 5)
        val ownAnswer = Message("assistant", "Answer", 6)

        val merged = mergeChatMessages(
            listOf(hello, reply, ownUser, ownAnswer),
            listOf(otherUser, otherAnswer, ownUser, ownAnswer),
        )

        assertEquals(listOf(hello, reply, otherUser, otherAnswer, ownUser, ownAnswer), merged)
    }

    @Test
    fun mergeReplacesCachedTrailingTurnWithAnAuthoritativeTail() {
        val older = Message("user", "One", 1)
        val cachedOwn = Message("user", "Next", 5)
        val cachedAnswer = Message("assistant", "Answer", 6)
        val other = Message("user", "Other device", 3)
        val otherAnswer = Message("assistant", "Other answer", 4)

        val merged = mergeChatMessages(
            listOf(older, cachedOwn, cachedAnswer),
            listOf(other, otherAnswer, cachedOwn, cachedAnswer),
        )

        assertEquals(listOf(older, other, otherAnswer, cachedOwn, cachedAnswer), merged)
    }

    @Test
    fun mergeDeduplicatesLocalTurnsAroundARemoteTurn() {
        val older = Message("user", "Hello", 1)
        val firstSend = Message("user", "First", 2)
        val remote = Message("user", "Other device", 3)
        val secondSend = Message("user", "Second", 4)

        val merged = mergeChatMessages(
            listOf(older, firstSend, secondSend),
            listOf(firstSend, remote, secondSend),
        )

        assertEquals(listOf(older, firstSend, remote, secondSend), merged)
    }

    @Test
    fun mergeOlderPrependsTheOlderPageAndDropsTheOverlap() {
        val one = Message("user", "One", 1)
        val two = Message("assistant", "Two", 2)
        val three = Message("user", "Three", 3)
        val four = Message("assistant", "Four", 4)

        val merged = mergeOlderMessages(
            existing = listOf(three, four),
            older = listOf(one, two, three, four),
        )

        assertEquals(listOf(one, two, three, four), merged)
    }

    @Test
    fun mergeOlderKeepsExistingEntriesAuthoritativeOnATimeMatch() {
        val one = Message("user", "One", 1)
        val updated = Message("assistant", "Updated", 2)
        val olderCopy = Message("assistant", "Old text", 2)

        val merged = mergeOlderMessages(
            existing = listOf(updated),
            older = listOf(one, olderCopy),
        )

        assertEquals(listOf(one, updated), merged)
    }

    @Test
    fun mergeOlderWithEmptyPageKeepsExistingUnchanged() {
        val existing = listOf(Message("user", "One", 1))
        assertEquals(existing, mergeOlderMessages(existing, emptyList()))
    }

    @Test
    fun mergeOlderKeepsDistinctOlderTurnsSharingRoleAndTime() {
        val firstOlder = Message("user", "First", 10)
        val secondOlder = Message("user", "Second", 10)
        val existing = listOf(Message("assistant", "Answer", 20))

        val merged = mergeOlderMessages(
            existing = existing,
            older = listOf(firstOlder, secondOlder),
        )

        assertEquals(listOf(firstOlder, secondOlder, existing.single()), merged)
    }

    @Test
    fun mergeOlderKeepsAUserTurnSharingRoleAndTimeWithTheLoadedMessage() {
        val old = Message("user", "Old", 10)
        val loaded = Message("user", "New", 10)

        val merged = mergeOlderMessages(
            existing = listOf(loaded),
            older = listOf(old),
        )

        assertEquals(listOf(old, loaded), merged)
    }

    @Test
    fun splitOlderKeepsAUserTurnSharingRoleAndTimeWithTheLoadedMessage() {
        val old = Message("user", "Old", 10)
        val older = Message("user", "Older", 10)
        val loaded = Message("user", "New", 10)

        val split = splitOlderMessages(
            existing = listOf(loaded),
            window = listOf(old, older),
        )

        assertEquals(listOf(old, older), split.older)
        assertTrue(split.newer.isEmpty())
    }

    @Test
    fun splitOlderTreatsAnUpdatedAssistantCopyAsOverlap() {
        val one = Message("user", "One", 1)
        val updated = Message("assistant", "Updated", 2)
        val olderCopy = Message("assistant", "Old text", 2)

        val split = splitOlderMessages(
            existing = listOf(updated),
            window = listOf(one, olderCopy),
        )

        assertEquals(listOf(one), split.older)
        assertTrue(split.newer.isEmpty())
    }

    @Test
    fun splitOlderSeparatesANewerTailFromTheOverlap() {
        val two = Message("assistant", "Two", 2)
        val three = Message("user", "Three", 3)
        val one = Message("user", "One", 1)
        val newer = Message("user", "Newer", 4)

        val split = splitOlderMessages(
            existing = listOf(two, three),
            window = listOf(one, two, three, newer),
        )

        assertEquals(listOf(one), split.older)
        assertEquals(listOf(newer), split.newer)
    }

    @Test
    fun storeRemovesASessionCache() {
        val store = MemoryChatCacheStore()
        store.save("ses_one", ChatCache("h1", listOf(Message("user", "Hi", 1))))
        assertTrue(store.contains("ses_one"))

        store.remove("ses_one")

        assertFalse(store.contains("ses_one"))
        assertEquals(listOf("ses_one"), store.removed)
    }
}
