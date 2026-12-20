package de.hohlbein.agenteverywhere

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.SessionsFlow
import de.hohlbein.agenteverywhere.shared.ui.AeSessionsScreen
import de.hohlbein.agenteverywhere.shared.ui.rememberReconnect

private const val PHONE_CHANNEL = "phone"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneApp(
    client: BridgeClient,
    initialSession: Session? = null,
    openRequest: Int = 0,
) {
    var state by remember { mutableStateOf(PhoneSessionsState()) }
    var openSession by remember { mutableStateOf(initialSession) }
    var pullRefreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val flow = remember(client) {
        SessionsFlow(
            client = client,
            channel = PHONE_CHANNEL,
            scope = scope,
            onState = { state = it },
            onOpen = { openSession = it },
        )
    }

    val vpnConnected = rememberVpnConnection()
    rememberReconnect(
        vpnConnected = vpnConnected,
        loaded = state.loaded,
        unreachable = state.unreachable,
    ) { flow.load() }

    LaunchedEffect(Unit) {
        flow.load()
    }

    LaunchedEffect(state.loading) {
        if (!state.loading) pullRefreshing = false
    }

    LaunchedEffect(openSession) {
        if (openSession != null) pullRefreshing = false
    }

    LaunchedEffect(openRequest) {
        if (initialSession != null) openSession = initialSession
    }

    LaunchedEffect(state.createDirectly, openSession == null) {
        if (state.createDirectly && openSession == null) flow.create()
    }

    val session = openSession
    if (session != null) {
        val backToList = {
            openSession = null
            flow.load()
        }
        if (session.kind == SessionKind.DECISION) {
            DecisionPage(
                sessionId = session.id,
                client = client,
                onBack = backToList,
            )
        } else {
            PhoneChatScreen(
                session = session,
                client = client,
                vpnConnected = vpnConnected,
                onBack = backToList,
            )
        }
    } else {
        val pullState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = pullRefreshing,
            onRefresh = {
                pullRefreshing = true
                flow.load()
            },
            state = pullState,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = pullRefreshing,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .then(
                            if (pullRefreshing) {
                                Modifier.testTag("pull_refresh_indicator")
                            } else {
                                Modifier
                            },
                        ),
                )
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            AeSessionsScreen(
                state = state,
                vpnConnected = vpnConnected,
                onRetryLoad = { flow.load() },
                onCreate = { flow.create() },
                onOpen = { openSession = it },
                onRequestDelete = { flow.requestDelete(it.id) },
                onConfirmDelete = { flow.confirmDelete() },
                onCancelDelete = { flow.cancelDelete() },
            )
        }
    }
}
