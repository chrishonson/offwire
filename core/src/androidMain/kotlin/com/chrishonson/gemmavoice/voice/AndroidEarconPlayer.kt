package com.chrishonson.gemmavoice.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log

private const val LOG_TAG = "GemmaVoice"
private const val BYTES_PER_SHORT = 2

/**
 * Plays the synthesized [EarconTones] from static [AudioTrack]s, one per tone and audio usage, built on first use
 * and replayed from the start each time. In live voice the tones are call audio, like the reply, so they reach the
 * same device and the echo canceller has them as its reference; outside live voice they are media.
 */
class AndroidEarconPlayer(private val callAudio: CommunicationAudio?) : EarconPlayer {
    private val pcm: Map<Earcon, ShortArray> = Earcon.entries.associateWith { EarconTones.pcm16(it) }
    private val tracks = mutableMapOf<Pair<Earcon, Int>, AudioTrack>()
    private val lock = Any()

    override fun play(earcon: Earcon): Int {
        val usage = if (callAudio?.isActive == true) {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        } else {
            AudioAttributes.USAGE_MEDIA
        }
        return try {
            synchronized(lock) {
                val track = tracks.getOrPut(earcon to usage) { build(earcon, usage) }
                // A static track keeps its play head at the end; rewind it before each play.
                track.stop()
                track.reloadStaticData()
                track.play()
            }
            EarconTones.durationMs(earcon)
        } catch (e: IllegalStateException) {
            Log.w(LOG_TAG, "Earcon $earcon not played", e)
            0
        } catch (e: UnsupportedOperationException) {
            Log.w(LOG_TAG, "Earcon $earcon not played", e)
            0
        }
    }

    private fun build(earcon: Earcon, usage: Int): AudioTrack {
        val samples = pcm.getValue(earcon)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(EarconTones.SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(samples.size * BYTES_PER_SHORT)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(samples, 0, samples.size)
        return track
    }

    fun release() = synchronized(lock) {
        tracks.values.forEach { it.release() }
        tracks.clear()
    }
}
