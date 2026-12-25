package com.chrishonson.gemmavoice.bench

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.chrishonson.gemmavoice.llm.LiteRtLlmEngine
import com.chrishonson.gemmavoice.llm.LlmBackend
import com.chrishonson.gemmavoice.llm.LlmPrompt
import com.chrishonson.gemmavoice.notes.EncryptedFileNotesRepository
import com.chrishonson.gemmavoice.resource.ResourceMonitor
import com.chrishonson.gemmavoice.router.AndroidIntentRouter
import com.chrishonson.gemmavoice.security.KeystoreVaultCipher
import com.chrishonson.gemmavoice.voice.VoiceConfig
import com.google.ai.edge.litertlm.BenchmarkInfo
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

private const val LOG_TAG = "GemmaVoiceBench"
private const val DEFAULT_TOP_K = 64
private const val DEFAULT_TOP_P = 0.95
private const val DEFAULT_TEMPERATURE = 1.0
private const val DEFAULT_SEED = 0
private const val RESOURCE_SAMPLE_INTERVAL_MS = 500L
private const val SYSTEM_INSTRUCTION = "Answer briefly."
private const val IMAGE_PROMPT = "What is this? Answer in one sentence."

private val TEXT_PROMPTS = listOf(
    "What is the capital of France?",
    "In two sentences, why does a GFCI outlet trip?",
    "Give me three tips for reading a furnace data plate."
)

private val saveNoteJson = Json {
    prettyPrint = true
    encodeDefaults = true
}

@Serializable
data class SaveNoteCheckReport(
    val backend: String,
    val deviceModel: String,
    val model: String,
    val libraryVersion: String,
    val loadMs: Long,
    val prompt: String,
    val routeLabel: String?,
    val routeTools: String?,
    val routeMs: Long?,
    val reply: String,
    val toolCalled: Boolean,
    val savedNoteTexts: List<String>,
    val postLoadPssMb: Double?,
    val peakPssMb: Double?,
    val peakCpuPercent: Double?,
    val error: String? = null
)

class LlmBenchmarkRunner(private val context: Context) {

    private val runMutex = Mutex()
    private val runLock = Any()
    private var activeConversation: Conversation? = null
    private var activeLlmEngine: LiteRtLlmEngine? = null
    private val resourceMonitor = ResourceMonitor(context)

    suspend fun run(params: LlmBenchmarkParams, onStatus: (String) -> Unit) {
        runMutex.withLock {
            when (params.harness) {
                "app" -> runAppBenchmark(params, onStatus)
                "save_note" -> runSaveNoteCheck(params, onStatus)
                "router" -> RouterBenchmarkRunner(context).run(params.runs, onStatus)
                else -> runBenchmark(params, onStatus)
            }
        }
    }

    /** Signals any in-flight generation to stop; actual engine teardown stays on the worker coroutine. */
    fun cancel() {
        synchronized(runLock) {
            activeConversation?.cancelProcess()
            activeLlmEngine?.cancel()
        }
    }

    private suspend fun runAppBenchmark(
        params: LlmBenchmarkParams,
        onStatus: (String) -> Unit
    ) = withContext(Dispatchers.Default) {
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val modelFile = resolveBenchmarkModelFile(baseDir, params.modelFileName)
        if (!modelFile.exists()) {
            onStatus("Error: Model missing at ${modelFile.absolutePath}")
            Log.e(LOG_TAG, "Model missing at ${modelFile.absolutePath}")
            return@withContext
        }
        val llmBackend = if (params.backend == "gpu") LlmBackend.GPU else LlmBackend.CPU
        val appEngine = LiteRtLlmEngine(
            context.cacheDir.path,
            VoiceConfig.DEFAULT_ASSISTANT_NAME,
            backend = llmBackend,
            contextTokens = params.contextTokens,
            multimodal = !params.textOnly
        )
        synchronized(runLock) { activeLlmEngine = appEngine }
        try {
            val report = benchmarkEngine(
                appEngine,
                modelFile.absolutePath,
                Build.MODEL,
                params.backend,
                params.runs,
                model = params.modelFileName,
                onStatus = onStatus
            )
            currentCoroutineContext().ensureActive()
            val resultsFile = File(baseDir, "bench/llm-app-${params.contextTokens}.json")
            writeBenchmarkReport(
                resultsFile,
                formatBenchmarkReportJson(report),
                "App benchmark complete",
                onStatus
            )
        } finally {
            synchronized(runLock) {
                if (activeLlmEngine === appEngine) activeLlmEngine = null
            }
            appEngine.close()
        }
    }

    private suspend fun runSaveNoteCheck(
        params: LlmBenchmarkParams,
        onStatus: (String) -> Unit
    ) = withContext(Dispatchers.Default) {
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val modelFile = resolveBenchmarkModelFile(baseDir, params.modelFileName)
        if (!modelFile.exists()) {
            onStatus("Error: Model missing at ${modelFile.absolutePath}")
            Log.e(LOG_TAG, "Model missing at ${modelFile.absolutePath}")
            return@withContext
        }
        val promptText = params.prompt ?: DEFAULT_SAVE_NOTE_PROMPT
        val vaultDir = prepareSaveNoteVaultDir(context.cacheDir)
        try {
            val notesFile = File(vaultDir, "notes.bin")
            val cipher = KeystoreVaultCipher()
            val notesRepo = EncryptedFileNotesRepository(notesFile, cipher)
            val router = AndroidIntentRouter(context)
            val llmBackend = if (params.backend == "gpu") LlmBackend.GPU else LlmBackend.CPU
            val llmEngine = LiteRtLlmEngine(
                cacheDir = context.cacheDir.path,
                assistantName = VoiceConfig.DEFAULT_ASSISTANT_NAME,
                backend = llmBackend,
                contextTokens = params.contextTokens,
                notes = notesRepo,
                router = router,
                multimodal = !params.textOnly
            )
            val outcome = executeSaveNoteTurn(this, llmEngine, router, modelFile, params, promptText, onStatus)
            currentCoroutineContext().ensureActive()
            val reloaded = EncryptedFileNotesRepository(notesFile, cipher)
            val savedTexts = reloaded.notes.value.map { it.text }
            val report = buildSaveNoteReport(params, promptText, llmEngine, outcome, savedTexts)
            val resultsFile = File(baseDir, "bench/save-note-${params.backend}.json")
            writeBenchmarkReport(
                resultsFile,
                saveNoteJson.encodeToString(report),
                "save_note check complete",
                onStatus
            )
        } finally {
            vaultDir.deleteRecursively()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun executeSaveNoteTurn(
        scope: CoroutineScope,
        llmEngine: LiteRtLlmEngine,
        router: AndroidIntentRouter,
        modelFile: File,
        params: LlmBenchmarkParams,
        promptText: String,
        onStatus: (String) -> Unit
    ): SaveNoteOutcome {
        var postLoadPssMb: Double? = null
        var peakPssMb: Double? = null
        var peakCpu: Double? = null
        var loadMs = 0L
        var reply = ""
        var errorMsg: String? = null
        synchronized(runLock) { activeLlmEngine = llmEngine }
        try {
            onStatus("Loading ${params.modelFileName} for save_note")
            val loadStart = SystemClock.elapsedRealtime()
            val loadPeaks = measureWithResourceMonitor(scope) { llmEngine.load(modelFile.absolutePath) }
            loadMs = SystemClock.elapsedRealtime() - loadStart
            currentCoroutineContext().ensureActive()
            postLoadPssMb = resourceMonitor.sample().pssMb
            peakPssMb = maxOfNullable(loadPeaks.peakPssMb, postLoadPssMb)

            onStatus("Sending save_note prompt")
            val turnPeaks = measureWithResourceMonitor(scope) {
                llmEngine.generate(LlmPrompt.Text(promptText)).collect { reply = it }
            }
            peakPssMb = maxOfNullable(peakPssMb, turnPeaks.peakPssMb)
            peakCpu = turnPeaks.peakCpuPercent
            resourceMonitor.logTurnPeaks(peakCpu, turnPeaks.peakPssMb)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorMsg = e.message ?: e.toString()
            Log.e(LOG_TAG, "save_note check failed: $errorMsg", e)
        } finally {
            synchronized(runLock) {
                if (activeLlmEngine === llmEngine) activeLlmEngine = null
            }
            llmEngine.close()
            router.close()
        }
        return SaveNoteOutcome(loadMs, reply, postLoadPssMb, peakPssMb, peakCpu, errorMsg)
    }

    private fun buildSaveNoteReport(
        params: LlmBenchmarkParams,
        promptText: String,
        llmEngine: LiteRtLlmEngine,
        outcome: SaveNoteOutcome,
        savedTexts: List<String>
    ): SaveNoteCheckReport {
        val route = llmEngine.lastRoute
        val report = SaveNoteCheckReport(
            backend = params.backend,
            deviceModel = Build.MODEL,
            model = params.modelFileName,
            libraryVersion = LITERTLM_VERSION,
            loadMs = outcome.loadMs,
            prompt = promptText,
            routeLabel = route?.label,
            routeTools = route?.tools?.name,
            routeMs = route?.millis,
            reply = outcome.reply,
            toolCalled = savedTexts.isNotEmpty(),
            savedNoteTexts = savedTexts,
            postLoadPssMb = outcome.postLoadPssMb,
            peakPssMb = outcome.peakPssMb,
            peakCpuPercent = outcome.peakCpuPercent,
            error = outcome.error
        )
        Log.i(
            LOG_TAG,
            String.format(
                Locale.US,
                "save_note result: model=%s loadMs=%d route=%s/%s/%dms toolCalled=%s saved=%s reply=%s peakPss=%.1fMB",
                report.model,
                report.loadMs,
                report.routeLabel,
                report.routeTools,
                report.routeMs ?: -1L,
                report.toolCalled,
                report.savedNoteTexts,
                report.reply,
                report.peakPssMb ?: 0.0
            )
        )
        return report
    }

    private suspend fun runBenchmark(
        params: LlmBenchmarkParams,
        onStatus: (String) -> Unit
    ) = withContext(Dispatchers.Default) {
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val modelFile = resolveBenchmarkModelFile(baseDir, params.modelFileName)
        val benchDir = File(baseDir, "bench")
        val resultsFile = File(benchDir, "llm-${params.backend}.json")

        if (!modelFile.exists()) {
            onStatus("Error: Model missing at ${modelFile.absolutePath}")
            Log.e(LOG_TAG, "Model missing at ${modelFile.absolutePath}")
            return@withContext
        }

        val modeLabel = if (params.textOnly) "text-only" else "multimodal"
        onStatus("Loading ${params.modelFileName} (${params.backend}, $modeLabel)")
        val initResult = initializeBenchmarkEngine(this, modelFile, params.backend, params.textOnly)
        if (initResult == null) {
            val errorMsg = "Failed to initialize engine for ${params.modelFileName}"
            Log.e(LOG_TAG, errorMsg)
            onStatus("Error: $errorMsg")
            return@withContext
        }

        val activeEngine = initResult.engine
        try {
            currentCoroutineContext().ensureActive()
            val imageFiles = if (params.textOnly) {
                emptyList()
            } else {
                discoverBenchmarkImageFiles(File(benchDir, "img"), initResult.visionAvailable)
            }
            val caseResults = executeAllCases(this, activeEngine, imageFiles, params.runs, onStatus)
            val overallPeakPss = listOfNotNull(
                initResult.postLoadPssMb,
                initResult.peakPssMb,
                caseResults.flatMap { it.runs }.mapNotNull { it.peakPssMb }.maxOrNull()
            ).maxOrNull()
            val report = LlmBenchmarkReport(
                backend = params.backend,
                deviceModel = Build.MODEL,
                model = params.modelFileName,
                libraryVersion = LITERTLM_VERSION,
                loadMs = initResult.loadMs,
                visionAvailable = initResult.visionAvailable,
                visionError = initResult.visionError,
                cases = caseResults,
                postLoadPssMb = initResult.postLoadPssMb,
                peakPssMb = overallPeakPss
            )
            writeBenchmarkReport(resultsFile, formatBenchmarkReportJson(report), "Benchmark complete", onStatus)
        } finally {
            activeEngine.close()
        }
    }

    private suspend fun executeAllCases(
        scope: CoroutineScope,
        activeEngine: Engine,
        imageFiles: List<File>,
        runs: Int,
        onStatus: (String) -> Unit
    ): List<LlmCaseResult> {
        val cases = TEXT_PROMPTS.map { Triple(it, "text", Contents.of(Content.Text(it))) } +
            imageFiles.map { imgFile ->
                val contents = Contents.of(
                    Content.ImageFile(imgFile.absolutePath),
                    Content.Text(IMAGE_PROMPT)
                )
                Triple(imgFile.name, "image", contents)
            }
        return cases.mapIndexed { idx, (name, kind, contents) ->
            val caseNumber = idx + 1
            onStatus("Running case $caseNumber of ${cases.size}")
            Log.i(LOG_TAG, "Running case $caseNumber of ${cases.size}: $name")
            runCase(scope, activeEngine, name, kind, contents, runs)
        }
    }

    private suspend fun initializeBenchmarkEngine(
        scope: CoroutineScope,
        modelFile: File,
        backendParam: String,
        textOnly: Boolean
    ): EngineInitResult? {
        val cachePath = context.cacheDir.path
        if (textOnly) {
            return tryLoadEngine(
                scope,
                buildTextOnlyEngineConfig(modelFile.absolutePath, backendParam, cachePath),
                modeLabel = "text-only",
                modelName = modelFile.name,
                visionAvailable = false
            ) { e -> Log.e(LOG_TAG, "Text-only engine init failed: ${e.message}", e) }
        }
        var firstError: String? = null
        val visionResult = tryLoadEngine(
            scope,
            buildVisionEngineConfig(modelFile.absolutePath, backendParam, cachePath),
            modeLabel = "with vision",
            modelName = modelFile.name,
            visionAvailable = true
        ) { e ->
            firstError = e.message ?: e.toString()
            Log.w(LOG_TAG, "Vision init failed: $firstError. Retrying text-only.")
        }
        return visionResult ?: tryLoadEngine(
            scope,
            buildVisionFallbackEngineConfig(modelFile.absolutePath, backendParam, cachePath),
            modeLabel = "text-only fallback",
            modelName = modelFile.name,
            visionAvailable = false,
            visionError = firstError
        ) { fallbackEx ->
            Log.e(LOG_TAG, "Engine init fallback failed: ${fallbackEx.message}", fallbackEx)
        }
    }

    @Suppress("TooGenericExceptionCaught", "LongParameterList")
    private suspend fun tryLoadEngine(
        scope: CoroutineScope,
        config: EngineConfig,
        modeLabel: String,
        modelName: String,
        visionAvailable: Boolean,
        visionError: String? = null,
        onError: (Exception) -> Unit
    ): EngineInitResult? {
        val loadStart = SystemClock.elapsedRealtime()
        var initialized: Engine? = null
        return try {
            val peaks = measureWithResourceMonitor(scope) {
                val eng = Engine(config)
                initialized = eng
                eng.initialize()
            }
            val loadMs = SystemClock.elapsedRealtime() - loadStart
            val postLoadPss = resourceMonitor.sample().pssMb
            val peakPss = maxOfNullable(peaks.peakPssMb, postLoadPss)
            Log.i(
                LOG_TAG,
                String.format(
                    Locale.US,
                    "Loaded engine %s (%s) in %dms (postLoadPss=%.1fMB peakLoadPss=%.1fMB)",
                    modeLabel,
                    modelName,
                    loadMs,
                    postLoadPss ?: 0.0,
                    peakPss ?: 0.0
                )
            )
            EngineInitResult(
                engine = checkNotNull(initialized),
                loadMs = loadMs,
                visionAvailable = visionAvailable,
                visionError = visionError,
                postLoadPssMb = postLoadPss,
                peakPssMb = peakPss
            )
        } catch (e: CancellationException) {
            runCatching { initialized?.close() }
            throw e
        } catch (e: Exception) {
            runCatching { initialized?.close() }
            onError(e)
            null
        }
    }

    @Suppress("LongParameterList")
    private suspend fun runCase(
        scope: CoroutineScope,
        activeEngine: Engine,
        name: String,
        kind: String,
        contents: Contents,
        runs: Int
    ): LlmCaseResult {
        val runSummaries = mutableListOf<LlmRunSummary>()
        var firstRunReplyText: String? = null

        for (runIdx in 0 until runs) {
            val (summary, replyText) = executeRun(scope, activeEngine, contents)
            runSummaries.add(summary)
            if (runIdx == 0) {
                firstRunReplyText = replyText
            }
            Log.i(
                LOG_TAG,
                String.format(
                    Locale.US,
                    "Run %d: chunks=%d ttftMs=%s firstClauseMs=%s totalMs=%.1f decodeChunksPerSec=%s " +
                        "prefillTok=%s prefillTokPerSec=%s decodeTok=%s decodeTokPerSec=%s peakPss=%.1fMB",
                    runIdx,
                    summary.chunks,
                    summary.ttftMs,
                    summary.firstClauseMs,
                    summary.totalMs,
                    summary.decodeChunksPerSec,
                    summary.prefillTokens,
                    summary.prefillTokensPerSec,
                    summary.decodeTokens,
                    summary.decodeTokensPerSec,
                    summary.peakPssMb ?: 0.0
                )
            )
        }

        return LlmCaseResult(
            name = name,
            kind = kind,
            runs = runSummaries,
            aggregate = aggregate(runSummaries),
            replyText = firstRunReplyText
        )
    }

    private suspend fun executeRun(
        scope: CoroutineScope,
        activeEngine: Engine,
        contents: Contents
    ): Pair<LlmRunSummary, String> {
        val conversation = activeEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(Content.Text(SYSTEM_INSTRUCTION)),
                samplerConfig = SamplerConfig(
                    topK = DEFAULT_TOP_K,
                    topP = DEFAULT_TOP_P,
                    temperature = DEFAULT_TEMPERATURE,
                    seed = DEFAULT_SEED
                )
            )
        )
        var outcome: RunStreamOutcome? = null
        val peaks = measureWithResourceMonitor(scope) {
            outcome = collectRunStream(conversation, contents)
        }
        val captured = checkNotNull(outcome)
        if (captured.channelKeys.isNotEmpty()) {
            Log.i(LOG_TAG, "Run observed non-text channels: ${captured.channelKeys}")
        }
        resourceMonitor.logTurnPeaks(peaks.peakCpuPercent, peaks.peakPssMb)

        val baseSummary = summarize(
            LlmRunTiming(
                sendNanos = captured.sendNanos,
                chunkNanos = captured.chunkNanos,
                chunkTexts = captured.chunkTexts,
                endNanos = captured.endNanos,
                error = captured.error
            )
        )
        val summary = baseSummary.copy(
            prefillTokens = captured.prefillTokens,
            prefillTokensPerSec = captured.prefillTokPerSec,
            decodeTokens = captured.decodeTokens,
            decodeTokensPerSec = captured.decodeTokPerSec,
            peakPssMb = peaks.peakPssMb
        )
        return Pair(summary, captured.reply)
    }

    @OptIn(ExperimentalApi::class)
    @Suppress("TooGenericExceptionCaught")
    private suspend fun collectRunStream(
        conversation: Conversation,
        contents: Contents
    ): RunStreamOutcome {
        val chunkNanos = mutableListOf<Long>()
        val chunkTexts = mutableListOf<String>()
        val replyBuilder = StringBuilder()
        val channelKeys = mutableSetOf<String>()
        var runError: String? = null
        var info: BenchmarkInfo? = null
        val sendNanos = SystemClock.elapsedRealtimeNanos()
        var endNanos = sendNanos
        synchronized(runLock) { activeConversation = conversation }
        try {
            conversation.sendMessageAsync(contents).collect { message ->
                if (message.channels.isNotEmpty()) channelKeys.addAll(message.channels.keys)
                val chunkText = message.contents.contents
                    .mapNotNull { (it as? Content.Text)?.text }
                    .joinToString("")
                if (chunkText.isNotEmpty()) {
                    chunkNanos.add(SystemClock.elapsedRealtimeNanos())
                    chunkTexts.add(chunkText)
                    replyBuilder.append(chunkText)
                }
            }
            endNanos = SystemClock.elapsedRealtimeNanos()
            info = runCatching { conversation.getBenchmarkInfo() }.getOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            endNanos = SystemClock.elapsedRealtimeNanos()
            runError = e.message ?: e.toString()
            Log.e(LOG_TAG, "Run exception: $runError", e)
        } finally {
            synchronized(runLock) {
                if (activeConversation === conversation) activeConversation = null
                conversation.close()
            }
        }
        return RunStreamOutcome(
            sendNanos = sendNanos,
            endNanos = endNanos,
            chunkNanos = chunkNanos,
            chunkTexts = chunkTexts,
            reply = replyBuilder.toString(),
            channelKeys = channelKeys,
            error = runError,
            prefillTokens = info?.lastPrefillTokenCount,
            prefillTokPerSec = info?.lastPrefillTokensPerSecond,
            decodeTokens = info?.lastDecodeTokenCount,
            decodeTokPerSec = info?.lastDecodeTokensPerSecond
        )
    }

    private suspend fun measureWithResourceMonitor(
        scope: CoroutineScope,
        block: suspend () -> Unit
    ): ResourcePeaks {
        var peakCpu: Double? = null
        var peakPss: Double? = null
        fun recordSample() {
            val s = runCatching { resourceMonitor.sample() }.getOrNull() ?: return
            peakCpu = maxOfNullable(peakCpu, s.cpuPercent)
            peakPss = maxOfNullable(peakPss, s.pssMb)
        }
        recordSample()
        val samplerJob: Job = scope.launch {
            while (isActive) {
                delay(RESOURCE_SAMPLE_INTERVAL_MS)
                recordSample()
            }
        }
        try {
            block()
        } finally {
            withContext(NonCancellable) {
                samplerJob.cancelAndJoin()
            }
        }
        recordSample()
        return ResourcePeaks(peakCpu, peakPss)
    }

    private data class EngineInitResult(
        val engine: Engine,
        val loadMs: Long,
        val visionAvailable: Boolean,
        val visionError: String?,
        val postLoadPssMb: Double?,
        val peakPssMb: Double?
    )

    private data class ResourcePeaks(
        val peakCpuPercent: Double?,
        val peakPssMb: Double?
    )

    private data class SaveNoteOutcome(
        val loadMs: Long,
        val reply: String,
        val postLoadPssMb: Double?,
        val peakPssMb: Double?,
        val peakCpuPercent: Double?,
        val error: String?
    )

    private data class RunStreamOutcome(
        val sendNanos: Long,
        val endNanos: Long,
        val chunkNanos: List<Long>,
        val chunkTexts: List<String>,
        val reply: String,
        val channelKeys: Set<String>,
        val error: String?,
        val prefillTokens: Int?,
        val prefillTokPerSec: Double?,
        val decodeTokens: Int?,
        val decodeTokPerSec: Double?
    )
}
