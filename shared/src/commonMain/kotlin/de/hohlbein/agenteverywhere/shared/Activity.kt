package de.hohlbein.agenteverywhere.shared

/** Latest tool activity reported by the bridge for a running turn. */
data class ToolActivity(
    val tool: String,
    val label: String = "",
    val status: String = "",
    val input: String = "",
) {
    /** Readable label, falling back to a derived name when the bridge omitted it. */
    val title: String get() = label.trim().ifEmpty { readableToolLabel(tool) }
}

/** What the chat shows for the running turn; [None] hides the activity box. */
sealed interface ActivityState {
    data object None : ActivityState

    data object Thinking : ActivityState

    data class Running(val activity: ToolActivity) : ActivityState
}

fun activityStateFor(waiting: Boolean, activity: ToolActivity?): ActivityState = when {
    !waiting -> ActivityState.None
    activity != null -> ActivityState.Running(activity)
    else -> ActivityState.Thinking
}

private const val ACTIVITY_MAX_LINES = 3
private const val ACTIVITY_MAX_LINE = 80
private const val ACTIVITY_LINE_MAX = 80

private val TOOL_LABELS = mapOf(
    "shell" to "Shell",
    "bash" to "Shell",
    "execute" to "Execute",
    "read" to "Read",
    "edit" to "Edit",
    "write" to "Write",
    "patch" to "Patch",
    "apply_patch" to "Patch",
    "grep" to "Search",
    "glob" to "Search",
    "search" to "Search",
    "websearch" to "Search",
    "webfetch" to "Fetch",
    "list" to "List",
    "task" to "Task",
    "skill" to "Skill",
    "todowrite" to "Todo",
    "todoread" to "Todo",
)

/** Readable tool name for unknown or unlabeled tools, matching the bridge labels. */
fun readableToolLabel(tool: String): String {
    val name = tool.trim()
    TOOL_LABELS[name.lowercase()]?.let { return it }
    val words = name.replace('_', ' ').replace('-', ' ').trim()
        .split(' ')
        .filter { it.isNotEmpty() }
    if (words.isEmpty()) return name
    return words.joinToString(" ") { word ->
        word.replaceFirstChar { it.uppercase() }
    }
}

/** Short tool input at most three lines and 80 characters per line; no tool output. */
fun shortActivityInput(raw: String): String {
    val text = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
    if (text.isEmpty()) return ""
    val rawLines = text.split('\n')
    val lines = rawLines.take(ACTIVITY_MAX_LINES).map { line ->
        val trimmed = line.trimEnd()
        if (trimmed.length > ACTIVITY_MAX_LINE) {
            trimmed.take(ACTIVITY_MAX_LINE - 1).trimEnd() + "…"
        } else {
            trimmed
        }
    }.toMutableList()
    if (rawLines.size > ACTIVITY_MAX_LINES && lines.isNotEmpty()) {
        val last = lines.last()
        lines[lines.lastIndex] = if (last.length >= ACTIVITY_MAX_LINE) {
            last.take(ACTIVITY_MAX_LINE - 1).trimEnd() + "…"
        } else {
            last + "…"
        }
    }
    return lines.joinToString("\n")
}

/** How often a chat refreshes a turn running on another device. */
const val ACTIVITY_POLL_MS = 1_000L

/** One-line activity text for the car template. */
fun activityLine(state: ActivityState): String? = when (state) {
    ActivityState.None -> null
    ActivityState.Thinking -> "Denkt nach…"
    is ActivityState.Running -> {
        val activity = state.activity
        val title = activity.title
        val input = activity.input.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        val text = if (input.isEmpty()) title else "$title: $input"
        when {
            text.isBlank() -> null
            text.length > ACTIVITY_LINE_MAX ->
                text.take(ACTIVITY_LINE_MAX - 1).trimEnd() + "…"
            else -> text
        }
    }
}
