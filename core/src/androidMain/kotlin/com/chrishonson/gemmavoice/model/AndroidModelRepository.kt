package com.chrishonson.gemmavoice.model

import android.content.Context
import com.chrishonson.gemmavoice.net.NetworkClient
import com.chrishonson.gemmavoice.security.HfTokenStore
import com.chrishonson.gemmavoice.security.InMemoryHfTokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection

private const val MODELS_DIR = "models"
private const val BUFFER_SIZE = 64 * 1024
private const val EMIT_INTERVAL_BYTES = 1_048_576L
private const val HTTP_OK_START = 200
private const val HTTP_OK_END = 299

class AndroidModelRepository internal constructor(
    private val modelsDir: File,
    private val client: NetworkClient,
    private val hfTokenStore: HfTokenStore = InMemoryHfTokenStore()
) : ModelRepository {
    constructor(
        context: Context,
        client: NetworkClient,
        hfTokenStore: HfTokenStore = InMemoryHfTokenStore()
    ) : this(
        File(
            (context.applicationContext ?: context).let { ctx ->
                ctx.getExternalFilesDir(null) ?: ctx.filesDir
            },
            MODELS_DIR
        ).apply { mkdirs() },
        client,
        hfTokenStore
    )

    override fun modelPath(spec: ModelSpec): String =
        if (spec.isArchive) unpackDir(spec).absolutePath else modelFile(spec).absolutePath

    override fun isDownloaded(spec: ModelSpec): Boolean {
        if (spec.isArchive) {
            val dir = unpackDir(spec)
            return spec.unpacked.all { File(dir, it.name).let { f -> f.exists() && f.length() == it.sizeBytes } }
        }
        val file = modelFile(spec)
        return if (spec.sizeBytes > 0L) {
            file.exists() && file.length() == spec.sizeBytes
        } else {
            file.exists() && file.length() > 0L
        }
    }

    override fun download(spec: ModelSpec): Flow<Long> =
        downloadProgress(spec).map { it.bytesDownloaded }

    override fun downloadProgress(spec: ModelSpec): Flow<DownloadProgress> = flow {
        val targetFile = modelFile(spec)
        targetFile.parentFile?.let { parentDir ->
            if (!parentDir.exists()) parentDir.mkdirs()
        }
        val token = if (spec.gated) {
            hfTokenStore.load() ?: throw ModelAuthException(ModelAuthFailure.MISSING_TOKEN)
        } else {
            null
        }
        val partFile = File(targetFile.parentFile, "${spec.fileName}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val response = client.open(
            url = spec.url,
            purpose = "model download: ${spec.id}",
            resumeOffset = existingBytes,
            bearerToken = token
        )
        response.use { resp ->
            validateResponse(spec, resp.code)
            val append = existingBytes > 0L && resp.isPartial
            val startingBytes = if (append) existingBytes else 0L
            val totalBytes = resolveTotalBytes(spec, startingBytes, resp.contentLength)
            val bytesWritten = streamResponseToPartFile(
                input = resp.inputStream,
                partFile = partFile,
                append = append,
                startingBytes = startingBytes,
                totalBytes = totalBytes
            )
            if (totalBytes != null && bytesWritten != totalBytes) {
                throw IOException("Download incomplete: received $bytesWritten of $totalBytes bytes")
            }
        }
        finalizePartFile(partFile, targetFile)
        if (spec.isArchive) {
            unpack(targetFile, spec)
        }
    }.flowOn(Dispatchers.IO)

    private fun validateResponse(spec: ModelSpec, code: Int) {
        val error: Throwable? = when {
            spec.gated && code == HttpURLConnection.HTTP_UNAUTHORIZED ->
                ModelAuthException(ModelAuthFailure.UNAUTHORIZED)
            spec.gated && code == HttpURLConnection.HTTP_FORBIDDEN ->
                ModelAuthException(ModelAuthFailure.FORBIDDEN)
            code !in HTTP_OK_START..HTTP_OK_END ->
                IOException("Download failed with HTTP $code")
            else -> null
        }
        if (error != null) throw error
    }

    private fun resolveTotalBytes(spec: ModelSpec, startingBytes: Long, contentLength: Long): Long? = when {
        contentLength >= 0L -> startingBytes + contentLength
        spec.sizeBytes > 0L -> spec.sizeBytes
        else -> null
    }

    // Keeps only the files the spec names, flattened, and drops the archive once they are out.
    private fun unpack(archive: File, spec: ModelSpec) {
        val dir = unpackDir(spec).apply { mkdirs() }
        val wanted = spec.unpacked.map { it.name }.toSet()
        TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
            generateSequence { tar.nextEntry }
                .filter { !it.isDirectory && it.name.substringAfterLast('/') in wanted }
                .forEach { entry ->
                    FileOutputStream(File(dir, entry.name.substringAfterLast('/'))).use { out ->
                        tar.copyTo(out, BUFFER_SIZE)
                    }
                }
        }
        archive.delete()
        if (!isDownloaded(spec)) {
            throw IOException("Archive ${archive.name} did not contain the expected files")
        }
    }

    private fun modelFile(spec: ModelSpec): File = File(modelsDir, spec.fileName)

    private fun unpackDir(spec: ModelSpec): File = File(modelsDir, spec.id)

    private suspend fun FlowCollector<DownloadProgress>.streamResponseToPartFile(
        input: InputStream,
        partFile: File,
        append: Boolean,
        startingBytes: Long,
        totalBytes: Long?
    ): Long = FileOutputStream(partFile, append).use { output ->
        copyWithProgress(input, output, startingBytes, totalBytes)
    }

    private suspend fun FlowCollector<DownloadProgress>.copyWithProgress(
        input: InputStream,
        output: OutputStream,
        startingBytes: Long,
        totalBytes: Long?
    ): Long {
        var totalWritten = startingBytes
        var lastEmittedBytes = startingBytes
        emit(DownloadProgress(bytesDownloaded = totalWritten, totalBytes = totalBytes))
        val buffer = ByteArray(BUFFER_SIZE)
        var bytesRead = input.read(buffer)
        while (bytesRead >= 0) {
            output.write(buffer, 0, bytesRead)
            totalWritten += bytesRead
            if (totalWritten - lastEmittedBytes >= EMIT_INTERVAL_BYTES) {
                emit(DownloadProgress(bytesDownloaded = totalWritten, totalBytes = totalBytes))
                lastEmittedBytes = totalWritten
            }
            bytesRead = input.read(buffer)
        }
        output.flush()
        if (totalWritten != lastEmittedBytes) {
            emit(DownloadProgress(bytesDownloaded = totalWritten, totalBytes = totalBytes))
        }
        return totalWritten
    }

    private fun finalizePartFile(partFile: File, targetFile: File) {
        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (!partFile.renameTo(targetFile)) {
            throw IOException("Failed to rename ${partFile.name} to ${targetFile.name}")
        }
    }
}
