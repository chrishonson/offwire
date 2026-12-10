package com.chrishonson.gemmavoice.bench

import com.chrishonson.gemmavoice.llm.CONTEXT_TOKENS
import com.google.ai.edge.litertlm.Backend
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class LlmBenchmarkConfigTest {

    @Test
    fun defaultsToCpuAndGemma4E2BModel() {
        val params = parseLlmBenchmarkParams(
            backend = null,
            runs = 3,
            model = null
        )
        assertEquals("cpu", params.backend)
        assertEquals(3, params.runs)
        assertEquals("gemma-4-E2B-it.litertlm", params.modelFileName)
        assertNull(params.harness)
        assertEquals(CONTEXT_TOKENS, params.contextTokens)
        assertNull(params.prompt)
    }

    @Test
    fun blankModelFallsBackToDefault() {
        val params = parseLlmBenchmarkParams(
            backend = "GPU",
            runs = 0,
            model = "   ",
            harness = "SAVE_NOTE",
            contextTokens = 2048,
            prompt = "note that I took ibuprofen at 3pm"
        )
        assertEquals("gpu", params.backend)
        assertEquals(1, params.runs)
        assertEquals("gemma-4-E2B-it.litertlm", params.modelFileName)
        assertEquals("save_note", params.harness)
        assertEquals(2048, params.contextTokens)
        assertEquals("note that I took ibuprofen at 3pm", params.prompt)
    }

    @Test
    fun explicitModelNameIsPreservedAndResolvedUnderModelsDir() {
        val params = parseLlmBenchmarkParams(
            backend = "gpu",
            runs = 3,
            model = " medgemma-2-e4b-it.litertlm "
        )
        assertEquals("medgemma-2-e4b-it.litertlm", params.modelFileName)
        val baseDir = File("/sdcard/Android/data/app.offwire.console/files")
        val resolved = resolveBenchmarkModelFile(baseDir, params.modelFileName)
        assertEquals(
            File("/sdcard/Android/data/app.offwire.console/files/models/medgemma-2-e4b-it.litertlm"),
            resolved
        )
    }

    @Test
    fun textOnlyEngineConfigNeverEnablesVisionOrAudioEncoders() {
        val gpuConfig = buildTextOnlyEngineConfig(
            modelPath = "/models/medgemma-2-e4b-it.litertlm",
            backendParam = "gpu",
            cacheDir = "/cache"
        )
        assertEquals("/models/medgemma-2-e4b-it.litertlm", gpuConfig.modelPath)
        assertIs<Backend.GPU>(gpuConfig.backend)
        assertNull(gpuConfig.visionBackend)
        assertNull(gpuConfig.audioBackend)
        assertNull(gpuConfig.maxNumImages)
        assertEquals("/cache", gpuConfig.cacheDir)

        val cpuConfig = buildTextOnlyEngineConfig(
            modelPath = "/models/gemma-4-E2B-it.litertlm",
            backendParam = "cpu",
            cacheDir = "/cache"
        )
        assertIs<Backend.CPU>(cpuConfig.backend)
        assertNull(cpuConfig.visionBackend)
        assertNull(cpuConfig.audioBackend)
        assertNull(cpuConfig.maxNumImages)
    }
}
