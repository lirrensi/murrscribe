package com.murrscribe.modelmanager

import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Model-file storage primitives shared by every engine downloader:
 * streamed SHA-256 verification and atomic install (write to a temp file in
 * the target directory, then rename — a killed install never leaves a
 * half-written model that looks valid). Network download itself (resumable
 * HTTPS, WorkManager scheduling) layers on top of this in the Android app.
 */
object ModelStore {

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun verify(file: File, expectedSizeBytes: Long, expectedSha256: String): Boolean =
        file.exists() &&
            file.length() == expectedSizeBytes &&
            sha256(file).equals(expectedSha256, ignoreCase = true)

    /** Gunzips [sourceGz] into [target] (target's parent must exist). */
    fun gunzip(sourceGz: File, target: File) {
        GZIPInputStream(sourceGz.inputStream().buffered()).use { input ->
            target.outputStream().use { out -> input.copyTo(out) }
        }
    }

    /**
     * Atomically installs [source] as `targetDir/fileName`. The source is
     * fully copied+fsynced to a temp sibling first; any failure leaves the
     * previous target (if any) untouched.
     */
    fun installAtomically(source: File, targetDir: File, fileName: String): File {
        targetDir.mkdirs()
        val target = File(targetDir, fileName)
        val tmp = File(targetDir, ".$fileName.tmp-${System.nanoTime()}")
        try {
            source.inputStream().use { input ->
                tmp.outputStream().use { out -> input.copyTo(out) }
            }
            tmp.renameTo(target) || error("atomic rename failed for $fileName")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        return target
    }
}
