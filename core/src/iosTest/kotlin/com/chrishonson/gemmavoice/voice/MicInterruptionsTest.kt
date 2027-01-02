package com.chrishonson.gemmavoice.voice

import kotlinx.coroutines.flow.MutableStateFlow
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

// Simulators cannot place a call, so these post the notifications iOS sends for one to a private center.
class MicInterruptionsTest {
    private val center = NSNotificationCenter()
    private val interrupted = MutableStateFlow(false)
    private val mic = RecordingMic(interrupted)
    private val interruptions = MicInterruptions(mic, interrupted, center)

    @AfterTest
    fun tearDown() {
        interruptions.dispose()
    }

    @Test
    fun interruptionStartHaltsTheMicAndShowsItOff() {
        postBegan()

        assertTrue(interrupted.value, "the mic must not show on while a call holds it")
        assertEquals(listOf("halt"), mic.calls)
    }

    @Test
    fun endWithResumeRestartsCapture() {
        postBegan()
        postEnded(AVAudioSessionInterruptionOptionShouldResume)

        assertEquals(listOf("halt", "resume"), mic.calls)
        assertFalse(interrupted.value, "capture is back, so the next question is heard")
        assertFalse(mic.ended)
    }

    @Test
    fun endWithoutResumeEndsLiveVoice() {
        postBegan()
        postEnded(0uL)

        assertEquals(listOf("halt", "end"), mic.calls)
        assertNull(mic.endCause)
        assertTrue(interrupted.value, "the mic stays off until the flow has finished")
    }

    @Test
    fun endWithNoOptionsEndsLiveVoice() {
        postBegan()
        post(typeInfo(AVAudioSessionInterruptionTypeEnded))

        assertEquals(listOf("halt", "end"), mic.calls)
    }

    @Test
    fun failedResumeEndsLiveVoiceWithTheError() {
        val failure = IllegalStateException("Audio session failed")
        mic.resumeFailure = failure
        postBegan()
        postEnded(AVAudioSessionInterruptionOptionShouldResume)

        assertEquals(listOf("halt", "resume", "end"), mic.calls)
        assertSame(failure, mic.endCause)
        assertTrue(interrupted.value, "a failed restart must not show the mic on")
    }

    @Test
    fun micNeverShowsOnWhileItIsHalted() {
        postBegan()
        postBegan()
        postEnded(AVAudioSessionInterruptionOptionShouldResume)
        postBegan()
        postEnded(0uL)

        assertEquals(listOf("halt", "resume", "halt", "end"), mic.calls)
        assertEquals(emptyList(), mic.shownOnWhileHalted, "interrupted was false while the mic was halted")
    }

    @Test
    fun endWithoutAStartIsIgnored() {
        postEnded(AVAudioSessionInterruptionOptionShouldResume)

        assertEquals(emptyList(), mic.calls)
        assertFalse(interrupted.value)
    }

    @Test
    fun mediaServicesResetEndsLiveVoice() {
        center.postNotificationName(AVAudioSessionMediaServicesWereResetNotification, null)

        assertEquals(listOf("end"), mic.calls)
        assertTrue(interrupted.value)
    }

    @Test
    fun nothingHappensAfterLiveVoiceEnds() {
        postBegan()
        postEnded(0uL)
        postBegan()
        postEnded(AVAudioSessionInterruptionOptionShouldResume)
        center.postNotificationName(AVAudioSessionMediaServicesWereResetNotification, null)

        assertEquals(listOf("halt", "end"), mic.calls)
    }

    @Test
    fun disposeStopsObserving() {
        interruptions.dispose()
        postBegan()

        assertEquals(emptyList(), mic.calls)
    }

    private fun postBegan() {
        post(typeInfo(AVAudioSessionInterruptionTypeBegan))
    }

    private fun postEnded(options: ULong) {
        val info = typeInfo(AVAudioSessionInterruptionTypeEnded) +
            (AVAudioSessionInterruptionOptionKey to NSNumber(unsignedLong = options))
        post(info)
    }

    private fun post(info: Map<Any?, Any?>) {
        center.postNotificationName(AVAudioSessionInterruptionNotification, null, info)
    }

    private fun typeInfo(type: ULong): Map<Any?, Any?> =
        mapOf(AVAudioSessionInterruptionTypeKey to NSNumber(unsignedLong = type))
}

private class RecordingMic(private val interrupted: MutableStateFlow<Boolean>) : InterruptibleMic {
    val calls = mutableListOf<String>()
    val shownOnWhileHalted = mutableListOf<String>()
    var resumeFailure: Throwable? = null
    var ended = false
    var endCause: Throwable? = null
    private var halted = false

    override fun halt() {
        if (!interrupted.value) shownOnWhileHalted += "halt"
        calls += "halt"
        halted = true
    }

    override fun resume() {
        calls += "resume"
        resumeFailure?.let { throw it }
        halted = false
    }

    override fun end(cause: Throwable?) {
        if (halted && !interrupted.value) shownOnWhileHalted += "end"
        calls += "end"
        ended = true
        endCause = cause
    }
}
