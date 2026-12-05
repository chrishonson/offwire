package com.chrishonson.gemmavoice.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The short tones live voice can play: one when the wake word alone is heard, one when a question ends. */
enum class Earcon { WAKE, END_OF_SPEECH }

/** Plays an [Earcon] without blocking and returns how long it sounds in ms, or 0 when nothing plays. */
fun interface EarconPlayer {
    fun play(earcon: Earcon): Int
}

/** For apps without earcons (the classic app) and for tests: nothing plays. */
val SilentEarcons = EarconPlayer { 0 }

/**
 * Original tones, synthesized here rather than shipped as sound files. Each earcon is two short notes a fifth
 * apart: rising for the wake word ("go ahead"), falling and lower for the end of a question ("got it"). Each note
 * is a sine with a little second harmonic for a brighter blip, shaped by a raised-cosine fade in and out so it
 * starts and ends at silence and never clicks. The peak is well below full scale so the tones sit under the voice.
 */
object EarconTones {
    const val SAMPLE_RATE_HZ = 48_000

    /** Peak amplitude as a fraction of full scale, about -10 dBFS. */
    const val PEAK = 0.3

    private const val HARMONIC = 0.12
    private const val ATTACK_MS = 3
    private const val RELEASE_MS = 14
    private const val GAP_MS = 15
    private const val MS_PER_SECOND = 1000
    private const val HALF = 0.5

    // Equal-tempered pitches: E6, B6 for the wake; G6, C6 for the end of speech.
    private const val E6_HZ = 1318.51
    private const val B6_HZ = 1975.53
    private const val G6_HZ = 1567.98
    private const val C6_HZ = 1046.50
    private const val SHORT_NOTE_MS = 40
    private const val WAKE_LONG_NOTE_MS = 55
    private const val END_LONG_NOTE_MS = 60

    private class Note(val hz: Double, val ms: Int)

    private val NOTES: Map<Earcon, List<Note>> = mapOf(
        Earcon.WAKE to listOf(Note(E6_HZ, SHORT_NOTE_MS), Note(B6_HZ, WAKE_LONG_NOTE_MS)),
        Earcon.END_OF_SPEECH to listOf(Note(G6_HZ, SHORT_NOTE_MS), Note(C6_HZ, END_LONG_NOTE_MS))
    )

    fun durationMs(earcon: Earcon): Int {
        val notes = NOTES.getValue(earcon)
        return notes.sumOf { it.ms } + GAP_MS * (notes.size - 1)
    }

    /** Mono 16-bit PCM for [earcon] at [sampleRateHz]. */
    fun pcm16(earcon: Earcon, sampleRateHz: Int = SAMPLE_RATE_HZ): ShortArray {
        val out = ArrayList<Short>()
        NOTES.getValue(earcon).forEachIndexed { index, note ->
            if (index > 0) repeat(samples(GAP_MS, sampleRateHz)) { out.add(0) }
            appendNote(out, note, sampleRateHz)
        }
        return out.toShortArray()
    }

    private fun appendNote(out: MutableList<Short>, note: Note, sampleRateHz: Int) {
        val count = samples(note.ms, sampleRateHz)
        val attack = samples(ATTACK_MS, sampleRateHz)
        val release = samples(RELEASE_MS, sampleRateHz)
        for (k in 0 until count) {
            val phase = 2 * PI * note.hz * k / sampleRateHz
            val wave = (sin(phase) + HARMONIC * sin(2 * phase)) / (1 + HARMONIC)
            val value = PEAK * envelope(k, count, attack, release) * wave * Short.MAX_VALUE
            out.add(value.roundToInt().toShort())
        }
    }

    // Raised-cosine fade in over the first `attack` samples and out over the last `release`; 0 at both ends.
    private fun envelope(k: Int, count: Int, attack: Int, release: Int): Double = when {
        k < attack -> HALF - HALF * cos(PI * k / attack)
        k > count - 1 - release -> HALF - HALF * cos(PI * (count - 1 - k) / release)
        else -> 1.0
    }

    private fun samples(ms: Int, sampleRateHz: Int): Int = ms * sampleRateHz / MS_PER_SECOND
}
