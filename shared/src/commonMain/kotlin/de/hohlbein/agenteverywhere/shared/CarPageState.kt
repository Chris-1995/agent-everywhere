package de.hohlbein.agenteverywhere.shared

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

private const val CAR_PAGE_ERROR = "Could not load the page"
private const val CAR_PAGE_INTERACTION_ERROR = "Could not send the answer"

/** Loads a session's Lavish page model and forwards car interactions to the bridge. */
class CarPageState(
    private val client: BridgeClient,
    private val sessionId: String,
) {
    var page: CarPage? = null
        private set
    var loading: Boolean = true
        private set
    var interacting: Boolean = false
        private set
    var error: String? = null
        private set
    var unreachable: Boolean = false
        private set
    var loaded: Boolean = false
        private set

    suspend fun load(url: String? = null) {
        loading = true
        unreachable = false
        val result = withContext(ioDispatcher) {
            runCatching { client.carPage(sessionId, url) }
        }
        result.onSuccess { loadedPage ->
            if (loadedPage == null) {
                error = "Page not found"
                unreachable = false
            } else {
                page = loadedPage
                error = null
                loaded = true
                unreachable = false
            }
        }.onFailure {
            error = it.message ?: CAR_PAGE_ERROR
            unreachable = it.isBridgeUnreachable()
        }
        loading = false
    }

    /**
     * Background reload after an interaction to pick up the agent's page update.
     * Local form state wins over the unchanged HTML so typing is not lost.
     */
    suspend fun refresh(url: String? = null) {
        if (loading || interacting) return
        val (inputs, radios) = localFormState(page)
        val result = withContext(ioDispatcher) {
            runCatching { client.refreshCarPage(sessionId, url, inputs, radios) }
        }
        result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        val updated = result.getOrNull() ?: return
        page = mergeCarPage(page, updated, targetId = "")
        loaded = true
        error = null
        unreachable = false
    }

    suspend fun interact(
        elementId: String,
        action: String,
        value: String? = null,
        url: String? = null,
    ): Boolean {
        if (interacting) return false
        interacting = true
        error = null
        val (inputs, radios) = localFormState(page)
        return try {
            val result = withContext(ioDispatcher) {
                runCatching {
                    client.interactCarPage(
                        sessionId, elementId, action, value, url, inputs, radios,
                    )
                }
            }
            result.onSuccess { updated ->
                if (updated == null) {
                    error = "Page not found"
                    unreachable = false
                } else {
                    page = mergeCarPage(page, updated, elementId)
                    loaded = true
                    error = null
                    unreachable = false
                }
            }.onFailure {
                if (it is CancellationException) throw it
                error = it.message ?: CAR_PAGE_INTERACTION_ERROR
                unreachable = it.isBridgeUnreachable()
            }
            result.isSuccess && result.getOrNull() != null
        } finally {
            interacting = false
        }
    }

    /** Local input values and radio selections sent back so bridge rows stay in sync. */
    private fun localFormState(
        page: CarPage?,
    ): Pair<Map<String, String>, Map<String, String>> {
        if (page == null) {
            return emptyMap<String, String>() to emptyMap<String, String>()
        }
        val inputs = page.blocks
            .filterIsInstance<CarPageBlock.Input>()
            .filter { it.id.isNotEmpty() }
            .associate { it.id to it.value }
        val radios = page.blocks
            .filterIsInstance<CarPageBlock.Radio>()
            .filter { it.id.isNotEmpty() }
            .mapNotNull { block ->
                block.options.firstOrNull { it.selected && it.id.isNotEmpty() }
                    ?.let { block.id to it.id }
            }
            .toMap()
        return inputs to radios
    }

    /**
     * The bridge rebuilds the page from the unchanged Lavish HTML on every
     * interaction, so the response only carries the element just submitted.
     * Keep earlier local form state for every other block.
     */
    private fun mergeCarPage(current: CarPage?, updated: CarPage, targetId: String): CarPage {
        if (current == null) return updated
        val previous = current.blocks.associateBy { it.id }
        val blocks = updated.blocks.map { block ->
            if (block.id == targetId) return@map block
            when (block) {
                is CarPageBlock.Input -> {
                    val old = previous[block.id] as? CarPageBlock.Input
                    if (old != null) block.copy(value = old.value) else block
                }
                is CarPageBlock.Radio -> {
                    val old = previous[block.id] as? CarPageBlock.Radio
                    val selected = old?.options
                        ?.filter { it.selected }
                        ?.map { it.id }
                        ?.toSet()
                        .orEmpty()
                    if (selected.isNotEmpty()) {
                        block.copy(
                            options = block.options.map { option ->
                                option.copy(selected = option.id in selected)
                            },
                        )
                    } else {
                        block
                    }
                }
                else -> block
            }
        }
        return updated.copy(blocks = blocks)
    }
}
