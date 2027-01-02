package com.chrishonson.gemmavoice.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

interface ModelRepository {
    fun modelPath(spec: ModelSpec): String
    fun isDownloaded(spec: ModelSpec): Boolean
    fun download(spec: ModelSpec): Flow<Long>

    /** True when a download of [spec] is already running, such as one that carried on while the app was closed. */
    suspend fun isDownloading(spec: ModelSpec): Boolean = false

    /** Ids of specs whose download finished and passed its checks with nobody collecting [download]. */
    val finishedInBackground: Flow<String>
        get() = emptyFlow()
}
