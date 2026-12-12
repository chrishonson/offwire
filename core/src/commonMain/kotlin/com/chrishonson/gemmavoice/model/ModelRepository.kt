package com.chrishonson.gemmavoice.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class DownloadProgress(
    val bytesDownloaded: Long,
    val totalBytes: Long? = null
)

enum class ModelAuthFailure {
    MISSING_TOKEN,
    UNAUTHORIZED,
    FORBIDDEN
}

fun modelAuthErrorMessage(reason: ModelAuthFailure): String = when (reason) {
    ModelAuthFailure.MISSING_TOKEN ->
        "A Hugging Face token is required to download this model. " +
            "Add your token in Settings after accepting the model terms on huggingface.co."
    ModelAuthFailure.UNAUTHORIZED ->
        "Your Hugging Face token was rejected. " +
            "Check that your token is valid in Settings and that you accepted the model terms on huggingface.co."
    ModelAuthFailure.FORBIDDEN ->
        "Access to this model was denied. " +
            "Accept the model terms on huggingface.co with the account for your token."
}

class ModelAuthException(
    val reason: ModelAuthFailure,
    message: String = modelAuthErrorMessage(reason)
) : Exception(message)

interface ModelRepository {
    fun modelPath(spec: ModelSpec): String
    fun isDownloaded(spec: ModelSpec): Boolean
    fun download(spec: ModelSpec): Flow<Long>

    fun downloadProgress(spec: ModelSpec): Flow<DownloadProgress> =
        download(spec).map { bytes ->
            DownloadProgress(bytesDownloaded = bytes, totalBytes = spec.sizeBytes.takeIf { it > 0L })
        }
}
