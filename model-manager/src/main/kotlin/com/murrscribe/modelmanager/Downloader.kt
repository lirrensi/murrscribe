package com.murrscribe.modelmanager

import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/**
 * Resumable HTTPS downloader for model files (blocking IO — call from a
 * background dispatcher). Bytes land in [partFile]; an existing partial is
 * resumed with an HTTP Range request when the server honours it (206), and
 * restarted cleanly otherwise. Cancellation is cooperative via
 * [isCancelled], checked per chunk.
 */
object Downloader {

    fun download(
        url: String,
        partFile: File,
        expectedSizeBytes: Long? = null,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): Long {
        partFile.parentFile?.mkdirs()
        val existing = if (partFile.exists()) partFile.length() else 0L

        val connection = (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("Accept-Encoding", "identity")
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }

        val code = connection.responseCode
        val append: Boolean
        var downloaded = existing
        val total: Long = when (code) {
            HttpURLConnection.HTTP_PARTIAL -> {
                append = true
                expectedSizeBytes ?: (existing + connection.contentLengthLong)
            }
            HttpURLConnection.HTTP_OK -> {
                append = false
                downloaded = 0L
                expectedSizeBytes ?: connection.contentLengthLong
            }
            416 -> { // Range Not Satisfiable: already complete?
                if (expectedSizeBytes != null && existing == expectedSizeBytes) {
                    onProgress(existing, existing)
                    return existing
                }
                throw IOException("range not satisfiable but partial is $existing of $expectedSizeBytes")
            }
            else -> throw IOException("download failed: HTTP $code for $url")
        }

        connection.inputStream.use { input ->
            FileOutputStream(partFile, append).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (isCancelled()) throw CancellationException("download cancelled")
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    downloaded += read
                    onProgress(downloaded, total)
                }
                out.flush()
            }
        }
        if (isCancelled()) throw CancellationException("download cancelled")
        return downloaded
    }
}
