package com.chrishonson.gemmavoice.bench

import com.chrishonson.gemmavoice.llm.CONTEXT_TOKENS
import com.google.ai.edge.litertlm.Backend
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LlmBenchmarkConfigTest {

    @Test
    fun defaultsToCpuMultimodalAndGemma4E2BModel() {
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
        assertFalse(params.textOnly)
    }

    @Test
    fun blankModelFallsBackToDefaultAndTextOnlyOptInIsPreserved() {
        val params = parseLlmBenchmarkParams(
            backend = "GPU",
            runs = 0,
            model = "   ",
            harness = "SAVE_NOTE",
            contextTokens = 2048,
            prompt = "note that I took ibuprofen at 3pm",
            textOnly = true
        )
        assertEquals("gpu", params.backend)
        assertEquals(1, params.runs)
        assertEquals("gemma-4-E2B-it.litertlm", params.modelFileName)
        assertEquals("save_note", params.harness)
        assertEquals(2048, params.contextTokens)
        assertEquals("note that I took ibuprofen at 3pm", params.prompt)
        assertTrue(params.textOnly)
    }

    @Test
    fun explicitModelNameIsPreservedAndResolvedUnderModelsDir() {
        val params = parseLlmBenchmarkParams(
            backend = "gpu",
            runs = 3,
            model = " medgemma-2-e4b-it.litertlm "
        )
        assertEquals("medgemma-2-e4b-it.litertlm", params.modelFileName)
        assertFalse(params.textOnly)
        val baseDir = File("/sdcard/Android/data/app.offwire.console/files")
        val resolved = resolveBenchmarkModelFile(baseDir, params.modelFileName)
        assertEquals(
            File("/sdcard/Android/data/app.offwire.console/files/models/medgemma-2-e4b-it.litertlm"),
            resolved
        )
    }

    @Test
    fun visionEngineConfigEnablesVisionMatchingBackendAndCpuAudio() {
        val gpuConfig = buildVisionEngineConfig(
            modelPath = "/models/gemma-4-E2B-it.litertlm",
            backendParam = "gpu",
            cacheDir = "/cache"
        )
        assertEquals("/models/gemma-4-E2B-it.litertlm", gpuConfig.modelPath)
        assertIs<Backend.GPU>(gpuConfig.backend)
        assertIs<Backend.GPU>(gpuConfig.visionBackend)
        assertIs<Backend.CPU>(gpuConfig.audioBackend)
        assertEquals(1, gpuConfig.maxNumImages)
        assertEquals("/cache", gpuConfig.cacheDir)

        val cpuConfig = buildVisionEngineConfig(
            modelPath = "/models/gemma-4-E2B-it.litertlm",
            backendParam = "cpu",
            cacheDir = "/cache"
        )
        assertIs<Backend.CPU>(cpuConfig.backend)
        assertIs<Backend.CPU>(cpuConfig.visionBackend)
        assertIs<Backend.CPU>(cpuConfig.audioBackend)
        assertEquals(1, cpuConfig.maxNumImages)
    }

    @Test
    fun visionFallbackEngineConfigOmitsVisionAndKeepsCpuAudio() {
        val fallbackConfig = buildVisionFallbackEngineConfig(
            modelPath = "/models/gemma-4-E2B-it.litertlm",
            backendParam = "gpu",
            cacheDir = "/cache"
        )
        assertIs<Backend.GPU>(fallbackConfig.backend)
        assertNull(fallbackConfig.visionBackend)
        assertIs<Backend.CPU>(fallbackConfig.audioBackend)
        assertNull(fallbackConfig.maxNumImages)
        assertEquals("/cache", fallbackConfig.cacheDir)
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

    @Test
    fun discoverBenchmarkImageFilesReturnsSortedImagesOnlyWhenVisionAvailable() {
        val tempDir = Files.createTempDirectory("bench-img-test").toFile()
        try {
            val missingDir = File(tempDir, "missing")
            assertEquals(emptyList(), discoverBenchmarkImageFiles(missingDir, visionAvailable = true))

            val imgDir = File(tempDir, "img").apply { mkdirs() }
            File(imgDir, "b.PNG").writeText("png")
            File(imgDir, "a.jpg").writeText("jpg")
            File(imgDir, "c.JPEG").writeText("ignored")
            File(imgDir, "notes.txt").writeText("ignored")
            File(imgDir, "nested.png").mkdirs()

            assertEquals(emptyList(), discoverBenchmarkImageFiles(imgDir, visionAvailable = false))
            val discovered = discoverBenchmarkImageFiles(imgDir, visionAvailable = true)
            assertEquals(listOf("a.jpg", "b.PNG"), discovered.map { it.name })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun prepareSaveNoteVaultDirWipesStaleFilesAndCreatesCleanDirectory() {
        val cacheDir = Files.createTempDirectory("bench-vault-test").toFile()
        try {
            val existingVault = File(cacheDir, "bench-save-note").apply { mkdirs() }
            File(existingVault, "notes.bin").writeText("stale-vault")
            File(existingVault, "notes.bin.tmp").writeText("stale-tmp")

            val cleanVault = prepareSaveNoteVaultDir(cacheDir)
            assertEquals(existingVault.absolutePath, cleanVault.absolutePath)
            assertTrue(cleanVault.isDirectory)
            assertEquals(emptyList(), cleanVault.listFiles()?.toList().orEmpty())
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
