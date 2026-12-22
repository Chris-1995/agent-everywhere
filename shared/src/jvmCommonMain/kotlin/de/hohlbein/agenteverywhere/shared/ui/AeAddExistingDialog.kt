package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.ADD_EXISTING_PREFETCH
import de.hohlbein.agenteverywhere.shared.AddExistingFlow
import de.hohlbein.agenteverywhere.shared.AddExistingState
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.NO_MESSAGES_PREVIEW
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.latestMessagePreviewInlines

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AeAddExistingDialog(
    client: BridgeClient,
    onDismiss: () -> Unit,
    onSelect: (Session) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(AddExistingState()) }
    val flow = remember(client, scope) {
        AddExistingFlow(
            client = client,
            scope = scope,
            onState = { state = it },
        )
    }
    LaunchedEffect(flow) {
        flow.load()
    }

    BasicAlertDialog(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.padding(horizontal = DesignTokens.Spacing.Space4.dp)) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .testTag("add_existing_dialog"),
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
                            "Add Existing",
                            modifier = Modifier.weight(1f),
                            style = AeTheme.type.title,
                            color = AeTheme.colors.ink,
                        )
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("add_existing_close"),
                        ) {
                            Text("Close", style = AeTheme.type.label)
                        }
                    }
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = { query -> flow.setQuery(query) },
                        modifier = Modifier.fillMaxWidth().testTag("add_existing_search"),
                        placeholder = { Text("Search by title", style = AeTheme.type.body) },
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
                    val visible = state.visibleSessions
                    when {
                        state.loading && state.sessions.isEmpty() -> Row(
                            modifier = Modifier.fillMaxWidth().padding(
                                vertical = DesignTokens.Spacing.Space6.dp,
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(DesignTokens.Spacing.Space4.dp)
                                    .testTag("add_existing_loading"),
                                color = AeTheme.colors.primary,
                                strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
                            )
                        }
                        state.error != null && state.sessions.isEmpty() ->
                            Box(modifier = Modifier.fillMaxWidth().testTag("add_existing_error")) {
                                AeErrorRow(
                                    message = state.error.orEmpty(),
                                    onAction = { flow.retry() },
                                )
                            }
                        state.empty -> Text(
                            if (state.query.isBlank()) "No server sessions" else "No sessions found",
                            modifier = Modifier
                                .padding(vertical = DesignTokens.Spacing.Space4.dp)
                                .testTag("add_existing_empty"),
                            style = AeTheme.type.body,
                            color = AeTheme.colors.inkMuted,
                        )
                        else -> {
                            val listState = rememberLazyListState()
                            val lastVisible by remember {
                                derivedStateOf {
                                    listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                                }
                            }
                            LaunchedEffect(
                                lastVisible,
                                visible.size,
                                state.hasMore,
                                state.loading,
                                state.loadingMore,
                                state.error,
                            ) {
                                if (!state.loading && !state.loadingMore && state.hasMore &&
                                    state.error == null &&
                                    (visible.isEmpty() ||
                                        lastVisible >= visible.size - ADD_EXISTING_PREFETCH)
                                ) {
                                    flow.loadMore()
                                }
                            }
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 480.dp)
                                    .testTag("add_existing_list"),
                                verticalArrangement = Arrangement.spacedBy(
                                    DesignTokens.Spacing.Space2.dp,
                                ),
                            ) {
                                items(visible, key = { it.id }) { session ->
                                    AeAddExistingRow(
                                        session = session,
                                        onClick = { onSelect(session) },
                                    )
                                }
                                if (state.loadingMore) {
                                    item(key = "loading_more") {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = DesignTokens.Spacing.Space2.dp)
                                                .testTag("add_existing_loading_more"),
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(
                                                    DesignTokens.Spacing.Space4.dp,
                                                ),
                                                color = AeTheme.colors.primary,
                                                strokeWidth = (DesignTokens.Spacing.Space1 / 2f).dp,
                                            )
                                        }
                                    }
                                }
                                state.error?.let { message ->
                                    item(key = "error") {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("add_existing_error"),
                                        ) {
                                            AeErrorRow(
                                                message = message,
                                                onAction = { flow.retry() },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AeAddExistingRow(
    session: Session,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("add_existing_row_${session.id}")
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Small.dp),
        color = AeTheme.colors.surfaceSunken,
        contentColor = AeTheme.colors.ink,
        border = BorderStroke(1.dp, AeTheme.colors.line),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = DesignTokens.Spacing.Space3.dp,
                    vertical = DesignTokens.Spacing.Space2.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
        ) {
            Icon(
                imageVector = AeIcons.session(session.kind),
                contentDescription = session.kind.wire,
                modifier = Modifier.size(DesignTokens.Spacing.Space6.dp),
                tint = AeTheme.colors.inkMuted,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    if (session.title.isNotBlank()) {
                        Text(
                            session.title,
                            modifier = Modifier.weight(1f),
                            style = AeTheme.type.label,
                            color = AeTheme.colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f))
                    }
                    if (session.updated > 0) {
                        Text(
                            formatTime(session.updated),
                            style = AeTheme.type.caption,
                            color = AeTheme.colors.inkMuted,
                        )
                    }
                }
                val preview = remember(session.messages) {
                    latestMessagePreviewInlines(session.messages)
                }
                if (preview == null) {
                    Text(
                        NO_MESSAGES_PREVIEW,
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    AeMarkdownInlineText(
                        inlines = preview,
                        modifier = Modifier.fillMaxWidth(),
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
