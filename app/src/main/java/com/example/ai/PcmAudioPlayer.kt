package com.example.ai

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.sqrt

private const val TAG = "PcmAudioPlayer"
private const val DEFAULT_SAMPLE_RATE = 24_000

/**
 * Plays raw 16-bit mono PCM or WAV audio bytes and waits for complete hardware buffer
 * drain + acoustic echo tail decay before returning so microphones never pick up playback.
 */
class PcmAudioPlayer {
    private val activeTrack = AtomicReference<AudioTrack?>(null)
    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    suspend fun play(audioBytes: ByteArray, mimeType: String?) = withContext(Dispatchers.IO) {
        stop()
        if (audioBytes.isEmpty()) return@withContext

        val parsed = parseAudioPayload(audioBytes, mimeType)
        val pcmData = parsed.pcmData
        val sampleRate = parsed.sampleRate
        if (pcmData.isEmpty()) return@withContext

        val channelConfig = AudioFormat.CHANNEL_OUT_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelConfig, encoding)
            .coerceAtLeast(4096)
        val totalFrames = pcmData.size / 2

        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelConfig)
                        .setEncoding(encoding)
                        .build()
                )
                .setBufferSizeInBytes(minBuf.coerceAtLeast(pcmData.size.coerceAtMost(32_768)))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            activeTrack.set(track)
            track.play()

            val chunkSize = 2048
            var offset = 0
            while (offset < pcmData.size && isActive) {
                val toWrite = minOf(chunkSize, pcmData.size - offset)
                _audioLevel.value = computeChunkRms(pcmData, offset, toWrite)
                val written = track.write(pcmData, offset, toWrite)
                if (written < 0) break
                offset += written
            }
            _audioLevel.value = 0f

            if (isActive && totalFrames > 0) {
                // Wait until hardware playback head finishes playing all written frames.
                val maxDrainWaitMs = ((totalFrames * 1000L) / sampleRate + 600L).coerceAtMost(4_000L)
                val waitStart = System.currentTimeMillis()
                while (isActive &&
                    track.playState == AudioTrack.PLAYSTATE_PLAYING &&
                    track.playbackHeadPosition < totalFrames - 120 &&
                    System.currentTimeMillis() - waitStart < maxDrainWaitMs
                ) {
                    delay(40L)
                }
                // Extra speaker room-echo cooldown before mic reopens.
                delay(420L)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Audio playback failed", e)
        } finally {
            _audioLevel.value = 0f
            try {
                if (activeTrack.compareAndSet(track, null)) {
                    track?.pause()
                    track?.flush()
                    track?.release()
                } else {
                    track?.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing AudioTrack", e)
            }
        }
    }

    fun stop() {
        _audioLevel.value = 0f
        val current = activeTrack.getAndSet(null) ?: return
        try {
            if (current.playState == AudioTrack.PLAYSTATE_PLAYING) {
                current.pause()
                current.flush()
            }
            current.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioTrack", e)
        }
    }

    private fun computeChunkRms(pcm: ByteArray, offset: Int, length: Int): Float {
        if (length < 2) return 0f
        var sumSq = 0.0
        var count = 0
        var i = offset
        val end = (offset + length).coerceAtMost(pcm.size)
        while (i + 1 < end) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            sumSq += sample.toDouble() * sample.toDouble()
            count++
            i += 2
        }
        val rms = sqrt(sumSq / count.coerceAtLeast(1))
        return min(1f, (rms / 6_200.0).toFloat())
    }

    private data class ParsedAudio(val pcmData: ByteArray, val sampleRate: Int)

    private fun parseAudioPayload(bytes: ByteArray, mimeType: String?): ParsedAudio {
        if (bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) {
            val rate = ByteBuffer.wrap(bytes, 24, 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
                .takeIf { it in 8_000..48_000 } ?: DEFAULT_SAMPLE_RATE
            val dataStart = findWavDataOffset(bytes)
            return ParsedAudio(bytes.copyOfRange(dataStart, bytes.size), rate)
        }

        val rateRegex = Regex("rate=(\\d+)")
        val rate = mimeType
            ?.let { rateRegex.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
            ?.takeIf { it in 8_000..48_000 }
            ?: DEFAULT_SAMPLE_RATE

        return ParsedAudio(bytes, rate)
    }

    private fun findWavDataOffset(bytes: ByteArray): Int {
        var i = 12
        while (i + 8 <= bytes.size) {
            if (bytes[i] == 'd'.code.toByte() &&
                bytes[i + 1] == 'a'.code.toByte() &&
                bytes[i + 2] == 't'.code.toByte() &&
                bytes[i + 3] == 'a'.code.toByte()
            ) {
                return (i + 8).coerceAtMost(bytes.size)
            }
            val chunkSize = ByteBuffer.wrap(bytes, i + 4, 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
                .coerceAtLeast(0)
            i += 8 + chunkSize
        }
        return 44.coerceAtMost(bytes.size)
    }
}
