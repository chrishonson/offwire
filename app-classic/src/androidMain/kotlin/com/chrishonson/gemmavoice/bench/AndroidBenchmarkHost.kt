package com.chrishonson.gemmavoice.bench

import android.content.Context
import android.os.Build
import com.chrishonson.gemmavoice.llm.LlmBackend
import java.io.File
import java.util.Locale

/** Writes reports to bench/ under the app's external files directory, beside the adb benchmark's. */
class AndroidBenchmarkHost internal constructor(
    private val baseDir: File,
    override val deviceModel: String,
    backend: LlmBackend
) : BenchmarkHost {
    constructor(context: Context, backend: LlmBackend) : this(
        baseDir = context.getExternalFilesDir(null) ?: context.filesDir,
        deviceModel = Build.MODEL,
        backend = backend
    )

    override val backend: String = backend.name.lowercase(Locale.US)

    override fun writeReport(name: String, json: String): String {
        val file = File(baseDir, "bench/$name")
        file.parentFile?.mkdirs()
        file.writeText(json)
        return file.absolutePath
    }
}
