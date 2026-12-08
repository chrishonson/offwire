package com.chrishonson.gemmavoice

import android.content.Context
import com.chrishonson.gemmavoice.voice.pcm16ToFloats
import kotlin.random.Random

private const val SAMPLE_RATE = 16_000
private const val ROUNDS = 10
private const val NOISE = 0.01f
private const val WAV_DATA_HEADER = 8

/**
 * About 37 s of 16 kHz audio for the VAD tests: the "computer" clip in the test assets, a second of silence and a
 * second of low seeded noise, ten times, cut into [frameSamples] frames.
 */
fun vadTestFrames(context: Context, frameSamples: Int): List<FloatArray> {
    val wav = context.assets.open("bench/computer.wav").use { it.readBytes() }
    val data = String(wav, Charsets.ISO_8859_1).indexOf("data") + WAV_DATA_HEADER
    val speech = pcm16ToFloats(wav.copyOfRange(data, wav.size))
    val random = Random(0)
    val round = speech + FloatArray(SAMPLE_RATE) + FloatArray(SAMPLE_RATE) { (random.nextFloat() * 2 - 1) * NOISE }
    val signal = FloatArray(round.size * ROUNDS) { round[it % round.size] }
    return signal.asList().chunked(frameSamples).filter { it.size == frameSamples }.map { it.toFloatArray() }
}
