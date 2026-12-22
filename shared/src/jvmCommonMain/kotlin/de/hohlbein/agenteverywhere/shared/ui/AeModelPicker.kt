package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.DEFAULT_MODEL_VARIANT
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.ModelInfo
import de.hohlbein.agenteverywhere.shared.ModelPickerState
import de.hohlbein.agenteverywhere.shared.ModelRef
import de.hohlbein.agenteverywhere.shared.groupModels
import de.hohlbein.agenteverywhere.shared.modelChipLabel
import de.hohlbein.agenteverywhere.shared.normalizedModelVariant
import de.hohlbein.agenteverywhere.shared.recentModelEntries

@Composable
internal fun AeModelChip(
    state: ModelPickerState,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val label = modelChipLabel(state.current, state.models, state.loading)
    val shapes = RoundedCornerShape(DesignTokens.Radius.Small.dp)
    val content = if (enabled) AeTheme.colors.ink else AeTheme.colors.inkMuted
    Surface(
        modifier = Modifier
            .testTag("model_chip")
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        shape = shapes,
        color = if (enabled) AeTheme.colors.surfaceRaised else AeTheme.colors.surfaceSunken,
        contentColor = content,
        border = BorderStroke(1.dp, AeTheme.colors.line),
    ) {
        Text(
            label,
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space3.dp,
                vertical = DesignTokens.Spacing.Space2.dp,
            ),
            style = AeTheme.type.label,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AeModelPickerDialog(
    state: ModelPickerState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onSelect: (ModelInfo, String?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val recent = remember(state.recent, state.models, query) {
        recentModelEntries(state.recent, state.models, query)
    }
    val groups = remember(state.models, query) { groupModels(state.models, query) }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.padding(horizontal = DesignTokens.Spacing.Space4.dp)) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .testTag("model_picker"),
                shape = RoundedCornerShape(DesignTokens.Radius.Large.dp),
                color = AeTheme.colors.surfaceRaised,
                contentColor = AeTheme.colors.ink,
                tonalElevation = 0.dp,
                border = BorderStroke(1.dp, AeTheme.colors.line),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(DesignTokens.Spacing.Space4.dp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                    ) {
                        Text(
                            "Model",
                            modifier = Modifier.weight(1f),
                            style = AeTheme.type.title,
                            color = AeTheme.colors.ink,
                        )
                        if (state.loading || state.switching != null) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
                                color = AeTheme.colors.primary,
                                strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
                            )
                        }
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("model_picker_close"),
                        ) {
                            Text("Close", style = AeTheme.type.label)
                        }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().testTag("model_search"),
                        placeholder = { Text("Search", style = AeTheme.type.body) },
                        singleLine = true,
                        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = AeTheme.colors.ink,
                            unfocusedTextColor = AeTheme.colors.ink,
                            focusedBorderColor = AeTheme.colors.primary,
                            unfocusedBorderColor = AeTheme.colors.lineStrong,
                            focusedContainerColor = AeTheme.colors.surfaceSunken,
                            unfocusedContainerColor = AeTheme.colors.surfaceSunken,
                            cursorColor = AeTheme.colors.primary,
                            focusedPlaceholderColor = AeTheme.colors.inkMuted,
                            unfocusedPlaceholderColor = AeTheme.colors.inkMuted,
                        ),
                    )
                    state.switchError?.let { message ->
                        Text(
                            message,
                            modifier = Modifier.testTag("model_picker_error"),
                            style = AeTheme.type.body,
                            color = AeTheme.colors.danger,
                        )
                    }
                    state.error?.let { message ->
                        AeErrorRow(message = message, onAction = onRetry)
                    }
                    if (state.loading && state.models.isEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(
                                vertical = DesignTokens.Spacing.Space6.dp,
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(DesignTokens.Spacing.Space4.dp),
                                color = AeTheme.colors.primary,
                                strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
                            )
                            Text(
                                "Loading models",
                                modifier = Modifier.padding(start = DesignTokens.Spacing.Space2.dp),
                                style = AeTheme.type.body,
                                color = AeTheme.colors.inkMuted,
                            )
                        }
                    } else if (state.models.isNotEmpty()) {
                        if (recent.isEmpty() && groups.isEmpty()) {
                            Text(
                                "No models found",
                                modifier = Modifier.padding(vertical = DesignTokens.Spacing.Space4.dp),
                                style = AeTheme.type.body,
                                color = AeTheme.colors.inkMuted,
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 400.dp)
                                    .testTag("model_list"),
                                verticalArrangement = Arrangement.spacedBy(
                                    DesignTokens.Spacing.Space1.dp,
                                ),
                            ) {
                                if (recent.isNotEmpty()) {
                                    item(key = "recent_header") {
                                        AeModelSectionLabel("Recently used")
                                    }
                                    items(
                                        recent,
                                        key = { "recent_${it.model.providerID}_${it.model.id}" },
                                    ) { entry ->
                                        AeModelRow(
                                            model = entry.model,
                                            current = state.current,
                                            switching = state.switching,
                                            tagPrefix = "recent_model",
                                            onClick = { onSelect(entry.model, entry.ref.variant) },
                                            onVariant = { variant -> onSelect(entry.model, variant) },
                                        )
                                    }
                                }
                                groups.forEach { group ->
                                    item(key = "group_${group.providerID}") {
                                        AeModelSectionLabel(group.label)
                                    }
                                    items(
                                        group.models,
                                        key = { "model_${it.providerID}_${it.id}" },
                                    ) { model ->
                                        AeModelRow(
                                            model = model,
                                            current = state.current,
                                            switching = state.switching,
                                            tagPrefix = "model",
                                            onClick = { onSelect(model, null) },
                                            onVariant = { variant -> onSelect(model, variant) },
                                        )
                                    }
                                }
                            }
                        }
                    } else if (!state.loading && state.error == null) {
                        Text(
                            "No models found",
                            style = AeTheme.type.body,
                            color = AeTheme.colors.inkMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AeModelSectionLabel(label: String) {
    Text(
        label,
        modifier = Modifier.padding(
            top = DesignTokens.Spacing.Space3.dp,
            bottom = DesignTokens.Spacing.Space1.dp,
        ),
        style = AeTheme.type.caption,
        color = AeTheme.colors.inkMuted,
    )
}

@Composable
private fun AeModelRow(
    model: ModelInfo,
    current: ModelRef?,
    switching: ModelRef?,
    tagPrefix: String,
    onClick: () -> Unit,
    onVariant: (String) -> Unit,
) {
    val currentHere = current != null &&
        current.providerID == model.providerID &&
        current.id == model.id
    val currentVariant = if (currentHere) normalizedModelVariant(current?.variant) else null
    val variants = if (model.variants.isEmpty()) {
        emptyList()
    } else {
        listOf(DEFAULT_MODEL_VARIANT) + model.variants.filterNot {
            it == DEFAULT_MODEL_VARIANT
        }
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_${model.providerID}_${model.id}")
            .clickable(enabled = switching == null, role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        color = if (currentHere) AeTheme.colors.primarySoft else AeTheme.colors.surfaceSunken,
        contentColor = AeTheme.colors.ink,
        border = BorderStroke(
            1.dp,
            if (currentHere) AeTheme.colors.primary else AeTheme.colors.line,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = DesignTokens.Spacing.Space3.dp,
                    vertical = DesignTokens.Spacing.Space2.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
            ) {
                Text(
                    model.name,
                    modifier = Modifier.weight(1f),
                    style = AeTheme.type.body,
                    color = AeTheme.colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (currentHere) {
                    Text(
                        "Current",
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.primary,
                    )
                }
            }
            if (variants.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
                ) {
                    variants.forEach { variant ->
                        AeVariantChip(
                            label = variantLabel(variant),
                            selected = currentHere && currentVariant == variant,
                            enabled = switching == null,
                            tag = "${tagPrefix}_variant_${model.providerID}_${model.id}_$variant",
                            onClick = { onVariant(variant) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AeVariantChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .testTag(tag)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        color = if (selected) AeTheme.colors.primarySoft else AeTheme.colors.surfaceRaised,
        contentColor = if (selected) AeTheme.colors.primary else AeTheme.colors.inkMuted,
        border = BorderStroke(
            1.dp,
            if (selected) AeTheme.colors.primary else AeTheme.colors.line,
        ),
    ) {
        Text(
            label,
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space2.dp,
                vertical = DesignTokens.Spacing.Space1.dp,
            ),
            style = AeTheme.type.caption,
            color = if (selected) AeTheme.colors.primary else AeTheme.colors.inkMuted,
        )
    }
}

private fun variantLabel(variant: String): String =
    if (variant == DEFAULT_MODEL_VARIANT) {
        "Default"
    } else {
        variant.replaceFirstChar { it.uppercase() }
    }
