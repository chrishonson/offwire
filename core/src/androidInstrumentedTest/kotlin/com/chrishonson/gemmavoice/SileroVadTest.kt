package com.chrishonson.gemmavoice

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chrishonson.gemmavoice.voice.SileroVad
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

private const val TOLERANCE = 1e-3f

/**
 * Silero VAD on sherpa-onnx gives the speech probabilities the app's earlier ONNX Runtime VAD gave, frame by frame:
 * bench/silero-vad-expected.txt was logged by RouterVadBenchmarkTest on onnxruntime-android 1.31.1 (card 369).
 */
@RunWith(AndroidJUnit4::class)
class SileroVadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun givesTheProbabilitiesOfTheOnnxRuntimeVad() {
        val expected = context.assets.open("bench/silero-vad-expected.txt").bufferedReader().readLines()
            .filter { it.isNotBlank() }.map { it.toFloat() }
        val vad = SileroVad(context)
        try {
            val frames = vadTestFrames(context, vad.frameSamples)
            assertEquals(expected.size, frames.size)
            frames.forEachIndexed { i, frame ->
                assertEquals("frame $i", expected[i], vad.speechProbability(frame), TOLERANCE)
            }
            vad.reset()
            assertEquals("after reset", expected[0], vad.speechProbability(frames[0]), TOLERANCE)
        } finally {
            vad.close()
        }
    }
}
