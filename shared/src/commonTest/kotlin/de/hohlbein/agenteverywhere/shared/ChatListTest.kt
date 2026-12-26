package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatListTest {
    @Test
    fun inMemoryStoreStartsEmptyAndPersistsEntries() {
        val store = InMemoryChatListStore()
        assertTrue(store.load().isEmpty())

        val entries = listOf(ChatListEntry("ses_one", "Nightly run", "Last answer", 12))
        store.save(entries)

        assertEquals(entries, store.load())
    }

    @Test
    fun sessionMetadataBecomesTheCachedEntry() {
        val session = Session(
            id = "ses_one",
            title = "Nightly run",
            messages = listOf(
                Message("user", "Question", 10),
                Message("assistant", "Latest answer", 12, "general"),
                Message("assistant", "   ", 13),
            ),
            kind = SessionKind.WORK,
            page = "https://example.test/page",
        )

        val entry = session.toChatListEntry()

        assertEquals("ses_one", entry.sessionId)
        assertEquals("Nightly run", entry.title)
        assertEquals("Latest answer", entry.preview)
        assertEquals(12, entry.time)
        assertEquals(SessionKind.WORK, entry.kind)
        assertEquals("https://example.test/page", entry.page)
    }

    @Test
    fun cachedEntryFillsTheSessionOffline() {
        val entry = ChatListEntry(
            sessionId = "ses_one",
            title = "Nightly run",
            preview = "Latest answer",
            time = 12,
            kind = SessionKind.FACTORY,
        )

        val session = entry.toSession()

        assertEquals("ses_one", session.id)
        assertEquals("Nightly run", session.title)
        assertEquals("Latest answer", session.messages.single().text)
        assertEquals(12, session.messages.single().time)
        assertEquals(SessionKind.FACTORY, session.kind)
    }

    @Test
    fun refreshKeepsCachedPreviewWhenTheServerListHasNoMessages() {
        val cached = listOf(
            ChatListEntry("ses_one", "Old title", "Cached preview", 7),
        )
        val server = listOf(Session("ses_one", "New title"))

        val refreshed = cached.refreshFrom(server)

        val entry = refreshed.single()
        assertEquals("New title", entry.title)
        assertEquals("Cached preview", entry.preview)
        assertEquals(7, entry.time)
    }

    @Test
    fun serverPreviewUpdatesTheCachedMetadata() {
        val cached = listOf(ChatListEntry("ses_one", "Old title"))
        val message = Message("assistant", "New preview", 21)
        val server = listOf(Session("ses_one", "New title", listOf(message)))

        val entry = cached.refreshFrom(server).single()

        assertEquals("New title", entry.title)
        assertEquals("New preview", entry.preview)
        assertEquals(21, entry.time)
    }

    @Test
    fun treeFieldsSurviveTheLocalListAndServerProjection() {
        val parent = Session(
            id = "ses_parent",
            title = "Factory run",
            kind = SessionKind.FACTORY,
            parentId = null,
            agent = "general",
            status = "running",
            childrenRunning = 2,
            childrenCount = 3,
        )
        val child = Session(
            id = "ses_child",
            title = "Build",
            parentId = "ses_parent",
            agent = "factory",
            status = "running",
            childrenRunning = 0,
        )
        val entries = listOf(parent, child).map { it.toChatListEntry() }

        val refreshed = entries.refreshFrom(listOf(parent, child))

        assertEquals("ses_parent", refreshed[0].parentId)
        assertEquals(2, refreshed[0].childrenRunning)
        assertEquals(3, refreshed[0].childrenCount)
        assertEquals("ses_parent", refreshed[1].parentId)
        assertEquals("factory", refreshed[1].agent)
        val projected = entries.toSessions(serverSessions = listOf(parent, child))
        assertEquals("ses_parent", projected[1].parentId)
        assertEquals("factory", projected[1].agent)
        assertEquals("running", projected[1].status)
        assertEquals(2, projected[0].childrenRunning)
        assertEquals(3, projected[0].childrenCount)
    }

    @Test
    fun parentWithServerChildrenOpensTreeEvenWhenChildIsNotLocal() {
        val parent = Session(
            id = "ses_parent",
            title = "Factory run",
            kind = SessionKind.FACTORY,
            childrenCount = 1,
        )
        val child = Session(id = "ses_child", title = "Build", parentId = "ses_parent")

        assertTrue(parent.hasRunTree(listOf(parent)))
        assertFalse(child.hasRunTree(listOf(parent, child)))
        assertTrue(parent.copy(childrenCount = 0, childrenRunning = 1).hasRunTree(emptyList()))
        // A root factory run still opens its tree even from an old cached entry.
        assertTrue(parent.copy(childrenCount = 0).hasRunTree(listOf(parent)))
        val plain = Session(id = "ses_plain", title = "Chat")
        assertFalse(plain.hasRunTree(listOf(plain)))
    }

    @Test
    fun cacheEntryKeepsTreeFieldsOffline() {
        val entry = ChatListEntry(
            sessionId = "ses_child",
            title = "Build",
            parentId = "ses_parent",
            agent = "factory",
            status = "running",
            childrenRunning = 1,
        )

        val session = entry.toSession()

        assertEquals("ses_parent", session.parentId)
        assertEquals("factory", session.agent)
        assertEquals("running", session.status)
        assertEquals(1, session.childrenRunning)
    }

    @Test
    fun withSessionAddsOnlyNewEntriesAndWithoutSessionRemovesLocally() {
        val existing = listOf(ChatListEntry("ses_one", "One"))

        val added = existing.withSession(Session("ses_two", "Two"))
        assertEquals(listOf("ses_one", "ses_two"), added.map { it.sessionId })

        val updated = added.withSession(Session("ses_one", "Renamed"))
        assertEquals(listOf("ses_one", "ses_two"), updated.map { it.sessionId })
        assertEquals("Renamed", updated.first().title)

        val removed = updated.withoutSession("ses_one")
        assertEquals(listOf("ses_two"), removed.map { it.sessionId })
        assertFalse(removed.any { it.sessionId == "ses_one" })
    }

    @Test
    fun updatedWithSessionAddsNewSessionsAndMergesKnownOnes() {
        val existing = listOf(Session("ses_one", "One", messages = listOf(Message("assistant", "Hi", 5)), updated = 5))

        val added = existing.updatedWithSession(Session("ses_two", "Two"))
        assertEquals(listOf("ses_one", "ses_two"), added.map { it.id })

        val updated = added.updatedWithSession(
            Session(
                id = "ses_one",
                title = "",
                messages = emptyList(),
                page = "https://example.test/page",
            ),
        )

        assertEquals(listOf("ses_one", "ses_two"), updated.map { it.id })
        assertEquals("One", updated.first().title)
        assertEquals("https://example.test/page", updated.first().page)
        assertEquals(listOf(Message("assistant", "Hi", 5)), updated.first().messages)
        assertEquals(5, updated.first().updated)
    }

    @Test
    fun updatesWithoutAPageKeepTheCachedPage() {
        val cached = ChatListEntry(
            sessionId = "ses_one",
            title = "Nightly run",
            page = "https://example.test/page",
        )

        val refreshed = listOf(cached).refreshFrom(listOf(Session("ses_one", "Renamed"))).single()
        assertEquals("https://example.test/page", refreshed.page)

        val updated = listOf(cached).withSession(Session("ses_one", "Renamed")).single()
        assertEquals("https://example.test/page", updated.page)

        val newPage = listOf(cached)
            .refreshFrom(listOf(Session("ses_one", "Renamed", page = "https://example.test/new")))
            .single()
        assertEquals("https://example.test/new", newPage.page)
    }

    @Test
    fun cachedEntryKeepsTheLatestLavishPageFromPages() {
        val session = Session(
            id = "ses_pages",
            title = "Plan",
            pages = listOf(SessionPage("https://example.test/old", updated = 1), SessionPage("https://example.test/new", updated = 2)),
        )

        val entry = session.toChatListEntry()
        assertEquals("https://example.test/new", entry.page)

        val refreshed = listOf(entry).refreshFrom(
            listOf(Session("ses_pages", "Plan", pages = listOf(SessionPage("https://example.test/latest")))),
        ).single()
        assertEquals("https://example.test/latest", refreshed.page)
    }

    @Test
    fun toSessionsFallsBackToTheCachedPreview() {
        val entries = listOf(ChatListEntry("ses_one", "Nightly run", "Cached preview", 5))

        val sessions = entries.toSessions()

        assertEquals(1, sessions.size)
        assertEquals("Nightly run", sessions.single().title)
        assertEquals("Cached preview", sessions.single().messages.single().text)
        assertEquals(5, sessions.single().messages.single().time)
    }

    @Test
    fun cachedEntryKeepsPagesAndTitlesOffline() {
        val one = "https://example.test:4387/session/one"
        val two = "https://example.test:4387/session/two"
        val pages = listOf(
            SessionPage(one, "Plan review", 10),
            SessionPage(two, "Decision", 20),
        )
        val session = Session("ses_pages", "Plan", pages = pages)

        val entry = session.toChatListEntry()
        assertEquals(pages, entry.pages)

        val offline = entry.toSession()
        assertEquals(pages, offline.pages)
        assertEquals(pages, offline.lavishPages)
        val buttons = messagePageButtons(
            listOf(Message("assistant", "See $one", 10)),
            offline.lavishPages,
        )
        assertEquals(listOf(MessagePageButton(one, "Plan review")), buttons.single())
    }

    @Test
    fun updatesKeepCachedPagesUntilTheServerSendsNewOnes() {
        val cached = ChatListEntry(
            sessionId = "ses_pages",
            title = "Plan",
            page = "https://example.test/old",
            pages = listOf(SessionPage("https://example.test/old", "Old", 1)),
        )

        val kept = listOf(cached).refreshFrom(listOf(Session("ses_pages", "Plan"))).single()
        assertEquals(cached.pages, kept.pages)

        val updatedPage = SessionPage("https://example.test/new", "New", 2)
        val updated = listOf(cached)
            .refreshFrom(listOf(Session("ses_pages", "Plan", pages = listOf(updatedPage))))
            .single()
        assertEquals(listOf(updatedPage), updated.pages)

        val toSession = listOf(cached)
            .toSessions(serverSessions = listOf(Session("ses_pages", "Plan")))
            .single()
        assertEquals(cached.pages, toSession.pages)
    }

    @Test
    fun toSessionsCarriesServerPagesAndUpdated() {
        val entries = listOf(ChatListEntry("ses_one", "Plan"))
        val page = SessionPage("https://example.test/page", "Review", 10)

        val sessions = entries.toSessions(
            serverSessions = listOf(Session("ses_one", "Plan", updated = 20, pages = listOf(page))),
        )

        assertEquals(20L, sessions.single().updated)
        assertEquals(listOf(page), sessions.single().pages)
        assertEquals("https://example.test/page", sessions.single().page)
        assertTrue(sessions.single().hasLavishPage)
    }
}
