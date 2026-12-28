package de.hohlbein.agenteverywhere.shared

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val MAX_RECENT_MODELS = 5
const val DEFAULT_MODEL_VARIANT = "default"

data class ModelGroup(
    val providerID: String,
    val label: String,
    val models: List<ModelInfo>,
)

data class RecentModel(
    val model: ModelInfo,
    val ref: ModelRef,
)

fun normalizedModelVariant(variant: String?): String =
    variant?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_MODEL_VARIANT

fun modelKey(providerID: String, id: String): String = "$providerID/$id"

fun modelVariantLabel(variant: String): String {
    val normalized = normalizedModelVariant(variant)
    return if (normalized == DEFAULT_MODEL_VARIANT) {
        "Default"
    } else {
        normalized.replaceFirstChar { it.uppercase() }
    }
}

fun modelProviderLabel(providerID: String): String {
    val known = mapOf(
        "anthropic" to "Anthropic",
        "openai" to "OpenAI",
        "openrouter" to "OpenRouter",
        "google" to "Google",
        "opencode" to "OpenCode",
        "opencode-go" to "OpenCode Go",
        "opencode-free" to "OpenCode Free",
    )
    known[providerID.trim().lowercase()]?.let { return it }
    return providerID.trim()
        .split('-', '_', ' ', '.')
        .filter { it.isNotEmpty() }
        .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
        .ifEmpty { providerID.trim() }
}

private fun matchesModelQuery(model: ModelInfo, needle: String): Boolean {
    if (needle.isEmpty()) return true
    return model.name.lowercase().contains(needle) ||
        model.id.lowercase().contains(needle) ||
        model.providerID.lowercase().contains(needle) ||
        modelProviderLabel(model.providerID).lowercase().contains(needle)
}

/** Enabled models matching [query], grouped by provider in the bridge's order. */
fun groupModels(models: List<ModelInfo>, query: String = ""): List<ModelGroup> {
    val needle = query.trim().lowercase()
    return models
        .filter { it.enabled }
        .filter { matchesModelQuery(it, needle) }
        .groupBy { it.providerID }
        .map { (providerID, listed) ->
            ModelGroup(
                providerID = providerID,
                label = modelProviderLabel(providerID),
                models = listed,
            )
        }
}

/** The single enabled model matching [query], or null when zero or several match. */
fun uniqueModelMatch(models: List<ModelInfo>, query: String): ModelInfo? {
    if (query.isBlank()) return null
    return groupModels(models, query).singleOrNull()?.models?.singleOrNull()
}

/** Recently used models still present in the enabled catalog and matching [query]. */
fun recentModelEntries(
    recent: List<ModelRef>,
    models: List<ModelInfo>,
    query: String = "",
): List<RecentModel> {
    val needle = query.trim().lowercase()
    val enabled = models
        .filter { it.enabled }
        .associateBy { modelKey(it.providerID, it.id) }
    return recent.mapNotNull { ref ->
        val model = enabled[modelKey(ref.providerID, ref.id)] ?: return@mapNotNull null
        if (!matchesModelQuery(model, needle)) return@mapNotNull null
        RecentModel(model = model, ref = ref)
    }
}

fun withRecentModel(recent: List<ModelRef>, ref: ModelRef): List<ModelRef> =
    (listOf(ref) + recent.filterNot {
        it.providerID == ref.providerID && it.id == ref.id
    }).take(MAX_RECENT_MODELS)

fun modelChipLabel(
    current: ModelRef?,
    models: List<ModelInfo>,
    loading: Boolean = false,
): String {
    if (current == null) return if (loading) "Loading model" else "Model"
    val name = models.firstOrNull {
        it.providerID == current.providerID && it.id == current.id
    }?.name?.takeIf { it.isNotBlank() } ?: current.id
    val variant = normalizedModelVariant(current.variant)
    return if (variant == DEFAULT_MODEL_VARIANT) name else "$name · $variant"
}

data class ModelPickerState(
    val current: ModelRef? = null,
    val models: List<ModelInfo> = emptyList(),
    val recent: List<ModelRef> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val switching: ModelRef? = null,
    val switchError: String? = null,
    val unreachable: Boolean = false,
)

interface ModelRecentsStore {
    fun load(): List<ModelRef>

    fun save(models: List<ModelRef>)
}

class InMemoryModelRecentsStore(
    initial: List<ModelRef> = emptyList(),
) : ModelRecentsStore {
    private var models: List<ModelRef> = initial

    override fun load(): List<ModelRef> = models

    override fun save(models: List<ModelRef>) {
        this.models = models
    }
}

/**
 * Loads the current session model and the model catalog, and switches the session model.
 * Recents are kept outside the flow so they survive across sessions.
 */
class ModelPickerFlow(
    private val client: BridgeClient,
    private val sessionId: String,
    private val scope: CoroutineScope,
    private val recents: ModelRecentsStore = InMemoryModelRecentsStore(),
    onChange: () -> Unit = {},
) {
    var state: ModelPickerState by mutableStateOf(
        ModelPickerState(
            recent = runCatching { recents.load() }.getOrDefault(emptyList()),
        ),
    )
        private set
    private var loadInFlight = false
    // Bumped by every switch so a model load that started earlier cannot overwrite it.
    private var changeEpoch = 0
    private val listeners = mutableListOf(onChange)

    fun addOnChangeListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeOnChangeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun update(next: ModelPickerState) {
        state = next
        listeners.toList().forEach { it() }
    }

    fun load() {
        if (loadInFlight) return
        loadInFlight = true
        val startEpoch = changeEpoch
        val previous = state
        update(previous.copy(loading = true, error = null, unreachable = false))
        scope.launch {
            val (currentResult, modelsResult) = withContext(ioDispatcher) {
                coroutineScope {
                    val current = async { runCatching { client.sessionModel(sessionId) } }
                    val models = async { runCatching { client.models() } }
                    current.await() to models.await()
                }
            }
            val failures = listOfNotNull(
                currentResult.exceptionOrNull(),
                modelsResult.exceptionOrNull(),
            )
            val unreachable = failures.any { it.isBridgeUnreachable() }
            val failure = modelsResult.exceptionOrNull() ?: currentResult.exceptionOrNull()
            val error = when {
                unreachable -> null
                failure != null -> failure.message?.takeIf { it.isNotBlank() }
                    ?: "Could not load models"
                else -> null
            }
            val latest = state
            loadInFlight = false
            val loadedCurrent = currentResult.getOrNull() ?: latest.current
            update(latest.copy(
                current = if (changeEpoch == startEpoch) loadedCurrent else latest.current,
                models = modelsResult.getOrNull() ?: latest.models,
                loading = false,
                error = error,
                unreachable = unreachable,
            ))
        }
    }

    fun select(
        model: ModelInfo,
        variant: String? = null,
        onResult: (Boolean) -> Unit = {},
    ) {
        if (state.switching != null) return
        val ref = ModelRef(
            id = model.id,
            providerID = model.providerID,
            variant = normalizedModelVariant(variant),
        )
        changeEpoch++
        update(state.copy(switching = ref, switchError = null))
        scope.launch {
            val result = withContext(ioDispatcher) {
                runCatching { client.switchModel(sessionId, ref) }
            }
            result.fold(
                onSuccess = { switched ->
                    changeEpoch++
                    val nextRecent = withRecentModel(state.recent, switched)
                    runCatching { recents.save(nextRecent) }
                    update(state.copy(
                        current = switched,
                        recent = nextRecent,
                        switching = null,
                        switchError = null,
                        unreachable = false,
                    ))
                    onResult(true)
                },
                onFailure = { error ->
                    val down = error.isBridgeUnreachable()
                    update(state.copy(
                        switching = null,
                        switchError = if (down) null else {
                            error.message?.takeIf { it.isNotBlank() }
                                ?: "Could not switch model"
                        },
                        unreachable = state.unreachable || down,
                    ))
                    onResult(false)
                },
            )
        }
    }

    fun reloadIfNeeded() {
        if (state.unreachable || state.error != null) load()
    }
}
