@file:OptIn(ExperimentalForeignApi::class)

package com.chrishonson.gemmavoice.model

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSUserDomainMask

internal const val MODELS_DIR = "models"
private const val SESSION_IDENTIFIER = "app.offwire.classic.models"

/**
 * The one background download session of the process. iOS allows a single session per identifier, and it must be
 * recreated at launch so downloads that ran while the app was closed report back.
 */
object ModelDownloads {
    internal val delegate = DownloadDelegate(Models.ALL) { "${applicationSupportPath()}/$MODELS_DIR" }

    internal val session: NSURLSession by lazy {
        NSURLSession.sessionWithConfiguration(
            NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(SESSION_IDENTIFIER),
            delegate = delegate,
            delegateQueue = NSOperationQueue.mainQueue
        ).also { session ->
            session.getTasksWithCompletionHandler { _, _, downloads ->
                val tasks = downloads.orEmpty().filterIsInstance<NSURLSessionTask>()
                NSOperationQueue.mainQueue.addOperationWithBlock { delegate.reconcile(tasks) }
            }
        }
    }

    /** Creates the session, or reattaches to the one iOS kept running. */
    fun attach() {
        session
    }

    /**
     * Called from the app delegate when iOS relaunches the app for the session's events. Returns false for another
     * session's [identifier], whose [completionHandler] the caller then owns.
     */
    fun handleEventsForBackgroundURLSession(identifier: String, completionHandler: () -> Unit): Boolean {
        if (identifier != SESSION_IDENTIFIER) return false
        delegate.backgroundEventsDone = completionHandler
        attach()
        return true
    }
}

internal fun applicationSupportPath(): String =
    NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true)
        .firstOrNull() as? String ?: ""
