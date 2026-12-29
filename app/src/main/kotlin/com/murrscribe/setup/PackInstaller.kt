package com.murrscribe.setup

import com.murrscribe.AppGraph
import com.murrscribe.core.ModelDescriptor
import com.murrscribe.modelmanager.Downloader
import com.murrscribe.modelmanager.ModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Downloads catalog packs into model storage: per-file resumable download,
 * size + SHA-256 verification of the *downloaded* bytes, gunzip for tinyasr
 * packs, atomic rename into place, and a `.ready` marker written last —
 * a pack only counts as installed once every file is present and verified.
 */
class PackInstaller(private val graph: AppGraph) {

    suspend fun install(
        descriptor: ModelDescriptor,
        onProgress: (label: String, fraction: Float?) -> Unit = { _, _ -> },
    ): Boolean = withContext(Dispatchers.IO) {
        val dir = graph.packDir(descriptor)
        dir.mkdirs()
        val total = descriptor.files.sumOf { it.sizeBytes }.coerceAtLeast(1L)
        var base = 0L
        val job: Job? = currentCoroutineContext()[Job]

        for (file in descriptor.files) {
            currentCoroutineContext().ensureActive()
            val finalFile = File(dir, file.finalName)
            val alreadyOk = finalFile.length() > 0 &&
                (file.sha256.isBlank() ||
                    (!file.gunzip && ModelStore.verify(finalFile, file.sizeBytes, file.sha256)))
            onProgress(file.name, base.toFloat() / total.toFloat())
            if (alreadyOk) {
                base += file.sizeBytes
                continue
            }
            val part = File(dir, file.finalName + ".part")
            Downloader.download(
                url = file.url,
                partFile = part,
                expectedSizeBytes = file.sizeBytes,
                onProgress = { done, _ ->
                    onProgress(file.name, (base + done).toFloat() / total.toFloat())
                },
                isCancelled = { job?.isActive != true },
            )
            if (part.length() != file.sizeBytes) {
                throw IOException(
                    "${file.name}: size mismatch (got ${part.length()}, expected ${file.sizeBytes})",
                )
            }
            if (file.sha256.isNotBlank() &&
                !ModelStore.sha256(part).equals(file.sha256, ignoreCase = true)
            ) {
                throw IOException("${file.name}: SHA-256 mismatch after download")
            }
            if (file.gunzip) {
                val tmp = File(dir, file.finalName + ".tmp")
                ModelStore.gunzip(part, tmp)
                try {
                    ModelStore.installAtomically(tmp, dir, file.finalName)
                } finally {
                    tmp.delete()
                }
            } else {
                ModelStore.installAtomically(part, dir, file.finalName)
            }
            part.delete()
            base += file.sizeBytes
        }

        val readyTmp = File(dir, ".ready.tmp")
        readyTmp.writeText("${descriptor.id}\n${System.currentTimeMillis()}")
        check(readyTmp.renameTo(File(dir, ".ready"))) { ".ready marker rename failed" }
        onProgress("done", 1f)
        true
    }

    fun delete(descriptor: ModelDescriptor) {
        val dir = graph.packDir(descriptor)
        if (dir.exists()) {
            dir.deleteRecursively()
            return
        }
        // Legacy root-level default pack (pre-rewrite download location).
        val (pack, vad) = graph.tinyModelFiles()
        if (descriptor.id == com.murrscribe.core.DefaultCatalog.DEFAULT_PACK_ID) {
            pack.delete()
            vad.delete()
        }
    }
}
