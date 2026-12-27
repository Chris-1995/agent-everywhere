package de.hohlbein.agenteverywhere

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import de.hohlbein.agenteverywhere.shared.AppVersionInfo
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.FileChatCacheStore
import de.hohlbein.agenteverywhere.shared.FileChatListStore
import de.hohlbein.agenteverywhere.shared.FileModelRecentsStore
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.SessionToolCall
import de.hohlbein.agenteverywhere.shared.SessionsFlow
import de.hohlbein.agenteverywhere.shared.hasRunTree
import de.hohlbein.agenteverywhere.shared.lavishPageUrl
import de.hohlbein.agenteverywhere.shared.ui.AeSessionTreeScreen
import de.hohlbein.agenteverywhere.shared.ui.AeSessionsScreen
import de.hohlbein.agenteverywhere.shared.ui.rememberReconnect
import java.io.File

private const val PHONE_CHANNEL = "phone"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneApp(
    client: BridgeClient,
    initialSession: Session? = null,
    openRequest: Int = 0,
    vpnConnectedOverride: Boolean? = null,
) {
    var state by remember { mutableStateOf(PhoneSessionsState()) }
    var openSession by remember { mutableStateOf(initialSession) }
    val batteryExempt = rememberBatteryOptimizationIgnored()
    var batteryDialogOpen by remember { mutableStateOf(false) }
    var treeSession by remember { mutableStateOf<Session?>(null) }
    var treeCall by remember { mutableStateOf<SessionToolCall?>(null) }
    val versionInfo = remember {
        AppVersionInfo(
            versionCode = BuildConfig.VERSION_CODE,
            versionName = BuildConfig.VERSION_NAME,
            buildDate = BuildConfig.BUILD_DATE,
        )
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val chatCache = remember(context) {
        FileChatCacheStore(File(context.filesDir, "chat-cache").toPath())
    }
    val chatList = remember(context) {
        FileChatListStore(File(context.filesDir, "local-chats.json").toPath())
    }
    val modelRecents = remember(context) {
        FileModelRecentsStore(File(context.filesDir, "model-recents.json").toPath())
    }
    val flow = remember(client, chatCache, chatList) {
        SessionsFlow(
            client = client,
            channel = PHONE_CHANNEL,
            scope = scope,
            onState = { state = it },
            onOpen = { openSession = it },
            cache = chatCache,
            localList = chatList,
        )
    }

    val detectedVpn = rememberVpnConnection()
    val vpnConnected = vpnConnectedOverride ?: detectedVpn
    rememberReconnect(
        vpnConnected = vpnConnected,
        loaded = state.loaded,
        unreachable = state.unreachable,
    ) { flow.load() }

    LaunchedEffect(Unit) {
        flow.load()
    }

    LaunchedEffect(openRequest) {
        initialSession?.let { flow.open(it) }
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
    val tree = treeSession
    BackHandler(enabled = tree != null && session == null) {
        if (treeCall != null) {
            treeCall = null
        } else {
            treeSession = null
        }
    }
    if (session != null) {
        SessionPresence(session.id)
        val backToList = {
            openSession = null
            flow.load()
        }
        if (session.kind == SessionKind.DECISION) {
            DecisionPage(
                sessionId = session.id,
                client = client,
                onBack = backToList,
                vpnConnectedOverride = vpnConnected,
            )
        } else {
            PhoneChatScreen(
                session = session,
                client = client,
                vpnConnected = vpnConnected,
                onBack = backToList,
                cache = chatCache,
                modelRecents = modelRecents,
            )
        }
    } else if (tree != null) {
        AeSessionTreeScreen(
            parent = tree,
            client = client,
            onBack = {
                treeCall = null
                treeSession = null
            },
            onOpenSession = { selected ->
                treeCall = null
                treeSession = null
                flow.open(selected)
            },
            selectedCall = treeCall,
            onSelectCall = { treeCall = it },
        )
    } else {
        if (batteryDialogOpen) {
            BatteryExemptionDialog(onDismiss = { batteryDialogOpen = false })
        }
        PullToRefreshBox(
            isRefreshing = state.loading,
            onRefresh = { flow.load() },
            modifier = Modifier.fillMaxSize(),
            indicator = {},
        ) {
            AeSessionsScreen(
                state = state,
                client = client,
                versionInfo = versionInfo,
                vpnConnected = vpnConnected,
                onRetryLoad = { flow.load() },
                onCreate = { flow.create() },
                onOpen = { selected ->
                    if (selected.hasRunTree(state.sessions.orEmpty())) {
                        treeCall = null
                        treeSession = selected
                    } else {
                        flow.open(selected)
                    }
                },
                onAddExisting = { flow.addExisting(it) },
                onRequestDelete = { flow.requestDelete(it.id) },
                onConfirmDelete = { flow.confirmDelete() },
                onCancelDelete = { flow.cancelDelete() },
                banner = {
                    if (!batteryExempt) {
                        BatteryExemptionBanner(onClick = { batteryDialogOpen = true })
                    }
                },
            )
        }
    }
}
