package com.chrishonson.gemmavoice.router

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class IntentRouterTest {
    // 2-dim hidden states -> 5 BIO logits (O, B-SAVE, I-SAVE, B-ACTION, I-ACTION).
    // Dim 0 drives SAVE (B and I), dim 1 drives ACTION (B and I).
    private val config = TaggerConfig(
        headType = "linear",
        thresholds = mapOf(ToolIntent.SAVE to 1.0, ToolIntent.ACTION to 1.5),
        minSpan = 2,
        mode = "margin",
        exclusive = true,
        weights = arrayOf(
            doubleArrayOf(0.0, 3.0, 3.0, 0.0, 0.0),
            doubleArrayOf(0.0, 0.0, 0.0, 3.0, 3.0)
        ),
        bias = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0)
    )

    private val seen = mutableListOf<String>()

    private fun encoderFor(tokens: Array<FloatArray>) = TokenEncoder { text ->
        seen += text
        tokens
    }

    @Test
    fun decideCallsEncoderExactlyOnceWithRawTranscriptAndTimesIt() {
        var now = 100L
        val hidden = arrayOf(
            floatArrayOf(0f, 0f), // [CLS]
            floatArrayOf(1f, 0f),
            floatArrayOf(1f, 0f),
            floatArrayOf(0f, 0f)  // [SEP]
        )
        val router = TokenTaggerRouter(
            config,
            TokenEncoder { text ->
                seen += text
                now += 17L
                hidden
            },
            clockMs = { now }
        )
        val raw = "  Hey Computer, Save the gate code! "
        val decision = router.decide(raw)
        assertEquals(listOf(raw), seen)
        assertEquals("SAVE", decision.label)
        assertEquals(17L, decision.millis)
    }

    @Test
    fun forwardHeadMatchesLinearProjection() {
        val router = TokenTaggerRouter(config, encoderFor(emptyArray()))
        val logits = router.forwardHead(arrayOf(floatArrayOf(2f, -1f)))
        assertEquals(1, logits.size)
        assertEquals(listOf(1.0, 6.0, 6.0, -3.0, -3.0), logits[0].toList())
    }

    @Test
    fun decideFromHiddenStripsClsAndSepAndHandlesShortInputs() {
        val router = TokenTaggerRouter(config, encoderFor(emptyArray()))
        // Even strong logits in [CLS] and [SEP] must be ignored when only 1 content token exists.
        val tooShort = arrayOf(
            floatArrayOf(5f, 0f),
            floatArrayOf(5f, 0f),
            floatArrayOf(5f, 0f)
        )
        val shortDecision = router.decideFromHidden(tooShort)
        assertEquals("NONE", shortDecision.label)
        assertEquals(TAGGER_MARGIN_FLOOR, shortDecision.margins.getValue(ToolIntent.SAVE))
        assertEquals(TAGGER_MARGIN_FLOOR, shortDecision.margins.getValue(ToolIntent.ACTION))

        // 2 content tokens matching ACTION trigger ACTION.
        val actionTokens = arrayOf(
            floatArrayOf(0f, 0f),
            floatArrayOf(0f, 1f),
            floatArrayOf(0f, 1f),
            floatArrayOf(0f, 0f)
        )
        val actionDecision = router.decideFromHidden(actionTokens)
        assertEquals("ACTION", actionDecision.label)
        assertEquals(TAGGER_MARGIN_FLOOR, actionDecision.margins.getValue(ToolIntent.SAVE))
        assertTrue(actionDecision.margins.getValue(ToolIntent.ACTION) > 2.5)
    }

    @Test
    fun maxSpanMarginsRequiresTwoContiguousTokensAndHandlesMulti() {
        val baseO = doubleArrayOf(2.0, 0.0, 0.0, 0.0, 0.0)
        // Isolated 1-token SAVE spike must not fire.
        val singleSpike = arrayOf(
            doubleArrayOf(0.0, 5.0, 0.0, 0.0, 0.0),
            baseO,
            baseO
        )
        val spikeMargins = maxSpanMargins(singleSpike, minSpan = 2, exclusive = true)
        assertTrue(spikeMargins.getValue(ToolIntent.SAVE) < 0.0)
        assertTrue(spikeMargins.getValue(ToolIntent.ACTION) < 0.0)

        // Separate 2-token SAVE and 2-token ACTION spans fire both.
        val multi = arrayOf(
            doubleArrayOf(0.0, 5.0, 0.0, 0.0, 0.0),
            doubleArrayOf(0.0, 0.0, 4.5, 0.0, 0.0),
            baseO,
            doubleArrayOf(0.0, 0.0, 0.0, 4.0, 0.0),
            doubleArrayOf(0.0, 0.0, 0.0, 0.0, 4.2)
        )
        val multiDecision = TokenTaggerRouter(config, encoderFor(emptyArray())).decideFromContentLogits(multi)
        assertEquals("SAVE+ACTION", multiDecision.label)
        assertEquals(listOf(ToolIntent.SAVE, ToolIntent.ACTION), multiDecision.intents)
    }

    @Test
    fun exclusivityPreventsDoubleFireOnSingleAmbiguousSpan() {
        val ambiguous = arrayOf(
            doubleArrayOf(0.0, 4.0, 0.0, 3.0, 0.0),
            doubleArrayOf(0.0, 0.0, 4.0, 0.0, 3.0)
        )
        val excl = maxSpanMargins(ambiguous, minSpan = 2, exclusive = true)
        assertTrue(excl.getValue(ToolIntent.SAVE) > 3.5)
        assertEquals(TAGGER_MARGIN_FLOOR, excl.getValue(ToolIntent.ACTION))

        val nonExcl = maxSpanMargins(ambiguous, minSpan = 2, exclusive = false)
        assertTrue(nonExcl.getValue(ToolIntent.SAVE) > 3.5)
        assertTrue(nonExcl.getValue(ToolIntent.ACTION) > 2.5)
    }

    @Test
    fun logSumExpStaysFiniteForLargeLogits() {
        val huge = arrayOf(
            doubleArrayOf(1000.0, 1005.0, 1005.0, 0.0, 0.0),
            doubleArrayOf(1000.0, 1005.0, 1005.0, 0.0, 0.0)
        )
        val margins = maxSpanMargins(huge, minSpan = 2, exclusive = true)
        assertTrue(margins.getValue(ToolIntent.SAVE).isFinite())
        assertEquals(5.0 + kotlin.math.ln(2.0), margins.getValue(ToolIntent.SAVE), 1e-9)
    }

    @Test
    fun labelListsIntentsInSaveActionOrder() {
        assertEquals("SAVE+ACTION", RouteDecision(listOf(ToolIntent.ACTION, ToolIntent.SAVE), emptyMap()).label)
        assertEquals("NONE", RouteDecision(emptyList(), emptyMap()).label)
    }

    @Test
    fun parsesValidTaggerConfig() {
        val parsed = parseTaggerConfig(
            """{"head_type":"linear","tags":["O","B-SAVE","I-SAVE","B-ACTION","I-ACTION"],""" +
                """"thresholds":{"SAVE":2.25,"ACTION":2.9},"min_span":2,"mode":"margin","exclusive":true,""" +
                """"weights":{"w":[[1,2,3,4,5],[6,7,8,9,10]],"b":[0.1,0.2,0.3,0.4,0.5]}}"""
        )
        assertEquals("linear", parsed.headType)
        assertEquals(2, parsed.minSpan)
        assertEquals("margin", parsed.mode)
        assertTrue(parsed.exclusive)
        assertEquals(2.25, parsed.thresholds.getValue(ToolIntent.SAVE))
        assertEquals(2.9, parsed.thresholds.getValue(ToolIntent.ACTION))
        assertEquals(10.0, parsed.weights[1][4])
        assertEquals(0.5, parsed.bias[4])
    }

    @Test
    fun rejectsInvalidTaggerConfigs() {
        val valid = """{"head_type":"linear","tags":["O","B-SAVE","I-SAVE","B-ACTION","I-ACTION"],""" +
            """"thresholds":{"SAVE":2.0,"ACTION":2.0},"min_span":2,"mode":"margin","exclusive":true,""" +
            """"weights":{"w":[[0,0,0,0,0]],"b":[0,0,0,0,0]}}"""
        assertFailsWith<IllegalArgumentException> {
            parseTaggerConfig(valid.replace("\"linear\"", "\"mlp\""))
        }
        assertFailsWith<IllegalArgumentException> {
            parseTaggerConfig(valid.replace("\"B-SAVE\",\"I-SAVE\"", "\"I-SAVE\",\"B-SAVE\""))
        }
        assertFailsWith<IllegalArgumentException> {
            parseTaggerConfig(valid.replace("\"margin\"", "\"prob\""))
        }
        assertFailsWith<IllegalArgumentException> {
            parseTaggerConfig(valid.replace("\"min_span\":2", "\"min_span\":0"))
        }
        assertFailsWith<IllegalArgumentException> {
            parseTaggerConfig(valid.replace("[[0,0,0,0,0]]", "[[0,0,0]]"))
        }
        assertFailsWith<IllegalArgumentException> {
            parseTaggerConfig(valid.replace("[0,0,0,0,0]", "[0,0]"))
        }
        assertFailsWith<NoSuchElementException> {
            parseTaggerConfig(valid.replace("\"ACTION\":2.0", "\"OTHER\":2.0"))
        }
    }
}
