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
import android.util.Log
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.sqrt

private const val TAG = "LiveAudioPipeline"
private const val INPUT_SAMPLE_RATE = 16_000
private const val OUTPUT_SAMPLE_RATE = 24_000
private const val MIC_CHUNK_BYTES = 1_600 // 50ms of 16kHz 16-bit mono PCM for low latency
private const val SPEAKER_ECHO_COOLDOWN_MS = 480L
private const val PLAYBACK_IDLE_TIMEOUT_MS = 600L

/**
 * Custom low-latency, echo-proof bidirectional audio pipeline built directly on
 * LiveSession.receive() and LiveSession.sendAudioRealtime().
 *
 * Solves two major problems of black-box AudioHelper capture on Android loudspeakers:
 * 1. Holds strong references to AcousticEchoCanceler, NoiseSuppressor, and AutomaticGainControl
 *    for the full lifetime of the AudioRecord session so GC never disables hardware AEC.
 * 2. Actively gates microphone transmission during loudspeaker playback (with a short acoustic
 *    tail cooldown) so the AI never hears its own speaker output and never self-loops or cuts
 *    itself off—while preserving full-duplex barge-in on headsets AND instant tap-to-interrupt
 *    on loudspeaker.
 */
@OptIn(PublicPreviewAPI::class)
class LiveAudioPipeline(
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
    private var activeCallbacks: Callbacks? = null

    interface Callbacks {
        fun onInputTranscript(text: String)
        fun onOutputTranscript(text: String)
        fun onModelSpeakingChanged(speaking: Boolean)
        fun onTurnComplete()
        fun onModelInterrupted()
        fun onSessionClosing()
    }

    fun setMuted(muted: Boolean) {
        isMuted.set(muted)
        if (muted) {
            _audioLevel.value = 0f
        }
    }

    fun isMuted(): Boolean = isMuted.get()

    /**
     * Immediately stops the AI's current spoken audio, clears buffered audio,
     * drops speaker cooldown, and opens the microphone so the user can speak right away.
     */
    fun interruptAndListenNow() {
        if (!isRunning.get()) return
        suppressOldTurnPlayback.set(true)
        drainAndFlushPlayback()
        playbackCooldownUntilMs.set(0L)
        val wasSpeaking = isModelSpeaking.getAndSet(false)
        if (wasSpeaking) {
            activeCallbacks?.onModelSpeakingChanged(false)
        }
        activeCallbacks?.onModelInterrupted()
        _audioLevel.value = 0f
        Log.d(TAG, "User interrupted model playback; microphone immediately open.")
    }

    /**
     * Runs the full-duplex live audio pipeline until cancelled, session closes, or an error occurs.
     */
    @SuppressLint("MissingPermission")
    suspend fun run(
        session: LiveSession,
        callbacks: Callbacks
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

        val channel = Channel<ByteArray>(capacity = Channel.UNLIMITED)
        playbackChannel = channel

        val record = createAudioRecord()
        val track = createAudioTrack()
        audioRecord = record
        audioTrack = track
        attachAudioEffects(record.audioSessionId)

        try {
            record.startRecording()
            track.play()

            coroutineScope {
                val playbackJob = launch(Dispatchers.IO) {
                    runPlaybackLoop(track, channel)
                }
                val micJob = launch(Dispatchers.IO) {
                    runMicrophoneLoop(session, record)
                }
                val receiveJob = launch(Dispatchers.IO) {
                    runReceiveLoop(session, channel, callbacks)
                }

                // Wait for receive loop (authoritative session lifecycle) to finish or fail
                receiveJob.join()
                micJob.cancel()
                playbackJob.cancel()
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            stop()
        }
    }

    fun stop() {
        isRunning.set(false)
        isModelSpeaking.set(false)
        suppressOldTurnPlayback.set(false)
        _audioLevel.value = 0f
        activeCallbacks = null

        playbackChannel?.close()
        playbackChannel = null

        releaseAudioEffects()

        audioRecord?.let { rec ->
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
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
                echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply {
                    enabled = true
                }
                Log.d(TAG, "Hardware AcousticEchoCanceler attached (enabled=${echoCanceler?.enabled})")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not attach AcousticEchoCanceler", e)
        }

        try {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not attach NoiseSuppressor", e)
        }

        try {
            if (AutomaticGainControl.isAvailable()) {
                automaticGainControl = AutomaticGainControl.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not attach AutomaticGainControl", e)
        }
    }

    private fun releaseAudioEffects() {
        try {
            echoCanceler?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null

        try {
            noiseSuppressor?.release()
        } catch (_: Exception) {
        }
        noiseSuppressor = null

        try {
            automaticGainControl?.release()
        } catch (_: Exception) {
        }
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
            } catch (e: Exception) {
                Log.w(TAG, "Could not flush AudioTrack", e)
            }
        }
    }

    private suspend fun runReceiveLoop(
        session: LiveSession,
        channel: Channel<ByteArray>,
        callbacks: Callbacks
    ) {
        var turnDrainJob: Job? = null

        session.receive().collect { message ->
            if (!isRunning.get()) return@collect

            when (message) {
                is LiveServerContent -> {
                    if (message.interrupted) {
                        turnDrainJob?.cancel()
                        suppressOldTurnPlayback.set(false)
                        drainAndFlushPlayback()
                        if (isModelSpeaking.getAndSet(false)) {
                            callbacks.onModelSpeakingChanged(false)
                        }
                        callbacks.onModelInterrupted()
                        return@collect
                    }

                    // Input transcription (user's spoken words)
                    val inputText = message.inputTranscription?.text
                    if (!inputText.isNullOrBlank()) {
                        // Server heard new user speech -> next model response should play normally!
                        suppressOldTurnPlayback.set(false)
                        callbacks.onInputTranscript(inputText)
                    }

                    // Output transcription (AI's spoken words)
                    val outputText = message.outputTranscription?.text
                    if (!outputText.isNullOrBlank() && !suppressOldTurnPlayback.get()) {
                        callbacks.onOutputTranscript(outputText)
                    }

                    // Audio PCM chunks (24kHz 16-bit mono)
                    val parts = message.content?.parts.orEmpty()
                    for (part in parts) {
                        if (part is InlineDataPart && part.inlineData.isNotEmpty()) {
                            val mime = part.mimeType.lowercase()
                            if (mime.startsWith("audio/")) {
                                if (!suppressOldTurnPlayback.get()) {
                                    turnDrainJob?.cancel()
                                    if (!isModelSpeaking.getAndSet(true)) {
                                        callbacks.onModelSpeakingChanged(true)
                                    }
                                    pendingPlaybackChunks.incrementAndGet()
                                    channel.trySend(part.inlineData)
                                }
                            }
                        }
                    }

                    // Complete turn signal: wait until queued speaker audio finishes draining + echo cooldown
                    if (message.turnComplete || message.generationComplete) {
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
                }

                is LiveServerGoAway -> {
                    Log.w(TAG, "Server sent LiveServerGoAway; closing live audio pipeline.")
                    callbacks.onSessionClosing()
                }

                else -> Unit
            }
        }
    }

    private suspend fun waitForPlaybackDrain() {
        val startWait = SystemClock.elapsedRealtime()
        // Wait while playback chunks remain queued or were written very recently
        while (isRunning.get()) {
            val remaining = pendingPlaybackChunks.get()
            val sinceLastWrite = SystemClock.elapsedRealtime() - lastPlaybackWriteMs.get()
            if (remaining <= 0L && sinceLastWrite >= 220L) {
                break
            }
            if (SystemClock.elapsedRealtime() - startWait > 15_000L) {
                break
            }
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
                // Keep echo cooldown active slightly past the final hardware buffer drain
                playbackCooldownUntilMs.set(
                    SystemClock.elapsedRealtime() + SPEAKER_ECHO_COOLDOWN_MS
                )
            }
        }
    }

    private suspend fun runMicrophoneLoop(
        session: LiveSession,
        record: AudioRecord
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val buffer = ByteArray(MIC_CHUNK_BYTES)
        var lastHeadsetCheckMs = 0L
        var headsetConnected = commAudioManager.isHeadsetConnected()

        while (isRunning.get() && !session.isClosed()) {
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

            // ZERO-ECHO GATE:
            // When using the phone loudspeaker (no headset), never forward speaker bleed back
            // to the server while the AI is talking or during the brief room-reverb tail.
            // If the user wants to interrupt mid-sentence on loudspeaker, they tap "Interrupt & Speak"
            // (which immediately flushes AudioTrack, clears cooldown, and opens the mic).
            // With headphones/Bluetooth headset, stream full-duplex continuously for hands-free barge-in!
            if (!headsetConnected && (speakingNow || inEchoCooldown || recentPlayback)) {
                continue
            }

            val micRms = computePcmRmsLevel(buffer, bytesRead)
            _audioLevel.value = micRms

            val chunk = if (bytesRead == buffer.size) buffer.copyOf() else buffer.copyOf(bytesRead)
            try {
                session.sendAudioRealtime(
                    InlineData(chunk, "audio/pcm;rate=$INPUT_SAMPLE_RATE")
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isRunning.get()) {
                    Log.w(TAG, "sendAudioRealtime stopped: ${e.message}")
                }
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
        // Normalize typical speech RMS (~300..9000) into smooth 0f..1f range
        return min(1f, (rms / 6_500.0).toFloat())
    }
}
