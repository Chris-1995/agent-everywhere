package de.hohlbein.agenteverywhere.car

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import de.hohlbein.agenteverywhere.shared.AnswerSeenStore
import de.hohlbein.agenteverywhere.shared.AnswerWatcher
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.FileAnswerSeenStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.answerFingerprint
import de.hohlbein.agenteverywhere.shared.debugBridgeUrl
import java.io.File

/** Job id of the periodic answer watch; the E2E forces a run with it. */
const val ANSWER_WATCH_JOB_ID = 165

// 15 minutes is the shortest period Android allows for a JobScheduler job.
private const val ANSWER_WATCH_INTERVAL_MS = 15 * 60_000L
private const val ANSWER_WATCH_LIMIT = 10
private const val ANSWER_WATCH_HISTORY = 5
private const val ANSWER_WATCH_FILE = "answer-watch.json"

/** The chat on screen right now; its answer cards stay on the low-importance channel. */
object VisibleChat {
    @Volatile
    var sessionId: String? = null
}

/** Schedules the periodic answer watch; the system keeps it across reboots. */
fun scheduleAnswerWatch(context: Context) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    val job = JobInfo.Builder(
        ANSWER_WATCH_JOB_ID,
        ComponentName(context, AnswerWatchJobService::class.java),
    )
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPeriodic(ANSWER_WATCH_INTERVAL_MS)
        .setPersisted(true)
        .build()
    runCatching { scheduler.schedule(job) }
        .onFailure { Log.w(TAG, "Answer watch could not be scheduled", it) }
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
): List<String> {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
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
    return watcher.poll(sessions).mapNotNull { session ->
        if (postBackgroundAnswer(context, session)) session.id else null
    }
}

private fun postBackgroundAnswer(context: Context, session: Session): Boolean {
    val messages = session.messages.filter { it.text.isNotBlank() }
    val answer = messages.lastOrNull { it.role == "assistant" } ?: return false
    return postAnswerNotification(
        context = context,
        sessionId = session.id,
        title = session.title,
        messages = messages,
        kind = session.kind,
        onlyAlertOnce = true,
        quiet = VisibleChat.sessionId == session.id,
        fingerprint = answerFingerprint(answer),
    )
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
