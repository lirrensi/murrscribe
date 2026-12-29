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
import com.murrscribe.audio.AndroidAudioSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
                captureJob?.cancel()
                transcribeJob?.cancel()
                captureJob = null
                transcribeJob = null
                captured.clear()
                FloatingHost.isCapturing = false
                FloatingHost.cancelSession()
                FloatingHost.showState(FloatingUiState.Idle)
                FloatingHost.showStatus("Cancelled")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        if (captureJob?.isActive == true) return
        captured.clear()
        FloatingHost.isCapturing = true
        FloatingHost.showState(FloatingUiState.Starting)
        FloatingHost.showStatus("Listening… tap Talk again to stop")
        captureJob = scope.launch {
            runCatching {
                audioSource.capture { chunk ->
                    synchronized(captured) { captured += chunk }
                    if (FloatingHost.uiState == FloatingUiState.Starting) {
                        FloatingHost.showState(FloatingUiState.Listening)
                    }
                    var sumSq = 0.0
                    for (s in chunk) sumSq += (s.toDouble() * s.toDouble())
                    val rms = if (chunk.isEmpty()) 0.0 else sqrt(sumSq / chunk.size) / 32768.0
                    FloatingHost.onAudioLevel((rms * 3.0).toFloat().coerceIn(0f, 1f))
                }
            }
        }
    }

    private fun stopAndTranscribe() {
        val job = captureJob
        captureJob = null
        transcribeJob = scope.launch {
            job?.cancel()
            // Join before slicing: the final in-flight chunk(s) must land
            // in the buffer first (same release race as the IME door).
            runCatching { job?.join() }
            FloatingHost.recordingFinished()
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
            FloatingHost.isCapturing = false
            FloatingHost.showState(FloatingUiState.Processing)
            // Mic is closed (job cancelled) before recognition starts.
            try {
                if (samples.isEmpty()) {
                    FloatingHost.showStatus("No audio captured")
                } else {
                    val transcriber = FloatingHost.transcriber
                    if (transcriber == null) {
                        FloatingHost.showStatus("Dictation engine not wired by app")
                    } else {
                        FloatingHost.showStatus("Transcribing…")
                        val text = transcriber.transcribe(samples, FloatingHost.language)
                        if (text.isBlank()) {
                            FloatingHost.showStatus("No speech heard")
                        } else {
                            // Auto-insert is the default: commit at the cursor
                            // in the bound field. Only when that fails does
                            // the bubble offer Insert/Copy (handled inside
                            // the accessibility service's deliverAuto).
                            FloatingHost.deliver(text, generation)
                        }
                    }
                }
            } catch (e: CancellationException) {
                FloatingHost.showStatus("Cancelled")
            } catch (e: Exception) {
                FloatingHost.showStatus("Error: ${e.message}")
            } finally {
                FloatingHost.showState(FloatingUiState.Idle)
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
        const val EXTRA_GENERATION = "generation"
        const val ACTION_START = "com.murrscribe.feature.floating.START"
        const val ACTION_STOP = "com.murrscribe.feature.floating.STOP"
        const val ACTION_CANCEL = "com.murrscribe.feature.floating.CANCEL"
        private const val CHANNEL_ID = "murrscribe-floating"
        private const val NOTIF_ID = 1001
    }
}
