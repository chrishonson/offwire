package com.chrishonson.gemmavoice.bench

import com.chrishonson.gemmavoice.llm.LlmBackend
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AndroidBenchmarkHostTest {

    @Test
    fun writesReportUnderBenchDirectoryAndFormatsBackendLowercase() {
        val dir = Files.createTempDirectory("android-bench-host").toFile()
        try {
            val gpuHost = AndroidBenchmarkHost(dir, "Pixel 9 Pro", LlmBackend.GPU)
            assertEquals("Pixel 9 Pro", gpuHost.deviceModel)
            assertEquals("gpu", gpuHost.backend)

            val path = gpuHost.writeReport("llm-app.json", "{\"ok\":true}")
            val expected = File(dir, "bench/llm-app.json")
            assertEquals(expected.absolutePath, path)
            assertTrue(expected.isFile)
            assertEquals("{\"ok\":true}", expected.readText())

            val cpuHost = AndroidBenchmarkHost(dir, "Pixel 9 Pro", LlmBackend.CPU)
            assertEquals("cpu", cpuHost.backend)
        } finally {
            dir.deleteRecursively()
        }
    }
}
