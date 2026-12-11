package com.example.ai

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.example.data.GeminiVoiceOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.sqrt

private const val TAG = "RenderLiveAudioPipeline"
private const val INPUT_SAMPLE_RATE = 16_000
private const val OUTPUT_SAMPLE_RATE = 24_000
private const val MIC_CHUNK_BYTES = 1_600 // 50ms of 16kHz 16-bit mono PCM
private const val SPEAKER_ECHO_COOLDOWN_MS = 480L
private const val PLAYBACK_IDLE_TIMEOUT_MS = 600L

/**
 * Echo-proof real-time Live Voice + Camera Vision pipeline streaming over OkHttp WebSocket
 * to Raj Dev's self-hosted Render + MongoDB backend (zero Firebase App Check dependency).
 */
class RenderLiveAudioPipeline(
    private val backendClient: RenderBackendClient,
    private val commAudioManager: CommunicationAudioManager
) {
    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val isRunning = AtomicBoolean(false)
    private val isMuted = AtomicBoolean(false)
    private val isModelSpeaking = AtomicBoolean(false)
    private val suppressOldTurnPlayback = AtomicBoolean(false)
    private val playbackCooldownUntilMs = AtomicLong(0L)
    private val lastPlaybackWriteMs = AtomicLong(0L)
    private val pendingPlaybackChunks = AtomicLong(0L)

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var automaticGainControl: AutomaticGainControl? = null

    @Volatile
    private var playbackChannel: Channel<ByteArray>? = null

    @Volatile
    private var activeCallbacks: LiveAudioPipeline.Callbacks? = null

    fun isActive(): Boolean = isRunning.get() && activeWebSocket != null

    fun setMuted(muted: Boolean) {
        isMuted.set(muted)
        if (muted) _audioLevel.value = 0f
    }

    fun interruptAndListenNow() {
        if (!isRunning.get()) return
        suppressOldTurnPlayback.set(true)
        drainAndFlushPlayback()
        playbackCooldownUntilMs.set(0L)
        if (isModelSpeaking.getAndSet(false)) {
            activeCallbacks?.onModelSpeakingChanged(false)
        }
        activeCallbacks?.onModelInterrupted()
        _audioLevel.value = 0f
    }

    fun sendCameraFrame(jpegBytes: ByteArray) {
        val ws = activeWebSocket ?: return
        if (!isRunning.get()) return
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val payload = JSONObject()
            .put("type", "video")
            .put("data", b64)
            .toString()
        ws.send(payload)
    }

    fun sendText(prompt: String): Boolean {
        val ws = activeWebSocket ?: return false
        if (!isRunning.get()) return false
        val payload = JSONObject()
            .put("type", "text")
            .put("text", prompt)
            .toString()
        return ws.send(payload)
    }

    @SuppressLint("MissingPermission")
    suspend fun run(
        baseUrl: String,
        accessKey: String,
        deviceId: String,
        mode: String,
        voice: GeminiVoiceOption,
        sourceLang: String,
        targetLang: String,
        onConnected: () -> Unit,
        callbacks: LiveAudioPipeline.Callbacks
    ) = withContext(Dispatchers.IO) {
        stop()
        activeCallbacks = callbacks
        isRunning.set(true)
        isMuted.set(false)
        isModelSpeaking.set(false)
        suppressOldTurnPlayback.set(false)
        playbackCooldownUntilMs.set(0L)
        lastPlaybackWriteMs.set(0L)
        pendingPlaybackChunks.set(0L)

        val readySignal = CompletableDeferred<Unit>()
        val closedSignal = CompletableDeferred<Throwable?>()
        val channel = Channel<ByteArray>(capacity = Channel.UNLIMITED)
        playbackChannel = channel

        var turnDrainJob: Job? = null

        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isRunning.get()) return
                val json = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    return
                }

                when (json.optString("type")) {
                    "ready" -> {
                        if (!readySignal.isCompleted) readySignal.complete(Unit)
                    }

                    "inputTranscript" -> {
                        val t = json.optString("text")
                        if (t.isNotBlank()) {
                            suppressOldTurnPlayback.set(false)
                            callbacks.onInputTranscript(t)
                        }
                    }

                    "outputTranscript" -> {
                        val t = json.optString("text")
                        if (t.isNotBlank() && !suppressOldTurnPlayback.get()) {
                            callbacks.onOutputTranscript(t)
                        }
                    }

                    "audio" -> {
                        val b64 = json.optString("data")
                        if (b64.isNotBlank() && !suppressOldTurnPlayback.get()) {
                            val pcm = Base64.decode(b64, Base64.DEFAULT)
                            if (pcm.isNotEmpty()) {
                                turnDrainJob?.cancel()
                                if (!isModelSpeaking.getAndSet(true)) {
                                    callbacks.onModelSpeakingChanged(true)
                                }
                                pendingPlaybackChunks.incrementAndGet()
                                channel.trySend(pcm)
                            }
                        }
                    }

                    "interrupted" -> {
                        turnDrainJob?.cancel()
                        suppressOldTurnPlayback.set(false)
                        drainAndFlushPlayback()
                        if (isModelSpeaking.getAndSet(false)) {
                            callbacks.onModelSpeakingChanged(false)
                        }
                        callbacks.onModelInterrupted()
                    }

                    "turnComplete" -> {
                        val wasSuppressed = suppressOldTurnPlayback.getAndSet(false)
                        if (wasSuppressed) {
                            if (isModelSpeaking.getAndSet(false)) {
                                callbacks.onModelSpeakingChanged(false)
                            }
                        } else {
                            turnDrainJob?.cancel()
                            turnDrainJob = CoroutineScope(Dispatchers.IO).launch {
                                waitForPlaybackDrain()
                                if (!isRunning.get()) return@launch
                                playbackCooldownUntilMs.set(
                                    SystemClock.elapsedRealtime() + SPEAKER_ECHO_COOLDOWN_MS
                                )
                                if (isModelSpeaking.getAndSet(false)) {
                                    callbacks.onModelSpeakingChanged(false)
                                }
                                callbacks.onTurnComplete()
                            }
                        }
                    }

                    "goAway" -> {
                        callbacks.onSessionClosing()
                    }

                    "error" -> {
                        val msg = json.optString("message", "Live voice error on Render server.")
                        val err = IOException(msg)
                        if (!readySignal.isCompleted) readySignal.completeExceptionally(err)
                        if (!closedSignal.isCompleted) closedSignal.complete(err)
                    }

                    "closed" -> {
                        if (!closedSignal.isCompleted) closedSignal.complete(null)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val msg = if (response?.code == 401) {
                    "Unauthorized: check your Server Access Key in Raj Dev tab."
                } else {
                    t.localizedMessage ?: "Connection to Render Live server lost."
                }
                val err = IOException(msg, t)
                if (!readySignal.isCompleted) readySignal.completeExceptionally(err)
                if (!closedSignal.isCompleted) closedSignal.complete(err)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!readySignal.isCompleted) {
                    readySignal.completeExceptionally(IOException(reason.ifBlank { "Live session closed ($code)." }))
                }
                if (!closedSignal.isCompleted) closedSignal.complete(null)
            }
        }

        val ws = backendClient.openLiveWebSocket(
            baseUrl = baseUrl,
            accessKey = accessKey,
            deviceId = deviceId,
            mode = mode,
            voice = voice,
            sourceLang = sourceLang,
            targetLang = targetLang,
            listener = listener
        )
        activeWebSocket = ws

        try {
            // Render free-tier cold start can take a few seconds on first wake, allow 25s
            withTimeout(25_000L) {
                readySignal.await()
            }
            onConnected()

            val record = createAudioRecord()
            val track = createAudioTrack()
            audioRecord = record
            audioTrack = track
            attachAudioEffects(record.audioSessionId)

            record.startRecording()
            track.play()

            coroutineScope {
                val playbackJob = launch(Dispatchers.IO) {
                    runPlaybackLoop(track, channel)
                }
                val micJob = launch(Dispatchers.IO) {
                    runMicrophoneLoop(ws, record)
                }

                val closeError = closedSignal.await()
                micJob.cancel()
                playbackJob.cancel()
                turnDrainJob?.cancel()
                if (closeError != null) {
                    throw closeError
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            turnDrainJob?.cancel()
            stop()
        }
    }

    fun stop() {
        isRunning.set(false)
        isModelSpeaking.set(false)
        suppressOldTurnPlayback.set(false)
        _audioLevel.value = 0f
        activeCallbacks = null

        activeWebSocket?.let { ws ->
            try {
                ws.close(1000, "User ended live session")
            } catch (_: Exception) {
            }
        }
        activeWebSocket = null

        playbackChannel?.close()
        playbackChannel = null

        releaseAudioEffects()

        audioRecord?.let { rec ->
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
            } catch (_: Exception) {
            }
            try {
                rec.release()
            } catch (_: Exception) {
            }
        }
        audioRecord = null

        audioTrack?.let { trk ->
            try {
                trk.pause()
                trk.flush()
                trk.stop()
            } catch (_: Exception) {
            }
            try {
                trk.release()
            } catch (_: Exception) {
            }
        }
        audioTrack = null
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(MIC_CHUNK_BYTES * 2)

        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(INPUT_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .build()

        check(record.state == AudioRecord.STATE_INITIALIZED) {
            "Failed to initialize microphone AudioRecord."
        }
        return record
    }

    private fun createAudioTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(OUTPUT_SAMPLE_RATE / 5)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(OUTPUT_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        check(track.state == AudioTrack.STATE_INITIALIZED) {
            "Failed to initialize playback AudioTrack."
        }
        return track
    }

    private fun attachAudioEffects(audioSessionId: Int) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
            }
        } catch (e: Exception) {
            Log.w(TAG, "AEC unavailable", e)
        }
        try {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
        try {
            if (AutomaticGainControl.isAvailable()) {
                automaticGainControl = AutomaticGainControl.create(audioSessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseAudioEffects() {
        try { echoCanceler?.release() } catch (_: Exception) {}
        echoCanceler = null
        try { noiseSuppressor?.release() } catch (_: Exception) {}
        noiseSuppressor = null
        try { automaticGainControl?.release() } catch (_: Exception) {}
        automaticGainControl = null
    }

    private fun drainAndFlushPlayback() {
        val ch = playbackChannel
        if (ch != null) {
            while (ch.tryReceive().isSuccess) {
                pendingPlaybackChunks.decrementAndGet().coerceAtLeast(0L)
            }
        }
        pendingPlaybackChunks.set(0L)
        audioTrack?.let { trk ->
            try {
                if (trk.state == AudioTrack.STATE_INITIALIZED) {
                    trk.pause()
                    trk.flush()
                    trk.play()
                }
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun waitForPlaybackDrain() {
        val startWait = SystemClock.elapsedRealtime()
        while (isRunning.get()) {
            val remaining = pendingPlaybackChunks.get()
            val sinceLastWrite = SystemClock.elapsedRealtime() - lastPlaybackWriteMs.get()
            if (remaining <= 0L && sinceLastWrite >= 220L) break
            if (SystemClock.elapsedRealtime() - startWait > 15_000L) break
            delay(40L)
        }
    }

    private suspend fun runPlaybackLoop(
        track: AudioTrack,
        channel: Channel<ByteArray>
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        for (pcm in channel) {
            if (!isRunning.get()) break
            if (suppressOldTurnPlayback.get()) {
                pendingPlaybackChunks.decrementAndGet().coerceAtLeast(0L)
                continue
            }

            _audioLevel.value = computePcmRmsLevel(pcm, pcm.size)
            lastPlaybackWriteMs.set(SystemClock.elapsedRealtime())

            var offset = 0
            while (offset < pcm.size && isRunning.get() && !suppressOldTurnPlayback.get()) {
                val written = track.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
                lastPlaybackWriteMs.set(SystemClock.elapsedRealtime())
            }

            pendingPlaybackChunks.decrementAndGet().coerceAtLeast(0L)
            if (pendingPlaybackChunks.get() <= 0L) {
                playbackCooldownUntilMs.set(SystemClock.elapsedRealtime() + SPEAKER_ECHO_COOLDOWN_MS)
            }
        }
    }

    private suspend fun runMicrophoneLoop(
        ws: WebSocket,
        record: AudioRecord
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val buffer = ByteArray(MIC_CHUNK_BYTES)
        var lastHeadsetCheckMs = 0L
        var headsetConnected = commAudioManager.isHeadsetConnected()

        while (isRunning.get()) {
            val bytesRead = record.read(buffer, 0, buffer.size)
            if (bytesRead <= 0) {
                delay(10L)
                continue
            }

            if (isMuted.get()) {
                _audioLevel.value = 0f
                continue
            }

            val now = SystemClock.elapsedRealtime()
            if (now - lastHeadsetCheckMs > 2_000L) {
                headsetConnected = commAudioManager.isHeadsetConnected()
                lastHeadsetCheckMs = now
            }

            val speakingNow = isModelSpeaking.get()
            val inEchoCooldown = now < playbackCooldownUntilMs.get()
            val recentPlayback = (now - lastPlaybackWriteMs.get()) < PLAYBACK_IDLE_TIMEOUT_MS

            if (!headsetConnected && (speakingNow || inEchoCooldown || recentPlayback)) {
                continue
            }

            _audioLevel.value = computePcmRmsLevel(buffer, bytesRead)

            val b64 = Base64.encodeToString(buffer, 0, bytesRead, Base64.NO_WRAP)
            val payload = "{\"type\":\"audio\",\"data\":\"$b64\"}"
            if (!ws.send(payload)) {
                break
            }
        }
    }

    private fun computePcmRmsLevel(pcm: ByteArray, length: Int): Float {
        if (length < 2) return 0f
        var sumSquares = 0.0
        val samples = length / 2
        var i = 0
        while (i + 1 < length) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            sumSquares += sample.toDouble() * sample.toDouble()
            i += 2
        }
        val rms = sqrt(sumSquares / samples.coerceAtLeast(1))
        return min(1f, (rms / 6_500.0).toFloat())
    }
}
