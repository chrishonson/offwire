package com.chrishonson.gemmavoice

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chrishonson.gemmavoice.router.AndroidIntentRouter
import com.chrishonson.gemmavoice.voice.SileroVad
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

private const val TAG = "RouterVadBench"
private const val PASSES = 3
private const val WARM_UP_FRAMES = 20
private const val VALUES_PER_LINE = 100
private const val NANOS_PER_MS = 1e6

/**
 * Times the router and the VAD on a device, so a change of their runtime can be compared before and after on the
 * same phone. It asserts nothing: results go to logcat, `adb -s <serial> logcat -d -s RouterVadBench`. Skipped
 * unless asked for, so the device gate does not spend a minute on it:
 * `adb -s <serial> shell am instrument -w -e bench true -e class com.chrishonson.gemmavoice.RouterVadBenchmarkTest
 * com.chrishonson.gemmavoice.core.test/androidx.test.runner.AndroidJUnitRunner`.
 *
 * Router: decide() per message, the fastest of three passes (as scripts/eval/router_timing.py), on the R1 and R5
 * test sentences, after a timed first load, then each message's label. VAD: speechProbability() per 512-sample window
 * over [vadTestFrames], and every probability, to compare two VADs on the same input.
 */
@RunWith(AndroidJUnit4::class)
class RouterVadBenchmarkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun onlyWhenAsked() = assumeTrue(InstrumentationRegistry.getArguments().getString("bench") == "true")

    @Test
    fun timesTheRouter() {
        AndroidIntentRouter(context).use { router ->
            val loadMs = timeMs { router.warmUp() }
            Log.i(TAG, "router load_ms=${"%.1f".format(loadMs)}")
            for (set in listOf("r1", "r5")) {
                val texts = lines("bench/router-$set-test.txt")
                val best = texts.map { text -> (1..PASSES).minOf { timeMs { router.decide(text) } } }
                Log.i(TAG, "router $set ${summary(best)}")
                // The device's own labels, to score against the set's gold labels as router_heldout.py does.
                texts.map { router.decide(it).label }.chunked(VALUES_PER_LINE).forEachIndexed { i, chunk ->
                    Log.i(TAG, "router $set labels$i " + chunk.joinToString(","))
                }
            }
        }
    }

    @Test
    fun timesTheVad() {
        val vad = SileroVad(context)
        try {
            val frames = vadTestFrames(context, vad.frameSamples)
            repeat(WARM_UP_FRAMES) { vad.speechProbability(frames[it]) }
            vad.reset()
            val probabilities = FloatArray(frames.size)
            val times = frames.mapIndexed { i, frame ->
                timeMs { probabilities[i] = vad.speechProbability(frame) }
            }
            Log.i(TAG, "vad windows=${frames.size} ${summary(times)}")
            probabilities.asList().chunked(VALUES_PER_LINE).forEachIndexed { i, chunk ->
                Log.i(TAG, "vad p$i " + chunk.joinToString(",") { "%.5f".format(it) })
            }
        } finally {
            vad.close()
        }
    }

    private fun lines(asset: String): List<String> =
        context.assets.open(asset).bufferedReader().readLines().filter { it.isNotBlank() }

    private inline fun timeMs(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / NANOS_PER_MS
    }

    private fun summary(ms: List<Double>): String {
        val sorted = ms.sorted()
        fun at(q: Double) = sorted[((sorted.size - 1) * q).toInt()]
        return "n=${sorted.size} median_ms=${"%.3f".format(at(0.5))} p90_ms=${"%.3f".format(at(0.9))} " +
            "max_ms=${"%.3f".format(sorted.last())} mean_ms=${"%.3f".format(sorted.average())}"
    }
}
