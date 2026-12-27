package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

private val testPage = CarPage(
    url = "https://example.test:4387/session/abc",
    title = "Choose a plan",
    blocks = listOf(
        CarPageBlock.Text("text-1", "Choose a plan", heading = 1),
        CarPageBlock.Radio(
            "plan",
            label = "Plan",
            options = listOf(
                CarPageOption("starter", "Starter", selected = true),
                CarPageOption("pro", "Pro"),
            ),
        ),
        CarPageBlock.Input("note", "Note", value = "hello"),
    ),
    fallback = "Not shown here: table.",
)

private class CarPageFakeClient(
    var pageResult: () -> CarPage? = { testPage },
    var interactionResult: (String, String, String?, String?) -> CarPage? =
        { _, _, _, _ -> testPage },
    private val refreshResult:
        ((String?, Map<String, String>, Map<String, String>) -> CarPage?)? = null,
) : BridgeClient {
    val interactions = mutableListOf<List<Any?>>()

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = "ses_new"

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

    override fun deleteSession(sessionId: String): Boolean = true

    override fun carPage(sessionId: String, url: String?): CarPage? = pageResult()

    override fun refreshCarPage(
        sessionId: String,
        url: String?,
        inputs: Map<String, String>,
        radios: Map<String, String>,
    ): CarPage? = refreshResult?.invoke(url, inputs, radios) ?: pageResult()

    override fun interactCarPage(
        sessionId: String,
        elementId: String,
        action: String,
        value: String?,
        url: String?,
        inputs: Map<String, String>,
        radios: Map<String, String>,
    ): CarPage? {
        interactions += listOf(sessionId, elementId, action, value, url)
        return interactionResult(elementId, action, value, url)
    }
}

class CarPageStateTest {
    @Test
    fun loadsTheConvertedPage() = runBlocking {
        val state = CarPageState(CarPageFakeClient(), "ses_x")
        assertTrue(state.loading)

        state.load("https://example.test:4387/session/abc")

        assertFalse(state.loading)
        assertEquals(testPage, state.page)
        assertTrue(state.loaded)
        assertNull(state.error)
        assertFalse(state.unreachable)
    }

    @Test
    fun missingPageIsAReachableNotFound() = runBlocking {
        val state = CarPageState(CarPageFakeClient(pageResult = { null }), "ses_x")

        state.load()

        assertEquals("Page not found", state.error)
        assertFalse(state.unreachable)
        assertFalse(state.loaded)
        assertNull(state.page)
        assertFalse(state.loading)
    }

    @Test
    fun transportErrorMarksBridgeUnreachable() = runBlocking {
        val client = CarPageFakeClient(
            pageResult = { throw IllegalStateException("Bridge down") },
        )
        val state = CarPageState(client, "ses_x")

        state.load()

        assertEquals("Bridge down", state.error)
        assertTrue(state.unreachable)
        assertFalse(state.loaded)
    }

    @Test
    fun httpErrorKeepsBridgeReachable() = runBlocking {
        val client = CarPageFakeClient(
            pageResult = { throw BridgeResponseException(502, "page failed") },
        )
        val state = CarPageState(client, "ses_x")

        state.load()

        assertEquals("page failed", state.error)
        assertFalse(state.unreachable)
    }

    @Test
    fun interactionForwardsTheElementAndReplacesThePage() = runBlocking {
        val updated = testPage.copy(
            blocks = testPage.blocks.map { block ->
                if (block is CarPageBlock.Input) block.copy(value = "new text") else block
            },
        )
        val client = CarPageFakeClient(interactionResult = { _, _, _, _ -> updated })
        val state = CarPageState(client, "ses_x")
        state.load()

        val ok = state.interact("note", "input", "new text", testPage.url)

        assertTrue(ok)
        assertEquals(updated, state.page)
        assertEquals(
            listOf("ses_x", "note", "input", "new text", testPage.url),
            client.interactions.single(),
        )
        assertNull(state.error)
        assertFalse(state.interacting)
    }

    @Test
    fun failedInteractionKeepsThePageAndReportsTheError() = runBlocking {
        val client = CarPageFakeClient(
            interactionResult = { _, _, _, _ -> throw IllegalStateException("broken") },
        )
        val state = CarPageState(client, "ses_x")
        state.load()

        val ok = state.interact("note", "input", "new text")

        assertFalse(ok)
        assertEquals(testPage, state.page)
        assertEquals("broken", state.error)
        assertTrue(state.unreachable)
        assertFalse(state.interacting)
    }

    @Test
    fun cancelledInteractionReleasesTheLockWithoutAnError() = runBlocking {
        var cancelled = false
        val client = CarPageFakeClient(
            interactionResult = { _, _, _, _ ->
                if (!cancelled) {
                    cancelled = true
                    throw CancellationException("cancelled")
                }
                testPage
            },
        )
        val state = CarPageState(client, "ses_x")
        state.load()

        var thrown = false
        try {
            state.interact("note", "input", "new text")
        } catch (e: CancellationException) {
            thrown = true
        }

        assertTrue(thrown)
        assertFalse(state.interacting)
        assertNull(state.error)
        assertTrue(state.interact("note", "input", "next text"))
        assertEquals(testPage, state.page)
    }

    @Test
    fun twoSuccessiveInteractionsKeepEarlierFormState() = runBlocking {
        val formPage = CarPage(
            url = testPage.url,
            title = "Form",
            blocks = listOf(
                CarPageBlock.Radio(
                    "plan",
                    label = "Plan",
                    options = listOf(
                        CarPageOption("starter", "Starter"),
                        CarPageOption("pro", "Pro"),
                    ),
                ),
                CarPageBlock.Input("first", "First"),
                CarPageBlock.Input("second", "Second"),
            ),
        )
        val client = CarPageFakeClient(
            pageResult = { formPage },
            interactionResult = { elementId, action, value, _ ->
                formPage.copy(
                    blocks = formPage.blocks.map { block ->
                        when {
                            block is CarPageBlock.Input && block.id == elementId ->
                                block.copy(value = value.orEmpty())
                            block is CarPageBlock.Radio && block.id == elementId &&
                                action == "select" ->
                                block.copy(
                                    options = block.options.map {
                                        it.copy(selected = it.id == value)
                                    },
                                )
                            block is CarPageBlock.Input -> block.copy(value = "")
                            block is CarPageBlock.Radio ->
                                block.copy(options = block.options.map { it.copy(selected = false) })
                            else -> block
                        }
                    },
                )
            },
        )
        val state = CarPageState(client, "ses_x")
        state.load()

        assertTrue(state.interact("first", "input", "one", formPage.url))
        assertTrue(state.interact("second", "input", "two", formPage.url))

        val inputs = state.page!!.blocks.filterIsInstance<CarPageBlock.Input>()
        assertEquals(listOf("one", "two"), inputs.map { it.value })

        assertTrue(state.interact("plan", "select", "pro", formPage.url))
        assertTrue(state.interact("first", "input", "one more", formPage.url))

        val settled = state.page!!
        val radio = settled.blocks.filterIsInstance<CarPageBlock.Radio>().single()
        assertEquals(listOf("pro"), radio.options.filter { it.selected }.map { it.id })
        assertEquals(
            listOf("one more", "two"),
            settled.blocks.filterIsInstance<CarPageBlock.Input>().map { it.value },
        )
    }

    @Test
    fun refreshKeepsLocalFormStateAndTakesAgentBlocks() = runBlocking {
        val fresh = testPage.copy(
            blocks = testPage.blocks + CarPageBlock.Text("text-2", "Updated from agent"),
        )
        val client = CarPageFakeClient(
            pageResult = { fresh },
            interactionResult = { elementId, _, value, _ ->
                testPage.copy(
                    blocks = testPage.blocks.map { block ->
                        if (block is CarPageBlock.Input && block.id == elementId) {
                            block.copy(value = value.orEmpty())
                        } else {
                            block
                        }
                    },
                )
            },
        )
        val state = CarPageState(client, "ses_x")
        state.load()
        assertTrue(state.interact("note", "input", "local text", testPage.url))

        state.refresh(testPage.url)

        val page = state.page!!
        assertEquals("local text", page.blocks.filterIsInstance<CarPageBlock.Input>().single().value)
        assertTrue(page.blocks.any { it is CarPageBlock.Text && it.text == "Updated from agent" })
    }

    @Test
    fun refreshKeepsNonEmptyDeliveredRowsInSyncWithLocalFormState() = runBlocking {
        fun formPage(input: String, choice: String) = CarPage(
            url = testPage.url,
            title = "Form",
            blocks = listOf(
                CarPageBlock.Radio(
                    "plan",
                    label = "Plan",
                    options = listOf(
                        CarPageOption("a", "A", selected = choice == "a"),
                        CarPageOption("b", "B", selected = choice == "b"),
                    ),
                ),
                CarPageBlock.Input("note", "Note", value = input),
            ),
            rows = listOf(
                CarPageRow(
                    title = "A",
                    text = if (choice == "a") "Selected" else "",
                    action = "select", element = "plan", option = "a",
                ),
                CarPageRow(
                    title = "B",
                    text = if (choice == "b") "Selected" else "",
                    action = "select", element = "plan", option = "b",
                ),
                CarPageRow(
                    title = "Speak answer",
                    text = "Note: $input",
                    action = "speak", element = "note", mic = true,
                ),
            ),
        )
        var localInput = "old"
        var localChoice = "a"
        var refreshedInputs = emptyMap<String, String>()
        var refreshedRadios = emptyMap<String, String>()
        val client = CarPageFakeClient(
            pageResult = { formPage("old", "a") },
            interactionResult = { elementId, action, value, _ ->
                if (elementId == "note" && action == "input") localInput = value.orEmpty()
                if (elementId == "plan" && action == "select") localChoice = value.orEmpty()
                formPage(localInput, localChoice)
            },
            refreshResult = { _, inputs, radios ->
                refreshedInputs = inputs
                refreshedRadios = radios
                formPage(inputs["note"] ?: "old", radios["plan"] ?: "a")
            },
        )
        val state = CarPageState(client, "ses_x")
        state.load()

        assertTrue(state.interact("note", "input", "new answer", testPage.url))
        state.refresh(testPage.url)
        var rows = state.page!!.rows
        assertEquals(mapOf("note" to "new answer"), refreshedInputs)
        assertEquals(mapOf("plan" to "a"), refreshedRadios)
        assertEquals("Note: new answer", rows.first { it.action == "speak" }.text)
        assertEquals("Selected", rows.first { it.option == "a" }.text)

        assertTrue(state.interact("plan", "select", "b", testPage.url))
        state.refresh(testPage.url)
        rows = state.page!!.rows
        assertEquals(mapOf("note" to "new answer"), refreshedInputs)
        assertEquals(mapOf("plan" to "b"), refreshedRadios)
        assertEquals("", rows.first { it.option == "a" }.text)
        assertEquals("Selected", rows.first { it.option == "b" }.text)
        assertEquals("Note: new answer", rows.first { it.action == "speak" }.text)
    }

    @Test
    fun fallbackTextJoinsTheSummaryAndPhoneHint() {
        assertEquals(
            "Not shown here: table. Full page on the phone",
            testPage.fallbackText,
        )
        assertEquals(
            "Full page on the phone",
            CarPage().fallbackText,
        )
    }
}

