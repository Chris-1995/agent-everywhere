package de.hohlbein.agenteverywhere.shared.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionToolCall
import de.hohlbein.agenteverywhere.shared.SessionTree
import de.hohlbein.agenteverywhere.shared.SessionTreeApi
import de.hohlbein.agenteverywhere.shared.ioDispatcher
import kotlinx.coroutines.withContext

private const val TREE_DEPTH_LIMIT = 1

@Composable
fun AeSessionTreeScreen(
    parent: Session,
    client: SessionTreeApi,
    onBack: () -> Unit,
    onOpenSession: (Session) -> Unit,
    selectedCall: SessionToolCall? = null,
    onSelectCall: (SessionToolCall?) -> Unit = {},
    contentPadding: Dp = DesignTokens.Spacing.Space4.dp,
) {
    var tree by remember(parent.id) { mutableStateOf<SessionTree?>(null) }
    var loading by remember(parent.id) { mutableStateOf(true) }
    var loadError by remember(parent.id) { mutableStateOf<String?>(null) }
    val toolCalls = remember(parent.id) { mutableStateMapOf<String, List<SessionToolCall>>() }
    LaunchedEffect(parent.id) {
        loading = true
        loadError = null
        toolCalls.clear()
        val result = withContext(ioDispatcher) {
            runCatching {
                client.sessionTree(parent.id) ?: SessionTree(
                    session = parent,
                    toolCalls = mapOf(
                        parent.id to client.sessionDetail(parent.id)?.toolCalls.orEmpty(),
                    ),
                )
            }
        }
        val loaded = result.getOrNull()
        tree = loaded
        loaded?.toolCalls?.forEach { (id, calls) -> toolCalls[id] = calls }
        loadError = result.exceptionOrNull()?.message
        loading = false
    }
    val call = selectedCall
    if (call != null) {
        AeToolCallOutputScreen(
            call = call,
            onBack = { onSelectCall(null) },
            contentPadding = contentPadding,
        )
        return
    }
    val current = tree?.session ?: parent
    val children = tree?.children.orEmpty()
    val depthLimit = tree?.depthLimit ?: TREE_DEPTH_LIMIT
    val callsLoaded = toolCalls.containsKey(current.id) &&
        children.all { toolCalls.containsKey(it.id) }
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AeTheme.colors.surface,
        contentColor = AeTheme.colors.ink,
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 960.dp)
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    androidx.compose.material3.TextButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("tree_back"),
                    ) {
                        Text("Back", style = AeTheme.type.label)
                    }
                    if (current.title.isNotBlank()) {
                        Text(
                            current.title,
                            modifier = Modifier.weight(1f).testTag("tree_header"),
                            style = AeTheme.type.title,
                            color = AeTheme.colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
                Text(
                    "Depth limit: $depthLimit ${if (depthLimit == 1) "level" else "levels"}",
                    modifier = Modifier.testTag("tree_depth_limit"),
                    style = AeTheme.type.caption,
                    color = AeTheme.colors.inkMuted,
                )
                if (loading) {
                    Row(
                        modifier = Modifier.fillMaxWidth().testTag("tree_loading"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(DesignTokens.Spacing.Space4.dp))
                        Text("Loading run", style = AeTheme.type.caption, color = AeTheme.colors.inkMuted)
                    }
                }
                loadError?.let {
                    Text(
                        it,
                        modifier = Modifier.testTag("tree_error"),
                        style = AeTheme.type.caption,
                        color = AeTheme.colors.danger,
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("tree_list"),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    item(key = "parent_${current.id}") {
                        LaunchedEffect(current.id) {
                            if (!toolCalls.containsKey(current.id)) {
                                toolCalls[current.id] = loadSessionToolCalls(client, current.id)
                            }
                        }
                        AeTreeSessionRow(
                            session = current,
                            indent = 0,
                            onClick = { onOpenSession(current) },
                            tag = "tree_session_${current.id}",
                        )
                    }
                    items(
                        toolCalls[current.id].orEmpty(),
                        key = { "tool_${current.id}_${it.id}_${it.time}_${it.command.hashCode()}" },
                    ) { tool ->
                        AeTreeToolCallRow(
                            call = tool,
                            indent = 1,
                            onClick = { onSelectCall(tool) },
                        )
                    }
                    children.forEach { child ->
                        item(key = "child_${child.id}") {
                            LaunchedEffect(child.id) {
                                if (!toolCalls.containsKey(child.id)) {
                                    toolCalls[child.id] = loadSessionToolCalls(client, child.id)
                                }
                            }
                            AeTreeSessionRow(
                                session = child,
                                indent = 1,
                                onClick = { onOpenSession(child) },
                                tag = "tree_session_${child.id}",
                            )
                        }
                        items(
                            toolCalls[child.id].orEmpty(),
                            key = { "tool_${child.id}_${it.id}_${it.time}_${it.command.hashCode()}" },
                        ) { tool ->
                            AeTreeToolCallRow(
                                call = tool,
                                indent = 2,
                                onClick = { onSelectCall(tool) },
                            )
                        }
                    }
                    if (!loading && children.isEmpty() && callsLoaded && toolCalls.values.all { it.isEmpty() }) {
                        item(key = "empty") {
                            Text(
                                "No child sessions or shell calls.",
                                modifier = Modifier.padding(start = DesignTokens.Spacing.Space4.dp),
                                style = AeTheme.type.caption,
                                color = AeTheme.colors.inkMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}

private suspend fun loadSessionToolCalls(
    client: SessionTreeApi,
    sessionId: String,
): List<SessionToolCall> = withContext(ioDispatcher) {
    runCatching {
        client.sessionToolCalls(sessionId)
            ?: client.sessionDetail(sessionId)?.toolCalls
            ?: emptyList()
    }.getOrDefault(emptyList())
}

@Composable
private fun AeTreeSessionRow(
    session: Session,
    indent: Int,
    onClick: () -> Unit,
    tag: String,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (DesignTokens.Spacing.Space4 * indent).dp)
            .testTag(tag)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = AeTheme.colors.surfaceRaised,
        contentColor = AeTheme.colors.ink,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space4.dp,
                vertical = DesignTokens.Spacing.Space3.dp,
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
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp)) {
                if (session.title.isNotBlank()) {
                    Text(
                        session.title,
                        style = AeTheme.type.label,
                        color = AeTheme.colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    listOfNotNull(
                        session.agent?.takeIf { it.isNotBlank() },
                        session.kind.wire,
                        session.status.takeIf { it.isNotBlank() },
                        session.updated.takeIf { it > 0 }?.let { formatTime(it) },
                    ).joinToString(" · "),
                    modifier = Modifier.testTag("${tag}_meta"),
                    style = AeTheme.type.caption,
                    color = AeTheme.colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AeTreeToolCallRow(
    call: SessionToolCall,
    indent: Int,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (DesignTokens.Spacing.Space4 * indent).dp)
            .testTag("tree_tool_${call.id.ifBlank { call.command.hashCode().toString() }}")
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
        color = AeTheme.colors.surfaceSunken,
        contentColor = AeTheme.colors.ink,
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.Space4.dp,
                vertical = DesignTokens.Spacing.Space3.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp),
        ) {
            Text(
                call.command.ifBlank { "shell" },
                style = AeTheme.type.label,
                color = AeTheme.colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    call.status.takeIf { it.isNotBlank() },
                    call.time.takeIf { it > 0 }?.let { formatTime(it) },
                ).joinToString(" · "),
                style = AeTheme.type.caption,
                color = AeTheme.colors.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AeToolCallOutputScreen(
    call: SessionToolCall,
    onBack: () -> Unit,
    contentPadding: Dp,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AeTheme.colors.surface,
        contentColor = AeTheme.colors.ink,
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 960.dp)
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    androidx.compose.material3.TextButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("tool_output_back"),
                    ) {
                        Text("Back", style = AeTheme.type.label)
                    }
                    Text(
                        "Shell call",
                        modifier = Modifier.weight(1f),
                        style = AeTheme.type.title,
                        color = AeTheme.colors.ink,
                    )
                }
                Text(
                    listOfNotNull(
                        call.status.takeIf { it.isNotBlank() },
                        call.time.takeIf { it > 0 }?.let { formatTime(it) },
                    ).joinToString(" · "),
                    style = AeTheme.type.caption,
                    color = AeTheme.colors.inkMuted,
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("tool_output"),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space2.dp),
                ) {
                    item(key = "command") {
                        AeToolOutputBlock(label = "Command", value = call.command)
                    }
                    item(key = "output") {
                        AeToolOutputBlock(label = "Output", value = call.output.ifBlank { "(no output)" })
                    }
                }
            }
        }
    }
}

@Composable
private fun AeToolOutputBlock(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.Space1.dp)) {
        Text(label, style = AeTheme.type.caption, color = AeTheme.colors.inkMuted)
        Surface(
            shape = RoundedCornerShape(DesignTokens.Radius.Medium.dp),
            color = AeTheme.colors.surfaceRaised,
            contentColor = AeTheme.colors.ink,
        ) {
            Text(
                value,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(DesignTokens.Spacing.Space3.dp)
                    .testTag("tool_output_${label.lowercase()}"),
                style = AeTheme.type.body,
                color = AeTheme.colors.ink,
            )
        }
    }
}
