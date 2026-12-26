package de.hohlbein.agenteverywhere.car

enum class CarVoicePhase { IDLE, RECORDING, TRANSCRIBING, ERROR }

data class CarVoiceState(
    val phase: CarVoicePhase = CarVoicePhase.IDLE,
    val error: String? = null,
    val recordedPcm: ByteArray? = null,
) {
    val canRetry: Boolean get() = phase == CarVoicePhase.ERROR && recordedPcm != null && recordedPcm.isNotEmpty()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CarVoiceState) return false
        return phase == other.phase && error == other.error && recordedPcm.contentEquals(other.recordedPcm)
    }

    override fun hashCode(): Int {
        var result = phase.hashCode()
        result = 31 * result + (error?.hashCode() ?: 0)
        result = 31 * result + (recordedPcm?.contentHashCode() ?: 0)
        return result
    }
}

/** Pure recording state machine; the screen owns the actual CarAudioRecord. */
class CarVoiceRecorder {
    var state: CarVoiceState = CarVoiceState()
        private set

    fun start(): Boolean {
        if (state.phase == CarVoicePhase.RECORDING || state.phase == CarVoicePhase.TRANSCRIBING) return false
        state = CarVoiceState(phase = CarVoicePhase.RECORDING)
        return true
    }

    /** Stops recording; returns PCM to upload, or null when too short/missing. */
    fun stop(recordedPcm: ByteArray): ByteArray? {
        if (state.phase != CarVoicePhase.RECORDING) return null
        if (recordedPcm.size < MIN_AUDIO_BYTES) {
            state = CarVoiceState(phase = CarVoicePhase.ERROR, error = "Recording too short")
            return null
        }
        state = CarVoiceState(phase = CarVoicePhase.TRANSCRIBING, recordedPcm = recordedPcm)
        return recordedPcm
    }

    fun sent() {
        if (state.phase == CarVoicePhase.TRANSCRIBING) state = CarVoiceState()
    }

    /** Reuses a kept recording after an upload/transcription error. */
    fun retry(): ByteArray? {
        val pcm = state.recordedPcm ?: return null
        if (state.phase != CarVoicePhase.ERROR || pcm.isEmpty()) return null
        state = CarVoiceState(phase = CarVoicePhase.TRANSCRIBING, recordedPcm = pcm)
        return pcm
    }

    fun failed(message: String, keepForRetry: Boolean = true) {
        val pcm = if (keepForRetry) state.recordedPcm else null
        state = CarVoiceState(
            phase = CarVoicePhase.ERROR,
            error = message.ifBlank { "Could not send voice message" },
            recordedPcm = pcm,
        )
    }

    fun permissionDenied() {
        state = CarVoiceState(phase = CarVoicePhase.ERROR, error = "Microphone permission denied")
    }

    /** The host closed the microphone and capture ended without a user stop. */
    fun captureEnded() {
        if (state.phase == CarVoicePhase.RECORDING) {
            state = CarVoiceState(phase = CarVoicePhase.ERROR, error = "Recording stopped")
        }
    }

    /** Capture hit the bridge's upload cap and was stopped without keeping the audio. */
    fun tooLong() {
        if (state.phase == CarVoicePhase.RECORDING) {
            state = CarVoiceState(phase = CarVoicePhase.ERROR, error = "Recording too long")
        }
    }

    fun discard() {
        state = CarVoiceState()
    }

    companion object {
        // 16 kHz * 16-bit mono * 0.2 s.
        const val MIN_AUDIO_BYTES: Int = 6_400

        // Bridge AUDIO_MAX_BYTES; 16 kHz mono 16-bit PCM is 32,000 bytes/s (~8:44).
        const val MAX_AUDIO_BYTES: Int = 16 * 1024 * 1024
    }
}
