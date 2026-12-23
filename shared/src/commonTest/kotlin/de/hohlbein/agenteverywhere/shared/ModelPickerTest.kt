package de.hohlbein.agenteverywhere.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private val catalog = listOf(
    ModelInfo(
        id = "claude-sonnet",
        providerID = "anthropic",
        name = "Claude Sonnet",
        variants = listOf("low", "high"),
    ),
    ModelInfo(
        id = "glm-5.3-fast",
        providerID = "opencode-go",
        name = "GLM-5.3 Fast",
        variants = listOf("low", "high"),
    ),
    ModelInfo(
        id = "disabled-model",
        providerID = "opencode-free",
        name = "Disabled",
        enabled = false,
    ),
    ModelInfo(
        id = "savant-free",
        providerID = "opencode-free",
        name = "Savant Free",
    ),
)

private class ModelFlowFakeClient(
    var modelsResult: () -> List<ModelInfo> = { catalog },
    var sessionModelResult: () -> ModelRef? = {
        ModelRef("glm-5.3-fast", "opencode-go", "high")
    },
    var switchResult: (ModelRef) -> ModelRef = { it },
) : BridgeClient {
    val switched = mutableListOf<ModelRef>()

    override fun sessions(limit: Int): List<Session> = emptyList()

    override fun createSession(
        title: String,
        channel: String?,
        device: String?,
        agent: String,
    ): String = "ses_new"

    override fun history(sessionId: String, limit: Int): List<Message> = emptyList()

    override fun say(sessionId: String, text: String): Reply =
        Reply("", Message("user", text), 0)

    override fun card(sessionId: String): DecisionCard? = null

    override fun decision(
        sessionId: String,
        questionId: String,
        optionId: String,
        end: Boolean,
    ): DecisionCard? = null

    override fun deleteSession(sessionId: String): Boolean = true

    override fun models(): List<ModelInfo> = modelsResult()

    override fun sessionModel(sessionId: String): ModelRef? = sessionModelResult()

    override fun switchModel(sessionId: String, model: ModelRef): ModelRef {
        switched += model
        return switchResult(model)
    }
}

private suspend fun awaitModelUntil(condition: () -> Boolean) {
    withTimeout(5_000) {
        while (!condition()) delay(5)
    }
}

class ModelPickerTest {
    @Test
    fun groupsEnabledModelsByProviderAndSearchesNameIdAndProvider() {
        val groups = groupModels(catalog)

        assertEquals(listOf("Anthropic", "OpenCode Go", "OpenCode Free"), groups.map { it.label })
        assertEquals(listOf("claude-sonnet"), groups[0].models.map { it.id })
        assertEquals(listOf("glm-5.3-fast"), groups[1].models.map { it.id })
        assertEquals(listOf("savant-free"), groups[2].models.map { it.id })

        assertEquals(
            listOf("claude-sonnet"),
            groupModels(catalog, "SONNET").single().models.map { it.id },
        )
        assertEquals(
            listOf("glm-5.3-fast"),
            groupModels(catalog, "opencode go").single().models.map { it.id },
        )
        assertEquals(
            listOf("savant-free"),
            groupModels(catalog, "savant-free").single().models.map { it.id },
        )
        assertTrue(groupModels(catalog, "missing").isEmpty())
    }

    @Test
    fun providerLabelHandlesKnownAndUnknownIds() {
        assertEquals("OpenCode Go", modelProviderLabel("opencode-go"))
        assertEquals("OpenCode Free", modelProviderLabel("opencode-free"))
        assertEquals("Anthropic", modelProviderLabel("anthropic"))
        assertEquals("OpenRouter", modelProviderLabel("openrouter"))
        assertEquals("My Provider", modelProviderLabel("my_provider"))
    }

    @Test
    fun recentModelsKeepOrderDropDisabledAndFilterByQuery() {
        val recent = listOf(
            ModelRef("savant-free", "opencode-free", "default"),
            ModelRef("disabled-model", "opencode-free"),
            ModelRef("claude-sonnet", "anthropic", "high"),
        )

        val entries = recentModelEntries(recent, catalog)

        assertEquals(listOf("savant-free", "claude-sonnet"), entries.map { it.model.id })
        assertEquals("high", entries[1].ref.variant)
        assertEquals(
            listOf("claude-sonnet"),
            recentModelEntries(recent, catalog, "claude").map { it.model.id },
        )
    }

    @Test
    fun recentModelsMoveToFrontDedupeAndCapAtFive() {
        val existing = (1..5).map { ModelRef("m$it", "p") }
        val moved = withRecentModel(existing, ModelRef("m3", "p", "high"))

        assertEquals(listOf("m3", "m1", "m2", "m4", "m5"), moved.map { it.id })
        assertEquals("high", moved.first().variant)
        assertEquals(MAX_RECENT_MODELS, moved.size)
    }

    @Test
    fun chipLabelUsesModelNameAndVariant() {
        assertEquals(
            "GLM-5.3 Fast · high",
            modelChipLabel(ModelRef("glm-5.3-fast", "opencode-go", "high"), catalog),
        )
        assertEquals(
            "GLM-5.3 Fast",
            modelChipLabel(ModelRef("glm-5.3-fast", "opencode-go", "default"), catalog),
        )
        assertEquals("glm-5.3-fast", modelChipLabel(ModelRef("glm-5.3-fast", "other"), emptyList()))
        assertEquals("Loading model", modelChipLabel(null, catalog, loading = true))
        assertEquals("Model", modelChipLabel(null, catalog, loading = false))
    }

    @Test
    fun variantLabelAndUniqueSearchMatch() {
        assertEquals("Default", modelVariantLabel("default"))
        assertEquals("High", modelVariantLabel("high"))
        assertEquals("glm-5.3-fast", uniqueModelMatch(catalog, "savant")?.id)
        assertNull(uniqueModelMatch(catalog, "opencode"))
        assertNull(uniqueModelMatch(catalog, "  "))
    }

    @Test
    fun changeListenersAreNotifiedAndCanBeRemoved() = runBlocking {
        val flow = ModelPickerFlow(ModelFlowFakeClient(), "ses_one", this)
        var notifications = 0
        val listener: () -> Unit = { notifications++ }
        flow.addOnChangeListener(listener)

        flow.load()
        awaitModelUntil { !flow.state.loading }
        assertTrue(notifications >= 2)

        flow.removeOnChangeListener(listener)
        val before = notifications
        flow.select(catalog.first { it.id == "claude-sonnet" }, "high")
        awaitModelUntil { flow.state.switching == null && flow.state.current?.id == "claude-sonnet" }
        assertEquals(before, notifications)
    }

    @Test
    fun loadReadsCurrentModelAndCatalog() = runBlocking {
        val flow = ModelPickerFlow(ModelFlowFakeClient(), "ses_one", this)

        flow.load()
        awaitModelUntil { !flow.state.loading }

        assertEquals(
            ModelRef("glm-5.3-fast", "opencode-go", "high"),
            flow.state.current,
        )
        assertEquals(catalog, flow.state.models)
        assertNull(flow.state.error)
        assertFalse(flow.state.unreachable)
    }

    @Test
    fun staleLoadDoesNotOverwriteASwitchThatStartedAfterIt() = runBlocking {
        val sessionModelStarted = CompletableDeferred<Unit>()
        val releaseSessionModel = CompletableDeferred<Unit>()
        val client = ModelFlowFakeClient(
            sessionModelResult = {
                sessionModelStarted.complete(Unit)
                runBlocking { releaseSessionModel.await() }
                ModelRef("glm-5.3-fast", "opencode-go", "high")
            },
        )
        val flow = ModelPickerFlow(client, "ses_one", this)
        flow.load()
        sessionModelStarted.await()

        val chosen = catalog.first { it.id == "claude-sonnet" }
        var completed: Boolean? = null
        flow.select(chosen, "high") { completed = it }
        awaitModelUntil { completed != null }
        releaseSessionModel.complete(Unit)
        awaitModelUntil { !flow.state.loading }

        assertEquals(true, completed)
        assertEquals(
            ModelRef("claude-sonnet", "anthropic", "high"),
            flow.state.current,
        )
    }

    @Test
    fun loadTransportFailureMarksUnreachableWithoutErrorText() = runBlocking {
        val client = ModelFlowFakeClient(
            modelsResult = { throw IllegalStateException("Bridge down") },
        )
        val flow = ModelPickerFlow(client, "ses_one", this)

        flow.load()
        awaitModelUntil { !flow.state.loading }

        assertTrue(flow.state.unreachable)
        assertNull(flow.state.error)
    }

    @Test
    fun loadHttpFailureKeepsTheBridgeReachableAndShowsTheMessage() = runBlocking {
        val client = ModelFlowFakeClient(
            modelsResult = { throw BridgeResponseException(502, "model list unavailable") },
        )
        val flow = ModelPickerFlow(client, "ses_one", this)

        flow.load()
        awaitModelUntil { !flow.state.loading }

        assertFalse(flow.state.unreachable)
        assertEquals("model list unavailable", flow.state.error)
    }

    @Test
    fun selectSwitchesCurrentSessionAndUpdatesRecentModels() = runBlocking {
        val recents = InMemoryModelRecentsStore()
        val client = ModelFlowFakeClient(
            sessionModelResult = { ModelRef("glm-5.3-fast", "opencode-go", "default") },
            switchResult = { ref -> ref.copy(variant = "high") },
        )
        val flow = ModelPickerFlow(client, "ses_one", this, recents)
        flow.load()
        awaitModelUntil { !flow.state.loading }
        val chosen = catalog.first { it.id == "claude-sonnet" }
        var completed: Boolean? = null

        flow.select(chosen, "high") { completed = it }
        awaitModelUntil { flow.state.switching == null && completed != null }

        assertEquals(true, completed)
        assertEquals(listOf(ModelRef("claude-sonnet", "anthropic", "high")), client.switched)
        assertEquals(ModelRef("claude-sonnet", "anthropic", "high"), flow.state.current)
        assertEquals(
            listOf(ModelRef("claude-sonnet", "anthropic", "high")),
            flow.state.recent,
        )
        assertEquals(flow.state.recent, recents.load())
        assertNull(flow.state.switchError)
    }

    @Test
    fun selectWithoutAVariantUsesTheDefaultVariant() = runBlocking {
        val client = ModelFlowFakeClient(
            switchResult = { ref -> ref.copy(variant = "default") },
        )
        val flow = ModelPickerFlow(client, "ses_one", this)
        flow.load()
        awaitModelUntil { !flow.state.loading }
        val chosen = catalog.first { it.id == "savant-free" }

        flow.select(chosen)
        awaitModelUntil { flow.state.switching == null && flow.state.current?.id == "savant-free" }

        assertEquals(
            listOf(ModelRef("savant-free", "opencode-free", "default")),
            client.switched,
        )
    }

    @Test
    fun failedSwitchKeepsTheCurrentModelAndShowsTheError() = runBlocking {
        val client = ModelFlowFakeClient(
            switchResult = { throw BridgeResponseException(400, "unknown model") },
        )
        val flow = ModelPickerFlow(client, "ses_one", this)
        flow.load()
        awaitModelUntil { !flow.state.loading }
        val before = flow.state.current
        var completed: Boolean? = null

        flow.select(catalog.first { it.id == "claude-sonnet" }, "high") { completed = it }
        awaitModelUntil { flow.state.switching == null && completed != null }

        assertEquals(false, completed)
        assertEquals(before, flow.state.current)
        assertEquals("unknown model", flow.state.switchError)
        assertFalse(flow.state.unreachable)
    }

    @Test
    fun transportSwitchFailureMarksUnreachableWithoutErrorText() = runBlocking {
        val client = ModelFlowFakeClient(
            switchResult = { throw IllegalStateException("Bridge down") },
        )
        val flow = ModelPickerFlow(client, "ses_one", this)
        flow.load()
        awaitModelUntil { !flow.state.loading }
        var completed: Boolean? = null

        flow.select(catalog.first { it.id == "claude-sonnet" }) { completed = it }
        awaitModelUntil { flow.state.switching == null && completed != null }

        assertEquals(false, completed)
        assertTrue(flow.state.unreachable)
        assertNull(flow.state.switchError)
    }
}
