package com.murrscribe.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.murrscribe.core.AudioSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Microphone capture: 16 kHz mono PCM16 via [AudioRecord], same parameters
 * as the proven Java recorder (VOICE_RECOGNITION source). No VAD in v1 —
 * endpointing sits behind this seam.
 *
 * The recorder can be **pre-created** via [prepare] (call it when the IME
 * becomes visible) so that a press starts capturing instantly instead of
 * clipping the first syllables of short utterances while the device
 * opens. [releasePrepared] drops it again (e.g. onFinishInput).
 * Every start failure is loud (exception + log) — silent zero-sample
 * "recordings" must never masquerade as "no speech heard".
 */
class AndroidAudioSource : AudioSource {

    private val lock = Any()
    private var prepared: AudioRecord? = null

    /** Creates (or reuses) the recorder without starting it. IO-bound. */
    suspend fun prepare() {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                if (prepared == null) {
                    prepared = createRecorder()
                    Log.d(TAG, "recorder prepared (state=${prepared?.state})")
                }
            }
        }
    }

    /** Stops and releases any prepared recorder. IO-bound. */
    suspend fun releasePrepared() {
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                prepared?.let {
                    runCatching { it.stop() }
                    runCatching { it.release() }
                }
                prepared = null
            }
        }
    }

    @SuppressLint("MissingPermission") // permission is checked by the doors/app before capture
    override suspend fun capture(onSamples: (ShortArray) -> Unit) {
        withContext(Dispatchers.IO) {
            val wasPrepared: Boolean
            val recorder: AudioRecord
            synchronized(lock) {
                wasPrepared = prepared != null
                recorder = prepared ?: createRecorder().also { prepared = it }
            }
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                throw IOException("AudioRecord init failed (state=${recorder.state})")
            }
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IOException(
                    "AudioRecord failed to start (recordingState=${recorder.recordingState})",
                )
            }
            Log.d(TAG, "recording started (prePrepared=$wasPrepared)")
            try {
                val buffer = ShortArray(1024)
                while (isActive) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        onSamples(buffer.copyOf(read))
                    } else if (read < 0) {
                        throw IOException("AudioRecord.read returned $read")
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                // Keep the initialized recorder prepared for the next press;
                // releasePrepared() (onFinishInput) owns its lifetime end.
            }
            Log.d(TAG, "recording stopped")
        }
    }

    private fun createRecorder(): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        return AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, SAMPLE_RATE_HZ * 2),
        )
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        private const val TAG = "MurrAudio"
    }
}
