package com.chrishonson.gemmavoice.llm

import com.google.ai.edge.litertlm.Backend
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class LiteRtLlmEngineTest {

    @Test
    fun defaultBackendIsCpu() {
        val engine = LiteRtLlmEngine(cacheDir = "/tmp/cache", assistantName = "TestAssistant")
        assertEquals(LlmBackend.CPU, engine.backend)
    }

    @Test
    fun customBackendIsConfigured() {
        val engine = LiteRtLlmEngine(
            cacheDir = "/tmp/cache",
            assistantName = "TestAssistant",
            backend = LlmBackend.GPU
        )
        assertEquals(LlmBackend.GPU, engine.backend)
    }

    @Test
    fun multimodalEngineConfigEnablesVisionAndAudio() {
        val config = buildEngineConfig(
            modelPath = "/models/gemma.litertlm",
            backend = LlmBackend.GPU,
            cacheDir = "/tmp/cache",
            contextTokens = 4096,
            multimodal = true
        )
        assertEquals("/models/gemma.litertlm", config.modelPath)
        assertIs<Backend.GPU>(config.backend)
        assertIs<Backend.GPU>(config.visionBackend)
        assertIs<Backend.CPU>(config.audioBackend)
        assertEquals(1, config.maxNumImages)
        assertEquals(4096, config.maxNumTokens)
        assertEquals("/tmp/cache", config.cacheDir)
    }

    @Test
    fun textOnlyEngineConfigOmitsVisionAndAudioEncoders() {
        val config = buildEngineConfig(
            modelPath = "/models/custom.litertlm",
            backend = LlmBackend.GPU,
            cacheDir = "/tmp/cache",
            contextTokens = 4096,
            multimodal = false
        )
        assertEquals("/models/custom.litertlm", config.modelPath)
        assertIs<Backend.GPU>(config.backend)
        assertNull(config.visionBackend)
        assertNull(config.audioBackend)
        assertNull(config.maxNumImages)
        assertEquals(4096, config.maxNumTokens)
        assertEquals("/tmp/cache", config.cacheDir)
    }

    @Test
    fun medGemmaEngineConfigForcesTextOnlyAndCpuEvenWhenMultimodalAndGpuRequested() {
        val config = buildEngineConfig(
            modelPath = "/models/medgemma-2-e4b-it.litertlm",
            backend = LlmBackend.GPU,
            cacheDir = "/tmp/cache",
            contextTokens = 4096,
            multimodal = true
        )
        assertEquals("/models/medgemma-2-e4b-it.litertlm", config.modelPath)
        assertIs<Backend.CPU>(config.backend)
        assertNull(config.visionBackend)
        assertNull(config.audioBackend)
        assertNull(config.maxNumImages)
    }

    @Test
    fun gemma4EngineConfigsKeepMultimodalEnabled() {
        listOf("gemma-4-E2B-it.litertlm", "gemma-4-E4B-it.litertlm").forEach { fileName ->
            val config = buildEngineConfig(
                modelPath = "/models/$fileName",
                backend = LlmBackend.GPU,
                cacheDir = "/tmp/cache",
                contextTokens = 4096,
                multimodal = true
            )
            assertIs<Backend.GPU>(config.backend)
            assertIs<Backend.GPU>(config.visionBackend)
            assertIs<Backend.CPU>(config.audioBackend)
            assertEquals(1, config.maxNumImages)
        }
    }
}
