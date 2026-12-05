package com.chrishonson.gemmavoice.voice

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EarconTonesTest {
    @Test
    fun eachToneIsShortAndItsLengthMatchesItsDuration() {
        for (earcon in Earcon.entries) {
            val pcm = EarconTones.pcm16(earcon)
            val ms = EarconTones.durationMs(earcon)
            assertTrue(ms in 80..150, "$earcon lasts $ms ms")
            assertEquals(ms * EarconTones.SAMPLE_RATE_HZ / 1000, pcm.size)
        }
    }

    @Test
    fun tonesStartAndEndAtSilenceSoTheyNeverClick() {
        for (earcon in Earcon.entries) {
            val pcm = EarconTones.pcm16(earcon)
            assertEquals(0, pcm.first().toInt())
            assertEquals(0, pcm.last().toInt())
        }
    }

    @Test
    fun tonesStayBelowTheirPeakLevel() {
        val limit = EarconTones.PEAK * Short.MAX_VALUE + 1
        for (earcon in Earcon.entries) {
            val peak = EarconTones.pcm16(earcon).maxOf { abs(it.toInt()) }
            assertTrue(peak <= limit, "$earcon peaks at $peak")
            assertTrue(peak > limit / 2, "$earcon is nearly silent at $peak")
        }
    }

    @Test
    fun wakeAndEndOfSpeechSoundDifferent() {
        assertFalse(EarconTones.pcm16(Earcon.WAKE).contentEquals(EarconTones.pcm16(Earcon.END_OF_SPEECH)))
    }

    @Test
    fun silentEarconsPlayNothing() {
        assertEquals(0, SilentEarcons.play(Earcon.WAKE))
        assertEquals(0, SilentEarcons.play(Earcon.END_OF_SPEECH))
    }
}
