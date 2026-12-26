package com.example.ai

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

private const val TAG = "VoiceRecognizerCtrl"

/**
 * Main-thread wrapper around Android's SpeechRecognizer for seamless Hindi/Hinglish/English
 * voice capture whenever Gemini Live WebSocket falls back to turn-based voice mode.
 */
class VoiceRecognizerController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var isStopped = false
    private var consecutiveNetworkErrors = 0

    fun startListening(
        languageTag: String = "en-IN",
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onNoMatchOrTimeout: () -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            try {
                isStopped = false
                destroyInternal()
                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    onError("Speech recognition service is not available on this device.")
                    return@post
                }

                val sr = SpeechRecognizer.createSpeechRecognizer(context)
                recognizer = sr

                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (isStopped) return
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                        if (!partial.isNullOrBlank()) {
                            onPartial(partial)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (isStopped) return
                        consecutiveNetworkErrors = 0
                        val spoken = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                        if (!spoken.isNullOrBlank()) {
                            onFinal(spoken)
                        } else {
                            onNoMatchOrTimeout()
                        }
                    }

                    override fun onError(error: Int) {
                        if (isStopped) return
                        when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                            SpeechRecognizer.ERROR_CLIENT -> {
                                Log.d(TAG, "SpeechRecognizer transient code=$error; restarting listen loop")
                                onNoMatchOrTimeout()
                            }
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                onError("Microphone permission is required to listen.")
                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                                consecutiveNetworkErrors++
                                if (consecutiveNetworkErrors <= 2) {
                                    Log.w(TAG, "SpeechRecognizer transient network blip ($consecutiveNetworkErrors); retrying...")
                                    onNoMatchOrTimeout()
                                } else {
                                    consecutiveNetworkErrors = 0
                                    onError("Network error during speech recognition. Check internet connection.")
                                }
                            }
                            else -> {
                                Log.w(TAG, "SpeechRecognizer transient error code=$error")
                                onNoMatchOrTimeout()
                            }
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    // Snappy end-of-speech thresholds so the AI replies immediately after user finishes
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 250L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 550L)
                }

                sr.startListening(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start SpeechRecognizer", e)
                onError(e.localizedMessage ?: "Could not start voice listening.")
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            isStopped = true
            consecutiveNetworkErrors = 0
            try {
                recognizer?.stopListening()
                recognizer?.cancel()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping SpeechRecognizer", e)
            }
        }
    }

    fun destroy() {
        mainHandler.post {
            isStopped = true
            consecutiveNetworkErrors = 0
            destroyInternal()
        }
    }

    private fun destroyInternal() {
        val current = recognizer ?: return
        recognizer = null
        try {
            current.cancel()
            current.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "Error destroying SpeechRecognizer", e)
        }
    }
}
