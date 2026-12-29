package com.murrscribe.core

/** One recognized word with optional timings (milliseconds). */
data class Word(
    val text: String,
    val startMs: Long? = null,
    val endMs: Long? = null,
)

/**
 * The app-owned recognition result. Engines never leak their internal
 * formats; everything downstream (text pipeline, insertion sinks) consumes
 * this type only. [rawText] is the untouched engine output; [text] is the
 * (possibly post-processed) wording.
 */
data class Transcript(
    val text: String,
    val language: String? = null,
    val words: List<Word> = emptyList(),
    val rawText: String = text,
)
