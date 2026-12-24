@file:OptIn(ExperimentalForeignApi::class)

package com.chrishonson.gemmavoice.voice

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineManualRenderingModeOffline
import platform.AVFAudio.AVAudioPlayerNode
import platform.Foundation.NSThread
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import kotlin.concurrent.AtomicInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val LOOKUP_TIMEOUT_NANOS = 5_000_000_000L

class IosSpeechSynthesizerTest {
    @Test
    fun looksUpTheVoiceOffTheCallingThread() {
        val lookedUp = dispatch_semaphore_create(0)
        val lookupsOnMain = AtomicInt(0)
        val synthesizer = IosSpeechSynthesizer(findVoice = {
            if (NSThread.isMainThread) lookupsOnMain.incrementAndGet()
            dispatch_semaphore_signal(lookedUp)
            null
        })

        val timedOut = dispatch_semaphore_wait(lookedUp, dispatch_time(DISPATCH_TIME_NOW, LOOKUP_TIMEOUT_NANOS))

        assertEquals(0L, timedOut, "the voice was never looked up")
        assertEquals(0, lookupsOnMain.value, "a lookup on the main thread can freeze the launch")
        synthesizer.shutdown()
    }

    @Test
    fun speechEndsWhenTheMicEngineStopsThePlayer() {
        val route = IosVoiceRoute()
        // An offline engine stands in for the mic's, so the test needs no audio hardware.
        val engine = AVAudioEngine()
        engine.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, route.speechFormat, 4096u, null)
        val player = AVAudioPlayerNode()
        engine.attachNode(player)
        engine.connect(player, engine.mainMixerNode, route.speechFormat)
        route.player = player
        val synthesizer = IosSpeechSynthesizer(route)

        synthesizer.enqueue("A reply cut off by a route change.")
        assertTrue(synthesizer.isSpeaking.value)

        player.stop()
        route.onPlayerStopped?.invoke()

        assertFalse(synthesizer.isSpeaking.value, "a stopped player must not leave the mic ignored for good")
    }
}
