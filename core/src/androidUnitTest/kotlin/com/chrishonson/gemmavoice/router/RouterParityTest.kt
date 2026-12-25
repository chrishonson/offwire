package com.chrishonson.gemmavoice.router

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Holds the Kotlin linear BIO tagger to the Python card-379 tagger (scripts/eval/request_tagger.py) on all 818
 * test cases across R1 (heldout.jsonl test, punct and no-punct) and R5 (long.jsonl test, punct and no-punct):
 * eval/router/parity-all-MiniLM-L6-v2-tagger-linear.json, written by scripts/eval/export_router_parity.py.
 */
class RouterParityTest {
    private val root = generateSequence(File(".").canonicalFile) { it.parentFile }
        .first { File(it, "THIRD_PARTY_NOTICES.md").exists() }
    private val assets = File(root, "core/src/androidMain/assets")
    private val parity = Json.parseToJsonElement(
        File(root, "eval/router/parity-all-MiniLM-L6-v2-tagger-linear.json").readText()
    ).jsonObject
    private val cases = parity.getValue("cases").jsonArray.map { it.jsonObject }
    private val hiddenCases = parity.getValue("hidden_cases").jsonArray.map { it.jsonObject }
    private val vocab = parseVocab(File(assets, ROUTER_VOCAB_ASSET).readText())
    private val tokenizer = WordPieceTokenizer(vocab, ::nfd)
    private val config = parseTaggerConfig(File(assets, ROUTER_CONFIG_ASSET).readText())

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.ints(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.int }
    private fun JsonArray.doubles() = map { it.jsonPrimitive.double }.toDoubleArray()
    private fun JsonArray.floats() = map { it.jsonPrimitive.float }.toFloatArray()
    private fun JsonArray.doubleMatrix() = map { (it as JsonArray).doubles() }.toTypedArray()
    private fun JsonArray.floatMatrix() = map { (it as JsonArray).floats() }.toTypedArray()

    @Test
    fun theAppShipsTheCard379TaggerConfigAndModel() {
        assertEquals(
            File(root, "eval/router/tagger-all-MiniLM-L6-v2-linear.json").readText(),
            File(assets, ROUTER_CONFIG_ASSET).readText()
        )
        assertEquals("linear", config.headType)
        assertEquals(384, config.weights.size)
        assertEquals(5, config.bias.size)
        assertEquals(2.25, config.thresholds.getValue(ToolIntent.SAVE), 1e-9)
        assertEquals(2.9, config.thresholds.getValue(ToolIntent.ACTION), 1e-9)
        assertEquals(parity.getValue("min_span").jsonPrimitive.int, config.minSpan)
        assertEquals(30522, vocab.size)
        assertTrue(File(assets, ROUTER_MODEL_ASSET).exists())
    }

    @Test
    fun tokenizesEveryTestCaseAndEdgeCaseLikePython() {
        assertEquals(818, cases.size)
        var maxLen = 0
        for (case in cases) {
            val expectedIds = case.ints("ids")
            maxLen = maxOf(maxLen, expectedIds.size)
            assertEquals(
                expectedIds,
                tokenizer.encode(case.str("text")).toList(),
                "${case.str("split")}:${case.str("id")}"
            )
        }
        assertTrue(maxLen > 128, "expected R5 test set to exceed 128 tokens, saw max $maxLen")
        for (edge in parity.getValue("tokenizer_edges").jsonArray.map { it.jsonObject }) {
            assertEquals(edge.ints("ids"), tokenizer.encode(edge.str("text")).toList(), edge.str("text"))
        }
    }

    @Test
    fun forwardHeadAndDecodeFromHiddenMatchPythonIncludingLongSequences() {
        val router = TokenTaggerRouter(config, { error("not used") })
        assertEquals(16, hiddenCases.size)
        var sawLong = false
        for (case in hiddenCases) {
            val hidden = case.getValue("hidden").jsonArray.floatMatrix()
            if (hidden.size > 128) sawLong = true
            val expectedLogits = case.getValue("logits").jsonArray.doubleMatrix()
            val actualLogits = router.forwardHead(hidden)
            assertEquals(expectedLogits.size, actualLogits.size, case.str("id"))
            for (t in expectedLogits.indices) {
                for (c in expectedLogits[t].indices) {
                    assertEquals(expectedLogits[t][c], actualLogits[t][c], 1e-4, "${case.str("id")}[$t,$c]")
                }
            }
            val decision = router.decideFromHidden(hidden)
            val expectedMargins = case.getValue("margins").jsonObject
            for (intent in ToolIntent.entries) {
                assertEquals(
                    expectedMargins.getValue(intent.name).jsonPrimitive.double,
                    decision.margins.getValue(intent),
                    1e-4,
                    "${case.str("split")}:${case.str("id")}:${intent.name}"
                )
            }
            assertEquals(case.str("intent"), decision.label, "${case.str("split")}:${case.str("id")}")
        }
        assertTrue(sawLong, "expected at least one hidden parity case with >128 tokens")
    }

    @Test
    fun scoresMatchCard379ExactlyAcrossAllTestSplits() {
        val router = TokenTaggerRouter(config, { error("not used") })
        val rightBySplit = mutableMapOf<String, Int>()
        val totalBySplit = mutableMapOf<String, Int>()
        for (case in cases) {
            val split = case.str("split")
            val contentLogits = case.getValue("content_logits").jsonArray.doubleMatrix()
            val decision = router.decideFromContentLogits(contentLogits)
            val expectedMargins = case.getValue("margins").jsonObject
            for (intent in ToolIntent.entries) {
                assertEquals(
                    expectedMargins.getValue(intent.name).jsonPrimitive.double,
                    decision.margins.getValue(intent),
                    1e-4,
                    "$split:${case.str("id")}:${intent.name}"
                )
            }
            assertEquals(case.str("intent"), decision.label, "$split:${case.str("id")}")
            totalBySplit[split] = (totalBySplit[split] ?: 0) + 1
            if (decision.label == case.str("gold")) {
                rightBySplit[split] = (rightBySplit[split] ?: 0) + 1
            }
        }
        println(
            "RouterParityTest scores: " +
                "R1 (${totalBySplit["r1_test"]}): ${rightBySplit["r1_test"]}, " +
                "no punct: ${rightBySplit["r1_test_nopunct"]}; " +
                "R5 (${totalBySplit["r5_test"]}): ${rightBySplit["r5_test"]}, " +
                "no punct: ${rightBySplit["r5_test_nopunct"]}"
        )
        assertEquals(304, totalBySplit["r1_test"])
        assertEquals(296, rightBySplit["r1_test"])
        assertEquals(304, totalBySplit["r1_test_nopunct"])
        assertEquals(296, rightBySplit["r1_test_nopunct"])
        assertEquals(105, totalBySplit["r5_test"])
        assertEquals(99, rightBySplit["r5_test"])
        assertEquals(105, totalBySplit["r5_test_nopunct"])
        assertEquals(97, rightBySplit["r5_test_nopunct"])
    }
}
