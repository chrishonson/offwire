package com.chrishonson.gemmavoice.router

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.exp
import kotlin.math.ln

/**
 * The per-token BIO request tagger from scripts/eval/request_tagger.py (card-379, top2_linear_r1).
 *
 * Before Gemma replies, MiniLM (with its top two encoder layers fine-tuned for token tagging) reads the raw
 * transcript in a single encoder call (up to 512 WordPiece tokens, no mean-pooling):
 *  1. A 384 x 5 linear head projects each interior token vector to BIO logits: O, B-SAVE, I-SAVE, B-ACTION,
 *     I-ACTION.
 *  2. Each content token scores SAVE and ACTION by logSumExp(B, I) - O, with per-token exclusivity so an
 *     ambiguous token votes only for its higher-scoring intent.
 *  3. An intent fires when at least [TaggerConfig.minSpan] contiguous content tokens meet its fitted threshold
 *     (equivalently, the maximum over contiguous windows of that length of the window minimum).
 * Nothing firing is NONE: plain chat, and Gemma sees no tool schemas at all.
 *
 * eval/studies/2026-12-13-request-tagger/README.md has the scores and training config.
 */
enum class ToolIntent { SAVE, ACTION }

/** Floor margin used when an intent is masked by exclusivity or when fewer than minSpan content tokens exist. */
const val TAGGER_MARGIN_FLOOR = -1e9

private val TAGS = listOf("O", "B-SAVE", "I-SAVE", "B-ACTION", "I-ACTION")
private const val TAG_O = 0
private const val TAG_B_SAVE = 1
private const val TAG_I_SAVE = 2
private const val TAG_B_ACTION = 3
private const val TAG_I_ACTION = 4
private const val SPECIAL_TOKENS_COUNT = 2
private const val MODE_MARGIN = "margin"
private const val HEAD_LINEAR = "linear"

/** Turns a transcript into per-token hidden states (L x D), including [CLS] and [SEP]. */
fun interface TokenEncoder {
    fun encodeTokens(text: String): Array<FloatArray>
}

class TaggerConfig(
    val headType: String,
    val thresholds: Map<ToolIntent, Double>,
    val minSpan: Int,
    val mode: String,
    val exclusive: Boolean,
    /** inputDim x 5, columns O, B-SAVE, I-SAVE, B-ACTION, I-ACTION. */
    val weights: Array<DoubleArray>,
    val bias: DoubleArray
)

/** Reads eval/router/tagger-<model>-linear.json, the head.json file request_tagger.py writes. */
fun parseTaggerConfig(text: String): TaggerConfig {
    val root = Json.parseToJsonElement(text).jsonObject
    val headType = root.string("head_type")
    require(headType == HEAD_LINEAR) { "only the $HEAD_LINEAR tagger head is supported, got $headType" }
    val tags = root.getValue("tags").jsonArray.map { it.jsonPrimitive.content }
    require(tags == TAGS) { "tags must be $TAGS, got $tags" }
    val mode = root.string("mode")
    require(mode == MODE_MARGIN) { "only the $MODE_MARGIN score mode is supported, got $mode" }
    val minSpan = root.getValue("min_span").jsonPrimitive.int
    require(minSpan >= 1) { "min_span must be >= 1, got $minSpan" }
    val thresholdsObj = root.getValue("thresholds").jsonObject
    val thresholds = ToolIntent.entries.associateWith { thresholdsObj.getValue(it.name).jsonPrimitive.double }
    val weightsObj = root.getValue("weights").jsonObject
    val weights = weightsObj.getValue("w").matrix()
    require(weights.isNotEmpty() && weights.all { it.size == TAGS.size }) {
        "weights w must be non-empty with ${TAGS.size} columns"
    }
    val bias = weightsObj.getValue("b").jsonArray.doubles()
    require(bias.size == TAGS.size) { "weights b must have ${TAGS.size} entries, got ${bias.size}" }
    return TaggerConfig(
        headType = headType,
        thresholds = thresholds,
        minSpan = minSpan,
        mode = mode,
        exclusive = root.getValue("exclusive").jsonPrimitive.boolean,
        weights = weights,
        bias = bias
    )
}

private fun JsonElement.matrix() = jsonArray.map { row -> (row as JsonArray).doubles() }.toTypedArray()

private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
private fun JsonArray.doubles() = map { it.jsonPrimitive.double }.toDoubleArray()

/** One routing decision. [intents] best first; empty is NONE. [margins] are each intent's max span margin. */
data class RouteDecision(
    val intents: List<ToolIntent>,
    val margins: Map<ToolIntent, Double>,
    val millis: Long = 0L
) {
    /** "NONE", "SAVE", "ACTION" or "SAVE+ACTION", as the Python eval writes it. */
    val label: String
        get() = intents.sortedBy { it.ordinal }.joinToString("+") { it.name }.ifEmpty { "NONE" }
}

/** End-to-end linear BIO request tagger: one encoder pass per message, then span margin decoding. */
class TokenTaggerRouter(
    private val config: TaggerConfig,
    private val encoder: TokenEncoder,
    private val clockMs: () -> Long = { 0L }
) : TurnRouter {
    override fun decide(transcript: String): RouteDecision {
        val start = clockMs()
        val hidden = encoder.encodeTokens(transcript)
        return decideFromHidden(hidden).copy(millis = clockMs() - start)
    }

    /** Projects (L x D) hidden vectors through the linear head to (L x 5) BIO logits. */
    fun forwardHead(hidden: Array<FloatArray>): Array<DoubleArray> {
        val weights = config.weights
        val bias = config.bias
        return Array(hidden.size) { tokenIndex ->
            val vec = hidden[tokenIndex]
            require(vec.size == weights.size) { "hidden has ${vec.size} dims, weights ${weights.size}" }
            DoubleArray(bias.size) { col ->
                var sum = bias[col]
                for (d in vec.indices) sum += vec[d].toDouble() * weights[d][col]
                sum
            }
        }
    }

    /** Slices off [CLS] and [SEP], runs the linear head on content tokens, and decodes the decision. */
    fun decideFromHidden(hidden: Array<FloatArray>): RouteDecision {
        if (hidden.size < SPECIAL_TOKENS_COUNT + config.minSpan) {
            return RouteDecision(emptyList(), floorMargins())
        }
        val content = Array(hidden.size - SPECIAL_TOKENS_COUNT) { idx -> hidden[idx + 1] }
        return decideFromContentLogits(forwardHead(content))
    }

    /** Scores content-token BIO logits (excluding [CLS] and [SEP]) and fires intents meeting thresholds. */
    fun decideFromContentLogits(contentLogits: Array<DoubleArray>): RouteDecision {
        val margins = maxSpanMargins(contentLogits, config.minSpan, config.exclusive)
        val fired = ToolIntent.entries
            .filter { margins.getValue(it) >= config.thresholds.getValue(it) }
            .sortedByDescending { margins.getValue(it) }
        return RouteDecision(fired, margins)
    }
}

/**
 * Maximum over all contiguous [minSpan]-token windows of the minimum per-token intent margin.
 * Matches max_span_scores(..., mode="margin", agg="min") in scripts/eval/request_tagger.py.
 */
fun maxSpanMargins(
    contentLogits: Array<DoubleArray>,
    minSpan: Int,
    exclusive: Boolean = true
): Map<ToolIntent, Double> {
    if (contentLogits.size < minSpan) return floorMargins()
    val saveScores = DoubleArray(contentLogits.size)
    val actionScores = DoubleArray(contentLogits.size)
    for (i in contentLogits.indices) {
        val z = contentLogits[i]
        val sSave = logSumExp(z[TAG_B_SAVE], z[TAG_I_SAVE]) - z[TAG_O]
        val sAction = logSumExp(z[TAG_B_ACTION], z[TAG_I_ACTION]) - z[TAG_O]
        if (exclusive) {
            if (sSave >= sAction) {
                saveScores[i] = sSave
                actionScores[i] = TAGGER_MARGIN_FLOOR
            } else {
                saveScores[i] = TAGGER_MARGIN_FLOOR
                actionScores[i] = sAction
            }
        } else {
            saveScores[i] = sSave
            actionScores[i] = sAction
        }
    }
    return mapOf(
        ToolIntent.SAVE to maxWindowMin(saveScores, minSpan),
        ToolIntent.ACTION to maxWindowMin(actionScores, minSpan)
    )
}

private fun floorMargins(): Map<ToolIntent, Double> =
    mapOf(ToolIntent.SAVE to TAGGER_MARGIN_FLOOR, ToolIntent.ACTION to TAGGER_MARGIN_FLOOR)

private fun logSumExp(a: Double, b: Double): Double {
    val maxVal = maxOf(a, b)
    return maxVal + ln(exp(a - maxVal) + exp(b - maxVal))
}

private fun maxWindowMin(scores: DoubleArray, windowSize: Int): Double {
    var best = Double.NEGATIVE_INFINITY
    val lastStart = scores.size - windowSize
    for (start in 0..lastStart) {
        var windowMin = scores[start]
        for (offset in 1 until windowSize) {
            val v = scores[start + offset]
            if (v < windowMin) windowMin = v
        }
        if (windowMin > best) best = windowMin
    }
    return best
}
