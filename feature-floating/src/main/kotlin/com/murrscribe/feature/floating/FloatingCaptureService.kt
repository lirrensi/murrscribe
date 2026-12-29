package com.murrscribe.feature.floating

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.murrscribe.audio.AndroidAudioSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Microphone foreground host for the floating door (HumType `CaptureService`
 * shape): owns exactly one recording session, keeps the mic foreground
 * notification alive while capturing, closes the mic before transcription,
 * and delivers the result through the accessibility service's sink.
 *
 * Started/stopped by the bubble (in the accessibility service) via
 * explicit intents. The IME door deliberately does NOT use this service.
 */
class FloatingCaptureService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val audioSource = AndroidAudioSource()
    private var captureJob: Job? = null
    private var transcribeJob: Job? = null
    private var quietJob: Job? = null
    @Volatile private var speechSeen = false
    @Volatile private var lastVoiceAtMs = 0L
    private var generation: Long = -1L
    private val captured = mutableListOf<ShortArray>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        when (intent?.action) {
            ACTION_START -> {
                generation = intent.getLongExtra(EXTRA_GENERATION, -1L)
                startCapture()
            }
            ACTION_STOP -> stopAndTranscribe()
            ACTION_CANCEL -> {
                quietJob?.cancel()
                quietJob = null
                captureJob?.cancel()
                transcribeJob?.cancel()
                captureJob = null
                transcribeJob = null
                captured.clear()
                FloatingHost.isCapturing = false
                FloatingHost.isProcessing = false
                FloatingHost.cancelSession()
                FloatingHost.showState(FloatingUiState.Idle)
                FloatingHost.showStatus(getString(R.string.float_cancelled))
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        if (captureJob?.isActive == true) return
        captured.clear()
        speechSeen = false
        lastVoiceAtMs = SystemClock.uptimeMillis()
        FloatingHost.isCapturing = true
        FloatingHost.showState(FloatingUiState.Starting)
        // No "Listening…" note: the coral disc + wave already say it, and a
        // say() note would linger 4 s past the end of the session.
        Log.d(TAG, "capture START gen=$generation")
        captureJob = scope.launch {
            val thisJob = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
            try {
                audioSource.capture { chunk ->
                    synchronized(captured) { captured += chunk }
                    if (FloatingHost.uiState == FloatingUiState.Starting) {
                        FloatingHost.showState(FloatingUiState.Listening)
                    }
                    var sumSq = 0.0
                    for (s in chunk) sumSq += (s.toDouble() * s.toDouble())
                    val rms = if (chunk.isEmpty()) 0.0 else sqrt(sumSq / chunk.size) / 32768.0
                    FloatingHost.onAudioLevel((rms * 3.0).toFloat().coerceIn(0f, 1f))
                    if (rms > 0.02) {
                        speechSeen = true
                        lastVoiceAtMs = SystemClock.uptimeMillis()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "capture failed", e)
                if (captureJob === thisJob && !FloatingHost.isProcessing) {
                    FloatingHost.isCapturing = false
                    FloatingHost.showState(FloatingUiState.Idle)
                    FloatingHost.showStatus(getString(R.string.float_mic_failed))
                }
            } finally {
                // Spontaneous capture death (not via STOP, which routes
                // through stopAndTranscribe + isProcessing) must never
                // leave the bubble stuck in Starting/Listening.
                if (captureJob === thisJob && !FloatingHost.isProcessing) {
                    FloatingHost.isCapturing = false
                    if (FloatingHost.uiState == FloatingUiState.Starting ||
                        FloatingHost.uiState == FloatingUiState.Listening
                    ) {
                        FloatingHost.showState(FloatingUiState.Idle)
                    }
                }
            }
        }
        // Quiet-stop watchdog (Settings → floating quiet stop, HumType-style):
        // ends the dictation after configured silence following speech.
        quietJob?.cancel()
        val quietMs = FloatingHost.quietStopMs
        if (quietMs > 0) {
            quietJob = scope.launch {
                while (true) {
                    delay(200)
                    if (speechSeen && SystemClock.uptimeMillis() - lastVoiceAtMs >= quietMs) {
                        Log.d(TAG, "quiet-stop after ${quietMs}ms of silence")
                        stopAndTranscribe()
                        break
                    }
                }
            }
        }
    }

    private fun stopAndTranscribe() {
        quietJob?.cancel()
        quietJob = null
        val job = captureJob
        captureJob = null
        FloatingHost.isProcessing = true
        val stopRequestedAt = SystemClock.uptimeMillis()
        Log.d(TAG, "stop requested gen=$generation")
        transcribeJob = scope.launch {
            try {
                job?.cancel()
                // Join before slicing: the final in-flight chunk(s) must land
                // in the buffer first (same release race as the IME door).
                runCatching { job?.join() }
                Log.d(
                    TAG,
                    "capture joined after ${SystemClock.uptimeMillis() - stopRequestedAt}ms",
                )
                FloatingHost.recordingFinished()
                // Mic is closed (job joined) before recognition starts.
                FloatingHost.isCapturing = false
                FloatingHost.showState(FloatingUiState.Processing)
                val samples: ShortArray = synchronized(captured) {
                    val total = captured.sumOf { it.size }
                    ShortArray(total).also { out ->
                        var off = 0
                        for (c in captured) {
                            c.copyInto(out, off)
                            off += c.size
                        }
                    }
                }
                captured.clear()
                Log.d(
                    TAG,
                    "samples=${samples.size} durationMs=${samples.size * 1000 / 16_000}",
                )
                if (samples.isEmpty()) {
                    FloatingHost.showStatus(getString(R.string.float_no_audio))
                } else {
                    val transcriber = FloatingHost.transcriber
                    if (transcriber == null) {
                        FloatingHost.showStatus(getString(R.string.float_engine_not_wired))
                    } else {
                        // No "Transcribing…" note either (the Working arc is the
                        // indicator): a say() note lives 4 s and reads as stuck.
                        val transcribeStartedAt = SystemClock.uptimeMillis()
                        val text = transcriber.transcribe(samples, FloatingHost.language)
                        Log.d(
                            TAG,
                            "transcribed chars=${text.length} in " +
                                "${SystemClock.uptimeMillis() - transcribeStartedAt}ms",
                        )
                        if (text.isBlank()) {
                            FloatingHost.showStatus(getString(R.string.float_no_speech))
                        } else {
                            // Auto-insert is the default: commit at the cursor
                            // in the bound field. Only when that fails does
                            // the bubble offer Insert/Copy (handled inside
                            // the accessibility service's deliverAuto).
                            if (FloatingHost.autoInsert) {
                                val delivered = FloatingHost.deliver(text, generation)
                                Log.d(TAG, "deliver(gen=$generation)=$delivered")
                                if (delivered) FloatingHost.clearNote()
                            } else {
                                FloatingHost.offer(text)
                                Log.d(TAG, "auto-insert off: kept for Insert/Copy gen=$generation")
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                Log.d(TAG, "transcribe cancelled")
                FloatingHost.showStatus(getString(R.string.float_cancelled))
            } catch (e: Exception) {
                Log.e(TAG, "transcribe failed", e)
                FloatingHost.showStatus(getString(R.string.float_error, e.message))
            } finally {
                // EVERY exit path (incl. cancellation before the inner try)
                // returns the bubble to Idle — a stuck Processing state was
                // the reported 3-5 s "transcribing forever" symptom.
                FloatingHost.isCapturing = false
                FloatingHost.isProcessing = false
                FloatingHost.showState(FloatingUiState.Idle)
                Log.d(
                    TAG,
                    "session done gen=$generation totalMs=" +
                        "${SystemClock.uptimeMillis() - stopRequestedAt}",
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun startForegroundNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Dictation", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, FloatingCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Murrscribe is listening")
                .setContentText("Tap Stop when you're done talking")
                .addAction(
                    Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(
                            this, android.R.drawable.ic_media_pause,
                        ),
                        "Stop",
                        stopIntent,
                    ).build(),
                )
                .setOngoing(true)
                .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onDestroy() {
        captureJob?.cancel()
        transcribeJob?.cancel()
        FloatingHost.isCapturing = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MurrCap"
        const val EXTRA_GENERATION = "generation"
        const val ACTION_START = "com.murrscribe.feature.floating.START"
        const val ACTION_STOP = "com.murrscribe.feature.floating.STOP"
        const val ACTION_CANCEL = "com.murrscribe.feature.floating.CANCEL"
        private const val CHANNEL_ID = "murrscribe-floating"
        private const val NOTIF_ID = 1001
    }
}
