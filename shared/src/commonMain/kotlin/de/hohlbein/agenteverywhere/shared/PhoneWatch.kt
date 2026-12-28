package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CancellationException

const val WATCH_POLL_MS = 1_000L
const val WATCH_IDLE_POLL_MS = 10_000L
const val WATCH_ANSWER_TIMEOUT_MS = 5 * 60_000L
private const val WATCH_HISTORY_LIMIT = 5
private const val NO_ANSWER_BASELINE = "no-answer"

enum class WatchConnection { WATCHING, BRIDGE_OFFLINE, VPN_OFFLINE }

/** One device-local session the phone foreground service watches. */
data class WatchSession(
    val id: String,
    val title: String = "",
    val kind: SessionKind = SessionKind.GENERAL,
)

data class WatchState(
    val connection: WatchConnection = WatchConnection.WATCHING,
    val sessionCount: Int = 0,
    val pending: Set<String> = emptySet(),
    val timedOut: Set<String> = emptySet(),
)

fun watchStatusText(state: WatchState, timeoutMs: Long = WATCH_ANSWER_TIMEOUT_MS): String {
    val minutes = (timeoutMs / 60_000L).coerceAtLeast(1L)
    return when {
        state.connection == WatchConnection.VPN_OFFLINE -> "VPN offline"
        state.connection == WatchConnection.BRIDGE_OFFLINE -> "Bridge unreachable"
        state.timedOut.isNotEmpty() -> "No answer after $minutes minutes"
        state.pending.isNotEmpty() -> "Waiting for an answer"
        state.sessionCount == 0 -> "No sessions to watch"
        state.sessionCount == 1 -> "Watching 1 session"
        else -> "Watching ${state.sessionCount} sessions"
    }
}

data class WatchSnapshot(
    val seen: Map<String, String> = emptyMap(),
    val pendingSince: Map<String, Long> = emptyMap(),
    val timedOut: Set<String> = emptySet(),
)

fun Message.watchAnswerKey(): String = "$time|${text.hashCode()}|${text.length}"

/**
 * Polls the bridge turn state of the phone's local sessions and reports an answer once
 * when a pending turn ends. [step] is synchronous and runs on the caller's IO thread.
 */
class PhoneWatcher(
    private val client: ChatHistoryApi,
    private val timeoutMs: Long = WATCH_ANSWER_TIMEOUT_MS,
    private val clock: () -> Long = { currentTimeMillis() },
) {
    var snapshot: WatchSnapshot = WatchSnapshot()
        private set
    var state: WatchState = WatchState()
        private set

    fun restore(snapshot: WatchSnapshot) {
        this.snapshot = snapshot
    }

    fun step(
        sessions: List<WatchSession>,
        vpnConnected: Boolean,
        onAnswer: (WatchSession, Message) -> Unit = { _, _ -> },
        onTimeout: (WatchSession) -> Unit = { _ -> },
    ): WatchState {
        val now = clock()
        val known = sessions.associateBy { it.id }
        val seen = snapshot.seen.filterKeys { it in known }.toMutableMap()
        val pendingSince = snapshot.pendingSince.filterKeys { it in known }.toMutableMap()
        val timedOut = snapshot.timedOut.filter { it in known }.toMutableSet()
        var reachable = true

        fun checkTimeout(session: WatchSession) {
            val started = pendingSince[session.id] ?: return
            if (session.id !in timedOut && now - started >= timeoutMs) {
                timedOut.add(session.id)
                onTimeout(session)
            }
        }

        // A BridgeResponseException is a definite answer from a reachable bridge; a 5xx
        // or a broken 200 response can be transient and deserves another poll.
        fun isDefinitiveRejection(failure: Throwable): Boolean =
            failure is BridgeResponseException && failure.status in 400..499

        fun seedBaseline(session: WatchSession): Boolean {
            val history = try {
                client.history(session.id, limit = WATCH_HISTORY_LIMIT)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (failure.isBridgeUnreachable()) {
                    reachable = false
                    return false
                }
                if (!isDefinitiveRejection(failure)) return false
                seen[session.id] = NO_ANSWER_BASELINE
                return true
            }
            val answer = history.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }
            seen[session.id] = answer?.watchAnswerKey() ?: NO_ANSWER_BASELINE
            return true
        }

        // Runs on every poll without a pending turn: a turn can start and end between two
        // idle polls, so the pending flag alone misses it. The answer key catches it.
        fun finishTurn(session: WatchSession) {
            val history = try {
                client.history(session.id, limit = WATCH_HISTORY_LIMIT)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (failure.isBridgeUnreachable()) {
                    reachable = false
                    return
                }
                if (!isDefinitiveRejection(failure)) return
                pendingSince.remove(session.id)
                timedOut.remove(session.id)
                return
            }
            pendingSince.remove(session.id)
            timedOut.remove(session.id)
            val answer = history.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }
                ?: return
            val key = answer.watchAnswerKey()
            val previous = seen[session.id]
            seen[session.id] = key
            // Without a baseline the answer may be older than the turn we saw pending.
            if (previous != null && previous != key) onAnswer(session, answer)
        }

        if (vpnConnected) {
            for (session in sessions) {
                if (session.id !in seen && !seedBaseline(session)) {
                    if (!reachable) break
                    continue
                }
                val result = try {
                    Result.success(client.pendingTurn(session.id))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Result.failure(failure)
                }
                if (result.isFailure) {
                    val failure = result.exceptionOrNull()!!
                    if (failure.isBridgeUnreachable()) {
                        reachable = false
                        break
                    }
                    finishTurn(session)
                    if (!reachable) break
                } else if (result.getOrNull() != null) {
                    if (session.id !in pendingSince) {
                        pendingSince[session.id] = now
                        timedOut.remove(session.id)
                    }
                    checkTimeout(session)
                } else {
                    finishTurn(session)
                    if (!reachable) break
                }
            }
        }
        // A pending answer also times out while the VPN or bridge is unreachable.
        for (session in sessions) checkTimeout(session)

        snapshot = WatchSnapshot(seen, pendingSince, timedOut)
        state = WatchState(
            connection = when {
                !vpnConnected -> WatchConnection.VPN_OFFLINE
                !reachable -> WatchConnection.BRIDGE_OFFLINE
                else -> WatchConnection.WATCHING
            },
            sessionCount = sessions.size,
            pending = pendingSince.keys.toSet(),
            timedOut = timedOut.toSet(),
        )
        return state
    }
}
