package com.murrscribe.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.murrscribe.core.AudioSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Microphone capture: 16 kHz mono PCM16 via [AudioRecord], same parameters
 * as the proven Java recorder (VOICE_RECOGNITION source). No VAD in v1 —
 * endpointing sits behind this seam (engine endpointing / energy tail /
 * future Silero), per swarm synthesis. Caller must hold RECORD_AUDIO.
 *
 * Cancelling the calling coroutine stops and releases the recorder.
 */
class AndroidAudioSource : AudioSource {

    @SuppressLint("MissingPermission") // permission is checked by the doors/app before capture
    override suspend fun capture(onSamples: (ShortArray) -> Unit) {
        withContext(Dispatchers.IO) {
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, SAMPLE_RATE_HZ * 2),
            )
            try {
                recorder.startRecording()
                val buffer = ShortArray(1024)
                while (isActive) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        onSamples(buffer.copyOf(read))
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
            }
        }
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
    }
}
