package com.chrishonson.gemmavoice.bench

import android.util.Log
import com.chrishonson.gemmavoice.llm.CONTEXT_TOKENS
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import java.util.Locale

const val DEFAULT_BENCHMARK_MODEL = "gemma-4-E2B-it.litertlm"
const val LITERTLM_VERSION = "0.19.1"
const val DEFAULT_SAVE_NOTE_PROMPT = "note that I took ibuprofen at 3pm"
private const val BENCH_LOG_TAG = "GemmaVoiceBench"
private const val SAVE_NOTE_VAULT_DIR_NAME = "bench-save-note"

data class LlmBenchmarkParams(
    val backend: String,
    val runs: Int,
    val modelFileName: String,
    val harness: String?,
    val contextTokens: Int,
    val prompt: String?,
    val textOnly: Boolean = false,
    val thinking: Boolean = false
)

fun parseLlmBenchmarkParams(
    backend: String?,
    runs: Int,
    model: String?,
    harness: String? = null,
    contextTokens: Int = CONTEXT_TOKENS,
    prompt: String? = null,
    textOnly: Boolean = false,
    thinking: Boolean = false
): LlmBenchmarkParams {
    val resolvedBackend = backend?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.US) ?: "cpu"
    val resolvedModel = model?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_BENCHMARK_MODEL
    val resolvedHarness = harness?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.US)
    val resolvedPrompt = prompt?.trim()?.takeIf { it.isNotEmpty() }
    return LlmBenchmarkParams(
        backend = resolvedBackend,
        runs = runs.coerceAtLeast(1),
        modelFileName = resolvedModel,
        harness = resolvedHarness,
        contextTokens = contextTokens.coerceAtLeast(1),
        prompt = resolvedPrompt,
        textOnly = textOnly,
        thinking = thinking
    )
}

fun resolveBenchmarkModelFile(baseDir: File, modelFileName: String): File =
    File(File(baseDir, "models"), modelFileName)

private fun backendFor(backendParam: String): Backend =
    if (backendParam.equals("gpu", ignoreCase = true)) Backend.GPU() else Backend.CPU()

/** Builds an [EngineConfig] with vision and audio encoders enabled. */
fun buildVisionEngineConfig(modelPath: String, backendParam: String, cacheDir: String): EngineConfig {
    val backendObj = backendFor(backendParam)
    return EngineConfig(
        modelPath = modelPath,
        backend = backendObj,
        visionBackend = backendObj,
        audioBackend = Backend.CPU(),
        maxNumImages = 1,
        cacheDir = cacheDir
    )
}

/** Builds a fallback [EngineConfig] without vision encoder when vision initialization fails. */
fun buildVisionFallbackEngineConfig(modelPath: String, backendParam: String, cacheDir: String): EngineConfig =
    EngineConfig(
        modelPath = modelPath,
        backend = backendFor(backendParam),
        audioBackend = Backend.CPU(),
        cacheDir = cacheDir
    )

/** Builds a text-only [EngineConfig] without vision or audio encoders. */
fun buildTextOnlyEngineConfig(modelPath: String, backendParam: String, cacheDir: String): EngineConfig =
    EngineConfig(
        modelPath = modelPath,
        backend = backendFor(backendParam),
        cacheDir = cacheDir
    )

/** Lists sorted `.jpg`/`.png` benchmark image inputs under [imgDir] when vision is enabled. */
fun discoverBenchmarkImageFiles(imgDir: File, visionAvailable: Boolean): List<File> {
    if (!visionAvailable || !imgDir.exists()) return emptyList()
    return imgDir.listFiles { file ->
        file.isFile && (file.extension.equals("jpg", ignoreCase = true) ||
            file.extension.equals("png", ignoreCase = true))
    }?.sortedBy { it.name } ?: emptyList()
}

/** Prepares a clean isolated directory under [cacheDir] for `save_note` benchmark vault storage. */
fun prepareSaveNoteVaultDir(cacheDir: File): File {
    val vaultDir = File(cacheDir, SAVE_NOTE_VAULT_DIR_NAME)
    vaultDir.deleteRecursively()
    vaultDir.mkdirs()
    return vaultDir
}

internal fun maxOfNullable(first: Double?, second: Double?): Double? = when {
    first == null -> second
    second == null -> first
    else -> maxOf(first, second)
}

internal fun writeBenchmarkReport(resultsFile: File, content: String, logLabel: String, onStatus: (String) -> Unit) {
    resultsFile.parentFile?.mkdirs()
    resultsFile.writeText(content)
    Log.i(BENCH_LOG_TAG, "$logLabel. Results written to ${resultsFile.absolutePath}")
    onStatus("Done, wrote ${resultsFile.absolutePath}")
}
