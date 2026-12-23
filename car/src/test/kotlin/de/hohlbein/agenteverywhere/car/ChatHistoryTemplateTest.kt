package de.hohlbein.agenteverywhere.car

import androidx.car.app.OnDoneCallback
import androidx.car.app.model.Action
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.VpnStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun Row.click() {
    onClickDelegate!!.sendClick(object : OnDoneCallback {})
}

private fun chatHistoryRows(template: androidx.car.app.model.ListTemplate): List<Row> =
    template.singleList!!.items.filterIsInstance<Row>()

private fun historyMessageTexts(template: androidx.car.app.model.ListTemplate): List<String> =
    chatHistoryRows(template).mapNotNull { row ->
        row.texts.singleOrNull()?.toString()?.takeIf { it.startsWith("message ") }
    }

class ChatHistoryTemplateTest {
    @Test
    fun showsNewestMessagesFirstAsPlainTextRowsWithSenderWithinHostLimit() {
        val messages = (1..12).map { index ->
            Message(
                if (index % 2 == 0) "assistant" else "user",
                "message $index **bold**",
                index * 1000L,
            )
        }

        val template = buildChatHistoryTemplate(
            title = "Nightly run",
            messages = messages,
            listLimit = 6,
        )

        val rows = chatHistoryRows(template)
        assertEquals(6, rows.size)
        assertEquals(HISTORY_LOAD_OLDER_TITLE, rows.first().title.toString())
        val messageRows = rows.drop(1)
        assertEquals(
            (12 downTo 8).map { "message $it bold" },
            messageRows.map { it.texts.single().toString() },
        )
        assertEquals(
            (12 downTo 8).map { if (it % 2 == 0) "Agent" else "Me" },
            messageRows.map { it.title.toString() },
        )
    }

    @Test
    fun usesMarkdownToPlainTextAndKeepsSenderLabel() {
        val row = historyMessageRow(
            Message("assistant", "**Done** with [the docs](https://example.test)", 5),
        )
        assertEquals("Agent", row.title.toString())
        assertEquals("Done with the docs", row.texts.single().toString())
    }

    @Test
    fun loadOlderRowIsClickableAndKeepsStableTitleWhileLoading() {
        var loaded = 0
        val messages = (1..5).map { Message("user", "message $it", it * 1000L) }
        val ready = buildChatHistoryTemplate(
            title = "Nightly run",
            messages = messages,
            hasMoreOlder = true,
            onLoadOlder = { loaded++ },
        )
        val readyRows = chatHistoryRows(ready)
        val readyTop = readyRows.first()
        assertEquals(HISTORY_LOAD_OLDER_TITLE, readyTop.title.toString())
        assertNotNull(readyTop.onClickDelegate)
        readyTop.click()
        assertEquals(1, loaded)

        val loading = buildChatHistoryTemplate(
            title = "Nightly run",
            messages = messages,
            hasMoreOlder = true,
            loadingOlder = true,
            onLoadOlder = { error("must not load while already loading") },
        )
        val loadingRows = chatHistoryRows(loading)
        assertEquals(readyRows.map { it.title.toString() }, loadingRows.map { it.title.toString() })
        val loadingTop = loadingRows.first()
        assertEquals(HISTORY_LOAD_OLDER_TITLE, loadingTop.title.toString())
        assertEquals("Loading older messages…", loadingTop.texts.single().toString())
        assertFalse(loadingTop.isEnabled)
        assertNull(loadingTop.onClickDelegate)
    }

    @Test
    fun anchoredStateReplacesTheWindowWithoutDuplicatesUntilStartOfSession() {
        val messages = (1..12).map { Message("user", "message $it", it * 1000L) }
        val slots = historyMessageSlots(listLimit = 6, statusCount = 0)
        assertEquals(5, slots)

        val newest = buildChatHistoryTemplate("Nightly run", messages)
        assertEquals(
            listOf("message 12", "message 11", "message 10", "message 9", "message 8"),
            historyMessageTexts(newest),
        )
        assertEquals(HISTORY_LOAD_OLDER_TITLE, chatHistoryRows(newest).first().title.toString())
        val firstBoundary = historyWindow(messages, null, slots).oldestKey
        assertNotNull(firstBoundary)

        val older = buildChatHistoryTemplate("Nightly run", messages, olderThan = firstBoundary)
        val olderTexts = historyMessageTexts(older)
        assertEquals(
            listOf("message 7", "message 6", "message 5", "message 4", "message 3"),
            olderTexts,
        )
        assertTrue(olderTexts.intersect(historyMessageTexts(newest)).isEmpty())
        assertEquals(HISTORY_LOAD_OLDER_TITLE, chatHistoryRows(older).first().title.toString())
        val nextBoundary = historyWindow(messages, firstBoundary, slots).oldestKey
        assertNotNull(nextBoundary)

        val start = buildChatHistoryTemplate("Nightly run", messages, olderThan = nextBoundary)
        assertEquals(listOf("message 2", "message 1"), historyMessageTexts(start))
        val startRows = chatHistoryRows(start)
        assertEquals(HISTORY_START_OF_SESSION_TITLE, startRows.first().title.toString())
        assertNull(startRows.first().onClickDelegate)
    }

    @Test
    fun loadOlderReplacesTheWindowWithNewlyLoadedOlderPage() {
        val old = (6..10).map { Message("user", "message $it", it * 1000L) }
        val combined = (1..5).map { Message("user", "message $it", it * 1000L) } + old
        val slots = historyMessageSlots(6, 0)

        val before = buildChatHistoryTemplate("Nightly run", old, hasMoreOlder = true)
        assertEquals(
            listOf("message 10", "message 9", "message 8", "message 7", "message 6"),
            historyMessageTexts(before),
        )
        val boundary = historyWindow(old, null, slots).oldestKey
        assertNotNull(boundary)

        val after = buildChatHistoryTemplate(
            title = "Nightly run",
            messages = combined,
            hasMoreOlder = false,
            olderThan = boundary,
        )
        assertEquals(
            listOf("message 5", "message 4", "message 3", "message 2", "message 1"),
            historyMessageTexts(after),
        )
        assertEquals(
            HISTORY_START_OF_SESSION_TITLE,
            chatHistoryRows(after).first().title.toString(),
        )
    }

    @Test
    fun newestMessagesArrivingBetweenLoadOlderTapsDoNotDuplicateRows() {
        val firstTen = (1..10).map { Message("user", "message $it", it * 1000L) }
        val slots = historyMessageSlots(listLimit = 6, statusCount = 0)
        val paging = HistoryPaging()

        val firstWindow = paging.window(firstTen, slots)
        assertEquals(
            listOf("message 10", "message 9", "message 8", "message 7", "message 6"),
            firstWindow.messages.map { it.text },
        )

        // A turn arrives at the newest end before Load older is tapped (the rendered
        // template may even be stale). The boundary stays the oldest shown message.
        val grown = firstTen + Message("assistant", "message 11", 11_000L)
        val step = paging.nextOlderStep(grown, slots)
        assertNotNull(step)
        assertTrue(step.hasOlderLoaded)
        assertEquals(
            historyMessageKeys(historyVisibleMessages(firstTen))[5],
            step.boundary,
        )
        assertTrue(paging.advanceTo(grown, step.boundary))
        val olderWindow = paging.window(grown, slots)
        assertEquals(
            listOf("message 5", "message 4", "message 3", "message 2", "message 1"),
            olderWindow.messages.map { it.text },
        )
        val firstTexts = firstWindow.messages.map { it.text }
        assertTrue(olderWindow.messages.none { it.text in firstTexts })

        // Another newest-end message while paged back leaves that window intact.
        val grownAgain = grown + Message("user", "message 12", 12_000L)
        val stillOlder = paging.window(grownAgain, slots)
        assertEquals(
            listOf("message 5", "message 4", "message 3", "message 2", "message 1"),
            stillOlder.messages.map { it.text },
        )
        val lastStep = paging.nextOlderStep(grownAgain, slots)
        assertNotNull(lastStep)
        assertFalse(lastStep.hasOlderLoaded)
        assertEquals(
            historyMessageKeys(historyVisibleMessages(grownAgain))[0],
            lastStep.boundary,
        )
    }

    @Test
    fun respectsHostListLimitAndFallsBackToSix() {
        val messages = (1..20).map { Message("user", "message $it", it * 1000L) }

        val small = buildChatHistoryTemplate("Nightly run", messages, listLimit = 4)
        val smallRows = chatHistoryRows(small)
        assertEquals(4, smallRows.size)
        assertEquals(HISTORY_LOAD_OLDER_TITLE, smallRows.first().title.toString())
        assertEquals(
            listOf("message 20", "message 19", "message 18"),
            historyMessageTexts(small),
        )

        val wide = buildChatHistoryTemplate("Nightly run", messages, listLimit = 8)
        assertEquals(8, chatHistoryRows(wide).size)

        val fallback = buildChatHistoryTemplate("Nightly run", messages, listLimit = 0)
        assertEquals(HISTORY_FALLBACK_ROW_LIMIT, chatHistoryRows(fallback).size)
        assertEquals(6, historyRowLimit(0))
        assertEquals(8, historyRowLimit(8))
        assertEquals(HISTORY_MAX_ITEMS, historyRowLimit(500))
    }

    @Test
    fun partialWindowAdvancesToTheMessageBeforeTheShownWindow() {
        val loaded = (21..122).map { Message("user", "message $it", it * 1000L) }
        val older = (1..20).map { Message("user", "message $it", it * 1000L) }
        val slots = historyMessageSlots(6, 0)
        val partialBoundary = historyMessageKeys(loaded)[2]
        val partial = buildChatHistoryTemplate(
            "Nightly run",
            loaded,
            hasMoreOlder = true,
            olderThan = partialBoundary,
        )
        assertEquals(listOf("message 22", "message 21"), historyMessageTexts(partial))
        assertEquals(HISTORY_LOAD_OLDER_TITLE, chatHistoryRows(partial).first().title.toString())
        val shownBoundary = historyWindow(loaded, partialBoundary, slots).oldestKey
        assertNotNull(shownBoundary)

        val combined = older + loaded
        val olderPage = buildChatHistoryTemplate(
            "Nightly run",
            combined,
            olderThan = shownBoundary,
        )
        assertEquals(
            listOf("message 20", "message 19", "message 18", "message 17", "message 16"),
            historyMessageTexts(olderPage),
        )
    }

    @Test
    fun changedStatusRowCountDuringFetchKeepsTheAnchoredWindow() {
        val loaded = (21..40).map { Message("user", "message $it", it * 1000L) }
        val older = (1..20).map { Message("user", "message $it", it * 1000L) }
        val offlineSlots = historyMessageSlots(6, statusCount = 1)
        val offline = buildChatHistoryTemplate(
            title = "Nightly run",
            messages = loaded,
            status = ConnectionStatus(BridgeStatus.OFFLINE),
        )
        assertEquals(offlineSlots, chatHistoryRows(offline).size - 2)
        assertEquals(4, historyMessageTexts(offline).size)
        val boundary = historyWindow(loaded, null, offlineSlots).oldestKey
        assertNotNull(boundary)

        val combined = older + loaded
        val online = buildChatHistoryTemplate("Nightly run", combined, olderThan = boundary)
        assertEquals(
            listOf("message 36", "message 35", "message 34", "message 33", "message 32"),
            historyMessageTexts(online),
        )
    }

    @Test
    fun markdownOnlyMessageIsNotRenderedAsRawMarkdown() {
        val messages = listOf(
            Message("user", "message 1", 1),
            Message("assistant", "---", 2),
            Message("assistant", "```\n```", 3),
        )
        val template = buildChatHistoryTemplate("Nightly run", messages)
        assertEquals(listOf("message 1"), historyMessageTexts(template))
        assertEquals(2, chatHistoryRows(template).size)
    }

    @Test
    fun statusRowsAndErrorStayWithinLimitWithStableRowTitles() {
        val messages = (1..10).map { Message("user", "message $it", it * 1000L) }
        val status = ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE)

        val loaded = buildChatHistoryTemplate(
            title = "Nightly run",
            messages = messages,
            status = status,
            error = "Bridge down",
            listLimit = 6,
        )
        val rows = chatHistoryRows(loaded)
        assertTrue(rows.size <= 6)
        assertEquals(listOf("Bridge offline", "VPN offline"), rows.take(2).map { it.title.toString() })
        val top = rows[2]
        assertEquals(HISTORY_LOAD_OLDER_TITLE, top.title.toString())
        assertEquals("Bridge down", top.texts.single().toString())
        assertEquals(6, rows.size)

        val empty = buildChatHistoryTemplate(
            title = "Nightly run",
            messages = emptyList(),
            error = "Bridge down",
            listLimit = 6,
        )
        val emptyRows = chatHistoryRows(empty)
        assertEquals(1, emptyRows.size)
        assertEquals("No messages yet", emptyRows.single().title.toString())
        assertEquals("Bridge down", emptyRows.single().texts.single().toString())
    }

    @Test
    fun historyHeaderShowsBackButtonWhenLoadedAndLoading() {
        val loaded = buildChatHistoryTemplate(
            "Nightly run",
            listOf(Message("user", "Hello", 1)),
        )
        assertEquals(Action.BACK, loaded.header!!.startHeaderAction)

        val loading = buildChatHistoryTemplate(
            "Nightly run",
            emptyList(),
            loading = true,
        )
        assertTrue(loading.isLoading)
        assertEquals(Action.BACK, loading.header!!.startHeaderAction)
    }
}
