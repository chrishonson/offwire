package com.chrishonson.gemmavoice

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chrishonson.gemmavoice.router.AndroidIntentRouter
import com.chrishonson.gemmavoice.router.ToolIntent
import com.chrishonson.gemmavoice.voice.ParakeetSpeechToText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

private const val SAMPLE_RATE = 16_000
private const val BYTES_PER_SAMPLE = 2
private const val LONGEST_SILENCE_TRANSCRIPT = 100

/**
 * The installed app finds the models it ships with. In an APK they are in the app's own assets. In an app bundle
 * they are in the install-time pack :model-pack, so run this against a bundle install to check that route too
 * (docs/RELEASING.md, "Google Play bundle").
 */
@RunWith(AndroidJUnit4::class)
class PackagedModelsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun routerLoadsItsModelAndRoutesIntentsIncludingLongMessages() {
        val longSave = "I stopped by the hardware store on the way back from the dentist because the kitchen " +
            "faucet has been dripping slowly every evening after we run the dishwasher. The clerk looked at " +
            "the photo I took under the sink and helped me match the brass supply lines and check the " +
            "cartridge style without having to tear the whole valve apart first. While I was standing in the " +
            "plumbing aisle my sister texted asking about the paint color we used in the hallway last spring " +
            "because she wants to try it in her entryway. Write down that the hallway paint is Sherwin " +
            "Williams Alabaster eggshell and the kitchen faucet cartridge part number is Moen 1225B. Then I " +
            "grabbed a roll of plumber tape, paid at the self checkout, and swung by the grocery store for " +
            "lemons and pasta before the evening traffic backed up on the bridge."
        AndroidIntentRouter(context).use { router ->
            assertEquals(listOf(ToolIntent.SAVE), router.decide("save a note that the garage door is open").intents)
            assertEquals(listOf(ToolIntent.ACTION), router.decide("set a timer for ten minutes").intents)
            assertEquals(emptyList(), router.decide("what is the capital of France").intents)
            assertEquals(
                "SAVE+ACTION",
                router.decide(
                    "save a note that the wifi password is cedar-pine and set a timer for ten minutes"
                ).label
            )
            assertEquals(listOf(ToolIntent.SAVE), router.decide(longSave).intents)
        }
    }

    @Test
    fun speechToTextLoadsItsModelAndTranscribesSilence() {
        val silence = ByteArray(SAMPLE_RATE * BYTES_PER_SAMPLE)
        val text = runBlocking { ParakeetSpeechToText(context).transcribe(silence, SAMPLE_RATE) }
        assertTrue(text.length < LONGEST_SILENCE_TRANSCRIPT, "one second of silence came back as: $text")
    }
}
