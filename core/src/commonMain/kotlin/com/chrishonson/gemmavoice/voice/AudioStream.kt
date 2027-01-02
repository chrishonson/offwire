package com.chrishonson.gemmavoice.voice

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The microphone. [frames] completes, or fails, when capture ends on its own and cannot come back. While [interrupted]
 * is true the system holds the microphone (a call, Siri, an alarm) and no frames arrive, though capture may resume.
 */
interface AudioStream {
    fun frames(): Flow<ByteArray>

    val interrupted: StateFlow<Boolean> get() = NeverInterrupted
}

private val NeverInterrupted: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
