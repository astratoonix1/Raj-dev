package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.CommunicationAudioManager
import com.example.ai.GeminiAiEngine
import com.example.ai.GeneratedSpeechAudio
import com.example.ai.LiveAudioPipeline
import com.example.ai.PcmAudioPlayer
import com.example.ai.RenderBackendClient
import com.example.ai.RenderLiveAudioPipeline
import com.example.ai.SimpleHistoryTurn
import com.example.ai.VoiceRecognizerController
import com.example.data.GeminiVoiceOption
import com.example.data.RajDevProfile
import com.example.data.UserStudioPreferences
import com.example.data.VoicePreferencesRepository
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.TextPart
import com.google.firebase.ai.type.content
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "RajDevViewModel"

enum class LiveConnectionState {
    IDLE,
    CONNECTING,
    LIVE_LISTENING,
    LIVE_SPEAKING,
    MUTED
}

enum class LiveSessionMode {
    NONE,
    ASSISTANT,
    TRANSLATOR
}

data class ConversationEntry(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val text: String,
    val isStreaming: Boolean = false,
    val hasVisionTag: Boolean = false,
    val isLiveTranscript: Boolean = false
)

data class TranslationRecord(
    val id: String = UUID.randomUUID().toString(),
    val sourceLang: String,
    val targetLang: String,
    val sourceText: String,
    val translatedText: String,
    val isLiveVoice: Boolean = false
)

data class RajDevUiState(
    val liveState: LiveConnectionState = LiveConnectionState.IDLE,
    val activeLiveMode: LiveSessionMode = LiveSessionMode.NONE,
    val audioLevel: Float = 0f,
    val isCameraEnabled: Boolean = false,
    val useFrontCamera: Boolean = false,
    val isSendingText: Boolean = false,
    val liveInputCaption: String = "",
    val liveOutputCaption: String = "",
    val messages: List<ConversationEntry> = emptyList(),
    val assistantError: String? = null,

    // Voice playback (TTS) state
    val speakingMessageId: String? = null,
    val previewingVoiceId: String? = null,
    val voiceError: String? = null,

    // Translator state
    val sourceLang: String = "Auto Detect",
    val targetLang: String = "Hindi",
    val translatorInput: String = "",
    val translatedOutput: String = "",
    val isTranslating: Boolean = false,
    val translatorError: String? = null,
    val liveTranslatorSourceCaption: String = "",
    val liveTranslatorTargetCaption: String = "",
    val translationHistory: List<TranslationRecord> = emptyList(),
    val isSpeakingTranslation: Boolean = false,

    // Render + MongoDB Cloud Backend status
    val isTestingBackend: Boolean = false,
    val backendStatusMessage: String? = null,
    val backendStatusOk: Boolean = false,
    val isSyncingMongoHistory: Boolean = false
)

@OptIn(PublicPreviewAPI::class)
class RajDevViewModel(application: Application) : AndroidViewModel(application) {

    private val preferencesRepo = VoicePreferencesRepository(application.applicationContext)
    private val aiEngine = GeminiAiEngine()
    private val renderClient = RenderBackendClient()
    private val audioPlayer = PcmAudioPlayer()
    private val voiceRecognizer = VoiceRecognizerController(application.applicationContext)
    private val commAudioManager = CommunicationAudioManager(application.applicationContext)
    private val liveAudioPipeline = LiveAudioPipeline(commAudioManager)
    private val renderLivePipeline = RenderLiveAudioPipeline(renderClient, commAudioManager)

    val preferences: StateFlow<UserStudioPreferences> = preferencesRepo.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = UserStudioPreferences()
        )

    private val _uiState = MutableStateFlow(RajDevUiState())
    val uiState: StateFlow<RajDevUiState> = _uiState.asStateFlow()

    private val chatHistory = mutableListOf<Content>()
    private val simpleHistory = mutableListOf<SimpleHistoryTurn>()

    @Volatile
    private var activeLiveSession: LiveSession? = null

    @Volatile
    private var renderLiveActive: Boolean = false

    @Volatile
    private var voiceTurnFallbackActive: Boolean = false

    @Volatile
    private var currentDeviceId: String = "rajdev_default"

    @Volatile
    private var lastSyncedBackendKey: String = ""

    @Volatile
    private var lastAssistantSpokenText: String = ""

    @Volatile
    private var lastAssistantSpeechEndedMs: Long = 0L

    private var liveJob: Job? = null
    private var voiceTurnProcessingJob: Job? = null
    private var textJob: Job? = null
    private var translateJob: Job? = null
    private var ttsJob: Job? = null
    private val lastFrameSentMs = AtomicLong(0L)

    @Volatile
    private var latestCameraBitmap: Bitmap? = null

    init {
        viewModelScope.launch {
            currentDeviceId = preferencesRepo.ensureDeviceId()
        }
        viewModelScope.launch {
            preferencesRepo.preferencesFlow.collect { prefs ->
                if (prefs.deviceId.isNotBlank()) {
                    currentDeviceId = prefs.deviceId
                }
                _uiState.update {
                    it.copy(
                        sourceLang = prefs.sourceLanguage,
                        targetLang = prefs.targetLanguage
                    )
                }
                if (prefs.isRenderBackendActive) {
                    val key = "${prefs.backendUrl}|${prefs.backendAccessKey}"
                    if (key != lastSyncedBackendKey) {
                        lastSyncedBackendKey = key
                        autoConnectRenderBackend(prefs.backendUrl, prefs.backendAccessKey)
                    }
                } else {
                    lastSyncedBackendKey = ""
                }
            }
        }
        viewModelScope.launch {
            liveAudioPipeline.audioLevel.collect { level ->
                if (!renderLiveActive) {
                    _uiState.update { it.copy(audioLevel = level) }
                }
            }
        }
        viewModelScope.launch {
            renderLivePipeline.audioLevel.collect { level ->
                if (renderLiveActive) {
                    _uiState.update { it.copy(audioLevel = level) }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Render + MongoDB Backend Configuration & Sync
    // -------------------------------------------------------------------------

    private fun autoConnectRenderBackend(url: String, accessKey: String) {
        if (url.isBlank()) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTestingBackend = true,
                    backendStatusMessage = "Connecting to Koyeb server…"
                )
            }
            // Pre-warm TLS/HTTP2 & container before checking status
            renderClient.warmUpConnection(url)
            var result = renderClient.testConnection(url, accessKey)
            if (!result.ok) {
                delay(1_500L)
                result = renderClient.testConnection(url, accessKey)
            }
            _uiState.update {
                it.copy(
                    isTestingBackend = false,
                    backendStatusOk = result.ok,
                    backendStatusMessage = result.message
                )
            }
            if (result.ok) {
                syncHistoryFromMongoDb(url, accessKey)
            }
        }
    }

    fun saveAndTestBackend(enabled: Boolean, rawUrl: String, accessKey: String) {
        val normalizedUrl = VoicePreferencesRepository.normalizeBaseUrl(rawUrl)
        if (!enabled) {
            viewModelScope.launch {
                stopLiveSessionInternal()
                preferencesRepo.setBackendConfig(
                    enabled = false,
                    url = normalizedUrl,
                    accessKey = accessKey
                )
                _uiState.update {
                    it.copy(
                        isTestingBackend = false,
                        backendStatusOk = false,
                        backendStatusMessage = "Switched to Default Cloud mode."
                    )
                }
            }
            return
        }

        if (normalizedUrl.isBlank()) {
            _uiState.update {
                it.copy(
                    backendStatusOk = false,
                    backendStatusMessage = "Please enter your Koyeb Server URL (e.g. https://solar-sari-dminemraj-b234628b.cloud.mistral.run)."
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTestingBackend = true,
                    backendStatusMessage = "Connecting to Koyeb server & MongoDB…"
                )
            }
            val result = renderClient.testConnection(normalizedUrl, accessKey)
            if (result.ok) {
                stopLiveSessionInternal()
                preferencesRepo.setBackendConfig(
                    enabled = true,
                    url = normalizedUrl,
                    accessKey = accessKey
                )
                _uiState.update {
                    it.copy(
                        isTestingBackend = false,
                        backendStatusOk = true,
                        backendStatusMessage = result.message,
                        assistantError = null,
                        translatorError = null
                    )
                }
                syncHistoryFromMongoDb(normalizedUrl, accessKey)
            } else {
                _uiState.update {
                    it.copy(
                        isTestingBackend = false,
                        backendStatusOk = false,
                        backendStatusMessage = result.message
                    )
                }
            }
        }
    }

    fun syncHistoryFromMongoDb(
        overrideUrl: String? = null,
        overrideKey: String? = null
    ) {
        val prefs = preferences.value
        val url = overrideUrl ?: prefs.backendUrl
        val key = overrideKey ?: prefs.backendAccessKey
        if (url.isBlank()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingMongoHistory = true) }
            try {
                val devId = if (currentDeviceId.isBlank()) preferencesRepo.ensureDeviceId() else currentDeviceId
                val remoteMsgs = renderClient.fetchMessages(url, key, devId)
                val remoteTranslations = renderClient.fetchTranslations(url, key, devId)

                if (remoteMsgs.isNotEmpty()) {
                    chatHistory.clear()
                    simpleHistory.clear()
                    remoteMsgs.takeLast(20).forEach { msg ->
                        val role = if (msg.isUser) "user" else "model"
                        chatHistory.add(content(role) { text(msg.text) })
                        simpleHistory.add(SimpleHistoryTurn(role = role, text = msg.text))
                    }
                }

                _uiState.update { state ->
                    state.copy(
                        messages = if (remoteMsgs.isNotEmpty()) {
                            remoteMsgs.map { m ->
                                ConversationEntry(
                                    id = m.id.ifBlank { UUID.randomUUID().toString() },
                                    isUser = m.isUser,
                                    text = m.text,
                                    hasVisionTag = m.hasVisionTag,
                                    isLiveTranscript = m.isLiveTranscript
                                )
                            }
                        } else {
                            state.messages
                        },
                        translationHistory = if (remoteTranslations.isNotEmpty()) {
                            remoteTranslations.map { t ->
                                TranslationRecord(
                                    id = t.id.ifBlank { UUID.randomUUID().toString() },
                                    sourceLang = t.sourceLang,
                                    targetLang = t.targetLang,
                                    sourceText = t.sourceText,
                                    translatedText = t.translatedText,
                                    isLiveVoice = t.isLiveVoice
                                )
                            }
                        } else {
                            state.translationHistory
                        },
                        isSyncingMongoHistory = false
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "MongoDB history sync skipped: ${e.message}")
                _uiState.update { it.copy(isSyncingMongoHistory = false) }
            }
        }
    }

    private fun enhanceErrorMessage(raw: String?): String {
        val msg = raw.orEmpty()
        return if (!preferences.value.isRenderBackendActive &&
            "app check" in msg.lowercase()
        ) {
            "$msg — Connect your Render + MongoDB server in the Raj Dev tab for permanent 24/7 access."
        } else {
            msg.ifBlank { "Request failed. Please try again." }
        }
    }

    private suspend fun streamAssistantReplyRouted(
        userPrompt: String,
        image: Bitmap? = null,
        preferFastLatency: Boolean = false,
        onChunk: (accumulated: String) -> Unit
    ): String {
        val prefs = preferences.value
        return if (prefs.isRenderBackendActive) {
            renderClient.streamChat(
                baseUrl = prefs.backendUrl,
                accessKey = prefs.backendAccessKey,
                deviceId = currentDeviceId,
                history = simpleHistory.toList(),
                prompt = userPrompt,
                image = image,
                preferFast = preferFastLatency,
                onChunk = onChunk
            )
        } else {
            aiEngine.streamAssistantReply(
                history = chatHistory.toList(),
                userPrompt = userPrompt,
                image = image,
                preferFastLatency = preferFastLatency,
                onChunk = onChunk
            )
        }
    }

    /**
     * One-shot online AI helper for the Games, Tournaments & Notes Hub.
     * Reuses the active Render + MongoDB or built-in Cloud backend without modifying main chat history.
     */
    suspend fun askHubAiOneShot(prompt: String): Result<String> {
        val clean = prompt.trim()
        if (clean.isBlank()) return Result.failure(IllegalArgumentException("Prompt cannot be empty."))
        return try {
            val prefs = preferences.value
            val reply = if (prefs.isRenderBackendActive) {
                renderClient.streamChat(
                    baseUrl = prefs.backendUrl,
                    accessKey = prefs.backendAccessKey,
                    deviceId = currentDeviceId,
                    history = emptyList(),
                    prompt = clean,
                    image = null,
                    preferFast = false,
                    onChunk = {}
                )
            } else {
                aiEngine.streamAssistantReply(
                    history = emptyList(),
                    userPrompt = clean,
                    image = null,
                    preferFastLatency = false,
                    onChunk = {}
                )
            }
            if (reply.isBlank()) {
                Result.failure(IllegalStateException("AI returned an empty reply."))
            } else {
                Result.success(reply.trim())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(enhanceErrorMessage(e.localizedMessage)))
        }
    }

    private suspend fun streamTranslationRouted(
        text: String,
        sourceLang: String,
        targetLang: String,
        isLiveVoice: Boolean = false,
        onChunk: (accumulated: String) -> Unit
    ): String {
        val prefs = preferences.value
        return if (prefs.isRenderBackendActive) {
            renderClient.streamTranslation(
                baseUrl = prefs.backendUrl,
                accessKey = prefs.backendAccessKey,
                deviceId = currentDeviceId,
                text = text,
                sourceLang = sourceLang,
                targetLang = targetLang,
                isLiveVoice = isLiveVoice,
                onChunk = onChunk
            )
        } else {
            aiEngine.streamTranslation(
                text = text,
                sourceLang = sourceLang,
                targetLang = targetLang,
                onChunk = onChunk
            )
        }
    }

    private suspend fun synthesizeSpeechRouted(
        text: String,
        voice: GeminiVoiceOption
    ): GeneratedSpeechAudio {
        val prefs = preferences.value
        return if (prefs.isRenderBackendActive) {
            renderClient.synthesizeSpeech(
                baseUrl = prefs.backendUrl,
                accessKey = prefs.backendAccessKey,
                text = text,
                voice = voice
            )
        } else {
            aiEngine.synthesizeSpeech(text, voice)
        }
    }

    fun currentVoice(): GeminiVoiceOption =
        RajDevProfile.findVoice(preferences.value.selectedVoiceId)

    fun selectVoice(voice: GeminiVoiceOption) {
        viewModelScope.launch {
            preferencesRepo.setSelectedVoice(voice.id)
            // If a full-duplex WebSocket live session is active, reconnect with the new voice.
            // In turn-based fallback mode, the next spoken reply automatically uses the new voice.
            val currentMode = _uiState.value.activeLiveMode
            if (currentMode != LiveSessionMode.NONE && !voiceTurnFallbackActive) {
                stopLiveSessionInternal()
                startLiveSession(currentMode)
            }
        }
    }

    fun setAutoSpeak(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepo.setAutoSpeak(enabled)
        }
    }

    fun dismissAssistantError() {
        _uiState.update { it.copy(assistantError = null) }
    }

    fun dismissVoiceError() {
        _uiState.update { it.copy(voiceError = null) }
    }

    fun dismissTranslatorError() {
        _uiState.update { it.copy(translatorError = null) }
    }

    fun clearConversation() {
        textJob?.cancel()
        chatHistory.clear()
        simpleHistory.clear()
        _uiState.update {
            it.copy(
                messages = emptyList(),
                liveInputCaption = "",
                liveOutputCaption = "",
                assistantError = null,
                isSendingText = false
            )
        }
        val prefs = preferences.value
        if (prefs.isRenderBackendActive) {
            viewModelScope.launch {
                try {
                    renderClient.clearMessages(prefs.backendUrl, prefs.backendAccessKey, currentDeviceId)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to clear MongoDB messages: ${e.message}")
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Gemini Live Real-Time Voice & Vision (with Seamless Voice Turn Fallback)
    // -------------------------------------------------------------------------

    fun toggleAssistantLive() {
        if (_uiState.value.activeLiveMode == LiveSessionMode.ASSISTANT &&
            _uiState.value.liveState != LiveConnectionState.IDLE
        ) {
            stopLiveSession()
        } else {
            startLiveSession(LiveSessionMode.ASSISTANT)
        }
    }

    fun toggleTranslatorLive() {
        if (_uiState.value.activeLiveMode == LiveSessionMode.TRANSLATOR &&
            _uiState.value.liveState != LiveConnectionState.IDLE
        ) {
            stopLiveSession()
        } else {
            startLiveSession(LiveSessionMode.TRANSLATOR)
        }
    }

    fun toggleMuteLive() {
        val current = _uiState.value.liveState
        val mode = _uiState.value.activeLiveMode
        if (mode == LiveSessionMode.NONE) return

        if (voiceTurnFallbackActive) {
            when (current) {
                LiveConnectionState.LIVE_LISTENING, LiveConnectionState.LIVE_SPEAKING -> {
                    voiceRecognizer.stopListening()
                    audioPlayer.stop()
                    voiceTurnProcessingJob?.cancel()
                    _uiState.update { it.copy(liveState = LiveConnectionState.MUTED, audioLevel = 0f) }
                }
                LiveConnectionState.MUTED -> {
                    _uiState.update { it.copy(liveState = LiveConnectionState.LIVE_LISTENING) }
                    listenForNextVoiceTurn(mode)
                }
                else -> Unit
            }
            return
        }

        when (current) {
            LiveConnectionState.LIVE_LISTENING, LiveConnectionState.LIVE_SPEAKING -> {
                if (renderLiveActive) renderLivePipeline.setMuted(true) else liveAudioPipeline.setMuted(true)
                _uiState.update { it.copy(liveState = LiveConnectionState.MUTED, audioLevel = 0f) }
            }
            LiveConnectionState.MUTED -> {
                if (renderLiveActive) renderLivePipeline.setMuted(false) else liveAudioPipeline.setMuted(false)
                _uiState.update { it.copy(liveState = LiveConnectionState.LIVE_LISTENING) }
            }
            else -> Unit
        }
    }

    /**
     * Immediately interrupts the AI while it is speaking, silences playback,
     * and opens the microphone so Raj Dev can speak right away without echo.
     */
    fun interruptModelAndListen() {
        val mode = _uiState.value.activeLiveMode
        if (mode == LiveSessionMode.NONE) return

        if (voiceTurnFallbackActive) {
            voiceTurnProcessingJob?.cancel()
            audioPlayer.stop()
            _uiState.update { state ->
                state.copy(
                    liveState = LiveConnectionState.LIVE_LISTENING,
                    liveOutputCaption = ""
                )
            }
            listenForNextVoiceTurn(mode)
            return
        }

        if (renderLiveActive) {
            renderLivePipeline.setMuted(false)
            renderLivePipeline.interruptAndListenNow()
            _uiState.update { it.copy(liveState = LiveConnectionState.LIVE_LISTENING) }
            return
        }

        if (activeLiveSession != null) {
            liveAudioPipeline.setMuted(false)
            liveAudioPipeline.interruptAndListenNow()
            _uiState.update { it.copy(liveState = LiveConnectionState.LIVE_LISTENING) }
        }
    }

    private fun startLiveSession(mode: LiveSessionMode) {
        stopAudioPlayback()
        liveJob?.cancel()
        voiceTurnProcessingJob?.cancel()
        liveJob = viewModelScope.launch {
            stopLiveSessionInternal()
            val voice = currentVoice()
            val instruction = when (mode) {
                LiveSessionMode.ASSISTANT -> RajDevProfile.ASSISTANT_SYSTEM_INSTRUCTION
                LiveSessionMode.TRANSLATOR -> RajDevProfile.buildLiveTranslatorInstruction(
                    _uiState.value.sourceLang,
                    _uiState.value.targetLang
                )
                LiveSessionMode.NONE -> return@launch
            }

            _uiState.update {
                it.copy(
                    liveState = LiveConnectionState.CONNECTING,
                    activeLiveMode = mode,
                    assistantError = if (mode == LiveSessionMode.ASSISTANT) null else it.assistantError,
                    translatorError = if (mode == LiveSessionMode.TRANSLATOR) null else it.translatorError,
                    liveInputCaption = "",
                    liveOutputCaption = "",
                    liveTranslatorSourceCaption = "",
                    liveTranslatorTargetCaption = ""
                )
            }

            val prefs = preferences.value
            if (prefs.isRenderBackendActive) {
                try {
                    commAudioManager.enterCommunicationMode()
                    renderLiveActive = true
                    voiceTurnFallbackActive = false
                    renderLivePipeline.run(
                        baseUrl = prefs.backendUrl,
                        accessKey = prefs.backendAccessKey,
                        deviceId = currentDeviceId,
                        mode = if (mode == LiveSessionMode.TRANSLATOR) "translator" else "assistant",
                        voice = voice,
                        sourceLang = _uiState.value.sourceLang,
                        targetLang = _uiState.value.targetLang,
                        onConnected = {
                            _uiState.update { it.copy(liveState = LiveConnectionState.LIVE_LISTENING) }
                        },
                        callbacks = createLiveAudioCallbacks(mode)
                    )
                    if (renderLiveActive && _uiState.value.activeLiveMode == mode) {
                        switchToVoiceTurnFallback(mode)
                    }
                } catch (e: CancellationException) {
                    if (e is TimeoutCancellationException) {
                        Log.w(TAG, "Render Live WebSocket timed out; activating continuous voice mode", e)
                        switchToVoiceTurnFallback(mode)
                    } else {
                        throw e
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Render Live WebSocket error: ${e.message}", e)
                    val msg = e.localizedMessage.orEmpty()
                    if ("401" in msg || "unauthorized" in msg.lowercase() || "gemini_api_key" in msg.lowercase()) {
                        setLiveError(mode, msg)
                        stopLiveSessionInternal()
                    } else {
                        switchToVoiceTurnFallback(mode)
                    }
                }
                return@launch
            }

            try {
                commAudioManager.enterCommunicationMode()
                val session = aiEngine.connectLiveSession(voice, instruction)
                activeLiveSession = session
                renderLiveActive = false
                voiceTurnFallbackActive = false
                _uiState.update { it.copy(liveState = LiveConnectionState.LIVE_LISTENING) }
                startAudioLoopOnSession(session, mode)
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    Log.w(TAG, "Live WebSocket timed out; activating continuous voice mode", e)
                    switchToVoiceTurnFallback(mode)
                } else {
                    throw e
                }
            } catch (e: Exception) {
                Log.w(TAG, "Live WebSocket closed or unavailable: ${e.message}", e)
                if (aiEngine.isLiveChannelClosedError(e)) {
                    switchToVoiceTurnFallback(mode)
                } else {
                    val msg = enhanceErrorMessage(e.localizedMessage ?: "Failed to start Raj Dev Live session.")
                    setLiveError(mode, msg)
                    stopLiveSessionInternal()
                }
            }
        }
    }

    private fun createLiveAudioCallbacks(mode: LiveSessionMode) = object : LiveAudioPipeline.Callbacks {
        override fun onInputTranscript(text: String) {
            handleLiveInputTranscript(mode, text)
        }

        override fun onOutputTranscript(text: String) {
            handleLiveOutputTranscript(mode, text)
        }

        override fun onModelSpeakingChanged(speaking: Boolean) {
            _uiState.update { state ->
                if (state.liveState == LiveConnectionState.MUTED ||
                    state.liveState == LiveConnectionState.IDLE
                ) {
                    state
                } else {
                    state.copy(
                        liveState = if (speaking) {
                            LiveConnectionState.LIVE_SPEAKING
                        } else {
                            LiveConnectionState.LIVE_LISTENING
                        }
                    )
                }
            }
        }

        override fun onTurnComplete() {
            commitLiveTurnTranscripts(mode)
        }

        override fun onModelInterrupted() {
            commitLiveTurnTranscripts(mode)
        }

        override fun onSessionClosing() {
            viewModelScope.launch {
                if (_uiState.value.activeLiveMode == mode) {
                    switchToVoiceTurnFallback(mode)
                }
            }
        }
    }

    private suspend fun startAudioLoopOnSession(session: LiveSession, mode: LiveSessionMode) {
        try {
            liveAudioPipeline.run(
                session = session,
                callbacks = createLiveAudioCallbacks(mode)
            )
            // If receive loop finished cleanly without user ending the session, fall back smoothly
            if (activeLiveSession === session && _uiState.value.activeLiveMode == mode) {
                switchToVoiceTurnFallback(mode)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Active Live audio stream dropped: ${e.message}", e)
            if (aiEngine.isLiveChannelClosedError(e)) {
                switchToVoiceTurnFallback(mode)
            } else {
                throw e
            }
        }
    }

    private fun switchToVoiceTurnFallback(mode: LiveSessionMode) {
        renderLiveActive = false
        renderLivePipeline.stop()
        liveAudioPipeline.stop()
        val oldSession = activeLiveSession
        activeLiveSession = null
        if (oldSession != null) {
            try {
                oldSession.stopReceiving()
            } catch (_: Exception) {
            }
        }
        voiceTurnFallbackActive = true
        _uiState.update {
            it.copy(
                activeLiveMode = mode,
                liveState = LiveConnectionState.LIVE_LISTENING,
                audioLevel = 0f,
                assistantError = if (mode == LiveSessionMode.ASSISTANT) null else it.assistantError,
                translatorError = if (mode == LiveSessionMode.TRANSLATOR) null else it.translatorError
            )
        }
        listenForNextVoiceTurn(mode)
    }

    private fun languageTagForMode(mode: LiveSessionMode): String {
        if (mode == LiveSessionMode.ASSISTANT) return "en-IN"
        return when (_uiState.value.sourceLang) {
            "Hindi" -> "hi-IN"
            "Bengali" -> "bn-IN"
            "Assamese" -> "as-IN"
            "Spanish" -> "es-ES"
            "French" -> "fr-FR"
            "Japanese" -> "ja-JP"
            else -> "en-IN"
        }
    }

    private fun listenForNextVoiceTurn(mode: LiveSessionMode) {
        if (!voiceTurnFallbackActive ||
            _uiState.value.activeLiveMode != mode ||
            _uiState.value.liveState == LiveConnectionState.MUTED ||
            _uiState.value.liveState == LiveConnectionState.IDLE
        ) {
            return
        }

        _uiState.update { it.copy(liveState = LiveConnectionState.LIVE_LISTENING) }

        voiceRecognizer.startListening(
            languageTag = languageTagForMode(mode),
            onPartial = { partial ->
                if (!voiceTurnFallbackActive) return@startListening
                _uiState.update { state ->
                    if (mode == LiveSessionMode.ASSISTANT) {
                        state.copy(liveInputCaption = partial)
                    } else {
                        state.copy(liveTranslatorSourceCaption = partial)
                    }
                }
            },
            onFinal = { spokenText ->
                if (!voiceTurnFallbackActive) return@startListening
                processVoiceTurnUtterance(mode, spokenText)
            },
            onNoMatchOrTimeout = {
                if (!voiceTurnFallbackActive) return@startListening
                viewModelScope.launch {
                    delay(350L)
                    if (voiceTurnFallbackActive &&
                        _uiState.value.activeLiveMode == mode &&
                        _uiState.value.liveState == LiveConnectionState.LIVE_LISTENING
                    ) {
                        listenForNextVoiceTurn(mode)
                    }
                }
            },
            onError = { errMsg ->
                Log.e(TAG, "Voice recognizer error: $errMsg")
                setLiveError(mode, errMsg)
                stopLiveSession()
            }
        )
    }

    private fun isLikelyEcho(spoken: String): Boolean {
        val elapsed = System.currentTimeMillis() - lastAssistantSpeechEndedMs
        if (elapsed > 2_000L || lastAssistantSpokenText.isBlank()) return false
        val normSpoken = spoken.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").trim()
        val normLast = lastAssistantSpokenText.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").trim()
        if (normSpoken.length < 4 || normLast.isBlank()) return false
        val spokenWords = normSpoken.split(Regex("\\s+")).filter { it.length > 2 }
        // Never discard short natural replies like "hello", "haan", "yes", "ok", "raj", "kya"
        if (spokenWords.size < 2 && normSpoken.length < 14) return false
        if (normSpoken.length >= 14 && normLast.contains(normSpoken)) return true
        val lastWordSet = normLast.split(Regex("\\s+")).filter { it.length > 2 }.toSet()
        if (spokenWords.isEmpty()) return false
        val overlap = spokenWords.count { it in lastWordSet }.toFloat() / spokenWords.size.toFloat()
        return overlap >= 0.8f
    }

    private fun processVoiceTurnUtterance(mode: LiveSessionMode, spokenText: String) {
        if (isLikelyEcho(spokenText)) {
            Log.d(TAG, "Ignoring echo transcript: $spokenText")
            listenForNextVoiceTurn(mode)
            return
        }
        voiceTurnProcessingJob?.cancel()
        voiceTurnProcessingJob = viewModelScope.launch {
            val voice = currentVoice()
            if (mode == LiveSessionMode.ASSISTANT) {
                val frame = if (_uiState.value.isCameraEnabled) latestCameraBitmap else null
                val userEntry = ConversationEntry(
                    isUser = true,
                    text = spokenText,
                    hasVisionTag = frame != null,
                    isLiveTranscript = true
                )
                val replyId = UUID.randomUUID().toString()
                val placeholder = ConversationEntry(
                    id = replyId,
                    isUser = false,
                    text = "",
                    isStreaming = true,
                    isLiveTranscript = true
                )

                _uiState.update {
                    it.copy(
                        liveInputCaption = "",
                        liveOutputCaption = "",
                        messages = it.messages + userEntry + placeholder,
                        liveState = LiveConnectionState.LIVE_SPEAKING,
                        assistantError = null
                    )
                }

                try {
                    val reply = streamAssistantReplyRouted(
                        userPrompt = spokenText,
                        image = frame,
                        preferFastLatency = true,
                        onChunk = { accumulated ->
                            _uiState.update { state ->
                                state.copy(
                                    liveOutputCaption = accumulated,
                                    messages = state.messages.map { msg ->
                                        if (msg.id == replyId) msg.copy(text = accumulated, isStreaming = true) else msg
                                    }
                                )
                            }
                        }
                    )

                    if (reply.isNotBlank()) {
                        chatHistory.add(content("user") { text(spokenText) })
                        chatHistory.add(content("model") { text(reply) })
                        simpleHistory.add(SimpleHistoryTurn("user", spokenText))
                        simpleHistory.add(SimpleHistoryTurn("model", reply))
                        while (chatHistory.size > 20) chatHistory.removeAt(0)
                        while (simpleHistory.size > 20) simpleHistory.removeAt(0)

                        _uiState.update { state ->
                            state.copy(
                                liveOutputCaption = "",
                                messages = state.messages.map { msg ->
                                    if (msg.id == replyId) msg.copy(text = reply, isStreaming = false) else msg
                                }
                            )
                        }

                        lastAssistantSpokenText = reply
                        try {
                            val audio = synthesizeSpeechRouted(reply, voice)
                            if (voiceTurnFallbackActive && _uiState.value.activeLiveMode == mode) {
                                audioPlayer.play(audio.bytes, audio.mimeType)
                                lastAssistantSpeechEndedMs = System.currentTimeMillis()
                            }
                        } catch (ttsErr: CancellationException) {
                            throw ttsErr
                        } catch (ttsErr: Exception) {
                            Log.w(TAG, "TTS playback failed in voice loop: ${ttsErr.message}", ttsErr)
                        }
                    } else {
                        _uiState.update { state ->
                            state.copy(messages = state.messages.filterNot { it.id == replyId })
                        }
                    }

                    if (voiceTurnFallbackActive &&
                        _uiState.value.activeLiveMode == mode &&
                        _uiState.value.liveState != LiveConnectionState.MUTED
                    ) {
                        listenForNextVoiceTurn(mode)
                    }
                } catch (e: TimeoutCancellationException) {
                    Log.e(TAG, "Voice turn timed out", e)
                    _uiState.update { state ->
                        state.copy(
                            messages = state.messages.filterNot { it.id == replyId && it.text.isBlank() },
                            assistantError = "Response timed out. Please speak again."
                        )
                    }
                    if (voiceTurnFallbackActive && _uiState.value.activeLiveMode == mode) {
                        listenForNextVoiceTurn(mode)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Voice turn AI call failed", e)
                    val msg = e.localizedMessage.orEmpty()
                    val isAuthError = "401" in msg || "unauthorized" in msg.lowercase()
                    _uiState.update { state ->
                        state.copy(
                            messages = state.messages.filterNot { it.id == replyId && it.text.isBlank() },
                            assistantError = enhanceErrorMessage(msg.ifBlank { "Failed to reach Raj Dev AI." })
                        )
                    }
                    if (isAuthError) {
                        stopLiveSessionInternal()
                    } else if (voiceTurnFallbackActive &&
                        _uiState.value.activeLiveMode == mode &&
                        _uiState.value.liveState != LiveConnectionState.MUTED
                    ) {
                        delay(450L)
                        listenForNextVoiceTurn(mode)
                    }
                }
            } else if (mode == LiveSessionMode.TRANSLATOR) {
                val sourceLang = _uiState.value.sourceLang
                val targetLang = _uiState.value.targetLang
                _uiState.update {
                    it.copy(
                        liveTranslatorSourceCaption = spokenText,
                        liveTranslatorTargetCaption = "",
                        liveState = LiveConnectionState.LIVE_SPEAKING,
                        translatorError = null
                    )
                }

                try {
                    val translated = streamTranslationRouted(
                        text = spokenText,
                        sourceLang = sourceLang,
                        targetLang = targetLang,
                        isLiveVoice = true,
                        onChunk = { accumulated ->
                            _uiState.update { it.copy(liveTranslatorTargetCaption = accumulated) }
                        }
                    )

                    if (translated.isNotBlank()) {
                        val record = TranslationRecord(
                            sourceLang = sourceLang,
                            targetLang = targetLang,
                            sourceText = spokenText,
                            translatedText = translated.trim(),
                            isLiveVoice = true
                        )
                        _uiState.update { state ->
                            state.copy(
                                liveTranslatorTargetCaption = translated.trim(),
                                translationHistory = (listOf(record) + state.translationHistory).take(30)
                            )
                        }

                        lastAssistantSpokenText = translated.trim()
                        try {
                            val audio = synthesizeSpeechRouted(translated.trim(), voice)
                            if (voiceTurnFallbackActive && _uiState.value.activeLiveMode == mode) {
                                audioPlayer.play(audio.bytes, audio.mimeType)
                                lastAssistantSpeechEndedMs = System.currentTimeMillis()
                            }
                        } catch (ttsErr: CancellationException) {
                            throw ttsErr
                        } catch (ttsErr: Exception) {
                            Log.w(TAG, "Translator TTS failed: ${ttsErr.message}", ttsErr)
                        }
                    }

                    if (voiceTurnFallbackActive &&
                        _uiState.value.activeLiveMode == mode &&
                        _uiState.value.liveState != LiveConnectionState.MUTED
                    ) {
                        listenForNextVoiceTurn(mode)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Voice translation failed", e)
                    setLiveError(mode, enhanceErrorMessage(e.localizedMessage ?: "Voice translation failed."))
                    stopLiveSessionInternal()
                }
            }
        }
    }

    private fun handleLiveInputTranscript(mode: LiveSessionMode, chunk: String) {
        if (mode == LiveSessionMode.ASSISTANT) {
            _uiState.update { state ->
                val updatedMessages = if (state.liveOutputCaption.isNotBlank()) {
                    state.messages + ConversationEntry(
                        isUser = false,
                        text = state.liveOutputCaption.trim(),
                        isLiveTranscript = true
                    )
                } else {
                    state.messages
                }
                val combinedInput = appendTranscriptChunk(state.liveInputCaption, chunk)
                state.copy(
                    liveState = if (state.liveState == LiveConnectionState.MUTED) state.liveState else LiveConnectionState.LIVE_LISTENING,
                    messages = updatedMessages,
                    liveInputCaption = combinedInput,
                    liveOutputCaption = ""
                )
            }
        } else if (mode == LiveSessionMode.TRANSLATOR) {
            _uiState.update { state ->
                val updatedHistory = if (state.liveTranslatorTargetCaption.isNotBlank() &&
                    state.liveTranslatorSourceCaption.isNotBlank()
                ) {
                    listOf(
                        TranslationRecord(
                            sourceLang = state.sourceLang,
                            targetLang = state.targetLang,
                            sourceText = state.liveTranslatorSourceCaption.trim(),
                            translatedText = state.liveTranslatorTargetCaption.trim(),
                            isLiveVoice = true
                        )
                    ) + state.translationHistory
                } else {
                    state.translationHistory
                }
                val nextSource = if (state.liveTranslatorTargetCaption.isNotBlank()) {
                    chunk.trim()
                } else {
                    appendTranscriptChunk(state.liveTranslatorSourceCaption, chunk)
                }
                state.copy(
                    liveState = if (state.liveState == LiveConnectionState.MUTED) state.liveState else LiveConnectionState.LIVE_LISTENING,
                    liveTranslatorSourceCaption = nextSource,
                    liveTranslatorTargetCaption = if (state.liveTranslatorTargetCaption.isNotBlank()) "" else state.liveTranslatorTargetCaption,
                    translationHistory = updatedHistory.take(30)
                )
            }
        }
    }

    private fun handleLiveOutputTranscript(mode: LiveSessionMode, chunk: String) {
        if (mode == LiveSessionMode.ASSISTANT) {
            _uiState.update { state ->
                val updatedMessages = if (state.liveInputCaption.isNotBlank()) {
                    state.messages + ConversationEntry(
                        isUser = true,
                        text = state.liveInputCaption.trim(),
                        isLiveTranscript = true
                    )
                } else {
                    state.messages
                }
                val combinedOutput = appendTranscriptChunk(state.liveOutputCaption, chunk)
                state.copy(
                    liveState = if (state.liveState == LiveConnectionState.MUTED) state.liveState else LiveConnectionState.LIVE_SPEAKING,
                    messages = updatedMessages,
                    liveInputCaption = "",
                    liveOutputCaption = combinedOutput
                )
            }
        } else if (mode == LiveSessionMode.TRANSLATOR) {
            _uiState.update { state ->
                val combinedTarget = appendTranscriptChunk(state.liveTranslatorTargetCaption, chunk)
                state.copy(
                    liveState = if (state.liveState == LiveConnectionState.MUTED) state.liveState else LiveConnectionState.LIVE_SPEAKING,
                    liveTranslatorTargetCaption = combinedTarget
                )
            }
        }
    }

    private fun commitLiveTurnTranscripts(mode: LiveSessionMode) {
        _uiState.update { state ->
            if (mode == LiveSessionMode.ASSISTANT) {
                var msgs = state.messages
                if (state.liveInputCaption.isNotBlank()) {
                    msgs = msgs + ConversationEntry(
                        isUser = true,
                        text = state.liveInputCaption.trim(),
                        isLiveTranscript = true
                    )
                }
                if (state.liveOutputCaption.isNotBlank()) {
                    msgs = msgs + ConversationEntry(
                        isUser = false,
                        text = state.liveOutputCaption.trim(),
                        isLiveTranscript = true
                    )
                }
                state.copy(
                    messages = msgs,
                    liveInputCaption = "",
                    liveOutputCaption = ""
                )
            } else if (mode == LiveSessionMode.TRANSLATOR) {
                var history = state.translationHistory
                if (state.liveTranslatorSourceCaption.isNotBlank() &&
                    state.liveTranslatorTargetCaption.isNotBlank()
                ) {
                    val alreadyAdded = history.firstOrNull()?.sourceText == state.liveTranslatorSourceCaption.trim() &&
                        history.firstOrNull()?.translatedText == state.liveTranslatorTargetCaption.trim()
                    if (!alreadyAdded) {
                        history = listOf(
                            TranslationRecord(
                                sourceLang = state.sourceLang,
                                targetLang = state.targetLang,
                                sourceText = state.liveTranslatorSourceCaption.trim(),
                                translatedText = state.liveTranslatorTargetCaption.trim(),
                                isLiveVoice = true
                            )
                        ) + history
                    }
                }
                state.copy(translationHistory = history.take(30))
            } else {
                state
            }
        }
    }

    private fun appendTranscriptChunk(existing: String, delta: String): String {
        val cleanDelta = delta.trim()
        if (existing.isBlank()) return cleanDelta
        if (cleanDelta.isBlank()) return existing
        return if (cleanDelta.startsWith(existing)) {
            cleanDelta
        } else {
            val separator = if (existing.endsWith(" ") || cleanDelta.firstOrNull() in listOf('.', ',', '!', '?', '।')) "" else " "
            existing + separator + cleanDelta
        }
    }

    fun stopLiveSession() {
        liveJob?.cancel()
        voiceTurnProcessingJob?.cancel()
        viewModelScope.launch {
            stopLiveSessionInternal()
        }
    }

    private suspend fun stopLiveSessionInternal() {
        voiceTurnFallbackActive = false
        renderLiveActive = false
        renderLivePipeline.stop()
        liveAudioPipeline.stop()
        voiceRecognizer.stopListening()
        audioPlayer.stop()
        commAudioManager.exitCommunicationMode()

        val session = activeLiveSession
        activeLiveSession = null
        if (session != null) {
            try {
                session.stopReceiving()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping live receiving", e)
            }
            try {
                session.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing live session", e)
            }
        }

        _uiState.update { state ->
            var msgs = state.messages
            if (state.liveInputCaption.isNotBlank()) {
                msgs = msgs + ConversationEntry(isUser = true, text = state.liveInputCaption.trim(), isLiveTranscript = true)
            }
            if (state.liveOutputCaption.isNotBlank()) {
                msgs = msgs + ConversationEntry(isUser = false, text = state.liveOutputCaption.trim(), isLiveTranscript = true)
            }
            var history = state.translationHistory
            if (state.liveTranslatorSourceCaption.isNotBlank() && state.liveTranslatorTargetCaption.isNotBlank()) {
                val alreadyAdded = history.firstOrNull()?.sourceText == state.liveTranslatorSourceCaption.trim()
                if (!alreadyAdded) {
                    history = listOf(
                        TranslationRecord(
                            sourceLang = state.sourceLang,
                            targetLang = state.targetLang,
                            sourceText = state.liveTranslatorSourceCaption.trim(),
                            translatedText = state.liveTranslatorTargetCaption.trim(),
                            isLiveVoice = true
                        )
                    ) + history
                }
            }
            state.copy(
                liveState = LiveConnectionState.IDLE,
                activeLiveMode = LiveSessionMode.NONE,
                messages = msgs,
                liveInputCaption = "",
                liveOutputCaption = "",
                liveTranslatorSourceCaption = "",
                liveTranslatorTargetCaption = "",
                translationHistory = history.take(30)
            )
        }
    }

    private fun setLiveError(mode: LiveSessionMode, message: String) {
        _uiState.update { state ->
            when (mode) {
                LiveSessionMode.ASSISTANT -> state.copy(assistantError = message)
                LiveSessionMode.TRANSLATOR -> state.copy(translatorError = message)
                LiveSessionMode.NONE -> state
            }
        }
    }

    // -------------------------------------------------------------------------
    // Camera Vision
    // -------------------------------------------------------------------------

    fun setCameraEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isCameraEnabled = enabled) }
        if (!enabled) {
            latestCameraBitmap = null
        }
    }

    fun toggleCameraLens() {
        _uiState.update { it.copy(useFrontCamera = !it.useFrontCamera) }
    }

    fun onCameraFrameCaptured(bitmap: Bitmap, jpegBytes: ByteArray) {
        latestCameraBitmap = bitmap
        if (_uiState.value.activeLiveMode != LiveSessionMode.ASSISTANT) return
        if (_uiState.value.liveState == LiveConnectionState.IDLE ||
            _uiState.value.liveState == LiveConnectionState.CONNECTING
        ) return

        val now = System.currentTimeMillis()
        val prev = lastFrameSentMs.get()
        if (now - prev >= 1_200L && lastFrameSentMs.compareAndSet(prev, now)) {
            if (renderLiveActive && renderLivePipeline.isActive()) {
                renderLivePipeline.sendCameraFrame(jpegBytes)
                return
            }
            val session = activeLiveSession ?: return
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    aiEngine.sendLiveCameraFrame(session, jpegBytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Skipping live video frame: ${e.message}")
                }
            }
        }
    }

    fun snapAndAnalyzeCamera(customPrompt: String? = null) {
        val frame = latestCameraBitmap
        if (frame == null) {
            _uiState.update {
                it.copy(assistantError = "Camera frame is still warming up. Please try again in a second.")
            }
            return
        }
        val prompt = customPrompt?.takeIf { it.isNotBlank() }
            ?: "Describe what you see right now in natural Hinglish/English. If there is text or code, read or explain it."
        sendAssistantPrompt(prompt = prompt, attachedImage = frame)
    }

    // -------------------------------------------------------------------------
    // Multimodal Text & Vision Chat
    // -------------------------------------------------------------------------

    fun sendAssistantPrompt(prompt: String, attachedImage: Bitmap? = null) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return

        if (attachedImage == null &&
            _uiState.value.activeLiveMode == LiveSessionMode.ASSISTANT &&
            _uiState.value.liveState != LiveConnectionState.IDLE
        ) {
            if (renderLiveActive && renderLivePipeline.isActive()) {
                val sentOverWs = renderLivePipeline.sendText(trimmed)
                if (sentOverWs) {
                    _uiState.update {
                        it.copy(
                            messages = it.messages + ConversationEntry(isUser = true, text = trimmed),
                            assistantError = null
                        )
                    }
                    return
                }
                Log.w(TAG, "Live WebSocket sendText returned false; falling through to fast SSE reply.")
            }
            val liveSession = activeLiveSession
            if (liveSession != null) {
                _uiState.update {
                    it.copy(
                        messages = it.messages + ConversationEntry(isUser = true, text = trimmed),
                        assistantError = null
                    )
                }
                viewModelScope.launch {
                    try {
                        aiEngine.sendLiveText(liveSession, trimmed)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to send text into live session", e)
                        _uiState.update {
                            it.copy(assistantError = enhanceErrorMessage(e.localizedMessage ?: "Could not send message to live session."))
                        }
                    }
                }
                return
            }
        }

        textJob?.cancel()
        val userEntry = ConversationEntry(
            isUser = true,
            text = trimmed,
            hasVisionTag = attachedImage != null
        )
        val modelMessageId = UUID.randomUUID().toString()
        val placeholderEntry = ConversationEntry(
            id = modelMessageId,
            isUser = false,
            text = "",
            isStreaming = true
        )

        _uiState.update {
            it.copy(
                messages = it.messages + userEntry + placeholderEntry,
                isSendingText = true,
                assistantError = null
            )
        }

        textJob = viewModelScope.launch {
            try {
                val reply = streamAssistantReplyRouted(
                    userPrompt = trimmed,
                    image = attachedImage,
                    preferFastLatency = attachedImage == null && trimmed.length <= 240,
                    onChunk = { accumulated ->
                        _uiState.update { state ->
                            state.copy(
                                messages = state.messages.map { msg ->
                                    if (msg.id == modelMessageId) {
                                        msg.copy(text = accumulated, isStreaming = true)
                                    } else msg
                                }
                            )
                        }
                    }
                )

                if (reply.isNotBlank()) {
                    chatHistory.add(content("user") { text(trimmed) })
                    chatHistory.add(content("model") { text(reply) })
                    simpleHistory.add(SimpleHistoryTurn("user", trimmed))
                    simpleHistory.add(SimpleHistoryTurn("model", reply))
                    while (chatHistory.size > 20) {
                        chatHistory.removeAt(0)
                    }
                    while (simpleHistory.size > 20) {
                        simpleHistory.removeAt(0)
                    }
                    _uiState.update { state ->
                        state.copy(
                            messages = state.messages.map { msg ->
                                if (msg.id == modelMessageId) {
                                    msg.copy(text = reply, isStreaming = false)
                                } else msg
                            },
                            isSendingText = false
                        )
                    }
                    if (preferences.value.autoSpeakReplies) {
                        speakMessage(modelMessageId, reply)
                    }
                } else {
                    _uiState.update { state ->
                        state.copy(
                            messages = state.messages.filterNot { it.id == modelMessageId },
                            isSendingText = false,
                            assistantError = "Model returned an empty response."
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Assistant response timed out", e)
                _uiState.update { state ->
                    state.copy(
                        messages = state.messages.filterNot { it.id == modelMessageId && it.text.isBlank() },
                        isSendingText = false,
                        assistantError = "Response timed out. Please try again."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Assistant generation failed", e)
                _uiState.update { state ->
                    state.copy(
                        messages = state.messages.filterNot { it.id == modelMessageId && it.text.isBlank() },
                        isSendingText = false,
                        assistantError = enhanceErrorMessage(e.localizedMessage ?: "Failed to get response from Raj Dev AI.")
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Native Neural TTS (Voice Preview, Read Message, Speak Translation)
    // -------------------------------------------------------------------------

    fun previewVoice(voice: GeminiVoiceOption) {
        if (_uiState.value.previewingVoiceId == voice.id) {
            stopAudioPlayback()
            return
        }
        stopAudioPlayback()
        ttsJob = viewModelScope.launch {
            _uiState.update { it.copy(previewingVoiceId = voice.id, voiceError = null) }
            try {
                val audio = synthesizeSpeechRouted(voice.previewLine, voice)
                audioPlayer.play(audio.bytes, audio.mimeType)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Voice preview timed out", e)
                _uiState.update { it.copy(voiceError = "Voice preview timed out. Please try again.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Voice preview failed", e)
                _uiState.update { it.copy(voiceError = enhanceErrorMessage(e.localizedMessage ?: "Voice preview failed.")) }
            } finally {
                _uiState.update {
                    if (it.previewingVoiceId == voice.id) it.copy(previewingVoiceId = null) else it
                }
            }
        }
    }

    fun speakMessage(messageId: String, text: String) {
        if (_uiState.value.speakingMessageId == messageId) {
            stopAudioPlayback()
            return
        }
        stopAudioPlayback()
        val voice = currentVoice()
        ttsJob = viewModelScope.launch {
            _uiState.update { it.copy(speakingMessageId = messageId, voiceError = null) }
            try {
                val audio = synthesizeSpeechRouted(text, voice)
                audioPlayer.play(audio.bytes, audio.mimeType)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Speech synthesis timed out", e)
                _uiState.update { it.copy(assistantError = "Voice playback timed out.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Speech synthesis failed", e)
                _uiState.update { it.copy(assistantError = enhanceErrorMessage(e.localizedMessage ?: "Voice playback failed.")) }
            } finally {
                _uiState.update {
                    if (it.speakingMessageId == messageId) it.copy(speakingMessageId = null) else it
                }
            }
        }
    }

    fun speakTranslation(text: String) {
        if (text.isBlank()) return
        if (_uiState.value.isSpeakingTranslation) {
            stopAudioPlayback()
            return
        }
        stopAudioPlayback()
        val voice = currentVoice()
        ttsJob = viewModelScope.launch {
            _uiState.update { it.copy(isSpeakingTranslation = true, translatorError = null) }
            try {
                val audio = synthesizeSpeechRouted(text, voice)
                audioPlayer.play(audio.bytes, audio.mimeType)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Translation speech timed out", e)
                _uiState.update { it.copy(translatorError = "Audio playback timed out.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Translation speech failed", e)
                _uiState.update { it.copy(translatorError = enhanceErrorMessage(e.localizedMessage ?: "Audio playback failed.")) }
            } finally {
                _uiState.update { it.copy(isSpeakingTranslation = false) }
            }
        }
    }

    fun stopAudioPlayback() {
        ttsJob?.cancel()
        audioPlayer.stop()
        _uiState.update {
            it.copy(
                speakingMessageId = null,
                previewingVoiceId = null,
                isSpeakingTranslation = false
            )
        }
    }

    // -------------------------------------------------------------------------
    // Live Translation Studio
    // -------------------------------------------------------------------------

    fun updateTranslatorInput(text: String) {
        _uiState.update { it.copy(translatorInput = text) }
    }

    fun setSourceLanguage(lang: String) {
        val currentTarget = _uiState.value.targetLang
        _uiState.update { it.copy(sourceLang = lang) }
        viewModelScope.launch {
            preferencesRepo.setTranslationLanguages(lang, currentTarget)
            if (_uiState.value.activeLiveMode == LiveSessionMode.TRANSLATOR && !voiceTurnFallbackActive) {
                stopLiveSessionInternal()
                startLiveSession(LiveSessionMode.TRANSLATOR)
            }
        }
    }

    fun setTargetLanguage(lang: String) {
        val currentSource = _uiState.value.sourceLang
        _uiState.update { it.copy(targetLang = lang) }
        viewModelScope.launch {
            preferencesRepo.setTranslationLanguages(currentSource, lang)
            if (_uiState.value.activeLiveMode == LiveSessionMode.TRANSLATOR && !voiceTurnFallbackActive) {
                stopLiveSessionInternal()
                startLiveSession(LiveSessionMode.TRANSLATOR)
            }
        }
    }

    fun swapTranslationLanguages() {
        val currentSource = _uiState.value.sourceLang
        val currentTarget = _uiState.value.targetLang
        val nextSource = currentTarget
        val nextTarget = if (currentSource == "Auto Detect") {
            if (currentTarget == "English") "Hindi" else "English"
        } else {
            currentSource
        }
        _uiState.update {
            it.copy(
                sourceLang = nextSource,
                targetLang = nextTarget,
                translatorInput = it.translatedOutput.ifBlank { it.translatorInput },
                translatedOutput = ""
            )
        }
        viewModelScope.launch {
            preferencesRepo.setTranslationLanguages(nextSource, nextTarget)
            if (_uiState.value.activeLiveMode == LiveSessionMode.TRANSLATOR && !voiceTurnFallbackActive) {
                stopLiveSessionInternal()
                startLiveSession(LiveSessionMode.TRANSLATOR)
            }
        }
    }

    fun translateCurrentText() {
        val input = _uiState.value.translatorInput.trim()
        if (input.isEmpty()) return

        val source = _uiState.value.sourceLang
        val target = _uiState.value.targetLang
        translateJob?.cancel()
        translateJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTranslating = true,
                    translatedOutput = "",
                    translatorError = null
                )
            }
            try {
                val result = streamTranslationRouted(
                    text = input,
                    sourceLang = source,
                    targetLang = target,
                    isLiveVoice = false,
                    onChunk = { accumulated ->
                        _uiState.update { it.copy(translatedOutput = accumulated) }
                    }
                )
                if (result.isNotBlank()) {
                    _uiState.update { state ->
                        val record = TranslationRecord(
                            sourceLang = source,
                            targetLang = target,
                            sourceText = input,
                            translatedText = result.trim(),
                            isLiveVoice = false
                        )
                        state.copy(
                            translatedOutput = result.trim(),
                            isTranslating = false,
                            translationHistory = (listOf(record) + state.translationHistory).take(30)
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isTranslating = false,
                            translatorError = "Translation returned empty output."
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Translation timed out", e)
                _uiState.update {
                    it.copy(
                        isTranslating = false,
                        translatorError = "Translation timed out. Please try again."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Translation failed", e)
                _uiState.update {
                    it.copy(
                        isTranslating = false,
                        translatorError = enhanceErrorMessage(e.localizedMessage ?: "Translation failed.")
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        voiceTurnFallbackActive = false
        renderLiveActive = false
        liveJob?.cancel()
        voiceTurnProcessingJob?.cancel()
        textJob?.cancel()
        translateJob?.cancel()
        ttsJob?.cancel()
        renderLivePipeline.stop()
        liveAudioPipeline.stop()
        voiceRecognizer.destroy()
        audioPlayer.stop()
        commAudioManager.exitCommunicationMode()
        val session = activeLiveSession
        activeLiveSession = null
        if (session != null) {
            try {
                session.stopReceiving()
            } catch (_: Exception) {
            }
        }
    }
}
