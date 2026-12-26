package de.hohlbein.agenteverywhere.car

import androidx.car.app.messaging.model.ConversationItem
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

        val loaded = buildChatTemplate(
            sessionId = "ses_new",
            title = "",
            messages = listOf(Message("user", "Hello")),
        )
        assertFalse(loaded.isLoading)
        assertNull(loaded.header!!.title)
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
    fun showsNewestTenInConversationAndOlderPagesInHistorySurface() {
        val messages = (1..12).map { index ->
            Message(if (index % 2 == 0) "assistant" else "user", "turn $index", index * 1000L)
        }

        val template = buildChatTemplate("ses_one", "Nightly run", messages)
        assertFalse(template.isLoading)
        val item = template.singleList!!.items.filterIsInstance<ConversationItem>().single()
        assertEquals("ses_one", item.id)
        assertEquals((3..12).map { "turn $it" }, item.messages.map { it.body.toString() })
        val historyLink = template.singleList!!.items.filterIsInstance<Row>()
            .single { it.title.toString() == "Message history" }
        assertNotNull(historyLink.onClickDelegate)

        val history = buildChatHistoryTemplate("Nightly run", messages)
        val historyRows = history.singleList!!.items.filterIsInstance<Row>()
            .filter { it.title.toString() == "Me" || it.title.toString() == "Agent" }
        assertEquals((1..12).map { "turn $it" }, historyRows.map { it.texts.single().toString() })
        assertEquals(
            (1..12).map { if (it % 2 == 0) "Agent" else "Me" },
            historyRows.map { it.title.toString() },
        )
    }

    @Test
    fun loadOlderRowShowsProgressAndDisablesASecondTap() {
        val template = buildChatTemplate(
            sessionId = "ses_one",
            title = "Nightly run",
            messages = listOf(Message("user", "Hello", 1)),
            hasMoreOlder = true,
            loadingOlder = true,
            onLoadOlder = { error("second tap must not load") },
        )

        val row = template.singleList!!.items.first() as Row
        assertEquals("Loading older messages…", row.title.toString())
        assertFalse(row.isEnabled)
        assertNull(row.onClickDelegate)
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
        assertEquals(
            listOf(
                "Sending · Sending",
                "Queued · Queued",
                "Delivered · Stored",
                "Failed · Broken",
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
        val item = answered.singleList!!.items.single() as ConversationItem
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
        assertTrue(none.singleList!!.items.none { it is Row })
    }

    @Test
    fun emptySessionStillOffersConversationItem() {
        val empty = buildChatTemplate("ses_one", "Nightly run", emptyList())
        val item = empty.singleList!!.items.single() as ConversationItem
        assertEquals("No messages yet", item.messages.single().body.toString())
    }

    @Test
    fun showsErrorInsteadOfEmptyScreen() {
        val failed = buildChatTemplate("ses_one", "Nightly run", emptyList(), error = "Bridge down")
        val items = failed.singleList!!.items
        assertTrue(items.first() is ConversationItem)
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
    fun historyTemplateStaysWithinListTemplateLimitAndPagesTheWindow() {
        val messages = (1..150).map { index -> Message("user", "turn $index", index * 1000L) }

        val template = buildChatHistoryTemplate("Nightly run", messages, error = "Bridge down")

        val items = template.singleList!!.items
        assertTrue(items.size <= HISTORY_MAX_ITEMS)
        val rows = items.filterIsInstance<Row>()
        val messageTexts = rows.mapNotNull { row ->
            row.texts.singleOrNull()?.toString()?.takeIf { it.startsWith("turn ") }
        }
        assertTrue(messageTexts.contains("turn 1"))
        assertFalse(messageTexts.contains("turn 150"))
        assertEquals("Bridge down", (items.last() as Row).title.toString())
        assertTrue(rows.any { it.title.toString() == "Newer messages" })
        assertTrue(rows.none { it.title.toString() == "Start of session" })

        val later = buildChatHistoryTemplate("Nightly run", messages, windowStart = 80)
        val laterRows = later.singleList!!.items.filterIsInstance<Row>()
        val laterTexts = laterRows.mapNotNull { row ->
            row.texts.singleOrNull()?.toString()?.takeIf { it.startsWith("turn ") }
        }
        assertFalse(laterTexts.contains("turn 1"))
        assertTrue(laterTexts.contains("turn 150"))
        assertTrue(laterRows.any { it.title.toString() == "Earlier messages" })
    }

    @Test
    fun startOfSessionOnlyShowsWhenAllLoadedMessagesFit() {
        val short = (1..5).map { Message("user", "turn $it", it * 1000L) }
        val shortRows = buildChatHistoryTemplate("Nightly run", short).singleList!!.items
            .filterIsInstance<Row>()
        assertTrue(shortRows.any { it.title.toString() == "Start of session" })
        assertTrue(shortRows.none { it.title.toString() == "Newer messages" })

        val long = (1..150).map { Message("user", "turn $it", it * 1000L) }
        val longRows = buildChatHistoryTemplate("Nightly run", long).singleList!!.items
            .filterIsInstance<Row>()
        assertTrue(longRows.none { it.title.toString() == "Start of session" })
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

        val row = template.singleList!!.items.filterIsInstance<Row>()
            .single { it.title.toString() == MODEL_ROW_TITLE }
        assertEquals("GLM-5.3 Fast · high", row.texts.single().toString())
        assertNotNull(row.onClickDelegate)
        assertFalse(opened)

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

        val row = template.singleList!!.items.filterIsInstance<Row>()
            .single { it.title.toString() == OPEN_PAGE_TITLE }
        assertEquals("Plan", row.texts.single().toString())
        assertNotNull(row.onClickDelegate)
        assertFalse(opened)
    }

    @Test
    fun keepsErrorAndActivityRowsWithinSixItemLimit() {
        val messages = (1..12).map { index -> Message("user", "turn $index", index * 1000L) }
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
}
