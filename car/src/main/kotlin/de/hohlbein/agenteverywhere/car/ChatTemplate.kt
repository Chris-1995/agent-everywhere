package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.CarText
import androidx.car.app.model.Item
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import de.hohlbein.agenteverywhere.shared.ActivityState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message
import de.hohlbein.agenteverywhere.shared.MessagePageButton
import de.hohlbein.agenteverywhere.shared.Session
import de.hohlbein.agenteverywhere.shared.SessionKind
import de.hohlbein.agenteverywhere.shared.activityLine
import de.hohlbein.agenteverywhere.shared.lavishPageUrl
import de.hohlbein.agenteverywhere.shared.lavishPages
import de.hohlbein.agenteverywhere.shared.messagePageButtons

internal const val LOAD_OLDER_TITLE = "Load older messages"
internal const val LOADING_OLDER_TITLE = "Loading older messages…"
internal const val HISTORY_ROW_TITLE = "History"
internal const val OPEN_PAGE_TITLE = "Open Lavish page"
internal const val MODEL_ROW_TITLE = "Model"
internal const val VOICE_RECORD_TITLE = "Record voice message"
internal const val VOICE_STOP_TITLE = "Stop and send"
internal const val VOICE_RECORDING_TITLE = "Recording…"
internal const val VOICE_TRANSCRIBING_TITLE = "Transcribing voice message…"
internal const val VOICE_RETRY_TITLE = "Retry voice message"
internal const val VOICE_DISCARD_TITLE = "Tap to discard recording"
internal const val VOICE_PERMISSION_TITLE = "Microphone permission needed"
internal const val VOICE_PERMISSION_HINT = "Allow Microphone in Agent Everywhere on your phone"
// The car host drops list items past the sixth row.
internal const val CHAT_MAX_ITEMS = 6

fun chatCallback(onReply: (String) -> Unit): ConversationCallback =
    object : ConversationCallback {
        override fun onMarkAsRead() {}

        override fun onTextReply(replyText: String) {
            onReply(replyText)
        }
    }

fun buildChatTemplate(
    sessionId: String,
    title: String,
    messages: List<Message>,
    loading: Boolean = false,
    error: String? = null,
    onReply: (String) -> Unit = {},
    kind: SessionKind = SessionKind.GENERAL,
    context: Context? = null,
    status: ConnectionStatus = ConnectionStatus(),
    activity: ActivityState = ActivityState.None,
    hasMoreOlder: Boolean = false,
    loadingOlder: Boolean = false,
    onLoadOlder: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    pageTitle: String? = null,
    onOpenPage: () -> Unit = {},
    modelLabel: String? = null,
    onOpenModel: () -> Unit = {},
    voice: CarVoiceState = CarVoiceState(),
    microphoneGranted: Boolean = true,
    onVoice: () -> Unit = {},
    onDiscardVoice: () -> Unit = {},
): ListTemplate {
    val headerTitle = sessionTitle(title)
    if (loading) return loadingTemplate(headerTitle, status, context)
    val turns = recentMessages(messages).map(::carMessage)
    val statusItems = statusRows(status)
    val activityRow = activityLine(activity)?.let { Row.Builder().setTitle(it).build() }
    val permissionHint = voicePermissionHint(voice, microphoneGranted)
    // The permission hint row already explains a denied permission; no second error row.
    val voiceError = voice.error?.takeIf {
        voice.phase == CarVoicePhase.ERROR && !permissionHint
    }
    val canDiscardVoice = voice.phase == CarVoicePhase.ERROR && voice.canRetry
    val errorRow = (error ?: voiceError)?.let { text ->
        val row = Row.Builder().setTitle(text)
        if (canDiscardVoice) row.addText(VOICE_DISCARD_TITLE)
        row.build()
    }
    val modelRow = modelLabel?.let { label ->
        val row = Row.Builder()
            .setTitle(MODEL_ROW_TITLE)
        row.addText(label)
        row.build()
    }
    val olderRow = if (hasMoreOlder) loadOlderRow(loadingOlder) else null
    val voiceRow = voiceRow(voice, microphoneGranted)
    val pageRow = pageTitle?.let { title ->
        val row = Row.Builder()
            .setTitle(OPEN_PAGE_TITLE)
        val detail = title.trim()
        if (detail.isNotEmpty()) row.addText(detail)
        row.build()
    }
    val historyRow = Row.Builder()
        .setTitle(HISTORY_ROW_TITLE)
        .build()
    // Keep conversation, activity and error rows; an active voice row cannot be dropped.
    val voiceActive = voiceRow != null && voice.phase != CarVoicePhase.IDLE
    val reserved = statusItems.size + 1 +
        (if (activityRow != null) 1 else 0) +
        (if (errorRow != null) 1 else 0) +
        (if (voiceActive) 1 else 0)
    val slots = (CHAT_MAX_ITEMS - reserved).coerceAtLeast(0)
    val showModel = modelRow != null && slots >= 1
    val afterModel = (slots - if (showModel) 1 else 0).coerceAtLeast(0)
    val showPage = pageRow != null && afterModel >= 1
    val afterPage = (afterModel - if (showPage) 1 else 0).coerceAtLeast(0)
    val showOlder = olderRow != null && afterPage >= 1
    val afterOlder = (afterPage - if (showOlder) 1 else 0).coerceAtLeast(0)
    val showVoice = voiceRow != null && (voiceActive || afterOlder >= 1)
    val afterVoice = (afterOlder - if (showVoice && !voiceActive) 1 else 0).coerceAtLeast(0)
    val showHistory = afterVoice >= 1
    val list = ItemList.Builder()
    val actions = mutableListOf<() -> Unit>()
    fun add(item: Item, action: () -> Unit) {
        list.addItem(item)
        actions += action
    }
    statusItems.forEach { add(it) {} }
    if (showModel) add(modelRow!!) { onOpenModel() }
    if (showOlder) add(olderRow!!) { if (!loadingOlder) onLoadOlder() }
    if (showPage) add(pageRow!!) { onOpenPage() }
    if (showVoice) add(voiceRow!!) { onVoice() }
    if (showHistory) add(historyRow) { onOpenHistory() }
    add(
        conversationItem(
            sessionId,
            headerTitle,
            turns.ifEmpty { listOf(placeholderMessage()) },
            onReply,
            kind,
            context,
        ),
    ) { onOpenHistory() }
    activityRow?.let { add(it) {} }
    errorRow?.let { add(it) { if (canDiscardVoice) onDiscardVoice() } }
    // Selectable list because a ConversationItem has no click listener; tapping the
    // conversation card or the History row opens the read-only history screen.
    list.setOnSelectedListener { index -> actions.getOrNull(index)?.invoke() }
    return ListTemplate.Builder()
        .setHeader(statusHeader(headerTitle, status, context))
        .setSingleList(list.build())
        .build()
}

internal fun voicePermissionHint(state: CarVoiceState, microphoneGranted: Boolean): Boolean =
    // The car host drops the permission dialog while driving and shows it on the phone,
    // so a missing grant needs a visible hint instead of a row that looks dead.
    !microphoneGranted && !state.canRetry &&
        (state.phase == CarVoicePhase.IDLE || state.phase == CarVoicePhase.ERROR)

internal fun voiceRow(state: CarVoiceState, microphoneGranted: Boolean = true): Row? {
    if (voicePermissionHint(state, microphoneGranted)) {
        return Row.Builder()
            .setTitle(VOICE_PERMISSION_TITLE)
            .addText(VOICE_PERMISSION_HINT)
            .build()
    }
    return when (state.phase) {
        CarVoicePhase.IDLE -> Row.Builder()
            .setTitle(VOICE_RECORD_TITLE)
            .build()
        CarVoicePhase.RECORDING -> Row.Builder()
            .setTitle(VOICE_RECORDING_TITLE)
            .addText(VOICE_STOP_TITLE)
            .build()
        CarVoicePhase.TRANSCRIBING -> Row.Builder()
            .setTitle(VOICE_TRANSCRIBING_TITLE)
            .setEnabled(false)
            .build()
        CarVoicePhase.ERROR -> {
            val row = Row.Builder()
                .setTitle(if (state.canRetry) VOICE_RETRY_TITLE else VOICE_RECORD_TITLE)
            row.build()
        }
    }
}

/** Latest Lavish page: a URL from new chat messages wins over the session snapshot. */
internal fun latestPageButton(session: Session, messages: List<Message>): MessagePageButton? {
    val fromMessages = messagePageButtons(messages, session.lavishPages).flatten().lastOrNull()
    val sessionUrl = session.lavishPageUrl()
    if (sessionUrl != null &&
        (fromMessages == null || session.lavishPages.any { it.url == fromMessages.url })
    ) {
        val title = session.lavishPages.firstOrNull { it.url == sessionUrl }?.title
            ?: session.lavishPages.lastOrNull()?.title
            ?: ""
        return MessagePageButton(sessionUrl, title)
    }
    return fromMessages
}

internal fun loadOlderRow(loadingOlder: Boolean): Row =
    if (loadingOlder) {
        // The list is selectable, so rows carry no click listener; a disabled loading
        // row shows progress and the selection route ignores the index while loading.
        Row.Builder()
            .setTitle(LOADING_OLDER_TITLE)
            .setEnabled(false)
            .build()
    } else {
        Row.Builder()
            .setTitle(LOAD_OLDER_TITLE)
            .build()
    }

private fun conversationItem(
    sessionId: String,
    title: String,
    messages: List<CarMessage>,
    onReply: (String) -> Unit,
    kind: SessionKind,
    context: Context?,
): ConversationItem {
    val builder = ConversationItem.Builder(
        sessionId,
        CarText.create(title),
        selfPerson,
        messages,
        chatCallback(onReply),
    )
    if (context != null) {
        builder.setIcon(CarTheme.sessionIcon(context, kind))
    }
    return builder.build()
}
