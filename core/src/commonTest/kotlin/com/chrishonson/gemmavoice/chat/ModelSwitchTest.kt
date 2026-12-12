package com.chrishonson.gemmavoice.chat

import com.chrishonson.gemmavoice.model.ModelRepository
import com.chrishonson.gemmavoice.llm.PromptLine
import com.chrishonson.gemmavoice.model.InMemoryTermsAgreementStore
import com.chrishonson.gemmavoice.model.ModelSpec
import com.chrishonson.gemmavoice.model.ModelTerms
import com.chrishonson.gemmavoice.model.Models
import com.chrishonson.gemmavoice.model.TermsAgreement
import com.chrishonson.gemmavoice.net.NetworkActivity
import com.chrishonson.gemmavoice.voice.InMemorySettingsStore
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
    private fun termsV(version: String) = ModelTerms(
        version = version,
        title = "Terms",
        url = "https://example.com/terms",
        summary = "summary",
        notice = "notice",
        disclaimer = "disclaimer"
    )
    private val medical = spec("medical", 4_000L).copy(terms = termsV("v1"))

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createStore(
        engine: FakeLlmEngine = FakeLlmEngine(),
        repo: ModelRepository = PerModelRepository(mutableSetOf("small", "large")),
        settings: InMemorySettingsStore = InMemorySettingsStore(),
        models: List<ModelSpec> = listOf(small, large),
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
        voiceSpec = null,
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
    fun theDefaultCatalogOffersGemma4AndGatedMedGemma() {
        assertEquals(listOf(Models.GEMMA_4_E2B, Models.GEMMA_4_E4B, Models.MEDGEMMA_2_E4B), Models.GEMMA)
        assertEquals(false, Models.GEMMA_4_E2B.gated)
        assertEquals(false, Models.GEMMA_4_E4B.gated)
        assertEquals(true, Models.MEDGEMMA_2_E4B.gated)
    }

    @Test
    fun aDeviceWithLittleRamIsOfferedOnlyE2b() {
        assertEquals(listOf(Models.GEMMA_4_E2B), Models.languageModelsFor(totalRamBytes = 3_000_000_000L))
    }

    @Test
    fun medGemmaNeedsTheSixGbClassAndStaysOffTheThreeGbIpad() {
        val pixel9ProRam = 15_957_116L * 1_024L
        assertTrue(Models.MEDGEMMA_2_E4B in Models.languageModelsFor(totalRamBytes = pixel9ProRam))
        assertTrue(Models.MEDGEMMA_2_E4B !in Models.languageModelsFor(totalRamBytes = 3_000_000_000L))
        assertTrue(Models.MEDGEMMA_2_E4B !in Models.languageModelsFor(totalRamBytes = 5_999_999_999L))
        // Card 372 measured a 4.63 GB peak PSS, so the floor sits above it and no lower than E4B's.
        assertTrue(Models.MEDGEMMA_2_E4B.minRamBytes >= Models.GEMMA_4_E4B.minRamBytes)
        assertTrue(Models.MEDGEMMA_2_E4B.minRamBytes > 4_628_500_000L)
    }

    @Test
    fun medGemmaIsTheMeasuredFileWithItsTermsAndPromptLines() {
        val med = Models.MEDGEMMA_2_E4B
        assertEquals("medgemma-2-e4b-it", med.id)
        assertEquals("medgemma-2-e4b-it.litertlm", med.fileName)
        assertEquals(4_692_606_976L, med.sizeBytes)
        assertEquals(
            "https://huggingface.co/litert-community/medgemma-2-e4b-it-litert-lm/resolve/main/" +
                "medgemma-2-e4b-it.litertlm",
            med.url
        )
        assertEquals("2024-11-15", med.terms?.version)
        assertEquals(setOf(PromptLine.NO_FLATTERY, PromptLine.SHORTER_ON_ASK, PromptLine.HONEST), med.promptLines)
    }

    @Test
    fun gemma4SpecsAreUnchanged() {
        assertEquals(
            ModelSpec(
                id = "gemma-4-E2B-it",
                displayName = "Gemma 4 E2B",
                url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/" +
                    "gemma-4-E2B-it.litertlm",
                fileName = "gemma-4-E2B-it.litertlm",
                sizeBytes = 2_588_147_712L
            ),
            Models.GEMMA_4_E2B
        )
        assertEquals(
            ModelSpec(
                id = "gemma-4-E4B-it",
                displayName = "Gemma 4 E4B",
                url = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/" +
                    "gemma-4-E4B-it.litertlm",
                fileName = "gemma-4-E4B-it.litertlm",
                sizeBytes = 3_659_530_240L,
                minRamBytes = 6_000_000_000L,
                promptLines = setOf(
                    PromptLine.NO_FLATTERY,
                    PromptLine.SHORTER_ON_ASK,
                    PromptLine.REACH_BACK,
                    PromptLine.HONEST
                )
            ),
            Models.GEMMA_4_E4B
        )
    }

    @Test
    fun pickingAModelWithTermsShowsThemAndSwitchesNothing() = runTest {
        val engine = FakeLlmEngine()
        val settings = InMemorySettingsStore()
        val store = createStore(engine = engine, settings = settings, models = listOf(small, medical))
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("medical"))
        advanceUntilIdle()

        assertEquals(medical, store.state.value.termsToAccept)
        assertEquals("small", store.state.value.modelId)
        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertEquals(listOf("/models/small.litertlm"), engine.loadedPaths)
        assertNull(settings.loadModelId())
    }

    @Test
    fun decliningTheTermsKeepsTheCurrentModelAndDownloadsNothing() = runTest {
        val engine = FakeLlmEngine()
        val repo = PerModelRepository(mutableSetOf("small"))
        val settings = InMemorySettingsStore()
        val terms = InMemoryTermsAgreementStore()
        val store = createStore(
            engine = engine,
            repo = repo,
            settings = settings,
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
        assertEquals("Model small", store.state.value.modelName)
        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertEquals(emptyList(), repo.downloads)
        assertEquals(listOf("/models/small.litertlm"), engine.loadedPaths)
        assertNull(settings.loadModelId())
        assertNull(terms.load("medical"))
        // Agreeing with no dialog open does nothing.
        store.dispatch(ChatIntent.AcceptModelTerms)
        advanceUntilIdle()
        assertEquals("small", store.state.value.modelId)
        assertNull(terms.load("medical"))
    }

    @Test
    fun agreeingRecordsTheVersionAndTimeThenSwitchesWithoutDownloading() = runTest {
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

        assertEquals(
            TermsAgreement(accepted = true, version = "v1", acceptedAtEpochMs = 1_765_000_000_000L),
            terms.load("medical")
        )
        assertNull(store.state.value.termsToAccept)
        assertEquals("medical", store.state.value.modelId)
        assertEquals("medical", settings.loadModelId())
        // The file is not here yet: the user starts the download, as for any model.
        assertEquals(ModelStatus.Missing, store.state.value.modelStatus)
        assertEquals(emptyList(), repo.downloads)
    }

    @Test
    fun agreeingToAModelAlreadyOnDiskLoadsIt() = runTest {
        val engine = FakeLlmEngine()
        val store = createStore(
            engine = engine,
            repo = PerModelRepository(mutableSetOf("small", "medical")),
            models = listOf(small, medical)
        )
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("medical"))
        store.dispatch(ChatIntent.AcceptModelTerms)
        advanceUntilIdle()

        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertEquals(listOf("/models/small.litertlm", "/models/medical.litertlm"), engine.loadedPaths)
    }

    @Test
    fun theTermsShowOncePerVersion() = runTest {
        val settings = InMemorySettingsStore()
        val terms = InMemoryTermsAgreementStore()
        val repo = PerModelRepository(mutableSetOf("small", "medical"))
        val store = createStore(repo = repo, settings = settings, models = listOf(small, medical), termsStore = terms)
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        store.dispatch(ChatIntent.SelectModel("medical"))
        store.dispatch(ChatIntent.AcceptModelTerms)
        advanceUntilIdle()
        store.dispatch(ChatIntent.SelectModel("small"))
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("medical"))
        advanceUntilIdle()
        assertNull(store.state.value.termsToAccept)
        assertEquals("medical", store.state.value.modelId)

        // New terms: the saved choice waits, and picking the model asks again.
        val revised = medical.copy(terms = termsV("v2"))
        val next = createStore(repo = repo, settings = settings, models = listOf(small, revised), termsStore = terms)
        assertEquals("medical", settings.loadModelId())
        assertEquals("small", next.state.value.modelId)
        next.dispatch(ChatIntent.Start)
        advanceUntilIdle()
        next.dispatch(ChatIntent.SelectModel("medical"))
        advanceUntilIdle()
        assertEquals(revised, next.state.value.termsToAccept)
        assertEquals("small", next.state.value.modelId)
    }

    @Test
    fun aSavedModelWhoseTermsWereNeverAgreedFallsBackToTheFirst() {
        val store = createStore(settings = InMemorySettingsStore(modelId = "medical"), models = listOf(small, medical))

        assertEquals("small", store.state.value.modelId)
    }

    @Test
    fun aModelWithoutTermsSwitchesWithNoDialog() = runTest {
        val store = createStore()
        store.dispatch(ChatIntent.Start)
        advanceUntilIdle()

        store.dispatch(ChatIntent.SelectModel("large"))
        advanceUntilIdle()

        assertNull(store.state.value.termsToAccept)
        assertEquals("large", store.state.value.modelId)
    }

    @Test
    fun aDeviceWithEnoughRamIsOfferedBoth() {
        assertEquals(Models.GEMMA, Models.languageModelsFor(totalRamBytes = 16_000_000_000L))
        assertEquals(Models.GEMMA, Models.languageModelsFor(totalRamBytes = Models.GEMMA_4_E4B.minRamBytes))
    }

    @Test
    fun gatedModelsAreExcludedWhenUnsupportedAndIncludedWhenSupported() {
        val supported = Models.languageModelsFor(
            totalRamBytes = 16_000_000_000L,
            gatedDownloadsSupported = true
        )
        val unsupported = Models.languageModelsFor(
            totalRamBytes = 16_000_000_000L,
            gatedDownloadsSupported = false
        )

        assertEquals(Models.GEMMA, supported)
        assertTrue(supported.any { it.gated })
        assertEquals(listOf(Models.GEMMA_4_E2B, Models.GEMMA_4_E4B), unsupported)
        assertTrue(unsupported.none { it.gated })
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
}
