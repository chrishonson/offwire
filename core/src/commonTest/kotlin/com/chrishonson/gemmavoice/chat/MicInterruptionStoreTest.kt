package com.chrishonson.gemmavoice.chat

import com.chrishonson.gemmavoice.model.ModelSpec
import com.chrishonson.gemmavoice.net.NetworkActivity
import com.chrishonson.gemmavoice.resource.ResourceSample
import com.chrishonson.gemmavoice.resource.ResourceSampler
import com.chrishonson.gemmavoice.voice.FakeVad
import com.chrishonson.gemmavoice.voice.InMemorySettingsStore
import com.chrishonson.gemmavoice.voice.VoiceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What live voice shows when the system takes the microphone (a call, Siri, an alarm) and when it gives it back. */
@OptIn(ExperimentalCoroutinesApi::class)
class MicInterruptionStoreTest {
    private val testDispatcher = StandardTestDispatcher()
    private val config = VoiceConfig()
    private val audioStream = FakeAudioStream(config)
    private val stt = FakeSpeechToText(defaultTranscript = "what time is it")
    private lateinit var store: ChatStore

    private fun createStore() = ChatStore(
        engine = FakeLlmEngine().apply { chunks = listOf("Noon.") },
        repo = FakeModelRepository(downloaded = true),
        audioStream = audioStream,
        synthesizer = FakeSpeechSynthesizer(),
        micPermission = FakeMicPermission(granted = true),
        stt = stt,
        config = config,
        vad = FakeVad(config),
        models = listOf(ModelSpec("test-model", "Test Gemma", "https://example.com/m.litertlm", "m.litertlm", 1000L)),
        settings = InMemorySettingsStore(),
        resourceMonitor = object : ResourceSampler {
            override fun sample() = ResourceSample(cpuPercent = null, pssMb = null, availMb = null, at = 0L)
            override fun logTurnPeaks(cpuPercent: Double?, pssMb: Double?) = Unit
        },
        resourceDispatcher = testDispatcher,
        networkActivity = NetworkActivity(now = { 0L })
    )

    // Whether the screen claims the mic is listening: the live panel shows "I'm listening" in this state.
    private val showsListening: Boolean
        get() = store.state.value.let { it.livePhase == LivePhase.LISTENING && !it.micMuted }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        store = createStore()
    }

    @AfterTest
    fun tearDown() {
        store.onCleared()
        Dispatchers.resetMain()
    }

    private fun TestScope.startLive() {
        store.dispatch(ChatIntent.Start)
        runCurrent()
        store.dispatch(ChatIntent.EnterLiveMode)
        runCurrent()
        assertTrue(showsListening)
    }

    private fun TestScope.askQuestion() {
        audioStream.push(audioStream.tone(ms = 400))
        audioStream.push(audioStream.silence(ms = 700))
        advanceUntilIdle()
    }

    @Test
    fun interruptionStartShowsTheMicOff() = runTest {
        startLive()

        audioStream.interrupted.value = true
        runCurrent()

        assertFalse(showsListening, "a call holds the mic, so the screen must not say it is listening")
        assertTrue(store.state.value.micMuted)
        assertEquals(LivePhase.LISTENING, store.state.value.livePhase)
        assertEquals(0f, store.state.value.liveLevel)
    }

    @Test
    fun endWithResumeListensAndHearsTheNextQuestion() = runTest {
        startLive()
        audioStream.interrupted.value = true
        runCurrent()

        audioStream.interrupted.value = false
        runCurrent()

        assertTrue(showsListening)
        askQuestion()
        assertEquals(1, stt.callCount, "the next question after the interruption was not heard")
        assertTrue(store.state.value.messages.any { it.text == "what time is it" })
    }

    @Test
    fun endWithoutResumeStopsLiveVoice() = runTest {
        startLive()
        audioStream.interrupted.value = true
        runCurrent()

        audioStream.end()
        runCurrent()

        assertEquals(LivePhase.IDLE, store.state.value.livePhase, "live voice must show it stopped")
        assertFalse(showsListening)
        assertFalse(store.state.value.micMuted)
        assertEquals(0, audioStream.activeCollectors)
    }

    @Test
    fun failedRestartStopsLiveVoiceWithoutCrashing() = runTest {
        startLive()
        audioStream.interrupted.value = true
        runCurrent()

        audioStream.end(IllegalStateException("Audio engine failed"))
        runCurrent()

        assertEquals(LivePhase.IDLE, store.state.value.livePhase)
    }

    @Test
    fun screenNeverSaysListeningWhileTheMicIsDead() = runTest {
        startLive()
        val seen = mutableListOf<Boolean>()
        val micDead = { audioStream.interrupted.value || audioStream.activeCollectors == 0 }
        fun record() {
            runCurrent()
            if (micDead()) seen += showsListening
        }

        audioStream.interrupted.value = true
        record()
        audioStream.interrupted.value = false
        record()
        audioStream.interrupted.value = true
        record()
        audioStream.end()
        record()
        // The stream leaves interrupted set until the next start, then clears it after the flow has ended.
        audioStream.interrupted.value = false
        record()

        assertEquals(List(seen.size) { false }, seen, "listening was shown while the mic was dead")
        assertTrue(seen.size >= 3)
    }

    @Test
    fun userMuteIsNotUndoneWhenAnInterruptionEnds() = runTest {
        startLive()
        store.dispatch(ChatIntent.ToggleMute)
        runCurrent()

        audioStream.interrupted.value = true
        runCurrent()
        audioStream.interrupted.value = false
        runCurrent()

        assertTrue(store.state.value.micMuted)
    }

    @Test
    fun interruptionWhileIdleChangesNothing() = runTest {
        store.dispatch(ChatIntent.Start)
        runCurrent()

        audioStream.interrupted.value = true
        runCurrent()

        assertEquals(LivePhase.IDLE, store.state.value.livePhase)
        assertFalse(store.state.value.micMuted)
    }
}
