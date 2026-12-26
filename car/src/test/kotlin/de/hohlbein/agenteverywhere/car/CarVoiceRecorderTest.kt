package de.hohlbein.agenteverywhere.car

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarVoiceRecorderTest {
    @Test
    fun startMovesIdleToRecording() {
        val recorder = CarVoiceRecorder()

        val started = recorder.start()

        assertTrue(started)
        assertEquals(CarVoicePhase.RECORDING, recorder.state.phase)
        assertNull(recorder.state.error)
    }

    @Test
    fun startIsIgnoredWhileRecordingOrTranscribing() {
        val recorder = CarVoiceRecorder()
        recorder.start()
        assertFalse(recorder.start())

        recorder.stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES))
        assertEquals(CarVoicePhase.TRANSCRIBING, recorder.state.phase)
        assertFalse(recorder.start())
    }

    @Test
    fun stopWithEnoughAudioMovesToTranscribingAndKeepsBytes() {
        val recorder = CarVoiceRecorder()
        val pcm = ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES) { 1 }
        recorder.start()

        val toSend = recorder.stop(pcm)

        assertArrayEquals(pcm, toSend)
        assertEquals(CarVoicePhase.TRANSCRIBING, recorder.state.phase)
        assertArrayEquals(pcm, recorder.state.recordedPcm)
    }

    @Test
    fun stopWithShortAudioFailsAndDiscards() {
        val recorder = CarVoiceRecorder()
        recorder.start()

        val toSend = recorder.stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES - 1))

        assertNull(toSend)
        assertEquals(CarVoicePhase.ERROR, recorder.state.phase)
        assertEquals("Recording too short", recorder.state.error)
        assertFalse(recorder.state.canRetry)
    }

    @Test
    fun sentClearsTranscribingState() {
        val recorder = CarVoiceRecorder()
        recorder.start()
        recorder.stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES))

        recorder.sent()

        assertEquals(CarVoicePhase.IDLE, recorder.state.phase)
        assertNull(recorder.state.recordedPcm)
    }

    @Test
    fun failedKeepsRecordingForRetry() {
        val recorder = CarVoiceRecorder()
        val pcm = ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES) { 2 }
        recorder.start()
        recorder.stop(pcm)

        recorder.failed("network down", keepForRetry = true)

        assertEquals(CarVoicePhase.ERROR, recorder.state.phase)
        assertEquals("network down", recorder.state.error)
        assertTrue(recorder.state.canRetry)
        assertArrayEquals(pcm, recorder.state.recordedPcm)
    }

    @Test
    fun retryMovesKeptRecordingBackToTranscribing() {
        val recorder = CarVoiceRecorder()
        val pcm = ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES) { 3 }
        recorder.start()
        recorder.stop(pcm)
        recorder.failed("upload failed", keepForRetry = true)

        val toSend = recorder.retry()

        assertArrayEquals(pcm, toSend)
        assertEquals(CarVoicePhase.TRANSCRIBING, recorder.state.phase)
        assertArrayEquals(pcm, recorder.state.recordedPcm)
    }

    @Test
    fun failedWithoutRetryDiscardsRecording() {
        val recorder = CarVoiceRecorder()
        recorder.start()
        recorder.stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES))

        recorder.failed("denied", keepForRetry = false)

        assertEquals(CarVoicePhase.ERROR, recorder.state.phase)
        assertFalse(recorder.state.canRetry)
        assertNull(recorder.state.recordedPcm)
    }

    @Test
    fun permissionDeniedIsAnErrorWithoutRetry() {
        val recorder = CarVoiceRecorder()
        recorder.start()

        recorder.permissionDenied()

        assertEquals(CarVoicePhase.ERROR, recorder.state.phase)
        assertEquals("Microphone permission denied", recorder.state.error)
        assertFalse(recorder.state.canRetry)
    }

    @Test
    fun captureEndedFailsOnlyWhileRecording() {
        val recorder = CarVoiceRecorder()
        recorder.captureEnded()
        assertEquals(CarVoicePhase.IDLE, recorder.state.phase)

        recorder.start()
        recorder.captureEnded()
        assertEquals(CarVoicePhase.ERROR, recorder.state.phase)
        assertEquals("Recording stopped", recorder.state.error)
        assertFalse(recorder.state.canRetry)

        val transcribing = CarVoiceRecorder()
        transcribing.start()
        transcribing.stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES))
        transcribing.captureEnded()
        assertEquals(CarVoicePhase.TRANSCRIBING, transcribing.state.phase)
    }

    @Test
    fun tooLongFailsOnlyWhileRecordingAndDiscards() {
        val recorder = CarVoiceRecorder()
        recorder.tooLong()
        assertEquals(CarVoicePhase.IDLE, recorder.state.phase)

        recorder.start()
        recorder.tooLong()

        assertEquals(CarVoicePhase.ERROR, recorder.state.phase)
        assertEquals("Recording too long", recorder.state.error)
        assertFalse(recorder.state.canRetry)
        assertNull(recorder.state.recordedPcm)
    }

    @Test
    fun recordingCapMatchesTheBridgeUploadLimit() {
        assertEquals(16 * 1024 * 1024, CarVoiceRecorder.MAX_AUDIO_BYTES)
    }

    @Test
    fun discardResetsToIdle() {
        val recorder = CarVoiceRecorder()
        recorder.start()
        recorder.stop(ByteArray(CarVoiceRecorder.MIN_AUDIO_BYTES))
        recorder.failed("boom", keepForRetry = true)

        recorder.discard()

        assertEquals(CarVoicePhase.IDLE, recorder.state.phase)
        assertNull(recorder.state.error)
        assertNull(recorder.state.recordedPcm)
    }
}
