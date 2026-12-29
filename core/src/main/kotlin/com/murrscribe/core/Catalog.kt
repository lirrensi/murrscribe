package com.murrscribe.core

/** One downloadable file belonging to a model pack. */
data class ModelFile(
    /** File name as published (e.g. "en-ru-uk.tzf.gz"). */
    val name: String,
    /** Published/download size in bytes (the .gz size when [gunzip]). */
    val sizeBytes: Long,
    /** SHA-256 of the *downloaded* file, or "" to verify size only. */
    val sha256: String,
    val url: String,
    /** Gunzip after verified download; installed under [finalName]. */
    val gunzip: Boolean = false,
    /** Installed file name override; empty = derive from [name]. */
    val installName: String = "",
) {
    val finalName: String
        get() = installName.ifEmpty {
            if (gunzip && name.endsWith(".gz")) name.dropLast(3) else name
        }
}

/**
 * A source-agnostic catalog descriptor for one downloadable model pack
 * (Handy-style descriptor layer): the same shape whether the entry comes
 * from the bundled catalog, an on-disk scan, or a later remote refresh.
 *
 * [family] is the runtime config shape inside the owning engine
 * (e.g. Sherpa transducer/whisper/moonshine), not a marketing model name.
 */
data class ModelDescriptor(
    val id: String,
    val engineId: String,
    val family: String,
    val displayName: String,
    val languages: List<String>,
    val files: List<ModelFile>,
    /** Role in the pipeline: "asr" (default), "langid", "vad". */
    val role: String = "asr",
    val streaming: Boolean = false,
    /** Minimum device RAM this pack should be offered on, in MB. */
    val minRamMb: Int? = null,
    /** Licence identifier/name for the weights (kept per pack). */
    val license: String? = null,
    /**
     * UI grouping (model select sections): e.g. "Telegram tinyasr",
     * "Sherpa-ONNX · Whisper". Empty = derive from [engineId]/[family].
     */
    val section: String = "",
) {
    val totalSizeBytes: Long get() = files.sumOf { it.sizeBytes }
}
