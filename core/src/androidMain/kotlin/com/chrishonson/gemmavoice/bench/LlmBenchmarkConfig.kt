package com.chrishonson.gemmavoice.bench

import com.chrishonson.gemmavoice.llm.CONTEXT_TOKENS
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import java.util.Locale

const val DEFAULT_BENCHMARK_MODEL = "gemma-4-E2B-it.litertlm"
const val LITERTLM_VERSION = "0.19.1"
const val DEFAULT_SAVE_NOTE_PROMPT = "note that I took ibuprofen at 3pm"

data class LlmBenchmarkParams(
    val backend: String,
    val runs: Int,
    val modelFileName: String,
    val harness: String?,
    val contextTokens: Int,
    val prompt: String?
)

fun parseLlmBenchmarkParams(
    backend: String?,
    runs: Int,
    model: String?,
    harness: String? = null,
    contextTokens: Int = CONTEXT_TOKENS,
    prompt: String? = null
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
        prompt = resolvedPrompt
    )
}

fun resolveBenchmarkModelFile(baseDir: File, modelFileName: String): File =
    File(File(baseDir, "models"), modelFileName)

/** Builds a text-only [EngineConfig] without vision or audio encoders. */
fun buildTextOnlyEngineConfig(modelPath: String, backendParam: String, cacheDir: String): EngineConfig {
    val backendObj = if (backendParam.equals("gpu", ignoreCase = true)) Backend.GPU() else Backend.CPU()
    return EngineConfig(
        modelPath = modelPath,
        backend = backendObj,
        cacheDir = cacheDir
    )
}
