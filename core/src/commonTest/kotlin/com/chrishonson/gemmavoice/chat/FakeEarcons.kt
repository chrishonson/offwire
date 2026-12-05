package com.chrishonson.gemmavoice.chat

import com.chrishonson.gemmavoice.voice.Earcon
import com.chrishonson.gemmavoice.voice.EarconPlayer

class FakeEarcons(private val durationMs: Int = 110) : EarconPlayer {
    val played = mutableListOf<Earcon>()

    override fun play(earcon: Earcon): Int {
        played += earcon
        return durationMs
    }
}
