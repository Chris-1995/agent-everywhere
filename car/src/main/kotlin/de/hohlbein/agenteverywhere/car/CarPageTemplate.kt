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
import de.hohlbein.agenteverywhere.shared.CarPage
import de.hohlbein.agenteverywhere.shared.CarPageBlock
import de.hohlbein.agenteverywhere.shared.CarPageRow
import de.hohlbein.agenteverywhere.shared.ConnectionStatus

internal const val CAR_PAGE_SPEAK_TITLE = "Speak answer"
internal const val CAR_PAGE_NO_CONTENT = "No supported content on this page"
internal const val CAR_PAGE_LOADING = "Loading page…"
internal const val CAR_PAGE_INPUT_TITLE = "Answer"

/**
 * Renders the page rows the bridge delivered with the car templates. The bridge owns the
 * host limits and row budget; this layout adds only the status rows and interaction-error
 * row around the given rows. Loading/error states are static messages instead of spinners.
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
    val body = message.ifBlank { "Page unavailable" }
    val builder = MessageTemplate.Builder(body)
        .setHeader(statusHeader(title, status, context))
    if (!actionTitle.isNullOrBlank()) {
        builder.addAction(
            Action.Builder()
                .setTitle(actionTitle)
                .setOnClickListener { onAction() }
                .build(),
        )
    }
    return builder.build()
}

/** Detail page with the non-interactive rows and at most two button actions. */
fun buildCarPagePaneTemplate(
    title: String,
    page: CarPage,
    status: ConnectionStatus = ConnectionStatus(),
    context: Context? = null,
    imageFor: (String) -> CarIcon? = { null },
    onButton: (buttonId: String) -> Unit = {},
): PaneTemplate {
    val pane = Pane.Builder()
    (statusRows(status) + paneRows(page, imageFor)).forEach { pane.addRow(it) }
    page.rows.map { it.imageUrl }
        .firstOrNull { it.isNotEmpty() }
        ?.let(imageFor)
        ?.let { pane.setImage(it) }
    page.blocks.filterIsInstance<CarPageBlock.Buttons>()
        .flatMap { it.items }
        .filter { it.enabled }
        .take(2)
        .forEach { button ->
            pane.addAction(
                Action.Builder()
                    .setTitle(button.label.ifBlank { "Open" })
                    .setOnClickListener { onButton(button.id) }
                    .build(),
            )
        }
    return PaneTemplate.Builder(pane.build())
        .setHeader(statusHeader(title, status, context))
        .build()
}

private fun paneRows(page: CarPage, imageFor: (String) -> CarIcon? = { null }): List<Row> =
    page.rows.filter { it.action.isEmpty() }.map { row ->
        val builder = Row.Builder().setTitle(row.title)
        if (row.text.isNotEmpty()) builder.addText(row.text)
        if (row.imageUrl.isNotEmpty()) imageFor(row.imageUrl)?.let { builder.setImage(it) }
        builder.build()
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
    val rows = mutableListOf<Row>()
    rows += statusRows(status)
    if (!error.isNullOrBlank()) {
        val row = Row.Builder()
            .setTitle(error)
            .addText("Tap to reload")
        row.setOnClickListener { onRetry() }
        rows += row.build()
    }
    page.rows.forEach { row ->
        rows += carPageRow(row, context, imageFor, onSelect, onButton, onInput, onSpeak)
    }
    return rows
}

private fun carPageRow(
    row: CarPageRow,
    context: Context?,
    imageFor: (String) -> CarIcon?,
    onSelect: (String, String) -> Unit,
    onButton: (String) -> Unit,
    onInput: (String) -> Unit,
    onSpeak: () -> Unit,
): Row {
    val builder = Row.Builder().setTitle(row.title)
    if (row.text.isNotEmpty()) builder.addText(row.text)
    if (row.imageUrl.isNotEmpty()) imageFor(row.imageUrl)?.let { builder.setImage(it) }
    if (row.mic && context != null) {
        builder.setImage(CarTheme.icon(context, R.drawable.ic_car_mic, CarTheme.inkMuted))
    }
    if (!row.enabled) builder.setEnabled(false)
    when (row.action) {
        "select" -> builder.setOnClickListener { onSelect(row.element, row.option) }
        "button" -> if (row.enabled) {
            builder.setOnClickListener { onButton(row.element) }
        }
        "input" -> builder.setOnClickListener { onInput(row.element) }
        "speak" -> builder.setOnClickListener { onSpeak() }
    }
    return builder.build()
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
        .setSearchHint(label.ifBlank { CAR_PAGE_SPEAK_TITLE })
        .setShowKeyboardByDefault(false)
    if (initialText.isNotBlank()) builder.setInitialSearchText(initialText)
    val list = ItemList.Builder()
    val draftText = draft.ifBlank { "Tap the search field and speak, or type when parked." }
    list.addItem(
        Row.Builder()
            .setTitle(label.ifBlank { CAR_PAGE_INPUT_TITLE })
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
        list.addItem(Row.Builder().setTitle(error).build())
    }
    return builder.setItemList(list.build()).build()
}
