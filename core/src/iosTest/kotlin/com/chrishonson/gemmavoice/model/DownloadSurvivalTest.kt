@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, ExperimentalCoroutinesApi::class)

package com.chrishonson.gemmavoice.model

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionTaskStateSuspended
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.writeToFile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A background session outlives the process, so after a relaunch its events reach a delegate with no memory of the
 * download. Each test drives a fresh [DownloadDelegate] the way the session would, with real tasks that never run.
 */
class DownloadSurvivalTest {
    private val baseDir = NSTemporaryDirectory() + NSUUID().UUIDString
    private val spec = ModelSpec(
        id = "tiny",
        displayName = "Tiny",
        url = "unsupported://localhost/tiny.bin",
        fileName = "tiny.bin",
        sizeBytes = 5L
    )
    private val delegate = DownloadDelegate(listOf(spec)) { "$baseDir/$MODELS_DIR" }
    private val fileManager = NSFileManager.defaultManager

    // Stands in for the session: starting a task through it fails the test.
    private val repo = IosModelRepository(baseDir, delegate) { fail("a second download task was started") }
    private val taskSource = NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.ephemeralSessionConfiguration
    )

    @AfterTest
    fun cleanUp() {
        taskSource.invalidateAndCancel()
        fileManager.removeItemAtPath(baseDir, error = null)
    }

    private fun task(): NSURLSessionDownloadTask =
        taskSource.downloadTaskWithURL(requireNotNull(NSURL.URLWithString(spec.url))).apply {
            taskDescription = spec.id
        }

    // What the session hands the delegate: a finished file in a temporary location.
    private fun finishedFile(contents: String): NSURL {
        val path = "$baseDir/tmp-${NSUUID().UUIDString}"
        fileManager.createDirectoryAtPath(baseDir, withIntermediateDirectories = true, attributes = null, error = null)
        NSString.create(string = contents)
            .writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        return NSURL.fileURLWithPath(path)
    }

    private fun finish(task: NSURLSessionDownloadTask, contents: String) {
        delegate.URLSession(taskSource, downloadTask = task, didFinishDownloadingToURL = finishedFile(contents))
    }

    @Test
    fun downloadFinishedAfterTheAppClosedIsKeptCheckedAndUsed() = runTest {
        val finished = mutableListOf<String>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.finishedInBackground.collect { finished += it }
        }

        finish(task(), "12345")

        assertEquals("$baseDir/models/tiny.bin", repo.modelPath(spec))
        assertTrue(repo.isDownloaded(spec))
        assertEquals(listOf("tiny"), finished)
        job.cancel()
    }

    @Test
    fun wrongSizeFileFinishedAfterTheAppClosedIsRejectedAndDeleted() = runTest {
        val finished = mutableListOf<String>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.finishedInBackground.collect { finished += it }
        }

        finish(task(), "123")

        assertFalse(fileManager.fileExistsAtPath(repo.modelPath(spec)))
        assertFalse(repo.isDownloaded(spec))
        assertTrue(finished.isEmpty())
        job.cancel()
    }

    @Test
    fun fileOfAnUnknownTaskIsLeftAlone() {
        val stranger = task().apply { taskDescription = "gone" }

        finish(stranger, "12345")

        assertFalse(fileManager.fileExistsAtPath(repo.modelPath(spec)))
    }

    @Test
    fun reopenMidDownloadShowsItsProgressAndStartsNoSecondTask() = runTest {
        val running = task()
        delegate.reconcile(listOf(running))
        assertTrue(repo.isDownloading(spec))

        val progress = mutableListOf<Long>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { repo.download(spec).collect { progress += it } }
        delegate.URLSession(
            taskSource,
            downloadTask = running,
            didWriteData = 3L,
            totalBytesWritten = 3L,
            totalBytesExpectedToWrite = 5L
        )
        finish(running, "12345")

        assertEquals(listOf(0L, 3L, 5L), progress)
        assertTrue(repo.isDownloaded(spec))
        assertFalse(repo.isDownloading(spec))
        job.cancel()
    }

    @Test
    fun adoptedTaskThatFinishesWithNobodyWatchingIsAnnouncedAndUsed() = runTest {
        val finished = mutableListOf<String>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.finishedInBackground.collect { finished += it }
        }
        val running = task()
        delegate.reconcile(listOf(running))

        // Nothing collects download(): the finish callback was queued before the app resumed the download.
        finish(running, "12345")

        assertEquals(listOf("tiny"), finished)
        assertTrue(repo.isDownloaded(spec))
        assertFalse(repo.isDownloading(spec))
        job.cancel()
    }

    @Test
    fun watchedDownloadIsNotAnnouncedAsFinishedInBackground() = runTest {
        val finished = mutableListOf<String>()
        val watcher = launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.finishedInBackground.collect { finished += it }
        }
        val running = task()
        delegate.reconcile(listOf(running))
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { repo.download(spec).collect { } }

        finish(running, "12345")

        assertTrue(finished.isEmpty())
        assertTrue(repo.isDownloaded(spec))
        job.cancel()
        watcher.cancel()
    }

    @Test
    fun duplicateTasksFromBeforeARelaunchAreCutToOne() = runTest {
        val first = task()
        val second = task()

        delegate.reconcile(listOf(first, second))

        assertTrue(repo.isDownloading(spec))
        val states = listOf(first.state, second.state)
        assertEquals(1, states.count { it == NSURLSessionTaskStateSuspended })
        assertNotEquals(states[0], states[1])
    }

    @Test
    fun cancelledDuplicateReportingBackLeavesTheKeptDownloadRunning() = runTest {
        val first = task()
        val second = task()
        delegate.reconcile(listOf(first, second))
        val kept = listOf(first, second).single { it.state == NSURLSessionTaskStateSuspended }
        val duplicate = if (kept == first) second else first
        val progress = mutableListOf<Long>()
        var error: Throwable? = null
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            runCatching { repo.download(spec).collect { progress += it } }.onFailure { error = it }
        }
        delegate.URLSession(taskSource, downloadTask = kept, didWriteData = 3L, totalBytesWritten = 3L,
            totalBytesExpectedToWrite = 5L)

        // What the session sends for the duplicate reconcile cancelled, which shares the kept task's description.
        delegate.URLSession(taskSource, downloadTask = duplicate, didWriteData = 1L, totalBytesWritten = 1L,
            totalBytesExpectedToWrite = 5L)
        delegate.URLSession(
            taskSource,
            task = duplicate,
            didCompleteWithError = NSError.errorWithDomain(
                NSURLErrorDomain,
                code = NSURLErrorCancelled,
                userInfo = null
            )
        )

        assertEquals(listOf(0L, 3L), progress)
        assertEquals(null, error)
        assertTrue(repo.isDownloading(spec))

        finish(kept, "12345")
        assertEquals(listOf(0L, 3L, 5L), progress)
        assertTrue(repo.isDownloaded(spec))
        job.cancel()
    }

    @Test
    fun wrongSizeFileOfAWatchedDownloadFailsItAndIsDeleted() = runTest {
        val running = task()
        delegate.reconcile(listOf(running))
        var error: Throwable? = null
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            runCatching { repo.download(spec).collect { } }.onFailure { error = it }
        }

        finish(running, "123")

        assertEquals("Downloaded 3 bytes of 5 for tiny.bin", error?.message)
        assertFalse(fileManager.fileExistsAtPath(repo.modelPath(spec)))
        job.cancel()
    }

    @Test
    fun noRunningTaskMeansNoDownloadIsRunning() = runTest {
        delegate.reconcile(emptyList())
        assertFalse(repo.isDownloading(spec))
    }
}
