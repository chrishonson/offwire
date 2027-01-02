package com.chrishonson.gemmavoice.chat

import com.chrishonson.gemmavoice.model.ModelRepository
import com.chrishonson.gemmavoice.model.ModelSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.yield

class FakeModelRepository(
    var downloaded: Boolean = false,
    var path: String = "/fake/models/gemma-4-E2B-it.litertlm"
) : ModelRepository {
    var progressEmissions: List<Long> = emptyList()
    var downloadError: Throwable? = null
    var downloadCalls: Int = 0
    var downloading: Boolean = false
    /** When set, only these spec ids are running, and each download marks only its own spec as downloaded. */
    var downloadingIds: Set<String>? = null
    val downloadedIds = mutableSetOf<String>()
    val downloadRequests = mutableListOf<String>()
    override val finishedInBackground = MutableSharedFlow<String>(extraBufferCapacity = 1)

    override fun modelPath(spec: ModelSpec): String = path

    override fun isDownloaded(spec: ModelSpec): Boolean = downloaded || spec.id in downloadedIds

    override suspend fun isDownloading(spec: ModelSpec): Boolean = downloadingIds?.contains(spec.id) ?: downloading

    override fun download(spec: ModelSpec): Flow<Long> = flow {
        downloadCalls++
        downloadRequests += spec.id
        for (bytes in progressEmissions) {
            emit(bytes)
            yield()
        }
        downloadError?.let { throw it }
        if (downloadingIds != null) downloadedIds += spec.id else downloaded = true
    }
}
