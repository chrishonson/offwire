package com.chrishonson.gemmavoice

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chrishonson.gemmavoice.router.AndroidIntentRouter
import com.chrishonson.gemmavoice.router.ToolIntent
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val TAG = "RouterLatencyBench"
private const val PASSES = 3
private const val NANOS_PER_MS = 1e6
private const val SHORT_MEDIAN_BUDGET_MS = 100.0
private const val LONG_MAX_BUDGET_MS = 500.0

private val SHORT_BUDGET_SAMPLES = listOf(
    "save a note that the garage door code is 4482" to listOf(ToolIntent.SAVE),
    "directions to the nearest hardware store" to listOf(ToolIntent.ACTION),
    "set a timer for ten minutes" to listOf(ToolIntent.ACTION),
    "what is the capital of iceland" to emptyList()
)

private const val LONG_BUDGET_SAMPLE =
    "I spent the morning organizing the shed and sorting through old paint cans before heading out. " +
        "My brother stopped by around noon to borrow the pressure washer for his driveway project. " +
        "Anyway, I need to meet the contractor at the south warehouse before traffic picks up. " +
        "Can you pull up directions to 840 West River Road?"

/**
 * Verifies the shipped intent router's accuracy and latency budget on emulator-5554, and provides an opt-in
 * full benchmark (-e bench true) matching the prior RouterVadBenchmarkTest harness.
 */
@RunWith(AndroidJUnit4::class)
class RouterLatencyBenchmarkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun routerRoutesAndStaysWithinLatencyBudget() {
        AndroidIntentRouter(context).use { router ->
            val loadMs = timeMs { router.warmUp() }
            val shortTimes = SHORT_BUDGET_SAMPLES.map { (text, expected) ->
                val best = (1..PASSES).minOf { timeMs { router.decide(text) } }
                val actual = router.decide(text).intents
                assertEquals(expected, actual, "unexpected route for: $text")
                best
            }
            val longMs = (1..PASSES).minOf { timeMs { router.decide(LONG_BUDGET_SAMPLE) } }
            val longIntents = router.decide(LONG_BUDGET_SAMPLE).intents
            assertEquals(listOf(ToolIntent.ACTION), longIntents, "unexpected route for long sample")

            val shortSorted = shortTimes.sorted()
            val shortMedian = shortSorted[(shortSorted.size - 1) / 2]
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "budget load_ms=%.1f short_median_ms=%.3f long_ms=%.3f",
                    loadMs,
                    shortMedian,
                    longMs
                )
            )
            assertTrue(
                shortMedian < SHORT_MEDIAN_BUDGET_MS,
                "short median ${shortMedian}ms exceeded ${SHORT_MEDIAN_BUDGET_MS}ms budget"
            )
            assertTrue(
                longMs < LONG_MAX_BUDGET_MS,
                "long latency ${longMs}ms exceeded ${LONG_MAX_BUDGET_MS}ms budget"
            )
        }
    }

    @Test
    fun benchmarkRouterLatency() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bench") == "true")
        AndroidIntentRouter(context).use { router ->
            val loadMs = timeMs { router.warmUp() }
            Log.i(TAG, String.format(Locale.US, "router load_ms=%.1f", loadMs))
            for ((label, asset) in listOf(
                "r1" to "bench/router-r1-test.txt",
                "r5" to "bench/router-r5-test.txt",
                "rematch-sample" to "bench/router-rematch-sample.txt"
            )) {
                val texts = lines(asset)
                val best = texts.map { text -> (1..PASSES).minOf { timeMs { router.decide(text) } } }
                Log.i(TAG, "router $label ${summary(best)}")
            }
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
        return String.format(
            Locale.US,
            "n=%d median_ms=%.3f p90_ms=%.3f max_ms=%.3f mean_ms=%.3f",
            sorted.size,
            at(0.5),
            at(0.9),
            sorted.last(),
            sorted.average()
        )
    }
}
