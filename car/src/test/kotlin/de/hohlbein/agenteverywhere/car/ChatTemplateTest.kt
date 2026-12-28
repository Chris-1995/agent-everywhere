package de.hohlbein.agenteverywhere.car

import androidx.car.app.OnDoneCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.ActivityState
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.LAVISH_PAGE_FALLBACK_TITLE
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.MessageState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionPage
import de.hohlbein.agenteverywhere.shared.ToolActivity
import de.hohlbein.agenteverywhere.shared.VpnStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun ItemList.select(index: Int) {
    onSelectedDelegate!!.sendSelected(index, object : OnDoneCallback {})
}

class ChatTemplateTest {
    @Test
    fun loadingAndLoadedBlankTitleBuildWithoutHeaderTitle() {
        val loading = buildChatTemplate(
            sessionId = "ses_new",
            title = "",
            messages = emptyList(),
            loading = true,
        )
        assertTrue(loading.isLoading)
        assertNull(loading.header!!.title)
        assertEquals(Action.BACK, loading.header!!.startHeaderAction)

        val loaded = buildChatTemplate(
            sessionId = "ses_new",
            title = "",
            messages = listOf(Message("user", "Hello")),
        )
        assertFalse(loaded.isLoading)
        assertNull(loaded.header!!.title)
        assertEquals(Action.BACK, loaded.header!!.startHeaderAction)
    }

    @Test
    fun chatHeaderShowsABackButton() {
        val loaded = buildChatTemplate("ses_one", "Nightly run", listOf(Message("user", "Hello")))
        assertEquals(Action.BACK, loaded.header!!.startHeaderAction)
    }

    @Test
    fun waitingTemplateIsLoading() {
        val template = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello")),
            loading = true,
        )

        assertTrue(template.isLoading)
        assertNull(template.singleList)
    }

    @Test
    fun mapsRolesToSenderNames() {
        assertEquals("Me", senderNameFor("user"))
        assertEquals("Agent", senderNameFor("assistant"))
    }

    @Test
    fun showsNewestTenInConversationAndNewestHistoryRowsFirst() {
        val messages = (1..12).map { index ->
            Message(if (index % 2 == 0) "assistant" else "user", "turn $index", index * 1000L)
        }

        val template = buildChatTemplate("ses_one", "Nightly run", messages)
        assertFalse(template.isLoading)
        val item = template.singleList!!.items.filterIsInstance<ConversationItem>().single()
        assertEquals("ses_one", item.id)
        assertEquals((3..12).map { "turn $it" }, item.messages.map { it.body.toString() })
        assertTrue(
            template.singleList!!.items.any {
                it is Row && it.title.toString() == "History"
            },
        )

        val history = buildChatHistoryTemplate("Nightly run", messages)
        val historyRows = history.singleList!!.items.filterIsInstance<Row>()
            .filter { it.title.toString() == "Me" || it.title.toString() == "Agent" }
        assertEquals(
            (12 downTo 8).map { "turn $it" },
            historyRows.map { it.texts.single().toString() },
        )
        assertEquals(
            (12 downTo 8).map { if (it % 2 == 0) "Agent" else "Me" },
            historyRows.map { it.title.toString() },
        )
    }

    @Test
    fun tappingConversationOrHistoryRowOpensHistory() {
        var opened = 0
        val short = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello")),
            onOpenHistory = { opened++ },
        )
        val shortList = short.singleList!!
        assertTrue(shortList.items.any { it is Row && it.title.toString() == "History" })
        shortList.select(shortList.items.indexOfFirst { it is ConversationItem })
        assertEquals(1, opened)

        val long = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = (1..12).map { Message("user", "turn $it", it * 1000L) },
            onOpenHistory = { opened++ },
        )
        val longList = long.singleList!!
        longList.select(longList.items.indexOfFirst {
            it is Row && it.title.toString() == "History"
        })
        assertEquals(2, opened)
        longList.select(longList.items.indexOfFirst { it is ConversationItem })
        assertEquals(3, opened)
    }

    @Test
    fun loadOlderRowShowsProgressAndDisablesASecondTap() {
        var loaded = 0
        val template = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello", 1)),
            hasMoreOlder = true,
            onLoadOlder = { loaded++ },
        )
        val readyList = template.singleList!!
        assertEquals("Load older messages", (readyList.items.first() as Row).title.toString())
        assertTrue(readyList.onSelectedDelegate != null)
        readyList.select(0)
        assertEquals(1, loaded)

        val loading = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello", 1)),
            hasMoreOlder = true,
            loadingOlder = true,
            onLoadOlder = { error("second tap must not load") },
        )
        val loadingList = loading.singleList!!
        val row = loadingList.items.first() as Row
        assertEquals("Loading older messages…", row.title.toString())
        assertFalse(row.isEnabled)
        assertNull(row.onClickDelegate)
        loadingList.select(0)
    }

    @Test
    fun userBubblesShowOneDeliveryState() {
        val messages = listOf(
            Message("user", "Sending", 1, state = MessageState.Sending),
            Message("user", "Queued", 2, state = MessageState.Queued),
            Message("user", "Stored", 3, state = MessageState.Delivered),
            Message("user", "Broken", 4, state = MessageState.Failed),
            Message("assistant", "Answer", 5),
        )

        val template = buildChatTemplate("ses_one", "Nightly run", messages)
        val item = template.singleList!!.items.filterIsInstance<ConversationItem>().single()
        assertEquals(
            listOf(
                "Sending · Sending",
                "Queued · Queued",
                "Delivered · Stored",
                "Failed · Broken",
                "Answer",
            ),
            item.messages.map { it.body.toString() },
        )

        val history = buildChatHistoryTemplate("Nightly run", messages)
        val rows = history.singleList!!.items.filterIsInstance<Row>()
            .filter { it.title.toString() == "Me" }
        // History rows are newest first, like the rest of the car history screen.
        assertEquals(
            listOf(
                "Failed · Broken",
                "Delivered · Stored",
                "Queued · Queued",
                "Sending · Sending",
            ),
            rows.map { it.texts.single().toString() },
        )
    }

    @Test
    fun showsAnswerAfterReply() {
        val before = listOf(Message("user", "What was in the nightly run?", 1000L))
        val after = before + listOf(
            Message("user", "Any failures?", 2000L),
            Message("assistant", "No failures.", 3000L),
        )

        val waiting = buildChatTemplate("ses_one", "Nightly run", before, loading = true)
        val answered = buildChatTemplate("ses_one", "Nightly run", after)

        assertTrue(waiting.isLoading)
        assertFalse(answered.isLoading)
        val item = answered.singleList!!.items.filterIsInstance<ConversationItem>().single()
        assertEquals(
            listOf("What was in the nightly run?", "Any failures?", "No failures."),
            item.messages.map { it.body.toString() },
        )
    }

    @Test
    fun showsShortActivityLineWhileTurnRuns() {
        val messages = listOf(Message("user", "Hello", 1))
        val running = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = messages,
            activity = ActivityState.Running(
                ToolActivity("shell", "Shell", "running", "pytest -q\ntests/"),
            ),
        )
        val runningRow = running.singleList!!.items.last() as Row
        assertEquals("Shell: pytest -q tests/", runningRow.title.toString())

        val thinking = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = messages,
            activity = ActivityState.Thinking,
        )
        val thinkingRow = thinking.singleList!!.items.last() as Row
        assertEquals("Denkt nach…", thinkingRow.title.toString())

        val none = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = messages,
            activity = ActivityState.None,
        )
        assertTrue(
            none.singleList!!.items.filterIsInstance<Row>().none {
                it.title.toString() == "Denkt nach…" || it.title.toString().startsWith("Shell:")
            },
        )
    }

    @Test
    fun emptySessionStillOffersConversationItem() {
        val empty = buildChatTemplate("ses_one", "Nightly run", emptyList())
        val item = empty.singleList!!.items.filterIsInstance<ConversationItem>().single()
        assertEquals("No messages yet", item.messages.single().body.toString())
        assertTrue(empty.singleList!!.items.any { it is Row && it.title.toString() == "History" })
    }

    @Test
    fun showsErrorInsteadOfEmptyScreen() {
        val failed = buildChatTemplate("ses_one", "Nightly run", emptyList(), error = "Bridge down")
        val items = failed.singleList!!.items
        assertTrue(items.any { it is ConversationItem })
        assertEquals("Bridge down", (items.last() as Row).title.toString())
    }

    @Test
    fun replyTextIsPassedThroughUnchanged() {
        val received = mutableListOf<String>()
        val callback = chatCallback { received += it }

        callback.onTextReply("  Any failures? ")

        assertEquals(listOf("  Any failures? "), received)
    }

    @Test
    fun historyTemplateStaysWithinHostListLimitAndShowsStartOfSession() {
        val messages = (1..150).map { index -> Message("user", "turn $index", index * 1000L) }

        val template = buildChatHistoryTemplate("Nightly run", messages)

        val items = template.singleList!!.items
        assertTrue(items.size <= HISTORY_FALLBACK_ROW_LIMIT)
        val rows = items.filterIsInstance<Row>()
        assertEquals(HISTORY_LOAD_OLDER_TITLE, rows.first().title.toString())
        val messageTexts = rows.mapNotNull { row ->
            row.texts.singleOrNull()?.toString()?.takeIf { it.startsWith("turn ") }
        }
        assertEquals(listOf("turn 150", "turn 149", "turn 148", "turn 147", "turn 146"), messageTexts)

        val firstPage = buildChatHistoryTemplate(
            "Nightly run",
            messages,
            olderThan = historyMessageKeys(messages)[5],
        )
        val firstRows = firstPage.singleList!!.items.filterIsInstance<Row>()
        assertEquals(HISTORY_START_OF_SESSION_TITLE, firstRows.first().title.toString())
        val firstTexts = firstRows.mapNotNull { row ->
            row.texts.singleOrNull()?.toString()?.takeIf { it.startsWith("turn ") }
        }
        assertEquals(listOf("turn 5", "turn 4", "turn 3", "turn 2", "turn 1"), firstTexts)
    }

    @Test
    fun startOfSessionOnlyShowsWhenNoOlderPageRemains() {
        val short = (1..5).map { Message("user", "turn $it", it * 1000L) }
        val shortRows = buildChatHistoryTemplate("Nightly run", short).singleList!!.items
            .filterIsInstance<Row>()
        assertEquals(HISTORY_START_OF_SESSION_TITLE, shortRows.first().title.toString())
        assertTrue(shortRows.none { it.title.toString() == HISTORY_LOAD_OLDER_TITLE })

        val long = (1..150).map { Message("user", "turn $it", it * 1000L) }
        val longRows = buildChatHistoryTemplate("Nightly run", long).singleList!!.items
            .filterIsInstance<Row>()
        assertEquals(HISTORY_LOAD_OLDER_TITLE, longRows.first().title.toString())
        assertTrue(longRows.none { it.title.toString() == HISTORY_START_OF_SESSION_TITLE })

        val pendingOlder = buildChatHistoryTemplate(
            "Nightly run",
            short,
            hasMoreOlder = true,
        ).singleList!!.items.filterIsInstance<Row>()
        assertEquals(HISTORY_LOAD_OLDER_TITLE, pendingOlder.first().title.toString())
        assertTrue(pendingOlder.none { it.title.toString() == HISTORY_START_OF_SESSION_TITLE })
    }

    @Test
    fun modelRowOpensThePickerAndKeepsTheChatWithinSixItems() {
        var opened = false
        val template = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello")),
            modelLabel = "GLM-5.3 Fast · high",
            onOpenModel = { opened = true },
        )
        val list = template.singleList!!
        val index = list.items.indexOfFirst { it is Row && it.title.toString() == MODEL_ROW_TITLE }
        assertTrue(index >= 0)
        val row = list.items[index] as Row
        assertEquals("GLM-5.3 Fast · high", row.texts.single().toString())
        assertNull(row.onClickDelegate)
        assertFalse(opened)
        list.select(index)
        assertTrue(opened)

        val crowded = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = (1..12).map { Message("user", "turn $it", it * 1000L) },
            error = "Bridge down",
            status = ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE),
            activity = ActivityState.Running(ToolActivity("shell", "Shell", "running", "pytest -q")),
            hasMoreOlder = true,
            pageTitle = "Plan",
            modelLabel = "GLM-5.3 Fast · high",
        )
        val items = crowded.singleList!!.items
        assertTrue(items.size <= CHAT_MAX_ITEMS)
        assertTrue(items.any { it is Row && it.title.toString() == MODEL_ROW_TITLE })
        assertTrue(items.any { it is ConversationItem })
    }

    @Test
    fun showsLoadOlderMessagesRowAtTheTop() {
        val template = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello", 1)),
            hasMoreOlder = true,
            onLoadOlder = {},
        )

        val items = template.singleList!!.items
        assertEquals("Load older messages", (items.first() as Row).title.toString())
        assertTrue(items.last() is ConversationItem)
    }

    @Test
    fun pageRowOpensTheLavishPage() {
        var opened = false
        val template = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello")),
            pageTitle = "Plan",
            onOpenPage = { opened = true },
        )
        val list = template.singleList!!
        val index = list.items.indexOfFirst { it is Row && it.title.toString() == OPEN_PAGE_TITLE }
        val row = list.items[index] as Row
        assertEquals("Plan", row.texts.single().toString())
        assertNull(row.onClickDelegate)
        assertFalse(opened)
        list.select(index)
        assertTrue(opened)
    }

    @Test
    fun keepsErrorAndActivityRowsWithinSixItemLimit() {
        val messages = (1..12).map { Message("user", "turn $it", it * 1000L) }
        val template = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = messages,
            error = "Bridge down",
            status = ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE),
            activity = ActivityState.Running(ToolActivity("shell", "Shell", "running", "pytest -q\ntests/")),
            hasMoreOlder = true,
            pageTitle = "Plan",
        )

        val items = template.singleList!!.items
        assertTrue(items.size <= CHAT_MAX_ITEMS)
        assertTrue(items.any { it is ConversationItem })
        val rows = items.filterIsInstance<Row>()
        assertEquals("Bridge down", rows.last().title.toString())
        assertTrue(rows.any { it.title.toString() == OPEN_PAGE_TITLE })
        assertTrue(rows.any { it.title.toString() == "Shell: pytest -q tests/" })
    }

    @Test
    fun latestPageButtonPrefersNewMessagePageOverSessionSnapshot() {
        val old = "https://example.test:4387/session/old"
        val new = "https://example.test:4387/session/new"
        val session = Session(
            id = "ses_one",
            title = "Nightly run",
            page = old,
            pages = listOf(SessionPage(old, "Old page")),
        )
        val messages = listOf(
            Message("user", "Hi", 1),
            Message("assistant", "New page: $new", 2),
        )

        val fromMessage = latestPageButton(session, messages)
        assertNotNull(fromMessage)
        assertEquals(new, fromMessage!!.url)
        assertEquals(LAVISH_PAGE_FALLBACK_TITLE, fromMessage.title)

        val fromSession = latestPageButton(session, emptyList())
        assertNotNull(fromSession)
        assertEquals(old, fromSession!!.url)
        assertEquals("Old page", fromSession.title)
    }

    @Test
    fun crowdedChatKeepsRetryRowForKeptRecording() {
        val recorder = CarVoiceRecorder().apply {
            start()
            stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES))
            failed("network", keepForRetry = true)
        }
        var retried = 0
        val template = buildChatTemplate(
            sessionId = "s1",
            title = "Run",
            messages = (1..12).map { Message("user", "turn $it", it * 1000L) },
            error = "network",
            status = ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE),
            activity = ActivityState.Running(ToolActivity("shell", "Shell", "running", "ls")),
            hasMoreOlder = true,
            pageTitle = "Plan",
            modelLabel = "GLM-5.3 Fast · high",
            voice = recorder.state,
            onVoice = { retried++ },
        )

        val list = template.singleList!!
        val items = list.items
        assertTrue(items.size <= CHAT_MAX_ITEMS)
        assertTrue(items.any { it is ConversationItem })
        val retryIndex = items.indexOfFirst {
            it is Row && it.title.toString() == VOICE_RETRY_TITLE
        }
        assertTrue(retryIndex >= 0)
        list.select(retryIndex)
        assertEquals(1, retried)
    }

    @Test
    fun voiceErrorRowDiscardsKeptRecording() {
        val recorder = CarVoiceRecorder().apply {
            start()
            stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES))
            failed("network", keepForRetry = true)
        }
        var discarded = 0
        val template = buildChatTemplate(
            sessionId = "s1",
            title = "Run",
            messages = listOf(Message("user", "Hi")),
            voice = recorder.state,
            onDiscardVoice = { discarded++ },
        )

        val list = template.singleList!!
        val items = list.items
        val errorIndex = items.indexOfFirst {
            it is Row &&
                it.title.toString() == "network" &&
                it.texts.singleOrNull()?.toString() == VOICE_DISCARD_TITLE
        }
        assertTrue(errorIndex >= 0)
        list.select(errorIndex)
        assertEquals(1, discarded)
    }

    @Test
    fun missingMicrophonePermissionRowSaysWhereToGrantIt() {
        var requested = 0
        val template = buildChatTemplate(
            sessionId = "s1",
            title = "Run",
            messages = listOf(Message("user", "Hi")),
            microphoneGranted = false,
            onVoice = { requested++ },
        )
        val list = template.singleList!!
        val index = list.items.indexOfFirst {
            it is Row && it.title.toString() == VOICE_PERMISSION_TITLE
        }
        assertTrue(index >= 0)
        val row = list.items[index] as Row
        assertEquals(VOICE_PERMISSION_HINT, row.texts.single().toString())
        list.select(index)
        assertEquals(1, requested)

        val denied = CarVoiceRecorder().apply {
            start()
            permissionDenied()
        }
        val deniedTemplate = buildChatTemplate(
            sessionId = "s1",
            title = "Run",
            messages = listOf(Message("user", "Hi")),
            voice = denied.state,
            microphoneGranted = false,
        )
        val deniedRows = deniedTemplate.singleList!!.items.filterIsInstance<Row>()
        assertEquals(
            1,
            deniedRows.count { it.title.toString() == VOICE_PERMISSION_TITLE },
        )
        assertTrue(
            deniedRows.none { it.title.toString() == "Microphone permission denied" },
        )

        val granted = buildChatTemplate(
            sessionId = "s1",
            title = "Run",
            messages = listOf(Message("user", "Hi")),
            microphoneGranted = true,
        )
        val grantedRows = granted.singleList!!.items.filterIsInstance<Row>()
        assertTrue(grantedRows.any { it.title.toString() == VOICE_RECORD_TITLE })
        assertTrue(grantedRows.none { it.title.toString() == VOICE_PERMISSION_TITLE })
    }

    @Test
    fun voiceRowShowsIdleRecordingTranscribingAndRetryStates() {
        val idle = buildChatTemplate("s1", "Run", listOf(Message("user", "Hi")))
        val idleRows = idle.singleList!!.items.filterIsInstance<Row>()
        assertTrue(idleRows.any { it.title.toString() == VOICE_RECORD_TITLE })

        val recording = CarVoiceRecorder().apply { start() }.state
        val recordingTemplate = buildChatTemplate(
            sessionId = "s1",
            title = "Run",
            messages = listOf(Message("user", "Hi")),
            voice = recording,
        )
        val recordingRow = recordingTemplate.singleList!!.items.filterIsInstance<Row>()
            .first { it.title.toString() == VOICE_RECORDING_TITLE }
        assertEquals(VOICE_STOP_TITLE, recordingRow.texts.single().toString())

        val transcribingRecorder = CarVoiceRecorder().apply {
            start(); stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES))
        }
        val transcribingTemplate = buildChatTemplate(
            sessionId = "s1",
            title = "Run",
            messages = listOf(Message("user", "Hi")),
            voice = transcribingRecorder.state,
        )
        val transcribingRow = transcribingTemplate.singleList!!.items.filterIsInstance<Row>()
            .first { it.title.toString() == VOICE_TRANSCRIBING_TITLE }
        assertFalse(transcribingRow.isEnabled)

        val retryRecorder = CarVoiceRecorder().apply {
            start(); stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES)); failed("network", keepForRetry = true)
        }
        val retryTemplate = buildChatTemplate(
            sessionId = "s1",
            title = "Run",
            messages = listOf(Message("user", "Hi")),
            voice = retryRecorder.state,
        )
        val retryRows = retryTemplate.singleList!!.items.filterIsInstance<Row>()
        assertTrue(retryRows.any { it.title.toString() == VOICE_RETRY_TITLE })
        assertTrue(retryRows.any { it.title.toString() == "network" })
    }
}
