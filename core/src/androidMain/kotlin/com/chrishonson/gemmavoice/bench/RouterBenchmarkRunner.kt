package com.chrishonson.gemmavoice.bench

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.chrishonson.gemmavoice.router.AndroidIntentRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

private const val LOG_TAG = "GemmaVoiceBench"
private const val NANOS_PER_MS = 1_000_000.0
private const val MEDIAN_FRACTION = 0.5
private const val REPORT_PATH = "bench/router-tagger.json"

private val routerBenchJson = Json {
    prettyPrint = true
    encodeDefaults = true
}

/** Benchmarks [AndroidIntentRouter] latency and labels across [ROUTER_BENCH_CASES]. */
class RouterBenchmarkRunner(private val context: Context) {

    suspend fun run(runs: Int, onStatus: (String) -> Unit) = withContext(Dispatchers.Default) {
        val passCount = runs.coerceAtLeast(1)
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val router = AndroidIntentRouter(context)
        try {
            onStatus("Loading request tagger")
            val loadStart = SystemClock.elapsedRealtime()
            router.warmUp()
            val loadMs = SystemClock.elapsedRealtime() - loadStart
            currentCoroutineContext().ensureActive()

            val caseResults = measureCases(router, passCount, onStatus)
            val report = buildRouterBenchmarkReport(Build.MODEL, loadMs, passCount, caseResults)
            Log.i(
                LOG_TAG,
                String.format(
                    Locale.US,
                    "router tagger bench: model=%s loadMs=%d matched=%d/%d median=%.2fms p95=%.2fms " +
                        "mean=%.2fms max=%.2fms runs=%d",
                    report.deviceModel,
                    report.loadMs,
                    report.matchedCount,
                    report.caseCount,
                    report.medianMs,
                    report.p95Ms,
                    report.meanMs,
                    report.maxMs,
                    report.runs
                )
            )
            writeBenchmarkReport(
                File(baseDir, REPORT_PATH),
                routerBenchJson.encodeToString(report),
                "Router benchmark complete",
                onStatus
            )
        } finally {
            router.close()
        }
    }

    private suspend fun measureCases(
        router: AndroidIntentRouter,
        passCount: Int,
        onStatus: (String) -> Unit
    ): List<RouterBenchCaseResult> {
        val timings = Array(ROUTER_BENCH_CASES.size) { mutableListOf<Double>() }
        val lastLabels = Array(ROUTER_BENCH_CASES.size) { "" }
        for (pass in 0 until passCount) {
            onStatus("Router pass ${pass + 1} of $passCount")
            for (idx in ROUTER_BENCH_CASES.indices) {
                currentCoroutineContext().ensureActive()
                val case = ROUTER_BENCH_CASES[idx]
                val t0 = SystemClock.elapsedRealtimeNanos()
                val decision = router.decide(case.text)
                val elapsedMs = (SystemClock.elapsedRealtimeNanos() - t0) / NANOS_PER_MS
                timings[idx] += elapsedMs
                lastLabels[idx] = decision.label
            }
        }
        return ROUTER_BENCH_CASES.mapIndexed { idx, case ->
            val sorted = timings[idx].sorted()
            val predicted = lastLabels[idx]
            RouterBenchCaseResult(
                id = case.id,
                expected = case.expected,
                predicted = predicted,
                matched = predicted == case.expected,
                medianMs = percentile(sorted, MEDIAN_FRACTION),
                allMs = timings[idx]
            )
        }
    }
}
