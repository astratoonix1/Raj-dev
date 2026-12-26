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
private const val MIC_CHUNK_BYTES = 1_280 // 40ms of 16kHz 16-bit mono PCM for ultra-low latency
private const val SPEAKER_ECHO_COOLDOWN_MS = 260L
private const val PLAYBACK_IDLE_TIMEOUT_MS = 340L
private const val LIVE_READY_TIMEOUT_MS = 15_000L
private const val SILENT_MIC_FAILOVER_CHUNKS = 35 // ~1.4s of dead zeros triggers MIC source fallback
private const val SILENT_PEAK_THRESHOLD = 45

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

    private val _outputAudioLevel = MutableStateFlow(0f)
    val outputAudioLevel: StateFlow<Float> = _outputAudioLevel.asStateFlow()

    private val isRunning = AtomicBoolean(false)
    private val isMuted = AtomicBoolean(false)
    private val isModelSpeaking = AtomicBoolean(false)
    private val suppressOldTurnPlayback = AtomicBoolean(false)
    private val turnEndedEmitted = AtomicBoolean(false)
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
        _outputAudioLevel.value = 0f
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
        // Ensure reply audio/transcript for this text turn is never suppressed by a prior interrupt
        suppressOldTurnPlayback.set(false)
        turnEndedEmitted.set(false)
        playbackCooldownUntilMs.set(0L)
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
        backupApiKey: String = "",
        deviceId: String,
        mode: String,
        voice: GeminiVoiceOption,
        sourceLang: String,
        targetLang: String,
        localTime: String = "",
        onConnected: () -> Unit,
        callbacks: LiveAudioPipeline.Callbacks
    ) = withContext(Dispatchers.IO) {
        stop()
        activeCallbacks = callbacks
        isRunning.set(true)
        isMuted.set(false)
        isModelSpeaking.set(false)
        suppressOldTurnPlayback.set(false)
        turnEndedEmitted.set(false)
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
                            turnEndedEmitted.set(false)
                            playbackCooldownUntilMs.set(0L)
                            callbacks.onInputTranscript(t)
                        }
                    }

                    "outputTranscript" -> {
                        val t = json.optString("text")
                        if (t.isNotBlank() && !suppressOldTurnPlayback.get()) {
                            turnEndedEmitted.set(false)
                            callbacks.onOutputTranscript(t)
                        }
                    }

                    "audio" -> {
                        val b64 = json.optString("data")
                        if (b64.isNotBlank() && !suppressOldTurnPlayback.get()) {
                            val pcm = Base64.decode(b64, Base64.DEFAULT)
                            if (pcm.isNotEmpty()) {
                                turnDrainJob?.cancel()
                                turnEndedEmitted.set(false)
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
                        turnEndedEmitted.set(false)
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
                        } else if (!turnEndedEmitted.getAndSet(true)) {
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
                        val msg = json.optString("message", "Live voice error on Cloud server.")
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
            backupApiKey = backupApiKey,
            deviceId = deviceId,
            mode = mode,
            voice = voice,
            sourceLang = sourceLang,
            targetLang = targetLang,
            localTime = localTime,
            listener = listener
        )
        activeWebSocket = ws

        try {
            // Prepare & start microphone hardware immediately while WebSocket finishes handshake
            // so the very first syllable spoken by the user is NEVER clipped!
            withTimeout(LIVE_READY_TIMEOUT_MS) {
                readySignal.await()
            }

            var activeSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
            var record = createAudioRecord(activeSource)
            val track = createAudioTrack()
            audioRecord = record
            audioTrack = track
            attachAudioEffects(record.audioSessionId, enableAgcAndNs = true)

            record.startRecording()
            track.play()
            Log.i(TAG, "Live audio started (micSource=VOICE_COMMUNICATION, headset=${commAudioManager.isHeadsetConnected()})")

            // Signal UI "Listening…" only AFTER the mic is live and actively capturing
            onConnected()

            coroutineScope {
                val playbackJob = launch(Dispatchers.IO) {
                    runPlaybackLoop(track, channel)
                }
                val micJob = launch(Dispatchers.IO) {
                    runMicrophoneLoop(ws, record, activeSource)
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
        _outputAudioLevel.value = 0f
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
    private fun createAudioRecord(audioSource: Int): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(MIC_CHUNK_BYTES * 2)

        val record = AudioRecord.Builder()
            .setAudioSource(audioSource)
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
            "Failed to initialize microphone AudioRecord (source=$audioSource)."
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

    private fun attachAudioEffects(audioSessionId: Int, enableAgcAndNs: Boolean) {
        releaseAudioEffects()
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
            }
        } catch (e: Exception) {
            Log.w(TAG, "AEC unavailable", e)
        }
        if (enableAgcAndNs) {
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

            val level = computePcmRmsLevel(pcm, pcm.size)
            _audioLevel.value = level
            _outputAudioLevel.value = level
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
                _outputAudioLevel.value = 0f
                playbackCooldownUntilMs.set(SystemClock.elapsedRealtime() + SPEAKER_ECHO_COOLDOWN_MS)
            }
        }
        _outputAudioLevel.value = 0f
    }

    private suspend fun runMicrophoneLoop(
        ws: WebSocket,
        initialRecord: AudioRecord,
        initialSource: Int
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var record = initialRecord
        var currentSource = initialSource
        val buffer = ByteArray(MIC_CHUNK_BYTES)
        var lastHeadsetCheckMs = 0L
        var headsetConnected = commAudioManager.isHeadsetConnected()
        var silentChunks = 0
        var switchedToFallbackMic = false
        var chunksSent = 0L
        var maxPeakSeen = 0

        while (isRunning.get()) {
            val bytesRead = try {
                record.read(buffer, 0, buffer.size)
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord.read error: ${e.message}")
                -1
            }
            if (bytesRead <= 0) {
                delay(15L)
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

            val lastWrite = lastPlaybackWriteMs.get()
            val speakingNow = isModelSpeaking.get()
            val inEchoCooldown = now < playbackCooldownUntilMs.get()
            val recentPlayback = lastWrite > 0L && (now - lastWrite) < PLAYBACK_IDLE_TIMEOUT_MS

            if (!headsetConnected && (speakingNow || inEchoCooldown || recentPlayback)) {
                continue
            }

            val peak = computeMaxAbsSample(buffer, bytesRead)
            if (peak > maxPeakSeen) maxPeakSeen = peak

            // AUTO-HEAL DEAD OEM MIC HAL:
            // Many Android phones return pure zeros on VOICE_COMMUNICATION + AGC/NS.
            // If ~1.4s of audio is completely silent, hot-swap transparently to AudioSource.MIC!
            if (!switchedToFallbackMic && currentSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
                if (peak < SILENT_PEAK_THRESHOLD) {
                    silentChunks++
                    if (silentChunks >= SILENT_MIC_FAILOVER_CHUNKS) {
                        Log.w(TAG, "VOICE_COMMUNICATION returned silent PCM (peak=$maxPeakSeen); hot-swapping to AudioSource.MIC")
                        val fallback = swapToFallbackMic(record)
                        if (fallback != null) {
                            record = fallback
                            currentSource = MediaRecorder.AudioSource.MIC
                            switchedToFallbackMic = true
                            silentChunks = 0
                            continue
                        } else {
                            switchedToFallbackMic = true
                        }
                    }
                } else {
                    silentChunks = 0
                }
            }

            // Gentle speech gain boost for quiet phone mics so server VAD always triggers on "hi/hello"
            val pcmToSend = if (peak in 120..3_200) {
                applySoftGain(buffer, bytesRead, gain = 2.2f)
            } else {
                buffer
            }

            _audioLevel.value = computePcmRmsLevel(pcmToSend, bytesRead)

            val b64 = Base64.encodeToString(pcmToSend, 0, bytesRead, Base64.NO_WRAP)
            val payload = "{\"type\":\"audio\",\"data\":\"$b64\"}"
            if (!ws.send(payload)) {
                Log.w(TAG, "WebSocket send returned false after $chunksSent audio chunks")
                break
            }
            chunksSent++
            if (chunksSent == 1L || chunksSent % 75L == 0L) {
                Log.d(TAG, "Live mic streaming: chunks=$chunksSent source=$currentSource peak=$peak maxPeak=$maxPeakSeen headset=$headsetConnected")
            }
        }
    }

    private fun swapToFallbackMic(oldRecord: AudioRecord): AudioRecord? {
        return try {
            try {
                if (oldRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) oldRecord.stop()
            } catch (_: Exception) {}
            try {
                oldRecord.release()
            } catch (_: Exception) {}

            val newRec = createAudioRecord(MediaRecorder.AudioSource.MIC)
            audioRecord = newRec
            attachAudioEffects(newRec.audioSessionId, enableAgcAndNs = false)
            newRec.startRecording()
            Log.i(TAG, "Fallback AudioSource.MIC started cleanly!")
            newRec
        } catch (e: Exception) {
            Log.e(TAG, "Failed to switch to fallback MIC", e)
            null
        }
    }

    private fun computeMaxAbsSample(pcm: ByteArray, length: Int): Int {
        var maxAbs = 0
        var i = 0
        while (i + 1 < length) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val abs = if (sample < 0) -sample else sample
            if (abs > maxAbs) maxAbs = abs
            i += 2
        }
        return maxAbs
    }

    private fun applySoftGain(src: ByteArray, length: Int, gain: Float): ByteArray {
        val out = ByteArray(length)
        var i = 0
        while (i + 1 < length) {
            val lo = src[i].toInt() and 0xFF
            val hi = src[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val boosted = (sample * gain).toInt().coerceIn(-32_000, 32_000)
            out[i] = (boosted and 0xFF).toByte()
            out[i + 1] = ((boosted shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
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
