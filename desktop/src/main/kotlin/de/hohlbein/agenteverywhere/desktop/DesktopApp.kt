package de.hohlbein.agenteverywhere.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.unit.dp
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.DesignTokens
import de.hohlbein.agenteverywhere.shared.FileChatCacheStore
import de.hohlbein.agenteverywhere.shared.FileChatListStore
import de.hohlbein.agenteverywhere.shared.FileModelRecentsStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.SessionsFlow
import de.hohlbein.agenteverywhere.shared.lavishPageUrl
import de.hohlbein.agenteverywhere.shared.ui.AeSessionsScreen
import de.hohlbein.agenteverywhere.shared.ui.AeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DesktopApp() {
    val store = remember { DesktopSettingsStore() }
    var settings by remember(store) { mutableStateOf(store.load()) }
    var showSettings by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }

    if (showSettings) {
        DesktopSettingsScreen(
            settings = settings,
            saveError = saveError,
            onSave = { updated ->
                val normalized = updated.normalized()
                store.save(normalized)
                    .onSuccess {
                        settings = normalized
                        saveError = null
                        showSettings = false
                    }
                    .onFailure {
                        saveError = "Could not save settings: ${it.message ?: "unknown error"}"
                    }
            },
            onCancel = {
                saveError = null
                showSettings = false
            },
        )
    } else {
        val client = remember(settings) { HttpBridgeClient(settings.bridgeUrl) }
        DesktopScreens(
            client = client,
            settings = settings,
            onOpenSettings = {
                saveError = null
                showSettings = true
            },
        )
    }
}

@Composable
private fun DesktopScreens(
    client: BridgeClient,
    settings: DesktopSettings,
    onOpenSettings: () -> Unit,
) {
    var state by remember(client) { mutableStateOf(PhoneSessionsState()) }
    var openSession by remember(client) { mutableStateOf<Session?>(null) }
    val scope = rememberCoroutineScope()
    val chatCache = remember { FileChatCacheStore(defaultDesktopChatCacheDir()) }
    val chatList = remember { FileChatListStore(defaultDesktopChatListFile()) }
    val modelRecents = remember { FileModelRecentsStore(defaultDesktopModelRecentsFile()) }
    val flow = remember(client, chatCache, chatList, settings.channel) {
        SessionsFlow(
            client = client,
            channel = settings.channel,
            device = "desktop",
            scope = scope,
            onState = { state = it },
            onOpen = { openSession = it },
            cache = chatCache,
            localList = chatList,
        )
    }

    LaunchedEffect(client) {
        flow.load()
    }

    val active = openSession
    val cached = active?.let { state.find(it.id) }
    val session = if (active != null && cached != null) {
        active.copy(
            title = active.title.ifBlank { cached.title },
            page = cached.lavishPageUrl() ?: active.lavishPageUrl(),
            pages = cached.pages.ifEmpty { active.pages },
        )
    } else {
        active
    }
    if (session != null) {
        LaunchedEffect(session.id, settings.channel) {
            withContext(Dispatchers.IO) {
                runCatching { client.setChannel(session.id, settings.channel) }
            }
        }
        val backToList = {
            openSession = null
            flow.load()
        }
        if (session.kind == SessionKind.DECISION) {
            DesktopDecisionPage(
                sessionId = session.id,
                sessionTitle = session.title,
                client = client,
                onBack = backToList,
            )
        } else {
            DesktopChatScreen(
                session = session,
                client = client,
                onBack = backToList,
                cache = chatCache,
                modelRecents = modelRecents,
            )
        }
    } else {
        AeSessionsScreen(
            state = state,
            client = client,
            versionInfo = desktopVersionInfo,
            vpnConnected = true,
            onRetryLoad = { flow.load() },
            onCreate = { flow.create() },
            onOpen = { flow.open(it) },
            onAddExisting = { flow.addExisting(it) },
            onRequestDelete = { flow.requestDelete(it.id) },
            onConfirmDelete = { flow.confirmDelete() },
            onCancelDelete = { flow.cancelDelete() },
            contentPadding = DesignTokens.Spacing.Space6.dp,
            headerActions = {
                TextButton(onClick = { flow.load() }, enabled = !state.loading) {
                    Text("Refresh", style = AeTheme.type.label)
                }
                TextButton(onClick = onOpenSettings) {
                    Text("Settings", style = AeTheme.type.label)
                }
            },
        )
    }
}
