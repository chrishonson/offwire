package com.chrishonson.gemmavoice.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

private const val ASSET_FILE_NAME = "silero_vad.onnx"
private const val FRAME_SAMPLES = 512
private const val CONTEXT_SAMPLES = 64
private const val WINDOW_SAMPLES = CONTEXT_SAMPLES + FRAME_SAMPLES
private const val SAMPLE_RATE = 16000
private const val THREADS = 1

/**
 * Silero VAD v5 through sherpa-onnx, the library that already runs speech recognition: one 512-sample frame at
 * 16 kHz per call. [Vad.compute] runs the model on exactly the samples it is given and keeps only the model's state,
 * so the 64 samples of context before each frame are kept here, as sherpa-onnx's own detector does. Its segmenting
 * and thresholds are not used.
 */
class SileroVad(context: Context) : VoiceActivityDetector {
    private val vad = Vad(
        context.assets,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(model = ASSET_FILE_NAME, windowSize = FRAME_SAMPLES),
            sampleRate = SAMPLE_RATE,
            numThreads = THREADS
        )
    )
    private val window = FloatArray(WINDOW_SAMPLES)

    override val frameSamples: Int = FRAME_SAMPLES

    /** A shorter frame is padded with silence and a longer one cut, as the model takes exactly one frame. */
    override fun speechProbability(frame: FloatArray): Float {
        window.copyInto(window, destinationOffset = 0, startIndex = FRAME_SAMPLES, endIndex = WINDOW_SAMPLES)
        window.fill(0f, fromIndex = CONTEXT_SAMPLES)
        frame.copyInto(window, destinationOffset = CONTEXT_SAMPLES, endIndex = minOf(frame.size, FRAME_SAMPLES))
        return vad.compute(window)
    }

    override fun reset() {
        vad.reset()
        window.fill(0f)
    }

    fun close() = vad.release()
}
