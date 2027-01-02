package com.chrishonson.gemmavoice.chat

import com.chrishonson.gemmavoice.AppConfig
import com.chrishonson.gemmavoice.llm.PromptLine
import com.chrishonson.gemmavoice.model.InMemoryTermsAgreementStore
import com.chrishonson.gemmavoice.model.ModelRepository
import com.chrishonson.gemmavoice.model.ModelSpec
import com.chrishonson.gemmavoice.model.ModelTerms
import com.chrishonson.gemmavoice.model.Models
import com.chrishonson.gemmavoice.model.TermsAgreement
import com.chrishonson.gemmavoice.net.NetworkActivity
import com.chrishonson.gemmavoice.voice.InMemorySettingsStore
import com.chrishonson.gemmavoice.voice.VoiceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun spec(id: String, sizeBytes: Long) = ModelSpec(
    id = id,
    displayName = "Model $id",
    url = "https://example.com/$id.litertlm",
    fileName = "$id.litertlm",
    sizeBytes = sizeBytes
)

/** Tracks each model on its own, so one can be on disk while the other is not. */
private class PerModelRepository(val downloaded: MutableSet<String>) : ModelRepository {
    val downloads = mutableListOf<String>()

    override fun modelPath(spec: ModelSpec): String = "/models/${spec.fileName}"

    override fun isDownloaded(spec: ModelSpec): Boolean = spec.id in downloaded

    override fun download(spec: ModelSpec): Flow<Long> = flow {
        downloads += spec.id
        emit(spec.sizeBytes)
        downloaded += spec.id
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ModelSwitchTest {
    private val testDispatcher = StandardTestDispatcher()
    private val small = spec("small", 2_000L)
    private val large = spec("large", 3_000L)
    private val voice = spec("voice", 500L)

    private fun termsV(version: String) = ModelTerms(
        version = version,
        title = "Terms",
        url = "https://example.com/terms",
        summary = "summary",
        notice = "notice",
        disclaimer = "disclaimer"
    )

    private val medical = spec("medical", 4_000L).copy(
        sideloadOnly = true,
        terms = termsV("v1")
    )

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Suppress("LongParameterList")
    private fun createStore(
        engine: FakeLlmEngine = FakeLlmEngine(),
        repo: ModelRepository = PerModelRepository(mutableSetOf("small", "large")),
        settings: InMemorySettingsStore = InMemorySettingsStore(),
        models: List<ModelSpec> = listOf(small, large),
        voiceSpec: ModelSpec? = null,
        termsStore: InMemoryTermsAgreementStore = InMemoryTermsAgreementStore(),
        wallClockMs: () -> Long = { 0L }
    ): ChatStore = ChatStore(
        engine = engine,
        repo = repo,
        audioStream = FakeAudioStream(),
        synthesizer = FakeSpeechSynthesizer(),
        micPermission = FakeMicPermission(granted = true),
        stt = FakeSpeechToText(),
        models = models,
        settings = settings,
        voiceSpec = voiceSpec,
        networkActivity = NetworkActivity(now = { 0L }),
        termsStore = termsStore,
        wallClockMs = wallClockMs
    )

    @Test
    fun startsWithTheFirstModelWhenNoneIsSaved() {
        val store = createStore()

        assertEquals("small", store.state.value.modelId)
        assertEquals("Model small", store.state.value.modelName)
    }

    @Test
    fun startsWithTheSavedModel() = runTest {
        val engine = FakeLlmEngine()
        val store = createStore(engine = engine, settings = InMemorySettingsStore(modelId = "large"))

        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        assertEquals("large", store.state.value.modelId)
        assertEquals(listOf("/models/large.litertlm"), engine.loadedPaths)
    }

    @Test
    fun unknownSavedModelFallsBackToTheFirst() {
        val store = createStore(settings = InMemorySettingsStore(modelId = "gone"))

        assertEquals("small", store.state.value.modelId)
    }

    @Test
    fun switchingToADownloadedModelReloadsTheEngineAndSavesTheChoice() = runTest {
        val engine = FakeLlmEngine()
        val settings = InMemorySettingsStore()
        val store = createStore(engine = engine, settings = settings)
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("large"))
        advanceUntilIdle()

        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertEquals("Model large", store.state.value.modelName)
        assertEquals("large", settings.loadModelId())
        assertEquals(listOf("/models/small.litertlm", "/models/large.litertlm"), engine.loadedPaths)
        assertEquals(1, engine.closeCount)
        assertEquals(1, engine.resetCount)
    }

    @Test
    fun switchingToAMissingModelAsksForItsDownloadAndKeepsTheOther() = runTest {
        val engine = FakeLlmEngine()
        val repo = PerModelRepository(mutableSetOf("small"))
        val store = createStore(engine = engine, repo = repo)
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("large"))
        advanceUntilIdle()
        assertEquals(ModelStatus.Missing, store.state.value.modelStatus)

        store.dispatch(ChatIntent.DownloadModel)
        assertEquals(ModelStatus.ConfirmDownload(large.sizeBytes), store.state.value.modelStatus)
        store.dispatch(ChatIntent.ConfirmDownload)
        advanceUntilIdle()

        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertEquals(setOf("small", "large"), repo.downloaded)
        assertEquals("/models/large.litertlm", engine.loadedPaths.last())
    }

    @Test
    fun switchingStartsANewChat() = runTest {
        val engine = FakeLlmEngine().apply { chunks = listOf("Hi") }
        val store = createStore(engine = engine)
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        store.dispatch(ChatIntent.InputChanged("Hello"))
        store.dispatch(ChatIntent.Send)
        advanceUntilIdle()
        assertTrue(store.state.value.messages.isNotEmpty())

        store.dispatch(ChatIntent.SelectModel("large"))
        advanceUntilIdle()

        assertTrue(store.state.value.messages.isEmpty())
    }

    @Test
    fun selectingTheCurrentModelDoesNothing() = runTest {
        val engine = FakeLlmEngine()
        val store = createStore(engine = engine)
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("small"))
        advanceUntilIdle()

        assertEquals(0, engine.closeCount)
        assertEquals(1, engine.loadedPaths.size)
    }

    @Test
    fun switchingIsIgnoredWhileTheModelLoads() = runTest {
        val engine = FakeLlmEngine().apply { loadGate = kotlinx.coroutines.CompletableDeferred() }
        val store = createStore(engine = engine)
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        assertEquals(ModelStatus.Loading, store.state.value.modelStatus)

        store.dispatch(ChatIntent.SelectModel("large"))
        engine.loadGate?.complete(Unit)
        advanceUntilIdle()

        assertEquals("small", store.state.value.modelId)
        assertEquals(listOf("/models/small.litertlm"), engine.loadedPaths)
    }

    @Test
    fun reloadLoadsTheSameModelAgainInANewChat() = runTest {
        val engine = FakeLlmEngine().apply { chunks = listOf("Hi") }
        val store = createStore(engine = engine)
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        store.dispatch(ChatIntent.InputChanged("Hello"))
        store.dispatch(ChatIntent.Send)
        advanceUntilIdle()

        store.dispatch(ChatIntent.ReloadModel)
        advanceUntilIdle()

        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertTrue(store.state.value.messages.isEmpty())
        assertEquals(listOf("/models/small.litertlm", "/models/small.litertlm"), engine.loadedPaths)
        assertEquals(1, engine.closeCount)
    }

    @Test
    fun theDefaultCatalogOffersE2bThenE4b() {
        assertEquals(listOf(Models.GEMMA_4_E2B, Models.GEMMA_4_E4B), Models.GEMMA)
    }

    @Test
    fun classicConfigExcludesMedGemma() {
        val classicConfig = AppConfig(clonedVoice = false, renameAssistant = true)
        assertFalse(classicConfig.medgemmaOption)
        val pixel9ProRam = 15_957_116L * 1_024L
        assertEquals(Models.GEMMA, Models.languageModelsFor(totalRamBytes = pixel9ProRam))
        assertEquals(
            Models.GEMMA,
            Models.languageModelsFor(totalRamBytes = pixel9ProRam, includeMedGemma = classicConfig.medgemmaOption)
        )
    }

    @Test
    fun aDeviceWithLittleRamIsOfferedOnlyE2b() {
        assertEquals(listOf(Models.GEMMA_4_E2B), Models.languageModelsFor(totalRamBytes = 3_000_000_000L))
    }

    @Test
    fun aDeviceWithEnoughRamIsOfferedBoth() {
        assertEquals(Models.GEMMA, Models.languageModelsFor(totalRamBytes = 16_000_000_000L))
        assertEquals(Models.GEMMA, Models.languageModelsFor(totalRamBytes = Models.GEMMA_4_E4B.minRamBytes))
    }

    @Test
    fun medGemmaNeedsTheSixGbClassWhenEnabledForConsole() {
        val pixel9ProRam = 15_957_116L * 1_024L
        assertTrue(
            Models.MEDGEMMA_2_E4B in Models.languageModelsFor(totalRamBytes = pixel9ProRam, includeMedGemma = true)
        )
        assertTrue(
            Models.MEDGEMMA_2_E4B !in Models.languageModelsFor(totalRamBytes = 3_000_000_000L, includeMedGemma = true)
        )
        assertTrue(
            Models.MEDGEMMA_2_E4B !in Models.languageModelsFor(totalRamBytes = 5_999_999_999L, includeMedGemma = true)
        )
        // Card 372 measured a 4.63 GB peak PSS, so the floor sits above it and no lower than E4B's.
        assertTrue(Models.MEDGEMMA_2_E4B.minRamBytes >= Models.GEMMA_4_E4B.minRamBytes)
        assertTrue(Models.MEDGEMMA_2_E4B.minRamBytes > 4_628_500_000L)
    }

    @Test
    fun medGemmaIsSideloadOnlyTextOnlyWithMeasuredSizeTermsAndPromptLines() {
        val med = Models.MEDGEMMA_2_E4B
        assertEquals("medgemma-2-e4b-it", med.id)
        assertEquals("medgemma-2-e4b-it.litertlm", med.fileName)
        assertEquals(4_692_606_976L, med.sizeBytes)
        assertEquals(6_000_000_000L, med.minRamBytes)
        assertTrue(med.sideloadOnly)
        assertFalse(med.multimodal)
        assertFalse(med.gpuBackend)
        assertTrue(Models.GEMMA_4_E2B.gpuBackend)
        assertTrue(Models.GEMMA_4_E4B.gpuBackend)
        assertEquals(
            setOf(PromptLine.NO_FLATTERY, PromptLine.SHORTER_ON_ASK, PromptLine.HONEST),
            med.promptLines
        )
        assertEquals(com.chrishonson.gemmavoice.limits.HAI_DEF_TERMS, med.terms)
    }

    @Test
    fun pickingAModelWithTermsWaitsForAgreementBeforeSwitching() = runTest {
        val engine = FakeLlmEngine()
        val repo = PerModelRepository(mutableSetOf("small"))
        val settings = InMemorySettingsStore()
        val terms = InMemoryTermsAgreementStore()
        val store = createStore(
            engine = engine,
            repo = repo,
            settings = settings,
            models = listOf(small, medical),
            termsStore = terms,
            wallClockMs = { 1_765_000_000_000L }
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("medical"))
        advanceUntilIdle()

        assertEquals(medical, store.state.value.termsToAccept)
        assertEquals("small", store.state.value.modelId)
        assertEquals(null, settings.loadModelId())
        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertTrue(repo.downloads.isEmpty())
    }

    @Test
    fun decliningTermsKeepsTheCurrentModelSelected() = runTest {
        val engine = FakeLlmEngine()
        val terms = InMemoryTermsAgreementStore()
        val store = createStore(
            engine = engine,
            repo = PerModelRepository(mutableSetOf("small", "medical")),
            models = listOf(small, medical),
            termsStore = terms
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("medical"))
        store.dispatch(ChatIntent.DeclineModelTerms)
        advanceUntilIdle()

        assertNull(store.state.value.termsToAccept)
        assertEquals("small", store.state.value.modelId)
        assertNull(terms.load("medical"))
        assertEquals(listOf("/models/small.litertlm"), engine.loadedPaths)
    }

    @Test
    fun acceptingTermsSavesAgreementAndMissingSideloadNeverDownloads() = runTest {
        val engine = FakeLlmEngine()
        val repo = PerModelRepository(mutableSetOf("small"))
        val settings = InMemorySettingsStore()
        val terms = InMemoryTermsAgreementStore()
        val store = createStore(
            engine = engine,
            repo = repo,
            settings = settings,
            models = listOf(small, medical),
            termsStore = terms,
            wallClockMs = { 1_765_000_000_000L }
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("medical"))
        store.dispatch(ChatIntent.AcceptModelTerms)
        advanceUntilIdle()

        assertNull(store.state.value.termsToAccept)
        assertEquals("medical", store.state.value.modelId)
        assertEquals(MissingSideload("/models/medical.litertlm", medical.sizeBytes), store.state.value.missingSideload)
        assertTrue(store.state.value.modelUsesHaiDefTerms)
        assertEquals(ModelStatus.Missing, store.state.value.modelStatus)
        assertEquals(
            TermsAgreement(accepted = true, version = "v1", acceptedAtEpochMs = 1_765_000_000_000L),
            terms.load("medical")
        )

        store.dispatch(ChatIntent.DownloadModel)
        store.dispatch(ChatIntent.ConfirmDownload)
        advanceUntilIdle()

        assertEquals(ModelStatus.Missing, store.state.value.modelStatus)
        assertTrue(repo.downloads.isEmpty())
    }

    @Test
    fun presentSideloadModelLoadsNormallyWithoutDownloading() = runTest {
        val engine = FakeLlmEngine()
        val repo = PerModelRepository(mutableSetOf("small", "medical"))
        val terms = InMemoryTermsAgreementStore(
            mutableMapOf("medical" to TermsAgreement(accepted = true, version = "v1", acceptedAtEpochMs = 1L))
        )
        val store = createStore(
            engine = engine,
            repo = repo,
            models = listOf(small, medical),
            termsStore = terms
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("medical"))
        advanceUntilIdle()

        assertNull(store.state.value.termsToAccept)
        assertEquals("medical", store.state.value.modelId)
        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertEquals(listOf("/models/small.litertlm", "/models/medical.litertlm"), engine.loadedPaths)
        assertTrue(repo.downloads.isEmpty())
    }

    @Test
    fun presentSideloadModelWithMissingVoiceDownloadsOnlyVoice() = runTest {
        val engine = FakeLlmEngine()
        val repo = PerModelRepository(mutableSetOf("medical"))
        val terms = InMemoryTermsAgreementStore(
            mutableMapOf("medical" to TermsAgreement(accepted = true, version = "v1", acceptedAtEpochMs = 1L))
        )
        val store = createStore(
            engine = engine,
            repo = repo,
            settings = InMemorySettingsStore(modelId = "medical"),
            models = listOf(small, medical),
            voiceSpec = voice,
            termsStore = terms
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        assertEquals(ModelStatus.Missing, store.state.value.modelStatus)
        assertNull(store.state.value.missingSideload)

        store.dispatch(ChatIntent.DownloadModel)
        store.dispatch(ChatIntent.ConfirmDownload)
        advanceUntilIdle()

        assertEquals(listOf("voice"), repo.downloads)
        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
    }

    @Test
    fun checkingAgainAfterPushingSideloadFileWithMissingVoiceClearsMissingSideload() = runTest {
        val engine = FakeLlmEngine()
        val repo = PerModelRepository(mutableSetOf())
        val terms = InMemoryTermsAgreementStore(
            mutableMapOf("medical" to TermsAgreement(accepted = true, version = "v1", acceptedAtEpochMs = 1L))
        )
        val store = createStore(
            engine = engine,
            repo = repo,
            settings = InMemorySettingsStore(modelId = "medical"),
            models = listOf(small, medical),
            voiceSpec = voice,
            termsStore = terms
        )
        assertEquals(MissingSideload("/models/medical.litertlm", medical.sizeBytes), store.state.value.missingSideload)

        repo.downloaded += "medical"
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        assertEquals(ModelStatus.Missing, store.state.value.modelStatus)
        assertNull(store.state.value.missingSideload)

        store.dispatch(ChatIntent.DownloadModel)
        store.dispatch(ChatIntent.ConfirmDownload)
        advanceUntilIdle()

        assertEquals(listOf("voice"), repo.downloads)
        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
    }

    @Test
    fun newTermsVersionAsksAgainAndUnagreedSavedModelFallsBackToFirst() = runTest {
        val medicalV2 = medical.copy(terms = termsV("v2"))
        val terms = InMemoryTermsAgreementStore(
            mutableMapOf("medical" to TermsAgreement(accepted = true, version = "v1", acceptedAtEpochMs = 1L))
        )
        val engine = FakeLlmEngine()
        val store = createStore(
            engine = engine,
            repo = PerModelRepository(mutableSetOf("small", "medical")),
            settings = InMemorySettingsStore(modelId = "medical"),
            models = listOf(small, medicalV2),
            termsStore = terms
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        assertEquals("small", store.state.value.modelId)
        store.dispatch(ChatIntent.SelectModel("medical"))
        assertEquals(medicalV2, store.state.value.termsToAccept)
    }

    @Test
    fun theStateListsTheModelsTheStoreWasGiven() {
        assertEquals(listOf(small, large), createStore().state.value.models)
    }

    @Test
    fun aSavedModelTheDeviceCannotRunFallsBackToTheFirst() = runTest {
        val engine = FakeLlmEngine()
        val store = ChatStore(
            engine = engine,
            repo = PerModelRepository(mutableSetOf("small", "large")),
            audioStream = FakeAudioStream(),
            synthesizer = FakeSpeechSynthesizer(),
            micPermission = FakeMicPermission(granted = true),
            stt = FakeSpeechToText(),
            models = listOf(small),
            settings = InMemorySettingsStore(modelId = "large"),
            voiceSpec = null,
            networkActivity = NetworkActivity(now = { 0L })
        )

        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        assertEquals("small", store.state.value.modelId)
        assertEquals(listOf("/models/small.litertlm"), engine.loadedPaths)
    }

    @Test
    fun textOnlyModelNeverReceivesAudioPromptWhenSttFails() = runTest {
        val textOnly = medical.copy(multimodal = false)
        val engine = FakeLlmEngine()
        val audio = FakeAudioStream()
        val stt = FakeSpeechToText().apply { error = IllegalStateException("stt failed") }
        val store = ChatStore(
            engine = engine,
            repo = PerModelRepository(mutableSetOf("medical")),
            audioStream = audio,
            synthesizer = FakeSpeechSynthesizer(),
            micPermission = FakeMicPermission(granted = true),
            stt = stt,
            models = listOf(textOnly),
            settings = InMemorySettingsStore(modelId = "medical"),
            voiceSpec = null,
            networkActivity = NetworkActivity(now = { 0L }),
            termsStore = InMemoryTermsAgreementStore(
                mutableMapOf("medical" to TermsAgreement(accepted = true, version = "v1", acceptedAtEpochMs = 1L))
            )
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        store.dispatch(ChatIntent.EnterLiveMode)
        advanceUntilIdle()

        audio.push(audio.tone(ms = 400))
        audio.push(audio.silence(ms = 1_500))
        advanceUntilIdle()

        assertTrue(engine.prompts.isEmpty())
        assertEquals(LivePhase.LISTENING, store.state.value.livePhase)
        audio.channel.close()
    }

    @Test
    fun textOnlyModelNeverReceivesAudioPromptWhenSendAudioToModelIsSet() = runTest {
        val textOnly = medical.copy(multimodal = false)
        val engine = FakeLlmEngine()
        val audio = FakeAudioStream()
        val store = ChatStore(
            engine = engine,
            repo = PerModelRepository(mutableSetOf("medical")),
            audioStream = audio,
            synthesizer = FakeSpeechSynthesizer(),
            micPermission = FakeMicPermission(granted = true),
            stt = FakeSpeechToText(transcripts = listOf("hello")),
            config = VoiceConfig(sendAudioToModel = true),
            models = listOf(textOnly),
            settings = InMemorySettingsStore(modelId = "medical"),
            voiceSpec = null,
            networkActivity = NetworkActivity(now = { 0L }),
            termsStore = InMemoryTermsAgreementStore(
                mutableMapOf("medical" to TermsAgreement(accepted = true, version = "v1", acceptedAtEpochMs = 1L))
            )
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        store.dispatch(ChatIntent.EnterLiveMode)
        advanceUntilIdle()

        audio.push(audio.tone(ms = 400))
        audio.push(audio.silence(ms = 1_500))
        advanceUntilIdle()

        assertTrue(engine.prompts.isEmpty())
        assertEquals(LivePhase.LISTENING, store.state.value.livePhase)
        audio.channel.close()
    }
}
