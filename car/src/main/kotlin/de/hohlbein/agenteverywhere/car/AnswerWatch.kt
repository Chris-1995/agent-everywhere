package de.hohlbein.agenteverywhere.car

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import de.hohlbein.agenteverywhere.shared.AnswerSeenStore
import de.hohlbein.agenteverywhere.shared.AnswerWatcher
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.FileAnswerSeenStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.answerFingerprint
import de.hohlbein.agenteverywhere.shared.debugBridgeUrl
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Job id of the periodic answer watch; the E2E forces a run with it. */
const val ANSWER_WATCH_JOB_ID = 165

// 15 minutes is the shortest period Android allows for a JobScheduler job.
private const val ANSWER_WATCH_INTERVAL_MS = 15 * 60_000L
private const val ANSWER_WATCH_LIMIT = 10
private const val ANSWER_WATCH_HISTORY = 5
private const val ANSWER_WATCH_FILE = "answer-watch.json"

/** Which session chat is on screen, so its answer cards stay on the low channel. */
fun interface ChatVisibility {
    fun isOpen(sessionId: String): Boolean
}

/** The chats on screen right now, one per surface. */
object VisibleChat : ChatVisibility {
    @Volatile
    var carSessionId: String? = null

    @Volatile
    var phoneSessionId: String? = null

    /** Phone-side presence helper (main #200): marks a session opened/closed. */
    fun opened(sessionId: String) {
        phoneSessionId = sessionId
    }

    fun closed(sessionId: String) {
        if (phoneSessionId == sessionId) phoneSessionId = null
    }

    override fun isOpen(sessionId: String): Boolean =
        carSessionId == sessionId || phoneSessionId == sessionId
}

/** Schedules the periodic answer watch; the system keeps it across reboots. */
fun scheduleAnswerWatch(context: Context) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    // Scheduling again restarts the period, so an often-opened app would postpone it forever.
    if (scheduler.getPendingJob(ANSWER_WATCH_JOB_ID) != null) return
    val job = JobInfo.Builder(
        ANSWER_WATCH_JOB_ID,
        ComponentName(context, AnswerWatchJobService::class.java),
    )
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPeriodic(ANSWER_WATCH_INTERVAL_MS)
        .setPersisted(true)
        .build()
    val result = runCatching { scheduler.schedule(job) }
    if (result.isFailure) {
        Log.w(TAG, "Answer watch could not be scheduled", result.exceptionOrNull())
    } else if (result.getOrNull() != JobScheduler.RESULT_SUCCESS) {
        Log.w(TAG, "Answer watch could not be scheduled (result=${result.getOrNull()})")
    }
}

fun answerWatchStore(context: Context): AnswerSeenStore =
    FileAnswerSeenStore(File(context.filesDir, ANSWER_WATCH_FILE).toPath())

private fun bridgeUrl(context: Context): String =
    debugBridgeUrl(context) ?: NotificationReplyService.bridgeUrl

/**
 * One background poll against the bridge: posts a MessagingStyle card per session whose
 * newest agent answer is new. Returns the posted session ids.
 */
fun pollAnswerWatch(
    context: Context,
    client: BridgeClient = HttpBridgeClient(bridgeUrl(context)),
    watcher: AnswerWatcher = AnswerWatcher(answerWatchStore(context)),
    visibility: ChatVisibility = VisibleChat,
): List<String> {
    if (!notificationsAllowed(context)) {
        // Keep the fingerprints as they are, so a later grant still reports the answers
        // that arrived meanwhile instead of losing them.
        Log.w(TAG, "Answer watch skipped: notifications are disabled")
        return emptyList()
    }
    val sessions = runCatching {
        client.sessionsWithMessages(limit = ANSWER_WATCH_LIMIT, historyLimit = ANSWER_WATCH_HISTORY)
    }.getOrElse {
        Log.w(TAG, "Answer watch could not reach the bridge", it)
        return emptyList()
    }
    return watcher.pollAndDeliver(
        sessions,
        isPending = { client.pendingTurn(it) != null },
        deliver = { postBackgroundAnswer(context, it, visibility) },
    ).map { it.id }
}

private fun postBackgroundAnswer(
    context: Context,
    session: Session,
    visibility: ChatVisibility,
): Boolean {
    val messages = session.messages.filter { it.text.isNotBlank() }
    val answer = messages.lastOrNull { it.role == "assistant" } ?: return false
    return postAnswerNotification(
        context = context,
        sessionId = session.id,
        title = sessionTitle(session.title),
        messages = messages,
        kind = session.kind,
        onlyAlertOnce = true,
        quiet = visibility.isOpen(session.id),
        fingerprint = answerFingerprint(answer),
    )
}

private val answerStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Records a handled answer without blocking the caller; the watch store is a file. */
private fun rememberHandledAnswer(context: Context, sessionId: String, fingerprint: String) {
    answerStoreScope.launch {
        runCatching { AnswerWatcher(answerWatchStore(context)).markHandled(sessionId, fingerprint) }
    }
}

/**
 * Posts the card for an answer the app already saw and records it, so the next background
 * poll neither repeats the card nor leaves mark-as-read without a fingerprint.
 */
fun postAnswerAndRemember(
    context: Context,
    sessionId: String,
    title: String,
    answer: Message,
    kind: SessionKind? = null,
    visibility: ChatVisibility = VisibleChat,
) {
    val fingerprint = answerFingerprint(answer)
    val posted = postAnswerNotification(
        context = context,
        sessionId = sessionId,
        title = title,
        messages = listOf(answer),
        kind = kind,
        onlyAlertOnce = true,
        quiet = visibility.isOpen(sessionId),
        fingerprint = fingerprint,
    )
    if (posted) rememberHandledAnswer(context, sessionId, fingerprint)
}

/** Runs one poll off the main thread and releases the job when it is done. */
class AnswerWatchJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val context = applicationContext
        Thread {
            runCatching { pollAnswerWatch(context) }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}
