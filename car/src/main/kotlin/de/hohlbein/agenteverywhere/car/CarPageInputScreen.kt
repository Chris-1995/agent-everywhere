package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import de.hohlbein.agenteverywhere.shared.CarPage
import de.hohlbein.agenteverywhere.shared.CarPageBlock
import de.hohlbein.agenteverywhere.shared.CarPageState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Speech-first text entry for one Lavish page text box: the host search field
 * provides speech-to-text while driving and a keyboard when the car is parked.
 */
class CarPageInputScreen(
    carContext: CarContext,
    private val state: CarPageState,
    private val pageUrl: String?,
    private val input: CarPageBlock.Input,
    private val onUpdated: (CarPage) -> Unit = {},
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var draft: String = input.value
    private var submitting = false
    private var error: String? = null

    init {
        lifecycle.addObserver(object : androidx.lifecycle.LifecycleEventObserver {
            override fun onStateChanged(
                source: androidx.lifecycle.LifecycleOwner,
                event: androidx.lifecycle.Lifecycle.Event,
            ) {
                if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) scope.cancel()
            }
        })
    }

    private fun submit(text: String) {
        if (submitting || text.isBlank()) return
        draft = text
        submitting = true
        error = null
        invalidate()
        scope.launch {
            val succeeded = state.interact(input.id, "input", text, pageUrl)
            submitting = false
            if (succeeded) {
                state.page?.let(onUpdated)
                invalidate()
                screenManager.pop()
            } else {
                error = state.error ?: "Could not send the answer"
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template =
        buildCarPageInputTemplate(
            label = input.label.ifBlank { input.id },
            initialText = draft,
            draft = draft,
            error = error,
            submitting = submitting,
            onDraftChange = {
                draft = it
                invalidate()
            },
            onSubmit = ::submit,
            onCancel = { screenManager.pop() },
        )
}
