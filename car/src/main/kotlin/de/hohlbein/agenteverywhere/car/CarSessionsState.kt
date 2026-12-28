package de.hohlbein.agenteverywhere.car

import de.hohlbein.agenteverywhere.shared.PhoneSessionsState
import de.hohlbein.agenteverywhere.shared.Session

// A car session starts on the car channel and the Android Auto head unit; the title stays
// empty so opencode names it from the conversation.
internal const val CAR_CHANNEL = "car"
internal const val CAR_DEVICE = "android-auto"
internal const val CAR_AGENT = "general"

/**
 * Car-only view of the shared session state: the delete confirmation names the session
 * row, while [PhoneSessionsState] keeps only the pending id.
 */
data class CarSessionsState(
    val pendingDelete: Session? = null,
) {
    companion object {
        fun of(state: PhoneSessionsState): CarSessionsState =
            CarSessionsState(pendingDelete = state.pendingDeleteId?.let { state.find(it) })
    }
}
