package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.RowSection
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.model.Template
import de.hohlbein.agenteverywhere.shared.CAR_PAGE_PHONE_HINT
import de.hohlbein.agenteverywhere.shared.CarPage
import de.hohlbein.agenteverywhere.shared.CarPageBlock
import de.hohlbein.agenteverywhere.shared.ConnectionStatus

internal const val CAR_PAGE_MAX_ROWS = 6
internal const val CAR_PAGE_CONTENT_RESERVE = 4
internal const val CAR_PAGE_ROW_TITLE_MAX = 80
internal const val CAR_PAGE_ROW_TEXT_MAX = 120
internal const val CAR_PAGE_SPEAK_TITLE = "Speak answer"
internal const val CAR_PAGE_MORE_TITLE = "More on the phone"
internal const val CAR_PAGE_MORE_INPUTS_TITLE = "More fields on the phone"
internal const val CAR_PAGE_NO_CONTENT = "No supported content on this page"
internal const val CAR_PAGE_LOADING = "Loading page…"
internal const val CAR_PAGE_INPUT_TITLE = "Answer"

/** Truncates row text to the host's two-line budget while driving. */
internal fun carRowText(value: String, limit: Int): String {
    val clean = value.trim().replace(Regex("\\s+"), " ")
    if (clean.length <= limit) return clean
    return clean.take((limit - 1).coerceAtLeast(1)).trimEnd() + "…"
}

/**
 * Renders the page model with the car templates. At most six rows are emitted,
 * the bottom row is the microphone entry point when the page has inputs, and
 * loading/error states are static messages instead of spinner animations.
 */
fun buildCarPageTemplate(
    title: String,
    page: CarPage? = null,
    loading: Boolean = false,
    error: String? = null,
    status: ConnectionStatus = ConnectionStatus(),
    apiLevel: Int = 7,
    context: Context? = null,
    imageFor: (String) -> CarIcon? = { null },
    onSelect: (groupId: String, optionId: String) -> Unit = { _, _ -> },
    onButton: (buttonId: String) -> Unit = {},
    onInput: (inputId: String) -> Unit = {},
    onSpeak: () -> Unit = {},
    onRetry: () -> Unit = {},
): Template {
    val headerTitle = title.ifBlank { page?.title.orEmpty() }
    if (loading) {
        return buildCarPageMessageTemplate(
            title = headerTitle,
            message = CAR_PAGE_LOADING,
            status = status,
            context = context,
        )
    }
    if (page == null) {
        return buildCarPageMessageTemplate(
            title = headerTitle,
            message = error ?: "No Lavish page for this session",
            status = status,
            context = context,
            actionTitle = if (error != null) "Retry" else null,
            onAction = onRetry,
        )
    }
    if (page.blocks.isEmpty()) {
        val message = listOfNotNull(
            error?.trim()?.takeIf { it.isNotEmpty() },
            page.fallbackText.ifBlank { CAR_PAGE_NO_CONTENT },
        ).joinToString(" ")
        return buildCarPageMessageTemplate(
            title = headerTitle,
            message = message,
            status = status,
            context = context,
            actionTitle = if (!error.isNullOrBlank()) "Retry" else null,
            onAction = onRetry,
        )
    }
    if (error.isNullOrBlank() && isShortPanePage(page, status)) {
        return buildCarPagePaneTemplate(
            title = headerTitle,
            page = page,
            status = status,
            context = context,
            imageFor = imageFor,
            onButton = onButton,
        )
    }
    if (apiLevel >= 8 && page.blocks.any { it is CarPageBlock.Radio }) {
        val rows = carPageRows(
            page, status, context, imageFor, onSelect, onButton, onInput, onSpeak,
            error = error, onRetry = onRetry,
        )
        return buildCarPageSectionedTemplate(headerTitle, rows, status, context)
    }
    val rows = carPageRows(
        page, status, context, imageFor, onSelect, onButton, onInput, onSpeak,
        error = error, onRetry = onRetry,
    )
    if (rows.isEmpty()) {
        return buildCarPageMessageTemplate(
            title = headerTitle,
            message = page.fallbackText.ifBlank { CAR_PAGE_NO_CONTENT },
            status = status,
            context = context,
        )
    }
    val list = ItemList.Builder()
    rows.forEach { list.addItem(it) }
    return ListTemplate.Builder()
        .setHeader(statusHeader(headerTitle, status, context))
        .setSingleList(list.build())
        .build()
}

/** Static message page for loading, errors and fallback summaries. */
fun buildCarPageMessageTemplate(
    title: String,
    message: String,
    status: ConnectionStatus = ConnectionStatus(),
    context: Context? = null,
    actionTitle: String? = null,
    onAction: () -> Unit = {},
): MessageTemplate {
    val body = carRowText(message.ifBlank { "Page unavailable" }, 220)
    val builder = MessageTemplate.Builder(body)
        .setHeader(statusHeader(title, status, context))
    if (!actionTitle.isNullOrBlank()) {
        builder.addAction(
            Action.Builder()
                .setTitle(carRowText(actionTitle, 24))
                .setOnClickListener { onAction() }
                .build(),
        )
    }
    return builder.build()
}

/** Detail page with up to four non-tappable rows and at most two button actions. */
fun buildCarPagePaneTemplate(
    title: String,
    page: CarPage,
    status: ConnectionStatus = ConnectionStatus(),
    context: Context? = null,
    imageFor: (String) -> CarIcon? = { null },
    onButton: (buttonId: String) -> Unit = {},
): PaneTemplate {
    val pane = Pane.Builder()
    val rows = statusRows(status) + paneRows(page)
    rows.take(4).forEach { pane.addRow(it) }
    page.blocks.filterIsInstance<CarPageBlock.Image>()
        .firstNotNullOfOrNull { imageFor(it.url) }
        ?.let { pane.setImage(it) }
    page.blocks.filterIsInstance<CarPageBlock.Buttons>()
        .flatMap { it.items }
        .filter { it.enabled }
        .take(2)
        .forEach { button ->
            pane.addAction(
                Action.Builder()
                    .setTitle(carRowText(button.label.ifBlank { "Open" }, 24))
                    .setOnClickListener { onButton(button.id) }
                    .build(),
            )
        }
    return PaneTemplate.Builder(pane.build())
        .setHeader(statusHeader(title, status, context))
        .build()
}

private fun paneRows(page: CarPage): List<Row> {
    val rows = mutableListOf<Row>()
    var clipped = false
    page.blocks.forEach { block ->
        when (block) {
            is CarPageBlock.Text -> {
                val clean = carRowText(block.text, Int.MAX_VALUE)
                if (clean.isEmpty()) return@forEach
                val title = carRowText(clean, CAR_PAGE_ROW_TITLE_MAX)
                val row = Row.Builder().setTitle(title)
                if (clean.length > CAR_PAGE_ROW_TITLE_MAX) {
                    val rest = carRowText(clean.drop(CAR_PAGE_ROW_TITLE_MAX), CAR_PAGE_ROW_TEXT_MAX)
                    if (rest.isNotEmpty()) row.addText(rest)
                }
                if (clean.length > CAR_PAGE_ROW_TITLE_MAX + CAR_PAGE_ROW_TEXT_MAX) clipped = true
                rows += row.build()
            }
            is CarPageBlock.Rows -> {
                block.items.forEach { item ->
                    val title = carRowText(item.title, CAR_PAGE_ROW_TITLE_MAX)
                    if (title.isNotEmpty()) {
                        val row = Row.Builder().setTitle(title)
                        val detail = carRowText(item.text, CAR_PAGE_ROW_TEXT_MAX)
                        if (detail.isNotEmpty()) row.addText(detail)
                        rows += row.build()
                    }
                }
            }
            is CarPageBlock.Image -> {
                val alt = carRowText(block.alt.ifBlank { "Image" }, CAR_PAGE_ROW_TITLE_MAX)
                rows += Row.Builder().setTitle(alt).build()
            }
            else -> Unit
        }
    }
    if (page.fallback.isNotBlank()) {
        val row = Row.Builder()
            .setTitle(carRowText(page.fallback, CAR_PAGE_ROW_TITLE_MAX))
        val hint = carRowText(page.phoneHint.ifBlank { CAR_PAGE_PHONE_HINT }, CAR_PAGE_ROW_TEXT_MAX)
        if (hint.isNotEmpty()) row.addText(hint)
        rows += row.build()
    } else if (clipped) {
        val row = Row.Builder().setTitle(CAR_PAGE_MORE_TITLE)
        val hint = carRowText(page.phoneHint.ifBlank { CAR_PAGE_PHONE_HINT }, CAR_PAGE_ROW_TEXT_MAX)
        if (hint.isNotEmpty()) row.addText(hint)
        rows += row.build()
    }
    return rows
}

private fun isShortPanePage(page: CarPage, status: ConnectionStatus): Boolean {
    val blocks = page.blocks
    if (blocks.any { it is CarPageBlock.Radio || it is CarPageBlock.Input }) return false
    val buttonCount = blocks.filterIsInstance<CarPageBlock.Buttons>().sumOf { it.items.size }
    if (buttonCount > 2) return false
    val rows = paneRows(page)
    return rows.isNotEmpty() && rows.size + statusRows(status).size <= 4
}

@OptIn(ExperimentalCarApi::class)
internal fun buildCarPageSectionedTemplate(
    title: String,
    rows: List<Row>,
    status: ConnectionStatus,
    context: Context?,
): SectionedItemTemplate {
    val builder = SectionedItemTemplate.Builder()
        .setHeader(statusHeader(title, status, context))
    if (rows.isNotEmpty()) {
        builder.addSection(RowSection.Builder().setItems(rows).build())
    }
    return builder.build()
}

internal fun carPageRows(
    page: CarPage,
    status: ConnectionStatus,
    context: Context?,
    imageFor: (String) -> CarIcon?,
    onSelect: (String, String) -> Unit,
    onButton: (String) -> Unit,
    onInput: (String) -> Unit,
    onSpeak: () -> Unit,
    error: String? = null,
    onRetry: () -> Unit = {},
): List<Row> {
    val statusRows = statusRows(status).toMutableList()
    if (!error.isNullOrBlank()) {
        val errorText = error ?: ""
        val errorRow = Row.Builder()
            .setTitle(carRowText(errorText, CAR_PAGE_ROW_TITLE_MAX))
            .addText("Tap to reload")
        errorRow.setOnClickListener { onRetry() }
        statusRows += errorRow.build()
    }
    val candidates = mutableListOf<Row>()
    val textRun = StringBuilder()

    fun flushTextRun() {
        val combined = textRun.toString().trim().replace(Regex("\\s+"), " ")
        textRun.clear()
        if (combined.isEmpty()) return
        var remaining = combined
        val rowMax = CAR_PAGE_ROW_TITLE_MAX + CAR_PAGE_ROW_TEXT_MAX
        while (remaining.isNotEmpty()) {
            val title = carRowText(remaining, CAR_PAGE_ROW_TITLE_MAX)
            if (title.isEmpty()) break
            val row = Row.Builder().setTitle(title)
            if (remaining.length > CAR_PAGE_ROW_TITLE_MAX) {
                val rest = carRowText(remaining.drop(CAR_PAGE_ROW_TITLE_MAX), CAR_PAGE_ROW_TEXT_MAX)
                if (rest.isNotEmpty()) row.addText(rest)
            }
            candidates += row.build()
            if (remaining.length <= rowMax) break
            remaining = remaining.drop(rowMax).trimStart()
        }
    }

    page.blocks.forEach { block ->
        if (block !is CarPageBlock.Text) flushTextRun()
        when (block) {
            is CarPageBlock.Text -> {
                if (textRun.length > 0) textRun.append(' ')
                textRun.append(block.text.trim())
            }
            is CarPageBlock.Rows -> {
                val label = carRowText(block.label, CAR_PAGE_ROW_TITLE_MAX)
                if (label.isNotEmpty()) {
                    candidates += Row.Builder().setTitle(label).build()
                }
                block.items.forEach { item ->
                    val title = carRowText(item.title, CAR_PAGE_ROW_TITLE_MAX)
                    if (title.isEmpty()) return@forEach
                    val row = Row.Builder().setTitle(title)
                    val detail = carRowText(item.text, CAR_PAGE_ROW_TEXT_MAX)
                    if (detail.isNotEmpty()) row.addText(detail)
                    candidates += row.build()
                }
            }
            is CarPageBlock.Radio -> {
                block.options.forEach { option ->
                    val row = Row.Builder()
                        .setTitle(carRowText(option.label.ifBlank { option.id }, CAR_PAGE_ROW_TITLE_MAX))
                    val detail = listOfNotNull(
                        option.text.takeIf { it.isNotBlank() },
                        "Selected".takeIf { option.selected },
                    ).joinToString(" · ")
                    if (detail.isNotEmpty()) row.addText(carRowText(detail, CAR_PAGE_ROW_TEXT_MAX))
                    row.setOnClickListener { onSelect(block.id, option.id) }
                    candidates += row.build()
                }
                if (block.options.isEmpty()) {
                    val label = carRowText(block.label, CAR_PAGE_ROW_TITLE_MAX)
                    if (label.isNotEmpty()) candidates += Row.Builder().setTitle(label).build()
                }
            }
            is CarPageBlock.Buttons -> {
                block.items.forEach { button ->
                    val row = Row.Builder()
                        .setTitle(carRowText(button.label.ifBlank { "Button" }, CAR_PAGE_ROW_TITLE_MAX))
                        .setEnabled(button.enabled)
                    if (button.enabled) {
                        row.setOnClickListener { onButton(button.id) }
                    }
                    candidates += row.build()
                }
            }
            is CarPageBlock.Input -> Unit
            is CarPageBlock.Image -> {
                val row = Row.Builder()
                    .setTitle(carRowText(block.alt.ifBlank { "Image" }, CAR_PAGE_ROW_TITLE_MAX))
                imageFor(block.url)?.let { row.setImage(it) }
                candidates += row.build()
            }
        }
    }
    flushTextRun()

    val budget = (CAR_PAGE_MAX_ROWS - statusRows.size).coerceAtLeast(1)
    val fallback = page.fallback.trim()
    val hasContent = candidates.isNotEmpty() || fallback.isNotEmpty()
    // Inputs collapse behind the More fields summary when the page has content
    // of its own, leaving room for at least three content rows and the hint.
    val contentReserve = if (hasContent) {
        minOf(CAR_PAGE_CONTENT_RESERVE, (budget - 1).coerceAtLeast(1))
    } else {
        0
    }
    val inputBudget = if (hasContent) (budget - contentReserve).coerceAtLeast(1) else budget
    val inputs = page.inputs
    val inputRows = mutableListOf<Row>()
    var inputSummary: Row? = null

    if (inputs.size == 1) {
        val input = inputs.single()
        val title = carRowText(input.label.ifBlank { input.id }, CAR_PAGE_ROW_TITLE_MAX)
        val value = if (input.value.isNotBlank()) input.value else input.placeholder
        val row = Row.Builder().setTitle(CAR_PAGE_SPEAK_TITLE)
        val detail = listOfNotNull(
            title.takeIf { it.isNotBlank() },
            value.takeIf { it.isNotBlank() },
        ).joinToString(": ")
        if (detail.isNotBlank()) row.addText(carRowText(detail, CAR_PAGE_ROW_TEXT_MAX))
        if (context != null) {
            row.setImage(CarTheme.icon(context, R.drawable.ic_car_mic, CarTheme.inkMuted))
        }
        row.setOnClickListener { onSpeak() }
        inputRows += row.build()
    } else if (inputs.size > 1) {
        val shown = when {
            inputs.size <= inputBudget -> inputs.size
            inputBudget <= 1 -> 1
            else -> inputBudget - 1
        }
        val omitted = inputs.size - shown
        inputs.take(shown).forEachIndexed { index, input ->
            val row = Row.Builder()
                .setTitle(carRowText(input.label.ifBlank { input.id }, CAR_PAGE_ROW_TITLE_MAX))
            val value = if (input.value.isNotBlank()) input.value else input.placeholder
            val detail = listOfNotNull(
                value.takeIf { it.isNotBlank() },
                "$omitted more fields".takeIf { omitted > 0 && inputBudget <= 1 },
            ).joinToString(" · ")
            if (detail.isNotBlank()) row.addText(carRowText(detail, CAR_PAGE_ROW_TEXT_MAX))
            if (context != null && index == shown - 1) {
                row.setImage(CarTheme.icon(context, R.drawable.ic_car_mic, CarTheme.inkMuted))
            }
            row.setOnClickListener { onInput(input.id) }
            inputRows += row.build()
        }
        if (omitted > 0 && inputBudget > 1) {
            val hint = carRowText(
                page.phoneHint.ifBlank { CAR_PAGE_PHONE_HINT },
                CAR_PAGE_ROW_TEXT_MAX,
            )
            inputSummary = Row.Builder()
                .setTitle(CAR_PAGE_MORE_INPUTS_TITLE)
                .addText(carRowText("$omitted more fields · $hint", CAR_PAGE_ROW_TEXT_MAX))
                .setOnClickListener { onInput(inputs[shown].id) }
                .build()
        }
    }

    val fixed = statusRows.size + inputRows.size + if (inputSummary != null) 1 else 0
    val available = (CAR_PAGE_MAX_ROWS - fixed).coerceAtLeast(0)
    val hintNeeded = fallback.isNotEmpty() || candidates.size > available
    val contentLimit = if (hintNeeded) (available - 1).coerceAtLeast(0) else available
    val chosen = candidates.take(contentLimit)
    val rows = mutableListOf<Row>()
    rows += statusRows
    rows += chosen
    if (hintNeeded && available >= 1) {
        val title = if (fallback.isNotEmpty()) {
            carRowText(fallback, CAR_PAGE_ROW_TITLE_MAX)
        } else {
            CAR_PAGE_MORE_TITLE
        }
        val row = Row.Builder().setTitle(title)
        val detail = carRowText(page.phoneHint.ifBlank { CAR_PAGE_PHONE_HINT }, CAR_PAGE_ROW_TEXT_MAX)
        if (detail.isNotEmpty()) row.addText(detail)
        rows += row.build()
    }
    inputSummary?.let { rows += it }
    rows += inputRows
    return rows.take(CAR_PAGE_MAX_ROWS)
}

/**
 * SearchTemplate for a page text box. The host supplies speech recognition in
 * the search field while driving; the keyboard stays available when parked but
 * is not opened by default.
 */
fun buildCarPageInputTemplate(
    label: String,
    initialText: String = "",
    draft: String = initialText,
    error: String? = null,
    submitting: Boolean = false,
    onDraftChange: (String) -> Unit = {},
    onSubmit: (String) -> Unit = {},
    onCancel: () -> Unit = {},
): SearchTemplate {
    val callback = object : SearchTemplate.SearchCallback {
        override fun onSearchTextChanged(searchText: String) {
            onDraftChange(searchText)
        }

        override fun onSearchSubmitted(searchText: String) {
            onDraftChange(searchText)
            if (!submitting && searchText.isNotBlank()) onSubmit(searchText)
        }
    }
    val builder = SearchTemplate.Builder(callback)
        .setHeaderAction(Action.BACK)
        .setSearchHint(carRowText(label.ifBlank { CAR_PAGE_SPEAK_TITLE }, 40))
        .setShowKeyboardByDefault(false)
    if (initialText.isNotBlank()) builder.setInitialSearchText(initialText)
    val list = ItemList.Builder()
    val draftText = carRowText(
        draft.ifBlank { "Tap the search field and speak, or type when parked." },
        CAR_PAGE_ROW_TEXT_MAX,
    )
    list.addItem(
        Row.Builder()
            .setTitle(carRowText(label.ifBlank { CAR_PAGE_INPUT_TITLE }, CAR_PAGE_ROW_TITLE_MAX))
            .addText(draftText)
            .build(),
    )
    if (submitting) {
        list.addItem(Row.Builder().setTitle("Sending…").setEnabled(false).build())
    } else {
        list.addItem(
            Row.Builder()
                .setTitle("Send answer")
                .setEnabled(draft.isNotBlank())
                .setOnClickListener { if (draft.isNotBlank()) onSubmit(draft) }
                .build(),
        )
    }
    list.addItem(
        Row.Builder()
            .setTitle("Cancel")
            .setOnClickListener { onCancel() }
            .build(),
    )
    if (error != null) {
        list.addItem(Row.Builder().setTitle(carRowText(error, CAR_PAGE_ROW_TITLE_MAX)).build())
    }
    return builder.setItemList(list.build()).build()
}
