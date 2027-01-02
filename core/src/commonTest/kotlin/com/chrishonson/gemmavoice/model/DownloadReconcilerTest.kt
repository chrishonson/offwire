package com.chrishonson.gemmavoice.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadReconcilerTest {
    private val spec = ModelSpec(
        id = "tiny",
        displayName = "Tiny",
        url = "https://example.com/tiny.bin",
        fileName = "tiny.bin",
        sizeBytes = 5L
    )
    private val catalog = listOf(spec)

    private fun task(id: Long, specId: String? = spec.id, active: Boolean = true, bytes: Long = 0L) =
        SessionTask(id = id, specId = specId, active = active, bytesReceived = bytes)

    @Test
    fun specOfATaskFromBeforeARelaunchComesFromTheCatalog() {
        assertEquals(spec, DownloadReconciler.specFor("tiny", tracked = emptyMap(), catalog = catalog))
    }

    @Test
    fun trackedSpecWinsOverTheCatalog() {
        val tracked = spec.copy(url = "https://example.com/other.bin")
        assertEquals(tracked, DownloadReconciler.specFor("tiny", mapOf("tiny" to tracked), catalog))
    }

    @Test
    fun taskWithNoOrAnUnknownDescriptionHasNoSpec() {
        assertNull(DownloadReconciler.specFor(null, emptyMap(), catalog))
        assertNull(DownloadReconciler.specFor("gone", emptyMap(), catalog))
    }

    @Test
    fun reopenMidDownloadAdoptsTheRunningTaskWithItsProgress() {
        val running = task(id = 7, bytes = 3L)
        val result = DownloadReconciler.reconcile(listOf(running), catalog, trackedTaskIds = emptyMap())
        assertEquals(mapOf("tiny" to running), result.adopt)
        assertTrue(result.cancel.isEmpty())
    }

    @Test
    fun aTaskAlreadyTrackedIsNeitherAdoptedAgainNorCancelled() {
        val result = DownloadReconciler.reconcile(listOf(task(id = 7)), catalog, mapOf("tiny" to 7L))
        assertTrue(result.adopt.isEmpty())
        assertTrue(result.cancel.isEmpty())
    }

    @Test
    fun duplicateTasksKeepTheFurthestAlongAndCancelTheRest() {
        val behind = task(id = 1, bytes = 1L)
        val ahead = task(id = 2, bytes = 4L)
        val result = DownloadReconciler.reconcile(listOf(behind, ahead), catalog, emptyMap())
        assertEquals(mapOf("tiny" to ahead), result.adopt)
        assertEquals(listOf(behind), result.cancel)
    }

    @Test
    fun aDownloadStartedBeforeTheTaskListArrivedWinsOverAnOldDuplicate() {
        val started = task(id = 9, bytes = 0L)
        val old = task(id = 1, bytes = 4L)
        val result = DownloadReconciler.reconcile(listOf(old, started), catalog, mapOf("tiny" to 9L))
        assertTrue(result.adopt.isEmpty())
        assertEquals(listOf(old), result.cancel)
    }

    @Test
    fun finishedTasksAreIgnoredAndUnknownRunningTasksAreCancelled() {
        val finished = task(id = 1, active = false)
        val orphan = task(id = 2, specId = "gone")
        val result = DownloadReconciler.reconcile(listOf(finished, orphan), catalog, emptyMap())
        assertTrue(result.adopt.isEmpty())
        assertEquals(listOf(orphan), result.cancel)
    }

    @Test
    fun onlyA2xxResponseCanBeAModel() {
        assertNull(DownloadReconciler.httpFailure(null))
        assertNull(DownloadReconciler.httpFailure(200L))
        assertEquals("Download failed with HTTP 404", DownloadReconciler.httpFailure(404L))
    }

    @Test
    fun aStoredFileOfTheWrongSizeIsRejected() {
        assertNull(DownloadReconciler.storedFailure(spec, stored = true, storedBytes = 5L))
        assertEquals(
            "Downloaded 3 bytes of 5 for tiny.bin",
            DownloadReconciler.storedFailure(spec, stored = true, storedBytes = 3L)
        )
        assertEquals("Could not store tiny.bin", DownloadReconciler.storedFailure(spec, stored = false, null))
    }

    @Test
    fun everyCatalogModelCanBeMatchedById() {
        assertEquals(Models.GEMMA + Models.POCKET_TTS, Models.ALL)
    }
}
