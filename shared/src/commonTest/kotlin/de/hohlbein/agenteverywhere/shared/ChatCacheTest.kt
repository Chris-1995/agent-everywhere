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
    fun mergeWithEmptyIncomingKeepsTheCacheUnchanged() {
        val cached = listOf(Message("user", "One", 1))
        assertEquals(cached, mergeChatMessages(cached, emptyList()))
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
    fun storeRemovesASessionCache() {
        val store = MemoryChatCacheStore()
        store.save("ses_one", ChatCache("h1", listOf(Message("user", "Hi", 1))))
        assertTrue(store.contains("ses_one"))

        store.remove("ses_one")

        assertFalse(store.contains("ses_one"))
        assertEquals(listOf("ses_one"), store.removed)
    }
}
