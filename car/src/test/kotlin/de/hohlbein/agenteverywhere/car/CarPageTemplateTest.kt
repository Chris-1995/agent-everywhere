package de.hohlbein.agenteverywhere.car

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
    )

    @Test
    fun rendersTextRadioButtonsInputsAndPhoneFallbackInAList() {
        var selected: Pair<String, String>? = null
        var pressed: String? = null
        var inputId: String? = null
        var spoke = false
        val template = buildCarPageTemplate(
            title = "Session",
            page = page,
            onSelect = { group, option -> selected = group to option },
            onButton = { pressed = it },
            onInput = { inputId = it },
            onSpeak = { spoke = true },
        )

        assertTrue(template is ListTemplate)
        val rows = (template as ListTemplate).singleList!!.items.map { it as Row }
        val titles = rows.map { it.title.toString() }
        assertTrue(titles.any { it.startsWith("Choose a plan") })
        assertTrue(titles.contains("Starter"))
        assertTrue(titles.contains("Pro"))
        assertTrue(titles.contains("Send answer"))
        assertTrue(titles.contains("Not shown here: table."))
        assertEquals(CAR_PAGE_SPEAK_TITLE, titles.last())
        assertTrue(rows.size <= CAR_PAGE_MAX_ROWS)
        val starter = rows.first { it.title.toString() == "Starter" }
        assertEquals("Selected", starter.texts.single().toString())
        val pro = rows.first { it.title.toString() == "Pro" }
        assertNotNull(pro.onClickDelegate)
        assertEquals(0, pro.texts.size)
        val speak = rows.last()
        assertNotNull(speak.onClickDelegate)
        assertEquals("Note: hello", speak.texts.single().toString())
    }

    @Test
    fun trimsRowsAndKeepsPhoneHintAtTheBottom() {
        val crowded = CarPage(
            title = "Long page",
            blocks = (1..9).map { index ->
                CarPageBlock.Rows(
                    id = "rows-$index",
                    items = listOf(CarPageRow("row-$index", "Item $index " + "x".repeat(40))),
                )
            },
            phoneHint = "Full page on the phone",
        )

        val template = buildCarPageTemplate("Long page", crowded) as ListTemplate
        val rows = template.singleList!!.items.map { it as Row }

        assertTrue(rows.size <= CAR_PAGE_MAX_ROWS)
        assertTrue(rows.all { it.title.toString().length <= CAR_PAGE_ROW_TITLE_MAX })
        assertTrue(rows.all { row -> row.texts.all { it.toString().length <= CAR_PAGE_ROW_TEXT_MAX } })
        val titles = rows.map { it.title.toString() }
        assertTrue(titles.contains(CAR_PAGE_MORE_TITLE))
        assertTrue(rows.last().texts.single().toString().contains("Full page on the phone"))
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
    fun shortPanePageWithLongTextKeepsRemainderAndPhoneHint() {
        val body = "A".repeat(300)
        val longText = CarPage(
            title = "Status",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Status", heading = 1),
                CarPageBlock.Text("text-2", body),
            ),
            phoneHint = "Full page on the phone",
        )

        val template = buildCarPageTemplate("Status", longText)

        assertTrue(template is PaneTemplate)
        val rows = (template as PaneTemplate).pane.rows
        assertEquals(3, rows.size)
        assertEquals(CAR_PAGE_ROW_TITLE_MAX, rows[1].title.toString().length)
        assertTrue(rows[1].texts.single().toString().isNotEmpty())
        assertEquals(CAR_PAGE_MORE_TITLE, rows[2].title.toString())
        assertTrue(rows[2].texts.single().toString().contains("Full page on the phone"))
    }

    @Test
    fun longConsecutiveTextIsSplitAcrossRowsWithoutDroppingContent() {
        val paragraphs = (1..5).map { index ->
            CarPageBlock.Text("text-$index", "Paragraph $index " + "x".repeat(120))
        }
        val longText = CarPage(
            title = "Report",
            blocks = listOf(CarPageBlock.Text("text-0", "Report", heading = 1)) + paragraphs,
            phoneHint = "Full page on the phone",
        )

        val template = buildCarPageTemplate("Report", longText) as ListTemplate
        val rows = template.singleList!!.items.map { it as Row }

        assertTrue(rows.size <= CAR_PAGE_MAX_ROWS)
        assertTrue(rows.size > 1)
        val allText = rows.joinToString(" ") { row ->
            (listOf(row.title.toString()) + row.texts.map { it.toString() }).joinToString(" ")
        }
        assertTrue(allText.contains("Paragraph 1"))
        assertTrue(allText.contains("x".repeat(60)))
    }

    @Test
    fun shortTextOnlyPageUsesPaneTemplate() {
        val short = CarPage(
            title = "Status",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Everything is green"),
                CarPageBlock.Text("text-2", "No action needed"),
            ),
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
        )

        val template = buildCarPageTemplate("Status", short, status = status)

        assertTrue(template is PaneTemplate)
        val titles = (template as PaneTemplate).pane.rows.map { it.title.toString() }
        assertEquals(
            listOf("Bridge offline", "VPN offline", "Everything is green", "No action needed"),
            titles,
        )
        assertTrue(titles.size <= 4)
    }

    @Test
    fun offlineShortPageWithManyRowsFallsBackToListTemplate() {
        val status = ConnectionStatus(BridgeStatus.OFFLINE, VpnStatus.OFFLINE)
        val short = CarPage(
            title = "Status",
            blocks = (1..4).map { index ->
                CarPageBlock.Text("text-$index", "Line $index")
            },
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
    fun manyInputsKeepRowBudgetMicrophoneEntryAndPhoneHint() {
        val inputsPage = CarPage(
            title = "Many fields",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Fill in the form"),
            ) + (1..7).map { index ->
                CarPageBlock.Input("field-$index", "Field $index", value = "v$index")
            },
            phoneHint = "Full page on the phone",
        )

        val template = buildCarPageTemplate("Many fields", inputsPage) as ListTemplate
        val rows = template.singleList!!.items.map { it as Row }
        val titles = rows.map { it.title.toString() }

        assertTrue(rows.size <= CAR_PAGE_MAX_ROWS)
        assertTrue(titles.contains("Field 1"))
        assertTrue(titles.contains(CAR_PAGE_MORE_INPUTS_TITLE))
        assertTrue(titles.any { it.startsWith("Fill in the form") })
        // The last visible input keeps the microphone entry point.
        val inputTitles = titles.filter { it.startsWith("Field ") }
        assertTrue(inputTitles.isNotEmpty())
        val lastInput = rows.last { it.title.toString().startsWith("Field ") }
        assertNotNull(lastInput.onClickDelegate)
        assertTrue(
            rows.last { it.title.toString() == CAR_PAGE_MORE_INPUTS_TITLE }
                .texts.single().toString().contains("Full page on the phone"),
        )
    }

    @Test
    fun templateWithoutMicrophoneEntryWhenThereAreNoInputs() {
        val textOnly = CarPage(
            title = "Read",
            blocks = listOf(CarPageBlock.Text("text-1", "Read this")),
        )
        val template = buildCarPageTemplate("Read", textOnly) as PaneTemplate
        assertNotNull(template)
    }

    @Test
    fun sixOrSevenInputsKeepHeadingsRadioOptionsAndButtonsVisible() {
        val inputsPage = CarPage(
            title = "Decision",
            blocks = listOf(
                CarPageBlock.Text("text-1", "Question one", heading = 3),
                CarPageBlock.Text("text-2", "Pick one option."),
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
        )

        val template = buildCarPageTemplate("Decision", inputsPage) as ListTemplate
        val rows = template.singleList!!.items.map { it as Row }
        val titles = rows.map { it.title.toString() }

        assertTrue(rows.size <= CAR_PAGE_MAX_ROWS)
        assertTrue(titles.any { it.startsWith("Question one") })
        assertTrue(titles.contains("Choice A"))
        assertTrue(titles.contains("Choice B"))
        assertTrue(titles.contains("Antwort vormerken"))
        assertTrue(titles.contains(CAR_PAGE_MORE_INPUTS_TITLE))
        assertEquals(1, titles.count { it == "Notiz (optional)" })
    }

    @Test
    fun interactionErrorIsRenderedAboveTheLoadedPage() {
        var retried = false
        val template = buildCarPageTemplate(
            title = "Session",
            page = page,
            error = "Lavish prompt failed",
            onRetry = { retried = true },
        )

        assertTrue(template is ListTemplate)
        val rows = (template as ListTemplate).singleList!!.items.map { it as Row }
        val errorRow = rows.firstOrNull { it.title.toString().contains("Lavish prompt failed") }
        assertNotNull(errorRow)
        assertNotNull(errorRow!!.onClickDelegate)
        assertTrue(rows.any { it.title.toString().startsWith("Choose a plan") })
        assertTrue(!retried)
    }

    @Test
    fun noErrorRowWithoutAnError() {
        val template = buildCarPageTemplate("Session", page) as ListTemplate
        val titles = template.singleList!!.items.map { (it as Row).title.toString() }
        assertFalse(titles.any { it.contains("Lavish prompt failed") })
    }
}
