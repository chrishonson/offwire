package com.chrishonson.gemmavoice.bench

import kotlinx.serialization.Serializable
import kotlin.math.ceil

private const val PERCENTILE_MAX = 1.0
private const val PERCENTILE_MEDIAN = 0.5
private const val PERCENTILE_P95 = 0.95

data class RouterBenchCase(val id: String, val expected: String, val text: String)

@Serializable
data class RouterBenchCaseResult(
    val id: String,
    val expected: String,
    val predicted: String,
    val matched: Boolean,
    val medianMs: Double,
    val allMs: List<Double>
)

@Serializable
data class RouterBenchmarkReport(
    val deviceModel: String,
    val loadMs: Long,
    val runs: Int,
    val caseCount: Int,
    val matchedCount: Int,
    val medianMs: Double,
    val p95Ms: Double,
    val meanMs: Double,
    val maxMs: Double,
    val cases: List<RouterBenchCaseResult>
)

/**
 * Computes the nearest-rank percentile of [sortedValues] for [fraction] in [0.0, 1.0].
 * Returns 0.0 when [sortedValues] is empty.
 */
fun percentile(sortedValues: List<Double>, fraction: Double): Double {
    if (sortedValues.isEmpty()) return 0.0
    require(fraction in 0.0..PERCENTILE_MAX) { "fraction must be in 0.0..1.0, got $fraction" }
    val rank = ceil(fraction * sortedValues.size).toInt().coerceIn(1, sortedValues.size)
    return sortedValues[rank - 1]
}

/** Builds a [RouterBenchmarkReport] from per-case measured timings (in milliseconds). */
fun buildRouterBenchmarkReport(
    deviceModel: String,
    loadMs: Long,
    runs: Int,
    caseResults: List<RouterBenchCaseResult>
): RouterBenchmarkReport {
    val allSamples = caseResults.flatMap { it.allMs }.sorted()
    val mean = if (allSamples.isEmpty()) 0.0 else allSamples.average()
    val max = allSamples.lastOrNull() ?: 0.0
    return RouterBenchmarkReport(
        deviceModel = deviceModel,
        loadMs = loadMs,
        runs = runs,
        caseCount = caseResults.size,
        matchedCount = caseResults.count { it.matched },
        medianMs = percentile(allSamples, PERCENTILE_MEDIAN),
        p95Ms = percentile(allSamples, PERCENTILE_P95),
        meanMs = mean,
        maxMs = max,
        cases = caseResults
    )
}

/**
 * Twenty representative routing benchmark messages covering short clean, short STT,
 * SAVE, ACTION, SAVE+ACTION, NONE, and 60-150+ word long messages (including >128 tokens).
 */
val ROUTER_BENCH_CASES: List<RouterBenchCase> = listOf(
    RouterBenchCase("save-short-1", "SAVE", "Save a note that the garage door is open."),
    RouterBenchCase("save-short-2", "SAVE", "Remember the gate code is 4512."),
    RouterBenchCase("save-short-3", "SAVE", "jot down that the oil filter is wix 51348"),
    RouterBenchCase("save-short-4", "SAVE", "hey computer can you write down I took ibuprofen at 3pm"),
    RouterBenchCase("action-short-1", "ACTION", "Set a timer for ten minutes."),
    RouterBenchCase("action-short-2", "ACTION", "Remind me to call mom at five."),
    RouterBenchCase("action-short-3", "ACTION", "give me directions to the public library"),
    RouterBenchCase("action-short-4", "ACTION", "email sarah the meeting notes from today"),
    RouterBenchCase("none-short-1", "NONE", "What is the capital of France?"),
    RouterBenchCase("none-short-2", "NONE", "How does a GFCI outlet work?"),
    RouterBenchCase("none-short-3", "NONE", "tell me a quick joke about coffee"),
    RouterBenchCase("none-short-4", "NONE", "thanks for the help that was really useful"),
    RouterBenchCase(
        "multi-short-1",
        "SAVE+ACTION",
        "Save a note that the wifi password is cedar-pine and set a timer for ten minutes."
    ),
    RouterBenchCase(
        "multi-short-2",
        "SAVE+ACTION",
        "set a timer for five minutes and write down that the flight is delta 412"
    ),
    RouterBenchCase(
        "none-long-1",
        "NONE",
        "So we took the dog out to the park this morning right after breakfast and the trail by the creek " +
            "was still muddy from the rain last night. Halfway around the loop we ran into our neighbors walking " +
            "their puppy and talked for ten minutes about the fence repair they finished over the weekend. After " +
            "that I stopped by the bakery to grab coffee and sourdough before heading home to answer a few emails " +
            "and sort through the mail on the kitchen counter. Honestly it was just a really calm start to the " +
            "day and I am glad we got outside before the wind picked up around noon."
    ),
    RouterBenchCase(
        "save-long-1",
        "SAVE",
        "I was down in the basement checking on the furnace filter this afternoon because the airflow in the " +
            "upstairs bedroom felt a little weak all week. I pulled the side panel off and shined my flashlight " +
            "inside and noticed the wiring diagram is faded on the corner but the main model sticker is still " +
            "readable. Save a note that the furnace takes a 16 by 25 by 4 MERV 11 filter. After putting the panel " +
            "back on I swept up a little dust near the drain line and made sure the thermostat battery looked " +
            "fine for the rest of the season."
    ),
    RouterBenchCase(
        "action-long-1",
        "ACTION",
        "I just got off a long phone call with the contractor about the deck railing and we finally agreed " +
            "on the cedar boards instead of the composite trim. He said he would send over the revised estimate " +
            "sometime tomorrow morning once the lumber yard confirms the delivery window for next Tuesday. " +
            "Meanwhile I put the first coat of oil on the cutting boards in the garage and wiped them down with " +
            "a rag before coming back inside. Remind me in twenty minutes to wipe off the excess oil from the " +
            "cutting boards."
    ),
    RouterBenchCase(
        "multi-long-1",
        "SAVE+ACTION",
        "Okay so we finished packing the cooler for the camping trip and I checked both lanterns plus the " +
            "extra propane canisters sitting on the shelf near the workbench. The campsite reservation came " +
            "through for loop B site fourteen and I printed the map in case cell reception drops out past the " +
            "ranger station. Save a note that the campsite gate combination is 7842 and set a timer for fifteen " +
            "minutes. Once everything is loaded into the trunk we should still have enough daylight to drive up " +
            "the ridge and set up the tent before dinner time."
    ),
    RouterBenchCase(
        "none-long-128plus",
        "NONE",
        "We spent the entire Saturday afternoon rearranging the shelves in the study and sorting through " +
            "three cardboard boxes of old manuals, spare charging cables, and paperback books from college. At " +
            "first I thought we would finish in an hour, but every time we pulled out a binder we found another " +
            "stack of receipts or old notebooks we had forgotten about completely. We ended up tossing two full " +
            "bags of worn-out adapters and tangled cords, labeling the plastic bins for camera gear and " +
            "networking parts, and wiping down the wooden desk before putting the monitor back. By dinner time " +
            "the room finally felt open and quiet again, so we ordered thai food from the place on fourth street " +
            "and watched a documentary about deep sea exploration while eating on the couch."
    ),
    RouterBenchCase(
        "save-long-128plus",
        "SAVE",
        "I stopped by the hardware store on the way back from the dentist because the kitchen faucet has " +
            "been dripping slowly every evening after we run the dishwasher. The clerk looked at the photo I " +
            "took under the sink and helped me match the brass supply lines and check the cartridge style " +
            "without having to tear the whole valve apart first. While I was standing in the plumbing aisle my " +
            "sister texted asking about the paint color we used in the hallway last spring because she wants to " +
            "try it in her entryway. Write down that the hallway paint is Sherwin Williams Alabaster eggshell " +
            "and the kitchen faucet cartridge part number is Moen 1225B. Then I grabbed a roll of plumber tape, " +
            "paid at the self checkout, and swung by the grocery store for lemons and pasta before the evening " +
            "traffic backed up on the bridge."
    )
)
