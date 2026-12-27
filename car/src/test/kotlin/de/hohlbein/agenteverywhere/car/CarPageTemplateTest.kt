package de.hohlbein.agenteverywhere.car

import androidx.car.app.OnDoneCallback
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SectionedItemTemplate
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.CarPage
import de.hohlbein.agenteverywhere.shared.CarPageBlock
import de.hohlbein.agenteverywhere.shared.CarPageButton
import de.hohlbein.agenteverywhere.shared.CarPageOption
import de.hohlbein.agenteverywhere.shared.CarPageRow
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.VpnStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val doneCallback = object : OnDoneCallback {}

private fun row(
    title: String,
    text: String = "",
    action: String = "",
    element: String = "",
    option: String = "",
    enabled: Boolean = true,
    imageUrl: String = "",
    mic: Boolean = false,
) = CarPageRow(
    title = title,
    text = text,
    action = action,
    element = element,
    option = option,
    enabled = enabled,
    imageUrl = imageUrl,
    mic = mic,
)

class CarPageTemplateTest {
    private val page = CarPage(
        url = "https://example.test:4387/session/abc",
        title = "Choose a plan",
        blocks = listOf(
            CarPageBlock.Text("text-1", "Choose a plan", heading = 1),
            CarPageBlock.Text("text-2", "Pick one option below."),
            CarPageBlock.Radio(
                id = "plan",
                label = "Plan",
                options = listOf(
                    CarPageOption("starter", "Starter", selected = true),
                    CarPageOption("pro", "Pro"),
                ),
            ),
            CarPageBlock.Input("note", "Note", value = "hello", placeholder = "Write"),
            CarPageBlock.Buttons(
                "buttons-1",
                listOf(CarPageButton("go", "Send answer")),
            ),
        ),
        fallback = "Not shown here: table.",
        phoneHint = "Full page on the phone",
        rows = listOf(
            row("Choose a plan", "Pick one option below."),
            row("Starter", "Selected", action = "select", element = "plan", option = "starter"),
            row("Pro", action = "select", element = "plan", option = "pro"),
            row("Send answer", action = "button", element = "go"),
            row("Not shown here: table.", "Full page on the phone"),
            row("Speak answer", "Note: hello", action = "speak", element = "note", mic = true),
        ),
    )

    @Test
    fun laysOutDeliveredRowsRadioButtonsAndSpeakInAList() {
        var selected: Pair<String, String>? = null
        var pressed: String? = null
        var spoke = false
        val template = buildCarPageTemplate(
            title = "Session",
            page = page,
            onSelect = { group, option -> selected = group to option },
            onButton = { pressed = it },
            onSpeak = { spoke = true },
        )

        assertTrue(template is ListTemplate)
        val rows = (template as ListTemplate).singleList!!.items.map { it as Row }
        val titles = rows.map { it.title.toString() }
        assertEquals(
            listOf(
                "Choose a plan",
                "Starter",
                "Pro",
                "Send answer",
                "Not shown here: table.",
                "Speak answer",
            ),
            titles,
        )
        val starter = rows[1]
        assertEquals("Selected", starter.texts.single().toString())
        val pro = rows[2]
        assertNotNull(pro.onClickDelegate)
        pro.onClickDelegate!!.sendClick(doneCallback)
        assertEquals("plan" to "pro", selected)
        val send = rows[3]
        assertNotNull(send.onClickDelegate)
        send.onClickDelegate!!.sendClick(doneCallback)
        assertEquals("go", pressed)
        assertEquals("Full page on the phone", rows[4].texts.single().toString())
        val speak = rows.last()
        assertEquals(CAR_PAGE_SPEAK_TITLE, speak.title.toString())
        assertEquals("Note: hello", speak.texts.single().toString())
        assertNotNull(speak.onClickDelegate)
        speak.onClickDelegate!!.sendClick(doneCallback)
        assertTrue(spoke)
    }

    @Test
    fun laysOutEveryDeliveredRowWithoutLocalTruncationOrDropping() {
        val longTitle = "T".repeat(200)
        val longText = "X".repeat(300)
        val rows = (1..8).map { index ->
            row("Row $index $longTitle", "$longText $index")
        }
        val crowd = CarPage(
            title = "Crowded",
            blocks = listOf(CarPageBlock.Text("text-1", "Crowded")),
            rows = rows,
        )

        val template = buildCarPageTemplate("Crowded", crowd) as ListTemplate
        val laidOut = template.singleList!!.items.map { it as Row }

        assertEquals(rows.size, laidOut.size)
        assertEquals(rows.first().title, laidOut.first().title.toString())
        assertEquals(rows.first().text, laidOut.first().texts.single().toString())
        assertEquals(rows.last().title, laidOut.last().title.toString())
    }

    @Test
    fun laysOutMoreOnThePhoneAndPhoneHintRowsAsDelivered() {
        val crowded = CarPage(
            title = "Long page",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Long page"),
                CarPageBlock.Input("note", "Note"),
            ),
            phoneHint = "Full page on the phone",
            rows = listOf(
                row("Item 1"),
                row("More on the phone", "Full page on the phone"),
            ),
        )

        val template = buildCarPageTemplate("Long page", crowded) as ListTemplate
        val rows = template.singleList!!.items.map { it as Row }
        val titles = rows.map { it.title.toString() }

        assertTrue(titles.contains("More on the phone"))
        assertEquals("Full page on the phone", rows.last().texts.single().toString())
    }

    @Test
    fun unsupportedOnlyPageFallsBackToMessageWithPhoneHint() {
        val fallback = CarPage(
            title = "Form",
            blocks = emptyList(),
            fallback = "Not shown here: table, svg.",
            phoneHint = "Full page on the phone",
        )

        val template = buildCarPageTemplate("Form", fallback)

        assertTrue(template is MessageTemplate)
        val message = (template as MessageTemplate).message.toString()
        assertTrue(message.contains("Not shown here"))
        assertTrue(message.contains("Full page on the phone"))
    }

    @Test
    fun loadingAndErrorUseStaticMessagesWithoutSpinner() {
        val loading = buildCarPageTemplate("Page", null, loading = true)
        assertTrue(loading is MessageTemplate)
        assertFalse((loading as MessageTemplate).isLoading)
        assertEquals(CAR_PAGE_LOADING, loading.message.toString())

        val error = buildCarPageTemplate("Page", null, error = "Bridge down", onRetry = {})
        assertTrue(error is MessageTemplate)
        assertEquals("Bridge down", (error as MessageTemplate).message.toString())
        assertEquals(1, error.actions.size)
    }

    @Test
    fun shortPanePageLaysOutDeliveredRowsAndPhoneHint() {
        val longText = CarPage(
            title = "Status",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Status", heading = 1),
                CarPageBlock.Text("text-2", "A".repeat(300)),
            ),
            phoneHint = "Full page on the phone",
            rows = listOf(
                row("Status"),
                row("A".repeat(79) + "…", "A".repeat(119) + "…"),
                row("More on the phone", "Full page on the phone"),
            ),
        )

        val template = buildCarPageTemplate("Status", longText)

        assertTrue(template is PaneTemplate)
        val rows = (template as PaneTemplate).pane.rows
        assertEquals(3, rows.size)
        assertEquals("Status", rows[0].title.toString())
        assertEquals("More on the phone", rows[2].title.toString())
        assertTrue(rows[2].texts.single().toString().contains("Full page on the phone"))
    }

    @Test
    fun shortTextOnlyPageUsesPaneTemplate() {
        val short = CarPage(
            title = "Status",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Everything is green"),
                CarPageBlock.Text("text-2", "No action needed"),
            ),
            rows = listOf(row("Everything is green"), row("No action needed")),
        )

        val template = buildCarPageTemplate("Status", short)

        assertTrue(template is PaneTemplate)
        val pane = (template as PaneTemplate).pane
        assertEquals(2, pane.rows.size)
        assertTrue(pane.rows.all { it.onClickDelegate == null && it.toggle == null })
    }

    @Test
    fun shortPaneShowsOfflineStatusRowsWithinTheRowBudget() {
        val status = ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE)
        val short = CarPage(
            title = "Status",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Everything is green"),
                CarPageBlock.Text("text-2", "No action needed"),
            ),
            rows = listOf(row("Everything is green"), row("No action needed")),
        )

        val template = buildCarPageTemplate("Status", short, status = status)

        assertTrue(template is PaneTemplate)
        val titles = (template as PaneTemplate).pane.rows.map { it.title.toString() }
        assertEquals(
            listOf("Bridge offline", "VPN offline", "Everything is green", "No action needed"),
            titles,
        )
    }

    @Test
    fun offlineShortPageWithManyRowsFallsBackToListTemplate() {
        val status = ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE)
        val short = CarPage(
            title = "Status",
            blocks = (1..4).map { index ->
                CarPageBlock.Text("text-$index", "Line $index")
            },
            rows = (1..4).map { index -> row("Line $index") },
        )

        val template = buildCarPageTemplate("Status", short, status = status)

        assertTrue(template is ListTemplate)
        val titles = (template as ListTemplate).singleList!!.items.map { (it as Row).title.toString() }
        assertEquals(listOf("Bridge offline", "VPN offline"), titles.take(2))
    }

    @OptIn(ExperimentalCarApi::class)
    @Test
    fun apiLevel8RadioPageUsesSectionedItemTemplateAndKeepsSelectionGroup() {
        val template = buildCarPageTemplate(
            title = "Choose",
            page = page,
            apiLevel = 8,
        )

        assertTrue(template is SectionedItemTemplate)
        val sectioned = template as SectionedItemTemplate
        val section = sectioned.sections.single()
        assertFalse(sectioned.isLoading)
        assertTrue(section.title == null || section.title.toString().isNotEmpty())
    }

    @Test
    fun inputTemplateUsesSearchWithSpeechFirstAndNoDefaultKeyboard() {
        val template = buildCarPageInputTemplate(
            label = "Note",
            initialText = "hello",
            draft = "hello",
            onSubmit = {},
            onCancel = {},
        )

        assertFalse(template.isShowKeyboardByDefault)
        assertEquals("Note", template.searchHint)
        assertEquals("hello", template.initialSearchText)
        assertNotNull(template.searchCallbackDelegate)
        val titles = template.itemList!!.items.map { (it as Row).title.toString() }
        assertTrue(titles.contains("Send answer"))
        assertTrue(titles.contains("Cancel"))
    }

    @Test
    fun manyInputsLayOutInputRowsSummaryAndPhoneHint() {
        val inputsPage = CarPage(
            title = "Many fields",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Fill in the form"),
            ) + (1..7).map { index ->
                CarPageBlock.Input("field-$index", "Field $index", value = "v$index")
            },
            phoneHint = "Full page on the phone",
            rows = listOf(
                row("Fill in the form"),
                row("Field 1", "v1", action = "input", element = "field-1"),
                row(
                    "More fields on the phone",
                    "5 more fields · Full page on the phone",
                    action = "input",
                    element = "field-2",
                ),
            ),
        )

        val template = buildCarPageTemplate("Many fields", inputsPage) as ListTemplate
        val rows = template.singleList!!.items.map { it as Row }
        val titles = rows.map { it.title.toString() }

        assertEquals(listOf("Fill in the form", "Field 1", "More fields on the phone"), titles)
        val firstInput = rows[1]
        assertNotNull(firstInput.onClickDelegate)
        assertTrue(
            rows.last().texts.single().toString().contains("Full page on the phone"),
        )
    }

    @Test
    fun templateWithoutMicrophoneEntryWhenThereAreNoInputs() {
        val textOnly = CarPage(
            title = "Read",
            blocks = listOf(CarPageBlock.Text("text-1", "Read this")),
            rows = listOf(row("Read this")),
        )
        val template = buildCarPageTemplate("Read", textOnly) as PaneTemplate
        assertNotNull(template)
        assertFalse(template.pane.rows.any { it.title.toString() == CAR_PAGE_SPEAK_TITLE })
    }

    @Test
    fun headingsRadioOptionsButtonsAndInputSummaryKeepTheirOrder() {
        val inputsPage = CarPage(
            title = "Decision",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Question one", heading = 3),
                CarPageBlock.Radio(
                    id = "q1",
                    label = "Question one",
                    options = listOf(
                        CarPageOption("A", "Choice A", selected = true),
                        CarPageOption("B", "Choice B"),
                    ),
                ),
                CarPageBlock.Buttons(
                    "buttons-1",
                    listOf(CarPageButton("b1", "Antwort vormerken")),
                ),
            ) + (1..7).map { index ->
                CarPageBlock.Input("note-$index", "Notiz (optional)")
            },
            rows = listOf(
                row("Question one", "Pick one option."),
                row("Choice A", "Selected", action = "select", element = "q1", option = "A"),
                row("Choice B", action = "select", element = "q1", option = "B"),
                row("Antwort vormerken", action = "button", element = "b1"),
                row("More fields on the phone", "6 more fields · Full page on the phone"),
                row("Notiz (optional)", action = "input", element = "note-1"),
            ),
        )

        val template = buildCarPageTemplate("Decision", inputsPage) as ListTemplate
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }

        assertEquals(
            listOf(
                "Question one",
                "Choice A",
                "Choice B",
                "Antwort vormerken",
                "More fields on the phone",
                "Notiz (optional)",
            ),
            titles,
        )
    }

    @Test
    fun interactionErrorIsRenderedAboveTheDeliveredRows() {
        var retried = false
        val template = buildCarPageTemplate(
            title = "Session",
            page = page,
            error = "Lavish prompt failed",
            onRetry = { retried = true },
        )

        assertTrue(template is ListTemplate)
        val rows = (template as ListTemplate).singleList!!.items.map { it as Row }
        assertEquals("Lavish prompt failed", rows.first().title.toString())
        assertNotNull(rows.first().onClickDelegate)
        assertTrue(rows.any { it.title.toString() == "Choose a plan" })
        assertFalse(retried)
    }

    @Test
    fun noErrorRowWithoutAnError() {
        val template = buildCarPageTemplate("Session", page) as ListTemplate
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }
        assertFalse(titles.any { it.contains("Lavish prompt failed") })
    }
}
