package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private class SessionsFlowFakeClient(
    private val sessionsResult: () -> List<Session> = { emptyList() },
    private val previewsResult: (Int, Int) -> List<Session> = { _, _ -> emptyList() },
    private val createResult: (String?, String?) -> String = { _, _ -> "ses_new" },
) : BridgeClient {
    val createdChannels = mutableListOf<Pair<String?, String?>>()
    val createdAgents = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    val previewCalls = mutableListOf<Pair<Int, Int>>()

    override fun sessions(limit: Int): List<Session> = sessionsResult()

    override fun sessionsWithMessages(limit: Int, historyLimit: Int): List<Session> {
        previewCalls += limit to historyLimit
        return previewsResult(limit, historyLimit)
    }

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String {
        createdChannels += channel to device
        createdAgents += agent
        return createResult(channel, device)
    }

    override fun history(sessionId: String, limit: Int): List<Message> = emptyList()

    override fun say(sessionId: String, text: String): Reply =
        Reply("", Message("user", text), 0)

    override fun card(sessionId: String): DecisionCard? = null

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? = null

    override fun deleteSession(sessionId: String): Boolean {
        deleted += sessionId
        return true
    }
}

private suspend fun awaitUntil(condition: () -> Boolean) {
    withTimeout(5_000) {
        while (!condition()) delay(5)
    }
}

class SessionsFlowTest {
    private val existing = Session("ses_one", "Nightly run")

    private fun store(vararg ids: String): InMemoryChatListStore =
        InMemoryChatListStore(ids.map { ChatListEntry(sessionId = it) })

    @Test
    fun freshInstallStartsEmptyAndDoesNotCreate() = runBlocking {
        val fake = SessionsFlowFakeClient(sessionsResult = { listOf(existing) })
        val localList = InMemoryChatListStore()
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            onState = {},
            onOpen = {},
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.loaded && !flow.state.loading }

        assertEquals(emptyList(), flow.state.sessions)
        assertTrue(fake.createdChannels.isEmpty())
        assertTrue(localList.load().isEmpty())
    }

    @Test
    fun emptyLoadCreatesOnceWithChannelAndDevice() = runBlocking {
        val created = CompletableDeferred<Session>()
        val fake = SessionsFlowFakeClient(
            sessionsResult = { emptyList() },
            createResult = { _, _ -> "ses_new" },
        )
        val localList = InMemoryChatListStore()
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "notebook",
            device = "desktop",
            scope = this,
            onState = {},
            onOpen = { created.complete(it) },
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.loaded && flow.state.sessions == emptyList<Session>() }

        flow.create()
        flow.create()
        val opened = withTimeout(5_000) { created.await() }

        assertEquals("ses_new", opened.id)
        assertEquals(listOf<Pair<String?, String?>>("notebook" to "desktop"), fake.createdChannels)
        assertEquals(listOf("ses_new"), flow.state.sessions!!.map { it.id })
        assertEquals(listOf("ses_new"), localList.load().map { it.sessionId })
    }

    @Test
    fun openAddsTheSessionAutomatically() = runBlocking {
        val opened = CompletableDeferred<Session>()
        val fake = SessionsFlowFakeClient(sessionsResult = { emptyList() })
        val localList = InMemoryChatListStore()
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            onOpen = { opened.complete(it) },
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.loaded && !flow.state.loading }
        flow.open(existing)

        assertEquals(existing, withTimeout(5_000) { opened.await() })
        assertEquals(listOf("ses_one"), flow.state.sessions!!.map { it.id })
        awaitUntil { localList.load().map { it.sessionId } == listOf("ses_one") }
        assertEquals(listOf("ses_one"), localList.load().map { it.sessionId })
    }

    @Test
    fun addExistingAddsAndOpensInOneStep() = runBlocking {
        val opened = CompletableDeferred<Session>()
        val message = Message("assistant", "Server answer", 9)
        val session = Session("ses_existing", "From server", listOf(message), SessionKind.WORK)
        val fake = SessionsFlowFakeClient(sessionsResult = { emptyList() })
        val localList = InMemoryChatListStore()
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            onOpen = { opened.complete(it) },
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.loaded && !flow.state.loading }
        flow.addExisting(session)

        assertEquals(session, withTimeout(5_000) { opened.await() })
        awaitUntil {
            val entry = localList.load().singleOrNull()
            entry?.sessionId == "ses_existing" &&
                entry.title == "From server" &&
                entry.preview == "Server answer" &&
                entry.time == 9L &&
                entry.kind == SessionKind.WORK
        }
        val entry = localList.load().single()
        assertEquals("ses_existing", entry.sessionId)
        assertEquals("From server", entry.title)
        assertEquals("Server answer", entry.preview)
        assertEquals(9, entry.time)
        assertEquals(SessionKind.WORK, entry.kind)
        assertEquals(listOf("ses_existing"), flow.state.sessions!!.map { it.id })
    }

    @Test
    fun openingWithoutAPageKeepsTheCachedPage() = runBlocking {
        val cached = Session("ses_one", "Nightly run", page = "https://example.test/page")
        val fake = SessionsFlowFakeClient(sessionsResult = { listOf(cached) })
        val localList = InMemoryChatListStore(listOf(cached.toChatListEntry()))
        val opened = CompletableDeferred<Session>()
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            onOpen = { opened.complete(it) },
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.loaded && !flow.state.loading }
        flow.open(Session("ses_one", "Nightly run"))

        val session = withTimeout(5_000) { opened.await() }
        assertEquals("https://example.test/page", session.page)
        awaitUntil { localList.load().single().page == "https://example.test/page" }
        assertEquals("https://example.test/page", localList.load().single().page)
    }

    @Test
    fun localDeleteWaitsForConfirmationAndNeverDeletesTheServerSession() = runBlocking {
        val fake = SessionsFlowFakeClient(sessionsResult = { listOf(existing) })
        val localList = store("ses_one")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }

        flow.requestDelete("ses_one")
        assertEquals("ses_one", flow.state.pendingDeleteId)
        flow.cancelDelete()
        assertNull(flow.state.pendingDeleteId)
        assertTrue(fake.deleted.isEmpty())

        flow.requestDelete("ses_one")
        flow.confirmDelete()
        awaitUntil {
            flow.state.sessions == emptyList<Session>() &&
                flow.state.pendingDeleteId == null &&
                localList.load().isEmpty()
        }

        assertTrue(fake.deleted.isEmpty())
        assertTrue(localList.load().isEmpty())
        assertTrue(flow.state.loaded)
    }

    @Test
    fun removeFromListRemovesOnlyTheLocalEntry() = runBlocking {
        val other = Session("ses_two", "Park")
        val fake = SessionsFlowFakeClient(sessionsResult = { listOf(existing, other) })
        val localList = store("ses_one", "ses_two")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions?.size == 2 && !flow.state.loading }

        flow.removeFromList("ses_one")

        assertEquals(listOf("ses_two"), flow.state.sessions!!.map { it.id })
        awaitUntil { localList.load().map { it.sessionId } == listOf("ses_two") }
        assertEquals(listOf("ses_two"), localList.load().map { it.sessionId })
        assertTrue(fake.deleted.isEmpty())

        flow.load()
        awaitUntil { !flow.state.loading && flow.state.sessions?.map { it.id } == listOf("ses_two") }
        assertTrue(fake.deleted.isEmpty())
    }

    @Test
    fun metadataCacheFillsTitlePreviewAndTimeOffline() = runBlocking {
        val message = Message("assistant", "Latest answer", 42)
        val session = Session("ses_one", "Nightly run", listOf(message))
        val localList = store("ses_one")
        val online = SessionsFlowFakeClient(
            sessionsResult = { listOf(session.copy(messages = emptyList())) },
            previewsResult = { _, _ -> listOf(session) },
        )
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = online,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { localList.load().single().preview == "Latest answer" }
        val cached = localList.load().single()
        assertEquals("Nightly run", cached.title)
        assertEquals("Latest answer", cached.preview)
        assertEquals(42, cached.time)

        val offline = SessionsFlowFakeClient(
            sessionsResult = { throw IllegalStateException("Bridge down") },
        )
        val restarted = SessionsFlow(
            client = offline,
            channel = "phone",
            scope = this,
            localList = localList,
        )
        restarted.load()
        awaitUntil { restarted.state.unreachable && restarted.state.sessions != null }

        val shown = restarted.state.sessions!!.single()
        assertEquals("Nightly run", shown.title)
        assertEquals("Latest answer", shown.messages.single().text)
        assertEquals(42, shown.messages.single().time)
        assertTrue(offline.deleted.isEmpty())
    }

    @Test
    fun deleteRemovesTheSessionChatCache() = runBlocking {
        val cacheStore = MemoryChatCacheStore()
        cacheStore.save("ses_one", ChatCache("h1", listOf(Message("user", "Hello", 1))))
        val localList = store("ses_one")
        val fake = SessionsFlowFakeClient(sessionsResult = { listOf(existing) })
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            fake,
            channel = "phone",
            scope = this,
            cache = cacheStore,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }

        flow.requestDelete("ses_one")
        flow.confirmDelete()
        awaitUntil { flow.state.pendingDeleteId == null && cacheStore.removed == listOf("ses_one") }

        assertEquals(listOf("ses_one"), cacheStore.removed)
        assertFalse(cacheStore.contains("ses_one"))
        assertTrue(fake.deleted.isEmpty())
    }

    @Test
    fun reloadRequestedDuringAFetchDiscardsTheStaleResponse() = runBlocking {
        val staleStarted = CompletableDeferred<Unit>()
        val releaseStale = CompletableDeferred<Unit>()
        val fresh = Session("ses_fresh", "Fresh")
        val first = Session("ses_one", "Nightly run")
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                when (calls++) {
                    0 -> listOf(first)
                    1 -> {
                        staleStarted.complete(Unit)
                        runBlocking { releaseStale.await() }
                        listOf(Session("ses_deleted", "Deleted"))
                    }
                    else -> listOf(fresh)
                }
            },
        )
        val localList = store("ses_one", "ses_fresh")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            fake,
            channel = "notebook",
            device = "desktop",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions?.any { it.id == "ses_one" } == true && !flow.state.loading }

        flow.load()
        withTimeout(5_000) { staleStarted.await() }
        flow.load()
        releaseStale.complete(Unit)

        awaitUntil {
            flow.state.sessions?.find { it.id == "ses_fresh" }?.title == "Fresh" &&
                !flow.state.loading
        }
        assertFalse(flow.state.sessions!!.any { it.id == "ses_deleted" })
        assertTrue(flow.state.sessions!!.any { it.id == "ses_one" })
    }

    @Test
    fun reloadRequestedDuringTheLocalListReadIsNotDropped() = runBlocking {
        val localReadStarted = CompletableDeferred<Unit>()
        val releaseLocalRead = CompletableDeferred<Unit>()
        val session = Session("ses_one", "Nightly run")
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                when (calls++) {
                    0 -> listOf(session.copy(title = "Initial"))
                    1 -> listOf(session.copy(title = "Stale"))
                    else -> listOf(session.copy(title = "Fresh"))
                }
            },
            previewsResult = { _, _ -> throw IllegalStateException("no previews") },
        )
        var gateStarted: CompletableDeferred<Unit>? = null
        var gateRelease: CompletableDeferred<Unit>? = null
        val storage = InMemoryChatListStore(listOf(ChatListEntry("ses_one", title = "Initial")))
        val localList = object : ChatListStore {
            override fun load(): List<ChatListEntry> {
                val started = gateStarted
                val release = gateRelease
                if (started != null && release != null) {
                    gateStarted = null
                    gateRelease = null
                    started.complete(Unit)
                    runBlocking { release.await() }
                }
                return storage.load()
            }

            override fun save(entries: List<ChatListEntry>) = storage.save(entries)
        }
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions?.singleOrNull()?.id == "ses_one" && !flow.state.loading }
        awaitUntil { fake.previewCalls.isNotEmpty() }

        gateStarted = localReadStarted
        gateRelease = releaseLocalRead
        flow.load()
        withTimeout(5_000) { localReadStarted.await() }
        flow.load()
        releaseLocalRead.complete(Unit)

        awaitUntil {
            flow.state.sessions?.singleOrNull()?.title == "Fresh" && !flow.state.loading
        }
        assertEquals("Fresh", flow.state.sessions!!.single().title)
        assertEquals(3, calls)
    }

    @Test
    fun staleLoadThatStartedBeforeCreateIsDiscarded() = runBlocking {
        val staleStarted = CompletableDeferred<Unit>()
        val releaseStale = CompletableDeferred<Unit>()
        val old = Session("ses_old", "Old")
        val fresh = Session("ses_new", "New")
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                when (calls++) {
                    0 -> {
                        staleStarted.complete(Unit)
                        runBlocking { releaseStale.await() }
                        listOf(old)
                    }
                    else -> listOf(fresh)
                }
            },
            createResult = { _, _ -> "ses_new" },
        )
        val localList = InMemoryChatListStore()
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        withTimeout(5_000) { staleStarted.await() }
        flow.create()
        awaitUntil { flow.state.sessions?.any { it.id == "ses_new" } == true && !flow.state.creating }
        releaseStale.complete(Unit)

        awaitUntil {
            flow.state.sessions?.singleOrNull()?.let { it.id == "ses_new" && it.title == "New" } == true &&
                flow.state.loaded &&
                !flow.state.loading
        }
        val session = flow.state.sessions!!.single()
        assertEquals("New", session.title)
        assertFalse(flow.state.sessions!!.any { it.id == "ses_old" })
    }

    @Test
    fun sessionsShowBeforePreviewsFinishAndPreviewsFillIn() = runBlocking {
        val previewStarted = CompletableDeferred<Unit>()
        val releasePreview = CompletableDeferred<Unit>()
        val message = Message("assistant", "Latest answer", 2)
        val fake = SessionsFlowFakeClient(
            sessionsResult = { listOf(existing) },
            previewsResult = { _, _ ->
                previewStarted.complete(Unit)
                runBlocking { releasePreview.await() }
                listOf(existing.copy(messages = listOf(message)))
            },
        )
        val localList = store("ses_one")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }
        assertTrue(flow.state.loaded)
        assertNull(flow.state.loadError)
        assertEquals(emptyList(), flow.state.sessions!!.single().messages)
        withTimeout(5_000) { previewStarted.await() }

        releasePreview.complete(Unit)
        awaitUntil { flow.state.sessions?.single()?.messages == listOf(message) }
        awaitUntil { localList.load().single().preview == "Latest answer" }
        assertEquals(listOf(10 to 5), fake.previewCalls)
        assertEquals("Latest answer", localList.load().single().preview)
        assertEquals(2, localList.load().single().time)
    }

    @Test
    fun aFailedPreviewLeavesTheSessionListVisible() = runBlocking {
        val fake = SessionsFlowFakeClient(
            sessionsResult = { listOf(existing) },
            previewsResult = { _, _ -> throw IllegalStateException("previews failed") },
        )
        val localList = store("ses_one")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }
        awaitUntil { fake.previewCalls == listOf(10 to 5) }
        delay(50)
        assertTrue(flow.state.loaded)
        assertNull(flow.state.loadError)
        assertEquals(emptyList(), flow.state.sessions!!.single().messages)
    }

    @Test
    fun aReloadDiscardsPreviewsFromThePreviousLoad() = runBlocking {
        val firstPreviewStarted = CompletableDeferred<Unit>()
        val releaseFirstPreview = CompletableDeferred<Unit>()
        val stale = Message("assistant", "Stale preview", 1)
        val fresh = Message("assistant", "Fresh preview", 2)
        var loads = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = { listOf(existing) },
            previewsResult = { _, _ ->
                if (loads == 0) {
                    firstPreviewStarted.complete(Unit)
                    runBlocking { releaseFirstPreview.await() }
                    listOf(existing.copy(messages = listOf(stale)))
                } else {
                    listOf(existing.copy(messages = listOf(fresh)))
                }
            },
        )
        val localList = store("ses_one")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }
        withTimeout(5_000) { firstPreviewStarted.await() }

        loads = 1
        flow.load()
        awaitUntil { flow.state.sessions?.single()?.messages == listOf(fresh) }
        releaseFirstPreview.complete(Unit)
        awaitUntil { fake.previewCalls.size == 2 }
        delay(50)
        assertEquals(listOf(fresh), flow.state.sessions!!.single().messages)
    }

    @Test
    fun freshInstallOfflineStillShowsTheEmptyLocalList() = runBlocking {
        val fake = SessionsFlowFakeClient(
            sessionsResult = { throw IllegalStateException("Bridge down") },
        )
        val localList = InMemoryChatListStore()
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { !flow.state.loading && flow.state.sessions != null }

        assertEquals(emptyList<Session>(), flow.state.sessions)
        assertTrue(flow.state.unreachable)
        assertTrue(localList.load().isEmpty())
    }

    @Test
    fun removeFromListDuringAnInFlightLoadStaysRemoved() = runBlocking {
        val staleStarted = CompletableDeferred<Unit>()
        val releaseStale = CompletableDeferred<Unit>()
        val other = Session("ses_two", "Park")
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                if (calls++ == 0) {
                    staleStarted.complete(Unit)
                    runBlocking { releaseStale.await() }
                }
                listOf(existing, other)
            },
        )
        val localList = store("ses_one", "ses_two")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        withTimeout(5_000) { staleStarted.await() }
        flow.removeFromList("ses_one")
        releaseStale.complete(Unit)

        awaitUntil {
            !flow.state.loading &&
                flow.state.sessions?.map { it.id } == listOf("ses_two") &&
                localList.load().map { it.sessionId } == listOf("ses_two")
        }
        flow.load()
        awaitUntil {
            !flow.state.loading &&
                flow.state.sessions?.map { it.id } == listOf("ses_two")
        }
        assertEquals(listOf("ses_two"), localList.load().map { it.sessionId })
        assertTrue(fake.deleted.isEmpty())
    }

    @Test
    fun openDuringAnInFlightLoadKeepsTheAddedSession() = runBlocking {
        val staleStarted = CompletableDeferred<Unit>()
        val releaseStale = CompletableDeferred<Unit>()
        val added = Session("ses_three", "Added")
        val other = Session("ses_two", "Not local")
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                if (calls++ == 0) {
                    staleStarted.complete(Unit)
                    runBlocking { releaseStale.await() }
                }
                listOf(existing, other, added)
            },
        )
        val localList = store("ses_one")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        withTimeout(5_000) { staleStarted.await() }
        flow.open(added)
        releaseStale.complete(Unit)

        awaitUntil {
            !flow.state.loading &&
                flow.state.sessions?.map { it.id } == listOf("ses_one", "ses_three") &&
                localList.load().map { it.sessionId } == listOf("ses_one", "ses_three")
        }
        assertEquals(listOf("ses_one", "ses_three"), localList.load().map { it.sessionId })
    }

    @Test
    fun latePreviewsDoNotDropASessionCreatedWhileTheyLoad() = runBlocking {
        val previewStarted = CompletableDeferred<Unit>()
        val releasePreview = CompletableDeferred<Unit>()
        val message = Message("assistant", "Latest answer", 2)
        val fake = SessionsFlowFakeClient(
            sessionsResult = { listOf(existing) },
            previewsResult = { _, _ ->
                previewStarted.complete(Unit)
                runBlocking { releasePreview.await() }
                listOf(existing.copy(messages = listOf(message)))
            },
            createResult = { _, _ -> "ses_new" },
        )
        val localList = store("ses_one")
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            fake,
            channel = "phone",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil { flow.state.sessions == listOf(existing) && !flow.state.loading }
        withTimeout(5_000) { previewStarted.await() }

        flow.create()
        awaitUntil { flow.state.sessions?.any { it.id == "ses_new" } == true && !flow.state.creating }
        releasePreview.complete(Unit)
        awaitUntil { flow.state.find("ses_one")?.messages == listOf(message) }
        assertEquals(listOf("ses_one", "ses_new"), flow.state.sessions!!.map { it.id })
        assertEquals(listOf("ses_one", "ses_new"), localList.load().map { it.sessionId })
    }

    @Test
    fun carCreateUsesTheCarValuesAndAddsTheSession() = runBlocking {
        val opened = CompletableDeferred<Session>()
        val fake = SessionsFlowFakeClient(
            sessionsResult = { emptyList() },
            createResult = { _, _ -> "ses_car" },
        )
        val localList = InMemoryChatListStore()
        val flow = SessionsFlow(
            client = fake,
            channel = "car",
            device = "android-auto",
            scope = this,
            onOpen = { opened.complete(it) },
            localList = localList,
            agent = "general",
        )

        flow.load()
        awaitUntil { flow.state.loaded && !flow.state.loading }
        flow.create()

        assertEquals("ses_car", withTimeout(5_000) { opened.await() }.id)
        assertEquals(
            listOf<Pair<String?, String?>>("car" to "android-auto"),
            fake.createdChannels,
        )
        assertEquals(listOf("general"), fake.createdAgents)
        assertEquals(listOf("ses_car"), flow.state.sessions!!.map { it.id })
        assertEquals(listOf("ses_car"), localList.load().map { it.sessionId })
    }

    @Test
    fun carListAddExistingAndDeleteUseTheSharedFlow() = runBlocking {
        val message = Message("assistant", "Charger is on the list.", 12)
        val carSession = Session("ses_car", "Road trip notes", listOf(message))
        val fake = SessionsFlowFakeClient(
            sessionsResult = { listOf(carSession.copy(messages = emptyList())) },
            previewsResult = { _, _ -> listOf(carSession) },
        )
        val cacheStore = MemoryChatCacheStore()
        cacheStore.save("ses_car", ChatCache("h1", listOf(Message("user", "Hi", 1))))
        val localList = store("ses_car")
        val opened = CompletableDeferred<Session>()
        lateinit var flow: SessionsFlow
        flow = SessionsFlow(
            client = fake,
            channel = "car",
            device = "android-auto",
            scope = this,
            onOpen = { opened.complete(it) },
            cache = cacheStore,
            localList = localList,
        )

        flow.load()
        awaitUntil {
            flow.state.sessions?.singleOrNull()?.messages == listOf(message) &&
                !flow.state.loading
        }
        assertEquals(listOf(10 to 5), fake.previewCalls)

        val picked = Session("ses_other", "Garden plan")
        flow.addExisting(picked)
        assertEquals(picked, withTimeout(5_000) { opened.await() })
        awaitUntil {
            localList.load().map { it.sessionId } == listOf("ses_car", "ses_other")
        }

        flow.requestDelete("ses_car")
        flow.confirmDelete()
        awaitUntil {
            flow.state.sessions?.map { it.id } == listOf("ses_other") &&
                flow.state.pendingDeleteId == null &&
                cacheStore.removed == listOf("ses_car")
        }
        assertEquals(listOf("ses_other"), localList.load().map { it.sessionId })
        assertTrue(fake.deleted.isEmpty())
    }

    @Test
    fun carReloadDuringAFetchDiscardsTheStaleResponse() = runBlocking {
        val staleStarted = CompletableDeferred<Unit>()
        val releaseStale = CompletableDeferred<Unit>()
        val fresh = Session("ses_fresh", "Fresh")
        var calls = 0
        val fake = SessionsFlowFakeClient(
            sessionsResult = {
                when (calls++) {
                    0 -> listOf(Session("ses_car", "Road trip notes"))
                    1 -> {
                        staleStarted.complete(Unit)
                        runBlocking { releaseStale.await() }
                        listOf(Session("ses_deleted", "Deleted"))
                    }
                    else -> listOf(fresh)
                }
            },
        )
        val localList = store("ses_car", "ses_fresh")
        val flow = SessionsFlow(
            client = fake,
            channel = "car",
            device = "android-auto",
            scope = this,
            localList = localList,
        )

        flow.load()
        awaitUntil {
            flow.state.sessions?.any { it.id == "ses_car" } == true && !flow.state.loading
        }
        flow.load()
        withTimeout(5_000) { staleStarted.await() }
        flow.load()
        releaseStale.complete(Unit)

        awaitUntil {
            flow.state.sessions?.find { it.id == "ses_fresh" }?.title == "Fresh" &&
                !flow.state.loading
        }
        assertFalse(flow.state.sessions!!.any { it.id == "ses_deleted" })
        assertTrue(flow.state.sessions!!.any { it.id == "ses_car" })
    }
}
