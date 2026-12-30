package com.murrscribe.feature.floating

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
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
import kotlinx.coroutines.flow.collectLatest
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
    private var streamingSession: FloatingStreamingSession? = null
    private var streamJob: Job? = null
    private var forwardJob: Job? = null
    private var partialJob: Job? = null
    private val liveQueue = mutableListOf<ShortArray>()
    @Volatile private var speechSeen = false
    @Volatile private var lastVoiceAtMs = 0L
    private var generation: Long = -1L
    private val captured = mutableListOf<ShortArray>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Belt-and-braces (the accessibility door checks first): a typed
        // microphone FGS without RECORD_AUDIO — e.g. revoked by Android's
        // auto-reset between press and start — must stop cleanly here,
        // never throw out of startForeground and crash-loop on restart.
        // STOP/CANCEL fall through: they need no promotion to take effect.
        if (intent?.action == ACTION_START &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "capture START refused: RECORD_AUDIO not granted")
            FloatingHost.isCapturing = false
            FloatingHost.showState(FloatingUiState.Idle)
            FloatingHost.showStatus(getString(R.string.float_mic_permission_needed))
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startForegroundNotification() && intent?.action == ACTION_START) {
            Log.w(TAG, "capture START refused: foreground promotion denied")
            FloatingHost.isCapturing = false
            FloatingHost.showState(FloatingUiState.Idle)
            FloatingHost.showStatus(getString(R.string.float_mic_permission_needed))
            stopSelf()
            return START_NOT_STICKY
        }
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
                teardownStreaming(clearLiveText = true)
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

    /** Cancels every streaming job/session; optionally removes provisional text. */
    private fun teardownStreaming(clearLiveText: Boolean) {
        streamJob?.cancel()
        streamJob = null
        forwardJob?.cancel()
        forwardJob = null
        partialJob?.cancel()
        partialJob = null
        streamingSession?.cancel()
        streamingSession = null
        synchronized(liveQueue) { liveQueue.clear() }
        if (clearLiveText) FloatingHost.clearLive(generation)
    }

    private fun startCapture() {
        if (captureJob?.isActive == true) return
        captured.clear()
        synchronized(liveQueue) { liveQueue.clear() }
        teardownStreaming(clearLiveText = false)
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
                    synchronized(liveQueue) { liveQueue += chunk }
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
                    teardownStreaming(clearLiveText = true)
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
        // Live streaming (floating door): open a session in parallel with
        // capture; chunks queue in-order and forward once the (possibly
        // slow first) load finishes; partials are throttled to the bubble.
        // Any failure here leaves today's offline path untouched.
        if (FloatingHost.liveInsertEnabled && FloatingHost.streamingOpener != null) {
            val gen = generation
            streamJob = scope.launch {
                val session = try {
                    FloatingHost.streamingOpener?.open(FloatingHost.language)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "live: opener failed: ${e.message}")
                    null
                }
                if (session == null || generation != gen) {
                    Log.d(TAG, "live: no streaming session, offline path")
                    session?.cancel()
                    return@launch
                }
                streamingSession = session
                Log.d(TAG, "live: streaming session open gen=$gen")
                forwardJob = launch {
                    while (true) {
                        val chunk = synchronized(liveQueue) {
                            if (liveQueue.isEmpty()) null else liveQueue.removeAt(0)
                        }
                        if (chunk == null) {
                            delay(25)
                            continue
                        }
                        try {
                            session.push(chunk)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "live push failed: ${e.message}")
                        }
                    }
                }
                partialJob = launch {
                    session.partials().collectLatest { partial ->
                        delay(180)
                        FloatingHost.onLivePartial(partial, gen)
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
                // Streaming finish first: drain anything the forwarder had
                // not pushed yet, then finalize. Blank/error falls through
                // to the offline transcribe below (same buffered audio).
                var streamedText: String? = null
                val hadStreaming = streamingSession != null
                val liveSession = streamingSession
                if (liveSession != null) {
                    partialJob?.cancel()
                    runCatching { partialJob?.join() }
                    partialJob = null
                    forwardJob?.cancel()
                    runCatching { forwardJob?.join() }
                    forwardJob = null
                    streamJob?.cancel()
                    streamJob = null
                    val rest = synchronized(liveQueue) {
                        liveQueue.toList().also { liveQueue.clear() }
                    }
                    streamedText = try {
                        rest.forEach { liveSession.push(it) }
                        liveSession.finish()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "live finish failed: ${e.message}")
                        null
                    }
                    runCatching { liveSession.cancel() }
                    streamingSession = null
                    Log.d(TAG, "live finished chars=${streamedText?.length ?: 0}")
                }
                if (samples.isEmpty() && streamedText.isNullOrBlank()) {
                    FloatingHost.showStatus(getString(R.string.float_no_audio))
                } else {
                    val transcriber = FloatingHost.transcriber
                    var text: String? = streamedText
                    if (text.isNullOrBlank() && transcriber == null) {
                        FloatingHost.showStatus(getString(R.string.float_engine_not_wired))
                    } else {
                        if (text.isNullOrBlank()) {
                            // Offline fallback (no streaming session, or it
                            // heard nothing): today's proven path. No
                            // "Transcribing…" note either (the Working arc
                            // is the indicator): say() notes live 4 s.
                            val transcribeStartedAt = SystemClock.uptimeMillis()
                            text = transcriber!!.transcribe(samples, FloatingHost.language)
                            Log.d(
                                TAG,
                                "transcribed chars=${text.length} in " +
                                    "${SystemClock.uptimeMillis() - transcribeStartedAt}ms",
                            )
                        }
                        if (text.isNullOrBlank()) {
                            if (hadStreaming) FloatingHost.clearLive(generation)
                            FloatingHost.showStatus(getString(R.string.float_no_speech))
                        } else {
                            // Auto-insert is the default: commit at the cursor
                            // in the bound field. Only when that fails does
                            // the bubble offer Insert/Copy (handled inside
                            // the accessibility service's deliverAuto).
                            if (FloatingHost.autoInsert) {
                                // Streaming sessions finalize the provisional
                                // live text under the guard's single claim;
                                // offline sessions take the normal insert.
                                val delivered = if (hadStreaming) {
                                    FloatingHost.finalizeLive(text, generation)
                                } else {
                                    FloatingHost.deliver(text, generation)
                                }
                                Log.d(TAG, "deliver(gen=$generation)=$delivered")
                                if (delivered) FloatingHost.clearNote()
                            } else {
                                if (hadStreaming) FloatingHost.clearLive(generation)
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
                teardownStreaming(clearLiveText = false)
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

    /** @return false if Android refused the promotion (permission lost). */
    private fun startForegroundNotification(): Boolean {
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
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "startForeground denied: ${e.message}")
            false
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
