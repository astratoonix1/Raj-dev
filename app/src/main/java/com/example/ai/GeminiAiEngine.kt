package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.GeminiVoiceOption
import com.example.data.RajDevProfile
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ActivityDetectionConfig
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RealtimeInputConfig
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.liveGenerationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

private const val TAG = "RajDevAiEngine"

private const val PRIMARY_MODEL_NAME = "gemini-4-hydrogen"
private const val FALLBACK_MODEL_NAME = "gemini-3.5-flash-lite"
private val LIVE_AUDIO_MODELS = listOf(
    "gemini-live-1",
    "gemini-4-live",
    "gemini-live-duplex-1",
    "gemini-3.1-flash-live-preview"
)
private const val TTS_MODEL_NAME = "gemini-3.1-flash-tts-preview"

private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val LIVE_CONNECT_TIMEOUT_MS = 12_000L
private const val TTS_TIMEOUT_MS = 25_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class GeneratedSpeechAudio(
    val bytes: ByteArray,
    val mimeType: String?
)

class GeminiAiEngine {

    private val assistantSystemContent by lazy {
        content { text(RajDevProfile.ASSISTANT_SYSTEM_INSTRUCTION) }
    }

    private fun createAssistantModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = assistantSystemContent
        )

    private val primaryAssistantModel by lazy {
        createAssistantModel(PRIMARY_MODEL_NAME, ThinkingLevel.LOW)
    }

    private val fallbackAssistantModel by lazy {
        createAssistantModel(FALLBACK_MODEL_NAME, ThinkingLevel.MINIMAL)
    }

    private fun createTranslatorModel(
        modelName: String,
        level: ThinkingLevel,
        sourceLang: String,
        targetLang: String
    ): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = content {
                text(RajDevProfile.buildLiveTranslatorInstruction(sourceLang, targetLang))
            }
        )

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    /**
     * Streams a multi-turn or multimodal (camera image + prompt) assistant response.
     * Uses fast minimal-thinking flash-lite for low-latency voice-only turns and
     * primary hydrogen + failover for multimodal vision and text conversations.
     */
    suspend fun streamAssistantReply(
        history: List<Content>,
        userPrompt: String,
        image: Bitmap? = null,
        preferFastLatency: Boolean = false,
        onChunk: (accumulated: String) -> Unit
    ): String {
        val messageContent = content("user") {
            if (image != null) {
                image(image)
            }
            text(userPrompt)
        }

        val firstModel = if (preferFastLatency && image == null) fallbackAssistantModel else primaryAssistantModel
        val secondModel = if (preferFastLatency && image == null) primaryAssistantModel else fallbackAssistantModel

        return runWithFallback(firstModel, secondModel) { model ->
            val chat = model.startChat(history = history)
            val accumulated = StringBuilder()
            chat.sendMessageStream(messageContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }

    /**
     * Streams a fast real-time text translation.
     */
    suspend fun streamTranslation(
        text: String,
        sourceLang: String,
        targetLang: String,
        onChunk: (accumulated: String) -> Unit
    ): String {
        val fastModel = createTranslatorModel(FALLBACK_MODEL_NAME, ThinkingLevel.MINIMAL, sourceLang, targetLang)
        val deepModel = createTranslatorModel(PRIMARY_MODEL_NAME, ThinkingLevel.LOW, sourceLang, targetLang)

        val prompt = "Translate the following text into $targetLang:\n$text"
        return runWithFallback(fastModel, deepModel) { model ->
            val accumulated = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }

    /**
     * Synthesizes natural spoken audio in any of the 6 voices
     * (Zephyr, Kore, Aoede, Puck, Charon, Fenrir).
     */
    @OptIn(PublicPreviewAPI::class)
    suspend fun synthesizeSpeech(
        text: String,
        voice: GeminiVoiceOption
    ): GeneratedSpeechAudio {
        val ttsModel = Firebase.ai.generativeModel(
            modelName = TTS_MODEL_NAME,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.AUDIO)
                speechConfig = SpeechConfig(voice = Voice(voice.id))
            }
        )

        val response = withTimeout(TTS_TIMEOUT_MS) {
            ttsModel.generateContent(
                content {
                    text("Read the following naturally with clear pronunciation and warmth:\n$text")
                }
            )
        }

        val audioPart = response.candidates
            .firstOrNull()
            ?.content
            ?.parts
            ?.filterIsInstance<InlineDataPart>()
            ?.firstOrNull { it.inlineData.isNotEmpty() }
            ?: throw IllegalStateException("Voice model returned no audio output.")

        return GeneratedSpeechAudio(
            bytes = audioPart.inlineData,
            mimeType = audioPart.mimeType
        )
    }

    fun isLiveChannelClosedError(e: Throwable): Boolean {
        val msg = e.message.orEmpty().lowercase()
        val className = e::class.java.simpleName.lowercase()
        return "channel was closed" in msg ||
            "unable to connect to the server" in msg ||
            "handshake" in className ||
            "closedreceivechannel" in className ||
            "websocket" in msg ||
            "1008" in msg ||
            "1011" in msg
    }

    /**
     * Opens a real-time bidirectional live audio session with tuned Voice Activity Detection
     * so the assistant ignores residual noise, waits for full sentences, responds fast,
     * and yields cleanly when the user speaks over it.
     */
    @OptIn(PublicPreviewAPI::class)
    suspend fun connectLiveSession(
        voice: GeminiVoiceOption,
        systemInstructionText: String
    ): LiveSession {
        val config = liveGenerationConfig {
            responseModality = ResponseModality.AUDIO
            speechConfig = SpeechConfig(voice = Voice(voice.id))
            inputAudioTranscription = AudioTranscriptionConfig()
            outputAudioTranscription = AudioTranscriptionConfig()
            realtimeInputConfig = RealtimeInputConfig.builder()
                .setAutomaticActivityDetection(
                    ActivityDetectionConfig.builder()
                        .setStartSensitivity(ActivityDetectionConfig.Sensitivity.LOW)
                        .setEndSensitivity(ActivityDetectionConfig.Sensitivity.LOW)
                        .setPrefixPaddingMs(100)
                        .setSilenceDurationMs(550)
                        .build()
                )
                .setActivityHandling(RealtimeInputConfig.ActivityHandling.INTERRUPT)
                .build()
        }

        var lastError: Exception? = null
        for (modelName in LIVE_AUDIO_MODELS) {
            try {
                val liveModel = Firebase.ai.liveModel(
                    modelName = modelName,
                    generationConfig = config,
                    systemInstruction = content { text(systemInstructionText) }
                )
                return withTimeout(LIVE_CONNECT_TIMEOUT_MS) {
                    liveModel.connect()
                }
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "Live model $modelName timed out connecting; trying next candidate")
                    lastError = e
                } else {
                    throw e
                }
            } catch (e: Exception) {
                Log.w(TAG, "Live model $modelName failed to connect: ${e.message}")
                lastError = e
                if (!isLiveChannelClosedError(e)) {
                    throw e
                }
            }
        }
        throw lastError ?: IllegalStateException("Channel was closed by the server.")
    }

    @OptIn(PublicPreviewAPI::class)
    suspend fun sendLiveCameraFrame(session: LiveSession, jpegBytes: ByteArray) {
        if (!session.isClosed()) {
            session.sendVideoRealtime(InlineData(jpegBytes, "image/jpeg"))
        }
    }

    @OptIn(PublicPreviewAPI::class)
    suspend fun sendLiveText(session: LiveSession, prompt: String) {
        if (!session.isClosed()) {
            session.send(prompt, true)
        }
    }
}
