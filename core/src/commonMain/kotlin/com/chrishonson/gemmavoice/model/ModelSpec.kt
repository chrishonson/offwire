package com.chrishonson.gemmavoice.model

import com.chrishonson.gemmavoice.limits.HAI_DEF_TERMS
import com.chrishonson.gemmavoice.llm.PromptLine

data class ModelFile(
    val name: String,
    val sizeBytes: Long
)

/**
 * A language or voice model. [sizeBytes] is the expected file size. When [unpacked] is set the download is a tar.bz2
 * archive and the model is the directory holding those files, so a download is complete only once they all exist.
 * A device with less total RAM than [minRamBytes] is not offered the model. A [sideloadOnly] model is never
 * downloaded in-app and must be pushed via adb. [multimodal] controls whether vision/audio encoders are enabled.
 * [gpuBackend] controls whether the model may run on the GPU backend; false forces CPU.
 * [promptLines] are the per-model system instruction lines its evals chose (see PromptLine). A model with [terms]
 * is switched to only after the user agrees to that version of them.
 */
data class ModelSpec(
    val id: String,
    val displayName: String,
    val url: String,
    val fileName: String,
    val sizeBytes: Long,
    val unpacked: List<ModelFile> = emptyList(),
    val minRamBytes: Long = 0L,
    val sideloadOnly: Boolean = false,
    val multimodal: Boolean = true,
    val gpuBackend: Boolean = true,
    val promptLines: Set<PromptLine> = emptySet(),
    val terms: ModelTerms? = null
) {
    val isArchive: Boolean
        get() = unpacked.isNotEmpty()
}

/** Terms a user agrees to before switching to a model. A new [version] asks again. */
data class ModelTerms(
    val version: String,
    val title: String,
    val url: String,
    val summary: String,
    val notice: String,
    val disclaimer: String
)

object Models {
    // Pinned to the revisions Offwire was tested with. The files on main get replaced, and their size with them.
    val GEMMA_4_E2B = ModelSpec(
        id = "gemma-4-E2B-it",
        displayName = "Gemma 4 E2B",
        url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/" +
            "resolve/0cf3bf1bda4b23e529296ca85ea8ba97807e027c/gemma-4-E2B-it.litertlm",
        fileName = "gemma-4-E2B-it.litertlm",
        sizeBytes = 2_588_147_712L
    )

    val GEMMA_4_E4B = ModelSpec(
        id = "gemma-4-E4B-it",
        displayName = "Gemma 4 E4B",
        url = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/" +
            "resolve/f254b5ba6e36f7d89cc7892e268e9877bc20f0a0/gemma-4-E4B-it.litertlm",
        fileName = "gemma-4-E4B-it.litertlm",
        sizeBytes = 3_659_530_240L,
        // iOS kills the app at 1.2 GB while loading it on a 3 GB iPad. A 16 GB Pixel 9 Pro runs it.
        minRamBytes = 6_000_000_000L,
        promptLines = setOf(
            PromptLine.NO_FLATTERY,
            PromptLine.SHORTER_ON_ASK,
            PromptLine.REACH_BACK,
            PromptLine.HONEST
        )
    )

    val MEDGEMMA_2_E4B = ModelSpec(
        id = "medgemma-2-e4b-it",
        displayName = "MedGemma 2 E4B",
        url = "",
        fileName = "medgemma-2-e4b-it.litertlm",
        // Measured on the Pixel 9 Pro in eval/studies/2026-12-09-medgemma-2-e4b-pixel.
        sizeBytes = 4_692_606_976L,
        // Peak PSS there was 4.63 GB cold, above Gemma 4 E4B, so it needs at least E4B's 6 GB class.
        minRamBytes = 6_000_000_000L,
        sideloadOnly = true,
        // Card 372 ran MedGemma text-only; its vision encoder reports CPU-only support in LiteRT-LM 0.19.1.
        multimodal = false,
        // Pixel 9 Pro Tensor G4 GPU prefill_1024 in LiteRT-LM 0.19.1 poisons global KV caches 5/11/17/23 into
        // deterministic [multimodal]<unused41>... output; CPU runs all multi-turn and long-prefill turns cleanly.
        gpuBackend = false,
        // eval/studies/2026-12-07-medgemma-2-e4b-evals: REACH_BACK fixed one case and broke the other.
        promptLines = setOf(PromptLine.NO_FLATTERY, PromptLine.SHORTER_ON_ASK, PromptLine.HONEST),
        terms = HAI_DEF_TERMS
    )

    /** The language models the user can pick from in classic; the first is the default. */
    val GEMMA = listOf(GEMMA_4_E2B, GEMMA_4_E4B)

    /** All language models, including console-only sideload options. */
    val ALL_LANGUAGE_MODELS = listOf(GEMMA_4_E2B, GEMMA_4_E4B, MEDGEMMA_2_E4B)

    /** The language models a device with [totalRamBytes] can run. */
    fun languageModelsFor(totalRamBytes: Long, includeMedGemma: Boolean = false): List<ModelSpec> {
        val candidates = if (includeMedGemma) ALL_LANGUAGE_MODELS else GEMMA
        return candidates.filter { totalRamBytes >= it.minRamBytes }
    }

    // Kyutai Pocket TTS as exported for sherpa-onnx. The archive's reference encoder is not used (see
    // PocketSpeechSynthesizer), so it is left in the archive and never unpacked.
    val POCKET_TTS = ModelSpec(
        id = "pocket-tts",
        displayName = "Computer voice",
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" +
            "sherpa-onnx-pocket-tts-int8-2026-01-26.tar.bz2",
        fileName = "sherpa-onnx-pocket-tts-int8-2026-01-26.tar.bz2",
        sizeBytes = 98_336_520L,
        unpacked = listOf(
            ModelFile(name = "lm_flow.int8.onnx", sizeBytes = 9_962_530L),
            ModelFile(name = "lm_main.int8.onnx", sizeBytes = 76_341_079L),
            ModelFile(name = "decoder.int8.onnx", sizeBytes = 22_693_618L),
            ModelFile(name = "text_conditioner.onnx", sizeBytes = 16_388_343L),
            ModelFile(name = "vocab.json", sizeBytes = 69_478L),
            ModelFile(name = "token_scores.json", sizeBytes = 123_616L)
        )
    )
}

/** Whether [modelPath] should load with vision and audio encoders enabled. Unknown files default to true. */
fun multimodalFor(modelPath: String, models: List<ModelSpec> = Models.ALL_LANGUAGE_MODELS): Boolean =
    models.firstOrNull { modelPath.substringAfterLast('/') == it.fileName }?.multimodal ?: true

/** Whether [modelPath] may run on the GPU backend. Unknown files default to true. */
fun gpuBackendFor(modelPath: String, models: List<ModelSpec> = Models.ALL_LANGUAGE_MODELS): Boolean =
    models.firstOrNull { modelPath.substringAfterLast('/') == it.fileName }?.gpuBackend ?: true
