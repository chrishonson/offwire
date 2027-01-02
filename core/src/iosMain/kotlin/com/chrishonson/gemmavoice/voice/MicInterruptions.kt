package com.chrishonson.gemmavoice.voice

import kotlinx.coroutines.flow.MutableStateFlow
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.Foundation.NSLog
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObjectProtocol

/** The mic engine as [MicInterruptions] drives it. Main thread only. */
internal interface InterruptibleMic {
    /** Stops capture and reply playback and detaches the reply player, so no speech waits on a stopped engine. */
    fun halt()

    /** Reactivates the audio session and starts capture again. Throws if it cannot. */
    fun resume()

    /** Ends live voice: the frames flow closes, failing with [cause] when there is one. */
    fun end(cause: Throwable?)
}

/**
 * Keeps [mic] in step with the audio session. A call, Siri or an alarm interrupts it: capture halts and [interrupted]
 * turns true. When the interruption ends with permission to resume, capture restarts and [interrupted] turns false.
 * Without that permission, or if the restart fails, live voice ends and [interrupted] stays true, so nothing shows
 * the mic on before the flow finishes. A media services reset invalidates every audio object, so it also ends live
 * voice. Notifications are delivered on the main queue.
 */
internal class MicInterruptions(
    private val mic: InterruptibleMic,
    private val interrupted: MutableStateFlow<Boolean>,
    private val center: NSNotificationCenter = NSNotificationCenter.defaultCenter
) {
    private var ended = false

    private val observers: List<NSObjectProtocol> = listOf(
        observe(AVAudioSessionInterruptionNotification, ::onInterruption),
        observe(AVAudioSessionMediaServicesWereResetNotification) { onMediaServicesReset() }
    )

    fun dispose() {
        observers.forEach(center::removeObserver)
    }

    private fun observe(name: String?, handle: (NSNotification) -> Unit): NSObjectProtocol =
        center.addObserverForName(name, null, NSOperationQueue.mainQueue) { note -> if (note != null) handle(note) }

    private fun onInterruption(note: NSNotification) {
        if (ended) return
        when (note.unsignedValue(AVAudioSessionInterruptionTypeKey)) {
            AVAudioSessionInterruptionTypeBegan -> began()
            AVAudioSessionInterruptionTypeEnded -> ended(note)
        }
    }

    private fun began() {
        if (interrupted.value) return
        NSLog("Audio session interrupted, halting the mic")
        interrupted.value = true
        mic.halt()
    }

    private fun ended(note: NSNotification) {
        if (!interrupted.value) return
        val options = note.unsignedValue(AVAudioSessionInterruptionOptionKey) ?: 0uL
        if (options and AVAudioSessionInterruptionOptionShouldResume == 0uL) {
            NSLog("Audio interruption ended without resume, ending live voice")
            end(null)
            return
        }
        runCatching { mic.resume() }
            .onSuccess {
                NSLog("Audio interruption ended, mic resumed")
                interrupted.value = false
            }
            .onFailure {
                NSLog("Mic resume failed after interruption: ${it.message}")
                end(it)
            }
    }

    private fun onMediaServicesReset() {
        if (ended) return
        NSLog("Media services were reset, ending live voice")
        interrupted.value = true
        end(null)
    }

    private fun end(cause: Throwable?) {
        ended = true
        mic.end(cause)
    }
}

private fun NSNotification.unsignedValue(key: String?): ULong? = (userInfo?.get(key) as? NSNumber)?.unsignedLongValue
