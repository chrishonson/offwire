package com.chrishonson.gemmavoice.bench

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RouterBenchmarkStatsTest {
    @Test
    fun percentileHandlesEmptyAndNearestRank() {
        assertEquals(0.0, percentile(emptyList(), 0.5))
        val values = listOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0)
        assertEquals(5.0, percentile(values, 0.5))
        assertEquals(10.0, percentile(values, 0.95))
        assertEquals(1.0, percentile(values, 0.0))
        assertEquals(10.0, percentile(values, 1.0))
    }

    @Test
    fun percentileRejectsOutOfRangeFraction() {
        assertFailsWith<IllegalArgumentException> { percentile(listOf(1.0), -0.1) }
        assertFailsWith<IllegalArgumentException> { percentile(listOf(1.0), 1.1) }
    }

    @Test
    fun buildReportAggregatesMatchesAndLatencyStats() {
        val cases = listOf(
            RouterBenchCaseResult("a", "SAVE", "SAVE", true, 5.0, listOf(4.0, 6.0)),
            RouterBenchCaseResult("b", "NONE", "ACTION", false, 9.0, listOf(8.0, 10.0))
        )
        val report = buildRouterBenchmarkReport("TestDevice", loadMs = 120L, runs = 2, caseResults = cases)
        assertEquals("TestDevice", report.deviceModel)
        assertEquals(120L, report.loadMs)
        assertEquals(2, report.runs)
        assertEquals(2, report.caseCount)
        assertEquals(1, report.matchedCount)
        assertEquals(6.0, report.medianMs)
        assertEquals(10.0, report.p95Ms)
        assertEquals(7.0, report.meanMs)
        assertEquals(10.0, report.maxMs)
    }

    @Test
    fun buildReportHandlesEmptyCases() {
        val report = buildRouterBenchmarkReport("TestDevice", loadMs = 0L, runs = 1, caseResults = emptyList())
        assertEquals(0, report.caseCount)
        assertEquals(0, report.matchedCount)
        assertEquals(0.0, report.medianMs)
        assertEquals(0.0, report.p95Ms)
        assertEquals(0.0, report.meanMs)
        assertEquals(0.0, report.maxMs)
    }

    @Test
    fun benchCasesCoverAllFourIntentsAndLongInputs() {
        assertEquals(20, ROUTER_BENCH_CASES.size)
        assertEquals(setOf("SAVE", "ACTION", "NONE", "SAVE+ACTION"), ROUTER_BENCH_CASES.map { it.expected }.toSet())
        assertTrue(ROUTER_BENCH_CASES.any { it.text.split(" ").size > 120 })
    }
}
