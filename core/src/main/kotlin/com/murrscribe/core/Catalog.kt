package com.murrscribe.core

/** One downloadable file belonging to a model pack. */
data class ModelFile(
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
    val url: String,
)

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
) {
    val totalSizeBytes: Long get() = files.sumOf { it.sizeBytes }
}
