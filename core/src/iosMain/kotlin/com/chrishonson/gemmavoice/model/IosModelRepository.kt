@file:OptIn(ExperimentalForeignApi::class)

package com.chrishonson.gemmavoice.model

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSURLSession

/**
 * Downloads models with the background session in [ModelDownloads] so a transfer continues while the app is off
 * screen or closed. The session delegate runs on the main queue, so [download] must be collected on the main
 * dispatcher, which is where `ChatStore` runs it. Archive specs are not unpacked on iOS yet.
 */
class IosModelRepository internal constructor(
    baseDir: String,
    private val delegate: DownloadDelegate,
    private val session: () -> NSURLSession
) : ModelRepository {
    constructor(baseDir: String = applicationSupportPath()) :
        this(baseDir, ModelDownloads.delegate, { ModelDownloads.session }) {
        ModelDownloads.attach()
    }

    private val modelsDir = "$baseDir/$MODELS_DIR"
    private val fileManager = NSFileManager.defaultManager

    init {
        fileManager.createDirectoryAtPath(
            modelsDir,
            withIntermediateDirectories = true,
            attributes = null,
            error = null
        )
        NSURL.fileURLWithPath(modelsDir).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    }

    override fun modelPath(spec: ModelSpec): String = "$modelsDir/${spec.fileName}"

    override fun isDownloaded(spec: ModelSpec): Boolean =
        !spec.isArchive && fileSize(modelPath(spec)) == spec.sizeBytes

    override suspend fun isDownloading(spec: ModelSpec): Boolean = delegate.isDownloading(spec.id)

    override val finishedInBackground: Flow<String>
        get() = delegate.finishedInBackground

    override fun download(spec: ModelSpec): Flow<Long> = flow {
        if (spec.isArchive) {
            throw UnsupportedOperationException("archive models are not unpacked on iOS yet")
        }
        // A task adopted from before a relaunch is already here; starting another would download the file twice.
        val progress = delegate.states[spec.id] ?: start(spec)
        progress.transformWhile { update ->
            when (update) {
                is Progress.Running -> emit(update.bytes)
                Progress.Done -> emit(spec.sizeBytes)
                is Progress.Failed -> throw IllegalStateException(update.message)
            }
            update is Progress.Running
        }.collect { emit(it) }
    }

    private fun start(spec: ModelSpec): MutableStateFlow<Progress> {
        fileManager.removeItemAtPath(modelPath(spec), error = null)
        val resumeData = delegate.resumeData.remove(spec.id)
        val task = if (resumeData != null) {
            session().downloadTaskWithResumeData(resumeData)
        } else {
            session().downloadTaskWithURL(requireNotNull(NSURL.URLWithString(spec.url)) { "Invalid URL ${spec.url}" })
        }
        task.taskDescription = spec.id
        val progress = delegate.track(spec, modelPath(spec), task)
        task.resume()
        return progress
    }

    private fun fileSize(path: String): Long? {
        val attributes = fileManager.attributesOfItemAtPath(path, error = null)
        return (attributes?.get(NSFileSize) as? NSNumber)?.longLongValue
    }
}
