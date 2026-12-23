package de.hohlbein.agenteverywhere.car

import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.DEFAULT_MODEL_VARIANT
import de.hohlbein.agenteverywhere.shared.ModelInfo
import de.hohlbein.agenteverywhere.shared.ModelPickerState
import de.hohlbein.agenteverywhere.shared.groupModels
import de.hohlbein.agenteverywhere.shared.modelProviderLabel
import de.hohlbein.agenteverywhere.shared.modelVariantLabel
import de.hohlbein.agenteverywhere.shared.normalizedModelVariant
import de.hohlbein.agenteverywhere.shared.recentModelEntries
import de.hohlbein.agenteverywhere.shared.uniqueModelMatch

internal const val MODEL_PICKER_SEARCH_HINT = "Search models"
internal const val MODEL_PICKER_RECENT_SECTION = "Recently used"
internal const val MODEL_PICKER_CURRENT = "Current"
internal const val MODEL_PICKER_LOADING = "Loading models"
internal const val MODEL_PICKER_NO_RESULTS = "No models found"
internal const val MODEL_PICKER_SWITCHING = "Switching model…"
internal const val MODEL_PICKER_RETRY_HINT = "Tap to retry"
internal const val MODEL_PICKER_MORE = "More models — search to narrow"
// The car host drops list items past the sixth row.
internal const val MODEL_PICKER_MAX_ITEMS = 6

private sealed interface ModelEntry {
    data class Section(val label: String) : ModelEntry
    data class Choice(
        val model: ModelInfo,
        val variant: String?,
        val providerLabel: String?,
    ) : ModelEntry
}

private fun modelChoices(model: ModelInfo, providerLabel: String? = null): List<ModelEntry> {
    val variants = model.variants
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != DEFAULT_MODEL_VARIANT }
        .distinct()
    return listOf(ModelEntry.Choice(model, variant = null, providerLabel = providerLabel)) +
        variants.map { ModelEntry.Choice(model, variant = it, providerLabel = null) }
}

private fun modelEntries(state: ModelPickerState, query: String): List<ModelEntry> {
    val entries = mutableListOf<ModelEntry>()
    val recent = recentModelEntries(state.recent, state.models, query)
    if (recent.isNotEmpty()) {
        entries += ModelEntry.Section(MODEL_PICKER_RECENT_SECTION)
        recent.forEach { entry ->
            val variant = entry.ref.variant
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it != DEFAULT_MODEL_VARIANT }
            entries += ModelEntry.Choice(
                entry.model,
                variant = variant,
                providerLabel = modelProviderLabel(entry.model.providerID),
            )
        }
    }
    groupModels(state.models, query).forEach { group ->
        entries += ModelEntry.Section(group.label)
        group.models.forEach { model -> entries += modelChoices(model) }
    }
    return entries
}

private fun modelRow(
    entry: ModelEntry.Choice,
    state: ModelPickerState,
    onSelect: (ModelInfo, String?) -> Unit,
): Row {
    val model = entry.model
    val current = state.current
    val currentHere = current != null &&
        current.providerID == model.providerID &&
        current.id == model.id
    val currentVariant = if (currentHere) normalizedModelVariant(current?.variant) else null
    val title = if (entry.variant == null) {
        model.name.ifBlank { model.id }
    } else {
        "${model.name.ifBlank { model.id }} · ${modelVariantLabel(entry.variant)}"
    }
    val detail = when {
        entry.variant != null && currentHere && currentVariant == entry.variant ->
            MODEL_PICKER_CURRENT
        entry.variant == null && currentHere -> listOfNotNull(
            MODEL_PICKER_CURRENT,
            entry.providerLabel,
        ).joinToString(" · ")
        entry.variant == null -> entry.providerLabel.orEmpty()
        else -> ""
    }
    val builder = Row.Builder().setTitle(carRowText(title, CAR_PAGE_ROW_TITLE_MAX))
    if (detail.isNotBlank()) {
        builder.addText(carRowText(detail, CAR_PAGE_ROW_TEXT_MAX))
    }
    if (state.switching == null) {
        builder.setOnClickListener { onSelect(model, entry.variant) }
    } else {
        builder.setEnabled(false)
    }
    return builder.build()
}

fun buildModelPickerTemplate(
    state: ModelPickerState,
    query: String = "",
    status: ConnectionStatus = ConnectionStatus(),
    onQueryChange: (String) -> Unit = {},
    onSelect: (ModelInfo, String?) -> Unit = { _, _ -> },
    onRetry: () -> Unit = {},
): SearchTemplate {
    val callback = object : SearchTemplate.SearchCallback {
        override fun onSearchTextChanged(searchText: String) {
            onQueryChange(searchText)
        }

        override fun onSearchSubmitted(searchText: String) {
            onQueryChange(searchText)
            if (state.switching != null) return
            val match = uniqueModelMatch(state.models, searchText) ?: return
            val current = state.current
            if (current != null && current.providerID == match.providerID && current.id == match.id) {
                return
            }
            onSelect(match, null)
        }
    }
    val builder = SearchTemplate.Builder(callback)
        .setHeaderAction(Action.BACK)
        .setSearchHint(MODEL_PICKER_SEARCH_HINT)
        .setShowKeyboardByDefault(false)
    if (query.isNotBlank()) builder.setInitialSearchText(query)

    val rows = mutableListOf<Row>()
    rows += statusRows(status)
    state.error?.let { message ->
        rows += Row.Builder()
            .setTitle(carRowText(message, CAR_PAGE_ROW_TITLE_MAX))
            .addText(MODEL_PICKER_RETRY_HINT)
            .setOnClickListener { onRetry() }
            .build()
    }
    state.switchError?.let { message ->
        rows += Row.Builder()
            .setTitle(carRowText(message, CAR_PAGE_ROW_TITLE_MAX))
            .build()
    }
    if (state.loading && state.models.isEmpty()) {
        rows += Row.Builder()
            .setTitle(MODEL_PICKER_LOADING)
            .setEnabled(false)
            .build()
    } else if (state.models.isEmpty()) {
        if (state.error == null) {
            rows += Row.Builder().setTitle(MODEL_PICKER_NO_RESULTS).build()
        }
    } else {
        val entries = modelEntries(state, query)
        if (entries.isEmpty()) {
            rows += Row.Builder().setTitle(MODEL_PICKER_NO_RESULTS).build()
        } else {
            if (state.switching != null) {
                rows += Row.Builder()
                    .setTitle(MODEL_PICKER_SWITCHING)
                    .setEnabled(false)
                    .build()
            }
            val capacity = (MODEL_PICKER_MAX_ITEMS - rows.size).coerceAtLeast(0)
            val needsMore = entries.size > capacity
            val take = if (needsMore) (capacity - 1).coerceAtLeast(0) else capacity
            entries.take(take).forEach { entry ->
                rows += when (entry) {
                    is ModelEntry.Section ->
                        Row.Builder()
                            .setTitle(carRowText(entry.label, CAR_PAGE_ROW_TITLE_MAX))
                            .build()
                    is ModelEntry.Choice -> modelRow(entry, state, onSelect)
                }
            }
            if (needsMore && capacity > 0) {
                rows += Row.Builder().setTitle(MODEL_PICKER_MORE).build()
            }
        }
    }
    val list = ItemList.Builder()
    rows.take(MODEL_PICKER_MAX_ITEMS).forEach { list.addItem(it) }
    return builder.setItemList(list.build()).build()
}
