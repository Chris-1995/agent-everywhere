package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private class ChatControllerChatFake(
    var historyResult: () -> List<Message> = { emptyList() },
    var sayResult: (String) -> Reply = { Reply("Answer", Message("user", it, 2), 3) },
    var historyPageResult: (String?) -> HistoryPage? = { null },
    var pendingTurnResult: () -> PendingTurn? = { null },
) : ChatApi {
    val said = mutableListOf<String>()
    var historyCalls = 0
    var onSayProgress: ((String, (String) -> Unit, (ToolActivity?) -> Unit) -> Reply)? = null

    override fun history(sessionId: String, limit: Int): List<Message> {
        historyCalls++
        return historyResult()
    }

    override fun historyHash(sessionId: String): String? = null

    override fun historyUpdate(sessionId: String, after: String?, limit: Int): HistoryUpdate? = null

    override fun historyPage(sessionId: String, before: String?, limit: Int): HistoryPage? =
        historyPageResult(before)

    override fun pendingTurn(sessionId: String): PendingTurn? = pendingTurnResult()

    override fun say(
        sessionId: String,
        text: String,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply {
        said += text
        onSayProgress?.let { return it(text, onPartial, onActivity) }
        return sayResult(text)
    }

    override fun sayAudio(
        sessionId: String,
        pcm16Mono16k: ByteArray,
        onPartial: (String) -> Unit,
        onActivity: (ToolActivity?) -> Unit,
    ): Reply = error("unused")
}

private class ChatControllerModelFake(
    var modelsResult: () -> List<ModelInfo> = { emptyList() },
    var sessionModelResult: () -> ModelRef? = { null },
    var switchResult: (ModelRef) -> ModelRef = { it },
) : ModelApi {
    val switched = mutableListOf<ModelRef>()

    override fun models(): List<ModelInfo> = modelsResult()

    override fun sessionModel(sessionId: String): ModelRef? = sessionModelResult()

    override fun switchModel(sessionId: String, model: ModelRef): ModelRef {
        switched += model
        return switchResult(model)
    }
}

private suspend fun awaitControllerUntil(condition: () -> Boolean) {
    withTimeout(5_000) {
        while (!condition()) delay(5)
    }
}

class ChatControllerTest {
    @Test
    fun loadFillsChatStateNotifiesListenersAndIgnoresASecondLoad() = runBlocking {
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val controller = ChatController(client, ChatControllerModelFake(), "ses_one", this)
        var changes = 0
        controller.addOnChangeListener { changes++ }

        controller.load()
        controller.load()
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }

        assertEquals(listOf("Hello"), controller.state.messages!!.map { it.text })
        assertNull(controller.state.error)
        assertEquals(1, client.historyCalls)
        assertTrue(changes > 0)
    }

    @Test
    fun pendingTurnShowsActivityAndRefreshReloadsWhenItEnds() = runBlocking {
        val shell = ToolActivity("shell", "Shell", "running", "pytest -q")
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(shell) },
        )
        val controller = ChatController(client, ChatControllerModelFake(), "ses_one", this)
        var sawPending = false
        controller.addOnChangeListener {
            if (controller.state.pendingElsewhere) sawPending = true
        }

        controller.load()
        awaitControllerUntil { controller.state.loaded && controller.state.pendingElsewhere }
        assertTrue(sawPending)
        assertEquals(ActivityState.Running(shell), controller.state.activityState)

        val read = ToolActivity("read", "Read", "running", "bridge.py")
        client.pendingTurnResult = { PendingTurn(read) }
        controller.refreshPending()
        awaitControllerUntil { controller.state.activity == read }
        assertTrue(controller.state.pendingElsewhere)

        client.pendingTurnResult = { null }
        client.historyResult = {
            listOf(
                Message("user", "Hello", 1),
                Message("assistant", "Done", 2),
            )
        }
        controller.refreshPending()
        awaitControllerUntil {
            !controller.state.pendingElsewhere && controller.state.messages?.lastOrNull()?.text == "Done"
        }

        assertEquals(ActivityState.None, controller.state.activityState)
        assertNull(controller.state.activity)
    }

    @Test
    fun pendingTurnPollsUntilItEndsWithoutTheScreen() = runBlocking {
        val shell = ToolActivity("shell", "Shell", "running", "pytest -q")
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(shell) },
        )
        val controller = ChatController(client, ChatControllerModelFake(), "ses_one", this)
        controller.load()
        awaitControllerUntil { controller.state.loaded && controller.state.pendingElsewhere }
        assertEquals(ActivityState.Running(shell), controller.state.activityState)

        client.pendingTurnResult = { null }
        client.historyResult = {
            listOf(
                Message("user", "Hello", 1),
                Message("assistant", "Done", 2),
            )
        }
        awaitControllerUntil {
            !controller.state.pendingElsewhere &&
                controller.state.messages?.lastOrNull()?.text == "Done"
        }
        assertEquals(ActivityState.None, controller.state.activityState)
    }

    @Test
    fun closeCancelsThePendingPoll() = runBlocking {
        val shell = ToolActivity("shell", "Shell", "running", "pytest -q")
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            pendingTurnResult = { PendingTurn(shell) },
        )
        val controllerJob = Job()
        val controller = ChatController(
            client,
            ChatControllerModelFake(),
            "ses_one",
            CoroutineScope(Dispatchers.Default + controllerJob),
        )
        controller.load()
        awaitControllerUntil {
            controller.state.loaded && controller.state.pendingElsewhere &&
                controllerJob.children.any { it.isActive }
        }

        try {
            controller.close()
            withTimeout(2_000) {
                controllerJob.children.toList().forEach { it.join() }
            }
        } finally {
            controllerJob.cancel()
        }
    }

    @Test
    fun reconnectAfterOfflineReloadsTheChat() = runBlocking {
        var offline = true
        val client = ChatControllerChatFake(
            historyResult = {
                if (offline) throw IllegalStateException("Bridge down")
                listOf(Message("user", "Hello", 1))
            },
        )
        val controller = ChatController(client, ChatControllerModelFake(), "ses_one", this)
        controller.onVpnChanged(true)

        controller.load()
        awaitControllerUntil { controller.state.unreachable && !controller.state.reloading }
        assertFalse(controller.state.loaded)

        offline = false
        controller.onVpnChanged(false)
        assertEquals(1, client.historyCalls)
        controller.onVpnChanged(true)
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }

        assertEquals(listOf("Hello"), controller.state.messages!!.map { it.text })
        assertNull(controller.state.error)
        assertFalse(controller.state.unreachable)
        assertEquals(2, client.historyCalls)
    }

    @Test
    fun controlEventButtonSendsPromptUnlessTheHostHandlesIt() = runBlocking {
        val markdown = """
            <div>
              <input type="text" name="name" placeholder="Your name">
              <button type="button">Send</button>
            </div>
        """.trimIndent()
        val button = parseMarkdown(markdown)
            .filterIsInstance<MarkdownBlock.Interactive>().single().items
            .filterIsInstance<MarkdownInteractiveItem.Button>().single()
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { Reply("Done", Message("user", it, 2), 3) },
        )
        val answers = mutableListOf<Message>()
        val controller = ChatController(
            chat = client,
            models = ChatControllerModelFake(),
            sessionId = "ses_one",
            scope = this,
            onAssistantAnswer = { answers += it },
        )
        controller.load()
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }

        val formState = MarkdownControlState().apply(
            MarkdownControlEvent.TextChanged("name", "Ada"),
        )
        val message = Message("assistant", markdown, 5)
        val event = MarkdownControlEvent.ButtonPressed(button.key, button.label)
        controller.handleControlEvent(event, message, formState)
        awaitControllerUntil { answers.isNotEmpty() }

        assertEquals(listOf("Your name: Ada\nSend"), client.said)
        assertEquals(listOf("Done"), answers.map { it.text })

        controller.handleControlEvent(
            MarkdownControlEvent.RadioSelected("pick", "a"),
            message,
            formState,
        )
        assertEquals(1, client.said.size)

        val hostedEvents = mutableListOf<MarkdownControlEvent>()
        val hosted = ChatController(
            chat = client,
            models = ChatControllerModelFake(),
            sessionId = "ses_two",
            scope = this,
            onControlEvent = { hostedEvents += it },
        )
        hosted.handleControlEvent(event, message, formState)

        assertEquals<List<MarkdownControlEvent>>(listOf(event), hostedEvents)
        assertEquals(1, client.said.size)
    }

    @Test
    fun concurrentSendsReportOnlyTheAnswerTheyAppended() = runBlocking {
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val client = ChatControllerChatFake(
            historyResult = {
                listOf(
                    Message("user", "Hello", 1),
                    Message("assistant", "Old answer", 2),
                )
            },
        )
        client.onSayProgress = { text, _, _ ->
            if (text == "two") {
                secondEntered.complete(Unit)
                runBlocking { secondGate.await() }
            } else {
                runBlocking { firstGate.await() }
            }
            Reply("New answer", Message("user", text, 10), 20)
        }
        val answers = mutableListOf<Message>()
        val controller = ChatController(
            chat = client,
            models = ChatControllerModelFake(),
            sessionId = "ses_one",
            scope = this,
            onAssistantAnswer = { answers += it },
        )
        controller.load()
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }
        var firstHandled: Boolean? = null
        var secondHandled: Boolean? = null

        controller.send("one") { firstHandled = it }
        awaitControllerUntil { client.said.size >= 1 }
        controller.send("two") { secondHandled = it }
        withTimeout(5_000) { secondEntered.await() }

        // The second poll returns first; its completion waits behind the first send.
        secondGate.complete(Unit)
        awaitControllerUntil { secondHandled != null }
        assertEquals(true, secondHandled)
        assertTrue(answers.isEmpty())

        firstGate.complete(Unit)
        awaitControllerUntil { firstHandled != null }
        assertEquals(true, firstHandled)
        assertEquals(listOf("New answer"), answers.map { it.text })
        assertEquals(
            listOf("Hello", "Old answer", "one", "two", "New answer"),
            controller.state.messages!!.map { it.text },
        )
    }

    @Test
    fun failedSendKeepsHistoryAndReportsTheErrorWithoutAnAnswer() = runBlocking {
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
            sayResult = { throw BridgeResponseException(502, "turn failed") },
        )
        val answers = mutableListOf<Message>()
        val controller = ChatController(
            chat = client,
            models = ChatControllerModelFake(),
            sessionId = "ses_one",
            scope = this,
            onAssistantAnswer = { answers += it },
        )
        controller.load()
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }
        var handled: Boolean? = null

        controller.send("Question") { handled = it }
        awaitControllerUntil { handled != null }

        assertEquals(false, handled)
        assertEquals("turn failed", controller.state.error)
        assertFalse(controller.state.waiting)
        assertFalse(controller.state.unreachable)
        assertEquals(listOf("Hello", "Question"), controller.state.messages!!.map { it.text })
        assertEquals(MessageState.Failed, controller.state.messages!!.last().state)
        assertTrue(answers.isEmpty())
    }

    @Test
    fun sendReportsWaitingWhileInFlightAndKeepsHistoryOnFailure() = runBlocking {
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val gate = CompletableDeferred<Unit>()
        client.onSayProgress = { _, _, _ ->
            runBlocking { gate.await() }
            throw BridgeResponseException(502, "turn failed")
        }
        val controllerJob = Job()
        val controller = ChatController(
            client,
            ChatControllerModelFake(),
            "ses_one",
            CoroutineScope(Dispatchers.Default + controllerJob),
        )
        controller.load()
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }
        var handled: Boolean? = null

        try {
            controller.send("Please retry this") { handled = it }
            awaitControllerUntil { controller.state.waiting }

            assertTrue(controller.state.waiting)
            assertNull(controller.state.error)
            assertNull(handled)
            assertEquals(
                listOf("Hello", "Please retry this"),
                controller.state.messages!!.map { it.text },
            )
            assertEquals(MessageState.Sending, controller.state.messages!!.last().state)

            gate.complete(Unit)
            awaitControllerUntil { handled != null }

            assertEquals(false, handled)
            assertFalse(controller.state.waiting)
            assertEquals("turn failed", controller.state.error)
            assertFalse(controller.state.unreachable)
            assertEquals(
                listOf("Hello", "Please retry this"),
                controller.state.messages!!.map { it.text },
            )
            assertEquals(MessageState.Failed, controller.state.messages!!.last().state)
        } finally {
            controllerJob.cancel()
        }
    }

    @Test
    fun sendStreamsPartialAnswerBeforeTurnEnds() = runBlocking {
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val firstPartial = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        client.onSayProgress = { text, onPartial, _ ->
            onPartial("Checking")
            runBlocking { firstPartial.await() }
            onPartial("Checking more")
            runBlocking { finish.await() }
            Reply("Checking more done", Message("user", text, 2), 3)
        }
        val controllerJob = Job()
        val controller = ChatController(
            client,
            ChatControllerModelFake(),
            "ses_one",
            CoroutineScope(Dispatchers.Default + controllerJob),
        )
        controller.load()
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }
        var handled: Boolean? = null

        try {
            controller.send("Question") { handled = it }
            awaitControllerUntil { controller.state.partialAnswer == "Checking" }

            assertTrue(controller.state.waiting)
            assertNull(handled)
            assertEquals("Checking", phoneChatUi(controller.state, "").messages.last().text)
            assertEquals(
                listOf("Hello", "Question"),
                controller.state.messages!!.map { it.text },
            )
            assertEquals(MessageState.Sending, controller.state.messages!!.last().state)

            firstPartial.complete(Unit)
            awaitControllerUntil { controller.state.partialAnswer == "Checking more" }
            assertTrue(controller.state.waiting)
            assertNull(handled)
            assertEquals("Checking more", phoneChatUi(controller.state, "").messages.last().text)

            finish.complete(Unit)
            awaitControllerUntil { handled != null }

            assertEquals(true, handled)
            assertFalse(controller.state.waiting)
            assertEquals("", controller.state.partialAnswer)
            assertEquals(
                listOf("Hello", "Question", "Checking more done"),
                controller.state.messages!!.map { it.text },
            )
        } finally {
            controllerJob.cancel()
        }
    }

    @Test
    fun modelChoiceLoadsCatalogAndSwitchesTheSessionModel() = runBlocking {
        val chosen = ModelInfo(
            id = "claude-sonnet",
            providerID = "anthropic",
            name = "Claude Sonnet",
            variants = listOf("high"),
        )
        val client = ChatControllerChatFake()
        val modelClient = ChatControllerModelFake(
            modelsResult = { listOf(chosen) },
            sessionModelResult = { ModelRef("glm-5.3-fast", "opencode-go", "default") },
            switchResult = { it.copy(variant = "high") },
        )
        val recents = InMemoryModelRecentsStore()
        val controller = ChatController(
            chat = client,
            models = modelClient,
            sessionId = "ses_one",
            scope = this,
            modelRecents = recents,
        )
        var changes = 0
        controller.addOnChangeListener { changes++ }

        controller.loadModels()
        awaitControllerUntil { !controller.modelState.loading }
        assertEquals(listOf(chosen), controller.modelState.models)
        assertEquals(
            ModelRef("glm-5.3-fast", "opencode-go", "default"),
            controller.modelState.current,
        )

        var switched: Boolean? = null
        controller.selectModel(chosen, "high") { switched = it }
        awaitControllerUntil { switched != null }

        assertEquals(true, switched)
        val expected = ModelRef("claude-sonnet", "anthropic", "high")
        assertEquals(listOf(expected), modelClient.switched)
        assertEquals(expected, controller.modelState.current)
        assertEquals(controller.modelState.recent, recents.load())
        assertTrue(changes > 0)
    }

    @Test
    fun loadOlderPrependsTheOlderPageAndReportsTheResult() = runBlocking {
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Two", 2)) },
            historyPageResult = {
                HistoryPage(listOf(Message("user", "One", 1)), next = null, hasMore = false)
            },
        )
        val controller = ChatController(client, ChatControllerModelFake(), "ses_one", this)
        controller.load()
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }
        var loaded: Boolean? = null

        controller.loadOlder { loaded = it }
        awaitControllerUntil { loaded != null }

        assertEquals(true, loaded)
        assertEquals(listOf("One", "Two"), controller.state.messages!!.map { it.text })
    }

    @Test
    fun removedListenersStopReceivingChanges() = runBlocking {
        val client = ChatControllerChatFake(
            historyResult = { listOf(Message("user", "Hello", 1)) },
        )
        val controller = ChatController(client, ChatControllerModelFake(), "ses_one", this)
        var changes = 0
        val listener: () -> Unit = { changes++ }
        controller.addOnChangeListener(listener)

        controller.load()
        awaitControllerUntil { controller.state.loaded && !controller.state.reloading }
        assertTrue(changes > 0)
        controller.removeOnChangeListener(listener)
        val beforeRemoved = changes
        var handled: Boolean? = null

        controller.send("Again") { handled = it }
        awaitControllerUntil { handled != null }

        assertEquals(beforeRemoved, changes)
        assertEquals(listOf("Hello", "Again", "Answer"), controller.state.messages!!.map { it.text })
    }
}
