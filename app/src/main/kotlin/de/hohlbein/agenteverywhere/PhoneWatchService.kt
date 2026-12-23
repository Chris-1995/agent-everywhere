package de.hohlbein.agenteverywhere

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.hohlbein.agenteverywhere.car.ensureMessageChannel
import de.hohlbein.agenteverywhere.car.notificationId
import de.hohlbein.agenteverywhere.car.postAnswerNotification
import de.hohlbein.agenteverywhere.shared.DEFAULT_BRIDGE_URL
import de.hohlbein.agenteverywhere.shared.FileChatListStore
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.PhoneWatcher
import de.hohlbein.agenteverywhere.shared.WATCH_ANSWER_TIMEOUT_MS
import de.hohlbein.agenteverywhere.shared.WATCH_IDLE_POLL_MS
import de.hohlbein.agenteverywhere.shared.WATCH_POLL_MS
import de.hohlbein.agenteverywhere.shared.WatchConnection
import de.hohlbein.agenteverywhere.shared.WatchSession
import de.hohlbein.agenteverywhere.shared.WatchSnapshot
import de.hohlbein.agenteverywhere.shared.WatchState
import de.hohlbein.agenteverywhere.shared.isVpnConnected
import de.hohlbein.agenteverywhere.shared.watchStatusText
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps the bridge watch running while the phone is locked and the app is in the
 * background. The Compose screens own none of this: the service has its own scope.
 */
class PhoneWatchService : Service() {
    companion object {
        const val ACTION_START = "de.hohlbein.agenteverywhere.action.START_WATCH"
        const val ACTION_STOP = "de.hohlbein.agenteverywhere.action.STOP_WATCH"
        const val EXTRA_BRIDGE_URL = "bridge_url"
        const val EXTRA_VPN_CONNECTED = "vpn_connected"
        const val EXTRA_VPN_OVERRIDE = "vpn_override"

        private const val WATCH_CHANNEL_ID = "agent-everywhere-watch"
        private const val MESSAGES_CHANNEL_ID = "messages"
        const val NOTIFICATION_ID = 19_901
        private const val TIMEOUT_TAG = "watch-timeout"
        private const val PREFS = "phone-watch"
        private const val PREF_BRIDGE_URL = "bridge_url"
        private const val PREF_VPN_OVERRIDE = "vpn_override"
        private const val PREF_VPN_CONNECTED = "vpn_connected"
        private const val PREF_SEEN = "seen"
        private const val PREF_PENDING = "pending"
        private const val PREF_TIMED_OUT = "timed_out"

        fun start(
            context: Context,
            bridgeUrl: String = DEFAULT_BRIDGE_URL,
            vpnOverride: Boolean? = null,
        ) {
            val intent = Intent(context, PhoneWatchService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_BRIDGE_URL, bridgeUrl)
                putExtra(EXTRA_VPN_OVERRIDE, vpnOverride != null)
                if (vpnOverride != null) putExtra(EXTRA_VPN_CONNECTED, vpnOverride)
            }
            context.startForegroundService(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val localList by lazy {
        FileChatListStore(File(filesDir, "local-chats.json").toPath())
    }
    private var watchJob: Job? = null
    private var activeConfig: String? = null
    private var bridgeUrl: String = DEFAULT_BRIDGE_URL
    private var vpnOverride: Boolean? = null
    private lateinit var watcher: PhoneWatcher
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundText: String? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopWatching()
            return START_NOT_STICKY
        }
        val wasStarted = watchJob?.isActive == true
        val requestedUrl = intent?.getStringExtra(EXTRA_BRIDGE_URL)?.takeIf { it.isNotBlank() }
        if (requestedUrl != null) {
            bridgeUrl = requestedUrl
            prefs.edit().putString(PREF_BRIDGE_URL, bridgeUrl).apply()
        } else if (!wasStarted) {
            bridgeUrl = prefs.getString(PREF_BRIDGE_URL, null) ?: DEFAULT_BRIDGE_URL
        }
        if (intent != null && intent.hasExtra(EXTRA_VPN_OVERRIDE)) {
            val hasOverride = intent.getBooleanExtra(EXTRA_VPN_OVERRIDE, false)
            vpnOverride = if (hasOverride) {
                intent.getBooleanExtra(EXTRA_VPN_CONNECTED, false)
            } else {
                null
            }
            prefs.edit().apply {
                putBoolean(PREF_VPN_OVERRIDE, vpnOverride != null)
                if (vpnOverride != null) putBoolean(PREF_VPN_CONNECTED, vpnOverride!!)
            }.apply()
        } else if (!wasStarted) {
            vpnOverride = if (prefs.getBoolean(PREF_VPN_OVERRIDE, false)) {
                prefs.getBoolean(PREF_VPN_CONNECTED, false)
            } else {
                null
            }
        }

        ensureWatchChannel()
        ensureWatcher()
        showForeground(watchStatusText(watcher.state))

        val config = "$bridgeUrl|$vpnOverride"
        if (config != activeConfig || watchJob?.isActive != true) {
            activeConfig = config
            startWatching()
        }
        return START_STICKY
    }

    private fun ensureWatcher() {
        if (!::watcher.isInitialized) {
            watcher = PhoneWatcher(HttpBridgeClient(bridgeUrl)).also {
                it.restore(loadSnapshot())
            }
        }
    }

    private fun startWatching() {
        watchJob?.cancel()
        val activeWatcher = PhoneWatcher(HttpBridgeClient(bridgeUrl)).also {
            it.restore(loadSnapshot())
        }
        watcher = activeWatcher
        val override = vpnOverride
        watchJob = scope.launch {
            while (isActive) {
                var nextDelay = WATCH_IDLE_POLL_MS
                try {
                    val sessions = loadSessions()
                    if (sessions.isEmpty()) {
                        releaseWakeLock()
                        showForeground(watchStatusText(WatchState()))
                    } else {
                        val vpn = override ?: isVpnConnected(applicationContext)
                        val before = activeWatcher.snapshot
                        val state = activeWatcher.step(
                            sessions = sessions,
                            vpnConnected = vpn,
                            onAnswer = { session, answer ->
                                postAnswerNotification(
                                    applicationContext,
                                    session.id,
                                    session.title,
                                    answer,
                                    session.kind,
                                )
                            },
                            onTimeout = { session -> postTimeoutNotification(session) },
                        )
                        if (!isActive) break
                        if (activeWatcher.snapshot != before) saveSnapshot(activeWatcher.snapshot)
                        showForeground(watchStatusText(state))
                        // A hung turn or a dead connection must not hold the CPU awake:
                        // a late answer is still found on the next idle poll.
                        val running = state.connection == WatchConnection.WATCHING &&
                            (state.pending - state.timedOut).isNotEmpty()
                        if (running) {
                            acquireWakeLock()
                            nextDelay = WATCH_POLL_MS
                        } else {
                            releaseWakeLock()
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    showForeground(watchStatusText(WatchState(connection = WatchConnection.BRIDGE_OFFLINE)))
                    releaseWakeLock()
                }
                delay(nextDelay)
            }
        }
    }

    private fun loadSessions(): List<WatchSession> =
        runCatching {
            localList.load().map { entry ->
                WatchSession(
                    id = entry.sessionId,
                    title = entry.title,
                    kind = entry.kind,
                )
            }
        }.getOrDefault(emptyList())

    private fun ensureWatchChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                WATCH_CHANNEL_ID,
                "Background watch",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) },
        )
    }

    private fun showForeground(text: String) {
        // The watch loop calls this every second while a turn runs; re-posting an
        // unchanged notification is wasted work.
        if (text == foregroundText) return
        foregroundText = text
        val notification = buildStandingNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildStandingNotification(text: String): Notification {
        val stopIntent = Intent(this, PhoneWatchService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, WATCH_CHANNEL_ID)
            .setSmallIcon(de.hohlbein.agenteverywhere.car.R.drawable.ic_notification)
            .setContentTitle("Agent Everywhere läuft")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppPendingIntent())
            .addAction(
                de.hohlbein.agenteverywhere.car.R.drawable.ic_notification,
                "Stop",
                stopPending,
            )
            .build()
    }

    private fun postTimeoutNotification(session: WatchSession) {
        val manager = NotificationManagerCompat.from(applicationContext)
        if (!manager.areNotificationsEnabled()) return
        ensureMessageChannel(applicationContext)
        val minutes = (WATCH_ANSWER_TIMEOUT_MS / 60_000L).coerceAtLeast(1L)
        val text = "No answer after $minutes minutes"
        val notification = NotificationCompat.Builder(applicationContext, MESSAGES_CHANNEL_ID)
            .setSmallIcon(de.hohlbein.agenteverywhere.car.R.drawable.ic_notification)
            .setContentTitle(session.title.ifBlank { "Agent Everywhere" })
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent())
            .build()
        manager.notify(TIMEOUT_TAG, notificationId(session.id), notification)
    }

    private fun openAppPendingIntent(): PendingIntent? {
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        } ?: return null
        return PendingIntent.getActivity(
            this,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun loadSnapshot(): WatchSnapshot {
        val seen = mutableMapOf<String, String>()
        runCatching {
            val obj = JSONObject(prefs.getString(PREF_SEEN, "{}") ?: "{}")
            for (key in obj.keys()) seen[key] = obj.optString(key)
        }
        val pending = mutableMapOf<String, Long>()
        runCatching {
            val obj = JSONObject(prefs.getString(PREF_PENDING, "{}") ?: "{}")
            for (key in obj.keys()) pending[key] = obj.optLong(key)
        }
        val timedOut = mutableSetOf<String>()
        runCatching {
            val array = JSONArray(prefs.getString(PREF_TIMED_OUT, "[]") ?: "[]")
            for (index in 0 until array.length()) {
                val id = array.optString(index)
                if (id.isNotBlank()) timedOut.add(id)
            }
        }
        return WatchSnapshot(seen, pending, timedOut)
    }

    private fun saveSnapshot(snapshot: WatchSnapshot) {
        val seen = JSONObject()
        snapshot.seen.forEach { (key, value) -> seen.put(key, value) }
        val pending = JSONObject()
        snapshot.pendingSince.forEach { (key, value) -> pending.put(key, value) }
        val timedOut = JSONArray()
        snapshot.timedOut.forEach { timedOut.put(it) }
        prefs.edit()
            .putString(PREF_SEEN, seen.toString())
            .putString(PREF_PENDING, pending.toString())
            .putString(PREF_TIMED_OUT, timedOut.toString())
            .commit()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(PowerManager::class.java) ?: return
        wakeLock = power.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "agent-everywhere:watch",
        ).apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
        wakeLock = null
    }

    private fun stopWatching() {
        watchJob?.cancel()
        watchJob = null
        activeConfig = null
        foregroundText = null
        releaseWakeLock()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep the foreground watch alive after the task is swiped away.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        watchJob?.cancel()
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
