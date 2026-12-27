package de.hohlbein.agenteverywhere.car

import androidx.car.app.OnDoneCallback
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import de.hohlbein.agenteverywhere.shared.BridgeStatus
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.ModelInfo
import de.hohlbein.agenteverywhere.shared.ModelPickerState
import de.hohlbein.agenteverywhere.shared.ModelRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

private fun loadedState(): ModelPickerState = ModelPickerState(
    current = ModelRef("glm-5.3-fast", "opencode-go", "high"),
    models = catalog,
    recent = listOf(
        ModelRef("glm-5.3-fast", "opencode-go", "high"),
        ModelRef("claude-sonnet", "anthropic", "high"),
    ),
    loading = false,
)

private fun rows(template: SearchTemplate): List<Row> =
    template.itemList!!.items.map { it as Row }

private val doneCallback = object : OnDoneCallback {}

class ModelPickerTemplateTest {
    @Test
    fun buildsVoiceSearchTemplateWithRecentsProviderGroupAndSearchRow() {
        val template = buildModelPickerTemplate(loadedState())

        assertFalse(template.isShowKeyboardByDefault)
        assertEquals(MODEL_PICKER_SEARCH_HINT, template.searchHint)
        assertNotNull(template.searchCallbackDelegate)
        val rowList = rows(template)
        val titles = rowList.map { it.title.toString() }
        assertEquals(MODEL_PICKER_MAX_ITEMS, rowList.size)
        assertEquals(MODEL_PICKER_RECENT_SECTION, titles[0])
        assertTrue(titles.contains("GLM-5.3 Fast · High"))
        assertTrue(titles.contains("Claude Sonnet · High"))
        assertTrue(titles.indexOf("Anthropic") > titles.indexOf(MODEL_PICKER_RECENT_SECTION))
        assertTrue(titles.contains("Claude Sonnet"))
        assertEquals(MODEL_PICKER_MORE, titles.last())
        assertFalse(titles.any { it.contains("Disabled") })
        assertFalse(titles.any { it.contains("Savant Free") })

        val currentModel = rowList.first { it.title.toString() == "GLM-5.3 Fast · High" }
        assertEquals(MODEL_PICKER_CURRENT, currentModel.texts.single().toString())
        val recentRow = rowList.first { it.title.toString() == "Claude Sonnet · High" }
        assertNotNull(recentRow.onClickDelegate)
        assertNull(rowList.first { it.title.toString() == MODEL_PICKER_RECENT_SECTION }.onClickDelegate)
    }

    @Test
    fun recentRowSelectsTheStoredVariant() {
        var picked: Pair<String, String?>? = null
        val template = buildModelPickerTemplate(
            loadedState(),
            onSelect = { model, variant -> picked = model.id to variant },
        )

        val recentRow = rows(template).first { it.title.toString() == "Claude Sonnet · High" }
        recentRow.onClickDelegate!!.sendClick(doneCallback)

        assertEquals("claude-sonnet" to "high", picked)
    }

    @Test
    fun queryShowsProviderGroupsAndVariantsWithinTheRowBudget() {
        val template = buildModelPickerTemplate(loadedState(), query = "sonnet")
        val rowList = rows(template)
        val titles = rowList.map { it.title.toString() }

        assertTrue(titles.contains("Claude Sonnet"))
        assertTrue(titles.contains("Claude Sonnet · Low"))
        assertTrue(titles.contains("Claude Sonnet · High"))
        assertTrue(titles.contains("Anthropic"))
        assertTrue(titles.contains(MODEL_PICKER_RECENT_SECTION))
        assertFalse(titles.any { it.contains("GLM-5.3 Fast") })
        assertFalse(titles.any { it.contains("Savant Free") })
        assertEquals(MODEL_PICKER_MAX_ITEMS, rowList.size)
    }

    @Test
    fun queryFiltersRecentModelsAndProviderGroups() {
        val template = buildModelPickerTemplate(loadedState(), query = "sonnet")
        val titles = rows(template).map { it.title.toString() }

        assertTrue(titles.contains("Claude Sonnet"))
        assertTrue(titles.contains("Claude Sonnet · Low"))
        assertTrue(titles.contains("Claude Sonnet · High"))
        assertTrue(titles.contains("Anthropic"))
        assertFalse(titles.any { it.contains("GLM-5.3 Fast") })
        assertFalse(titles.any { it.contains("Savant Free") })
        assertEquals("sonnet", template.initialSearchText)
    }

    @Test
    fun voiceSearchChangesTheFilterAndSelectsASingleMatch() {
        var changed: String? = null
        var picked: Pair<String, String?>? = null
        val template = buildModelPickerTemplate(
            loadedState(),
            onQueryChange = { changed = it },
            onSelect = { model, variant -> picked = model.id to variant },
        )
        val callback = template.searchCallbackDelegate!!

        callback.sendSearchTextChanged("savant", doneCallback)
        assertEquals("savant", changed)
        assertNull(picked)

        callback.sendSearchSubmitted("savant", doneCallback)
        assertEquals("savant", changed)
        assertEquals("savant-free" to null, picked)
    }

    @Test
    fun voiceSearchDoesNotSelectWhenSeveralModelsMatch() {
        var picked: Pair<String, String?>? = null
        val template = buildModelPickerTemplate(
            loadedState(),
            onSelect = { model, variant -> picked = model.id to variant },
        )

        template.searchCallbackDelegate!!.sendSearchSubmitted("opencode", doneCallback)

        assertNull(picked)
    }

    @Test
    fun voiceSearchDoesNotResetTheCurrentModelsVariant() {
        var picked: Pair<String, String?>? = null
        val template = buildModelPickerTemplate(
            loadedState(),
            onSelect = { model, variant -> picked = model.id to variant },
        )

        template.searchCallbackDelegate!!.sendSearchSubmitted("glm-5.3-fast", doneCallback)

        assertNull(picked)
    }

    @Test
    fun switchingDisablesModelRowsAndShowsProgress() {
        val state = loadedState().copy(switching = ModelRef("claude-sonnet", "anthropic", "low"))
        val rowList = rows(buildModelPickerTemplate(state, query = "sonnet"))
        val titles = rowList.map { it.title.toString() }

        assertTrue(titles.contains(MODEL_PICKER_SWITCHING))
        val model = rowList.first { it.title.toString() == "Claude Sonnet" }
        assertFalse(model.isEnabled)
        assertNull(model.onClickDelegate)
        val recent = rowList.first { it.title.toString() == "Claude Sonnet · High" }
        assertFalse(recent.isEnabled)
        assertNull(recent.onClickDelegate)
    }

    @Test
    fun loadingErrorAndEmptyStatesStayReadable() {
        val loading = rows(buildModelPickerTemplate(ModelPickerState(loading = true)))
        assertEquals(listOf(MODEL_PICKER_LOADING), loading.map { it.title.toString() })
        assertFalse(loading.single().isEnabled)

        val error = rows(
            buildModelPickerTemplate(
                ModelPickerState(loading = false, error = "model list unavailable"),
            ),
        )
        assertEquals("model list unavailable", error.single().title.toString())
        assertEquals(MODEL_PICKER_RETRY_HINT, error.single().texts.single().toString())
        assertNotNull(error.single().onClickDelegate)

        val empty = rows(buildModelPickerTemplate(ModelPickerState(loading = false)))
        assertEquals(listOf(MODEL_PICKER_NO_RESULTS), empty.map { it.title.toString() })
    }

    @Test
    fun offlineStatusRowsComeFirstAndTruncatedListsOfferSearch() {
        val offline = ConnectionStatus.of(BridgeStatus.OFFLINE, vpnConnected = true)
        val offlineRows = rows(buildModelPickerTemplate(loadedState(), status = offline))
        assertEquals("Bridge offline", offlineRows.first().title.toString())

        val large = ModelPickerState(
            models = (1..120).map { ModelInfo("m$it", "p", "Model $it") },
            loading = false,
        )
        val largeRows = rows(buildModelPickerTemplate(large))
        assertTrue(largeRows.size <= MODEL_PICKER_MAX_ITEMS)
        assertEquals(MODEL_PICKER_MORE, largeRows.last().title.toString())
    }
}
