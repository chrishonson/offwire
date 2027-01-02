@file:OptIn(ExperimentalForeignApi::class)

package com.chrishonson.gemmavoice.model

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskStateRunning
import platform.Foundation.NSURLSessionTaskStateSuspended
import platform.darwin.NSObject

private const val FINISHED_BUFFER = 8

internal sealed interface Progress {
    data class Running(val bytes: Long) : Progress
    data object Done : Progress
    data class Failed(val message: String) : Progress
}

/**
 * Tracks the tasks of the background download session. The session outlives the process, so after a relaunch a task
 * is matched to its spec by its description (the spec id) through [catalog], and a file it finished goes to
 * [defaultModelsDir]. Every callback arrives on the main queue, so these maps need no locking.
 */
internal class DownloadDelegate(
    private val catalog: List<ModelSpec>,
    private val defaultModelsDir: () -> String
) : NSObject(), NSURLSessionDownloadDelegateProtocol {
    val states = mutableMapOf<String, MutableStateFlow<Progress>>()
    val resumeData = mutableMapOf<String, NSData>()
    val finishedInBackground = MutableSharedFlow<String>(extraBufferCapacity = FINISHED_BUFFER)
    private val specs = mutableMapOf<String, ModelSpec>()
    private val targets = mutableMapOf<String, String>()
    private val taskIds = mutableMapOf<String, Long>()
    private val cancelled = mutableSetOf<Long>()
    private val reconciled = MutableStateFlow(false)

    /** Set while iOS waits for the events of a background relaunch; called once they are all handled. */
    var backgroundEventsDone: (() -> Unit)? = null

    /** Follows [task] as the download of [spec] into [target]. */
    fun track(spec: ModelSpec, target: String, task: NSURLSessionTask, bytes: Long = 0L): MutableStateFlow<Progress> {
        val progress = MutableStateFlow<Progress>(Progress.Running(bytes))
        states[spec.id] = progress
        specs[spec.id] = spec
        targets[spec.id] = target
        taskIds[spec.id] = task.taskIdentifier.toLong()
        return progress
    }

    /** Adopts the session's running [tasks] left from before a relaunch and cancels duplicates. */
    fun reconcile(tasks: List<NSURLSessionTask>) {
        val byId = tasks.associateBy { it.taskIdentifier.toLong() }
        val result = DownloadReconciler.reconcile(tasks.map { it.toSessionTask() }, catalog, taskIds)
        result.cancel.forEach { duplicate ->
            cancelled += duplicate.id
            byId[duplicate.id]?.cancel()
        }
        result.adopt.forEach { (specId, found) ->
            val spec = DownloadReconciler.specFor(specId, specs, catalog) ?: return@forEach
            track(spec, defaultTarget(spec), requireNotNull(byId[found.id]), found.bytesReceived)
        }
        reconciled.value = true
    }

    /** Whether a download of [specId] runs, once the session's existing tasks are known. */
    suspend fun isDownloading(specId: String): Boolean {
        reconciled.first { it }
        return specId in states
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didWriteData: Long,
        totalBytesWritten: Long,
        totalBytesExpectedToWrite: Long
    ) {
        val id = downloadTask.taskDescription ?: return
        if (!owns(downloadTask, id)) return
        states[id]?.value = Progress.Running(totalBytesWritten)
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didFinishDownloadingToURL: NSURL
    ) {
        val id = downloadTask.taskDescription ?: return
        if (!owns(downloadTask, id)) return
        val spec = DownloadReconciler.specFor(id, specs, catalog) ?: return
        // An adopted task is in states before anyone collects it, so only a subscriber means someone is watching.
        val unwatched = (states[spec.id]?.subscriptionCount?.value ?: 0) == 0
        val status = (downloadTask.response as? NSHTTPURLResponse)?.statusCode
        val failure = DownloadReconciler.httpFailure(status)
            ?: moveIntoPlace(didFinishDownloadingToURL, targets[spec.id] ?: defaultTarget(spec), spec)
        if (failure == null && unwatched) finishedInBackground.tryEmit(spec.id)
        finish(spec.id, failure?.let { Progress.Failed(it) } ?: Progress.Done)
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        val id = task.taskDescription ?: return
        if (!owns(task, id)) {
            // Each task completes once, so a cancelled duplicate is not seen again.
            cancelled -= task.taskIdentifier.toLong()
            return
        }
        if (didCompleteWithError == null) return
        (didCompleteWithError.userInfo[NSURLSessionDownloadTaskResumeData] as? NSData)?.let { resumeData[id] = it }
        finish(id, Progress.Failed(didCompleteWithError.localizedDescription))
    }

    override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
        backgroundEventsDone?.invoke()
        backgroundEventsDone = null
    }

    // A duplicate shares the kept task's description; its callbacks must not touch the kept download.
    private fun owns(task: NSURLSessionTask, specId: String): Boolean {
        val taskId = task.taskIdentifier.toLong()
        return taskId !in cancelled && (taskIds[specId] ?: taskId) == taskId
    }

    private fun defaultTarget(spec: ModelSpec) = "${defaultModelsDir()}/${spec.fileName}"

    private fun moveIntoPlace(temporary: NSURL, target: String, spec: ModelSpec): String? {
        val fileManager = NSFileManager.defaultManager
        // A background relaunch can finish a download before any repository has created the directory.
        fileManager.createDirectoryAtPath(
            target.substringBeforeLast('/'),
            withIntermediateDirectories = true,
            attributes = null,
            error = null
        )
        fileManager.removeItemAtPath(target, error = null)
        val moved = fileManager.moveItemAtURL(temporary, toURL = NSURL.fileURLWithPath(target), error = null)
        val size = (fileManager.attributesOfItemAtPath(target, error = null)?.get(NSFileSize) as? NSNumber)
            ?.longLongValue
        return DownloadReconciler.storedFailure(spec, moved, size)?.also {
            fileManager.removeItemAtPath(target, error = null)
        }
    }

    private fun finish(id: String, result: Progress) {
        states.remove(id)?.value = result
        specs.remove(id)
        targets.remove(id)
        taskIds.remove(id)
    }
}

private fun NSURLSessionTask.toSessionTask() = SessionTask(
    id = taskIdentifier.toLong(),
    specId = taskDescription,
    active = state == NSURLSessionTaskStateRunning || state == NSURLSessionTaskStateSuspended,
    bytesReceived = countOfBytesReceived
)
