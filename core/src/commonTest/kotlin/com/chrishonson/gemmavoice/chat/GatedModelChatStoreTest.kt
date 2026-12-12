package com.chrishonson.gemmavoice.chat

import com.chrishonson.gemmavoice.model.DownloadProgress
import com.chrishonson.gemmavoice.model.ModelAuthException
import com.chrishonson.gemmavoice.model.ModelAuthFailure
import com.chrishonson.gemmavoice.model.ModelRepository
import com.chrishonson.gemmavoice.model.ModelSpec
import com.chrishonson.gemmavoice.model.Models
import com.chrishonson.gemmavoice.model.modelAuthErrorMessage
import com.chrishonson.gemmavoice.net.NetworkActivity
import com.chrishonson.gemmavoice.security.InMemoryHfTokenStore
import com.chrishonson.gemmavoice.security.SecretToken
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
import kotlin.test.assertTrue

private class GatedFakeModelRepository(
    var failure: Throwable? = null,
    var progress: List<DownloadProgress> = listOf(
        DownloadProgress(50L, 100L),
        DownloadProgress(100L, 100L)
    )
) : ModelRepository {
    var downloadCalls = 0
    private var isReady = false

    override fun modelPath(spec: ModelSpec): String = "/models/${spec.fileName}"

    override fun isDownloaded(spec: ModelSpec): Boolean = isReady

    override fun download(spec: ModelSpec): Flow<Long> = flow {
        downloadProgress(spec).collect { emit(it.bytesDownloaded) }
    }

    override fun downloadProgress(spec: ModelSpec): Flow<DownloadProgress> = flow {
        downloadCalls++
        failure?.let { throw it }
        progress.forEach { emit(it) }
        isReady = true
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class GatedModelChatStoreTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createStore(
        repo: ModelRepository = GatedFakeModelRepository(),
        tokenStore: InMemoryHfTokenStore = InMemoryHfTokenStore(),
        engine: FakeLlmEngine = FakeLlmEngine()
    ): ChatStore = ChatStore(
        engine = engine,
        repo = repo,
        audioStream = FakeAudioStream(),
        synthesizer = FakeSpeechSynthesizer(),
        micPermission = FakeMicPermission(granted = true),
        stt = FakeSpeechToText(),
        models = listOf(Models.GEMMA_4_E2B, Models.MEDGEMMA_2_E4B),
        voiceSpec = null,
        networkActivity = NetworkActivity(now = { 0L }),
        hfTokenStore = tokenStore
    )

    @Test
    fun tokenIntentsSaveAndRemoveFromStoreWithoutExposingRawToken() {
        val tokenStore = InMemoryHfTokenStore()
        val store = createStore(tokenStore = tokenStore)
        assertFalse(store.state.value.hasHfToken)

        store.dispatch(ChatIntent.SaveHfToken(SecretToken("hf_ui_token_1")))
        assertTrue(store.state.value.hasHfToken)
        assertEquals("hf_ui_token_1", tokenStore.load()?.value())

        store.dispatch(ChatIntent.RemoveHfToken)
        assertFalse(store.state.value.hasHfToken)
        assertEquals(null, tokenStore.load())
    }

    @Test
    fun gatedDownloadWithoutTokenShowsClearMessageAndSkipsDownload() = runTest {
        val repo = GatedFakeModelRepository()
        val store = createStore(repo = repo)

        store.dispatch(ChatIntent.SelectModel(Models.MEDGEMMA_2_E4B.id))
        store.dispatch(ChatIntent.AcceptModelTerms)
        advanceUntilIdle()
        assertTrue(store.state.value.isGatedModel)

        store.dispatch(ChatIntent.DownloadModel)
        assertEquals(ModelStatus.ConfirmDownload(Models.MEDGEMMA_2_E4B.sizeBytes), store.state.value.modelStatus)

        store.dispatch(ChatIntent.ConfirmDownload)
        advanceUntilIdle()

        assertEquals(0, repo.downloadCalls)
        assertEquals(
            ModelStatus.Error(modelAuthErrorMessage(ModelAuthFailure.MISSING_TOKEN)),
            store.state.value.modelStatus
        )
    }

    @Test
    fun gatedDownloadWithTokenStreamsRuntimeSizeAndLoadsModel() = runTest {
        val repo = GatedFakeModelRepository()
        val engine = FakeLlmEngine()
        val tokenStore = InMemoryHfTokenStore(SecretToken("hf_valid_token"))
        val store = createStore(repo = repo, tokenStore = tokenStore, engine = engine)

        store.dispatch(ChatIntent.SelectModel(Models.MEDGEMMA_2_E4B.id))
        store.dispatch(ChatIntent.AcceptModelTerms)
        advanceUntilIdle()
        store.dispatch(ChatIntent.DownloadModel)
        store.dispatch(ChatIntent.ConfirmDownload)
        advanceUntilIdle()

        assertEquals(1, repo.downloadCalls)
        assertEquals(ModelStatus.Ready, store.state.value.modelStatus)
        assertEquals(listOf("/models/${Models.MEDGEMMA_2_E4B.fileName}"), engine.loadedPaths)
    }

    @Test
    fun auth403MapsToTermsMessageInChatState() = runTest {
        val repo = GatedFakeModelRepository(failure = ModelAuthException(ModelAuthFailure.FORBIDDEN))
        val tokenStore = InMemoryHfTokenStore(SecretToken("hf_valid_but_no_terms"))
        val store = createStore(repo = repo, tokenStore = tokenStore)

        store.dispatch(ChatIntent.SelectModel(Models.MEDGEMMA_2_E4B.id))
        store.dispatch(ChatIntent.AcceptModelTerms)
        advanceUntilIdle()
        store.dispatch(ChatIntent.DownloadModel)
        store.dispatch(ChatIntent.ConfirmDownload)
        advanceUntilIdle()

        assertEquals(
            ModelStatus.Error(modelAuthErrorMessage(ModelAuthFailure.FORBIDDEN)),
            store.state.value.modelStatus
        )
    }
}
