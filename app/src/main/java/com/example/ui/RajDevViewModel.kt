package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AppUpdateInfo
import com.example.ai.CommunicationAudioManager
import com.example.ai.DirectGeminiRestClient
import com.example.ai.GeminiAiEngine
import com.example.ai.GeneratedImageResult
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
import com.example.util.DeviceActionHelper
import com.example.util.ParsedAlarmRequest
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
    val outputAudioLevel: Float = 0f,
    val isSpeakingOutput: Boolean = false,
    val isCameraEnabled: Boolean = false,
    val useFrontCamera: Boolean = false,
    val isSendingText: Boolean = false,
    val liveInputCaption: String = "",
    val liveOutputCaption: String = "",
    val messages: List<ConversationEntry> = emptyList(),
    val assistantError: String? = null,
    val alarmNotice: String? = null,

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

    // Cloud Backend & App Update status
    val isTestingBackend: Boolean = false,
    val backendStatusMessage: String? = null,
    val backendStatusOk: Boolean = false,
    val isSyncingMongoHistory: Boolean = false,
    val appUpdate: AppUpdateInfo = AppUpdateInfo(),
    val isCheckingUpdate: Boolean = false,
    val updateNotice: String? = null,
    val isCodeBusy: Boolean = false,

    // User API Token verification & IST Alarm state
    val isTestingBackupKey: Boolean = false,
    val backupKeyStatus: String? = null,
    val backupKeyOk: Boolean = false,
    val activeAlarmSummary: String? = null,
    val needsAlarmPermissions: Boolean = false
)

@OptIn(PublicPreviewAPI::class)
class RajDevViewModel(application: Application) : AndroidViewModel(application) {

    private val preferencesRepo = VoicePreferencesRepository(application.applicationContext)
    private val aiEngine = GeminiAiEngine()
    private val directGeminiClient = DirectGeminiRestClient()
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
    private var userRequestedLiveStop: Boolean = false

    @Volatile
    private var liveReconnectAttempts: Int = 0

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
        _uiState.update {
            it.copy(
                activeAlarmSummary = DeviceActionHelper.getSavedAlarmSummary(application.applicationContext)
            )
        }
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
                    _uiState.update { state ->
                        val isSpeakingFallback = state.liveState == LiveConnectionState.LIVE_SPEAKING &&
                            !voiceTurnFallbackActive
                        state.copy(
                            audioLevel = level,
                            outputAudioLevel = if (isSpeakingFallback) level else state.outputAudioLevel,
                            isSpeakingOutput = if (isSpeakingFallback) true else state.isSpeakingOutput
                        )
                    }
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
        viewModelScope.launch {
            renderLivePipeline.outputAudioLevel.collect { level ->
                if (renderLiveActive) {
                    _uiState.update { state ->
                        val speaking = level > 0.015f || state.liveState == LiveConnectionState.LIVE_SPEAKING
                        state.copy(
                            outputAudioLevel = if (speaking) level else 0f,
                            isSpeakingOutput = speaking
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            audioPlayer.audioLevel.collect { level ->
                val ttsPlaying = _uiState.value.let {
                    it.speakingMessageId != null ||
                        it.previewingVoiceId != null ||
                        it.isSpeakingTranslation ||
                        voiceTurnFallbackActive
                }
                if (ttsPlaying || !renderLiveActive) {
                    _uiState.update { state ->
                        val liveSpeaking = !renderLiveActive &&
                            !voiceTurnFallbackActive &&
                            state.liveState == LiveConnectionState.LIVE_SPEAKING
                        if (!liveSpeaking) {
                            state.copy(
                                outputAudioLevel = level,
                                isSpeakingOutput = level > 0.015f
                            )
                        } else {
                            state
                        }
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Cloud Backend Configuration, App Updates, Backup Key & Sync
    // -------------------------------------------------------------------------

    private fun autoConnectRenderBackend(url: String, accessKey: String) {
        if (url.isBlank()) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTestingBackend = true,
                    backendStatusMessage = "Connecting to cloud service…"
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
                    backendStatusMessage = result.message,
                    appUpdate = result.appUpdate
                )
            }
            if (result.ok) {
                syncHistoryFromMongoDb(url, accessKey)
            }
        }
    }

    fun refreshAppUpdate() {
        val url = preferences.value.backendUrl
        if (url.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingUpdate = true, updateNotice = null) }
            try {
                val info = renderClient.fetchAppUpdate(url)
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = false,
                        appUpdate = info,
                        updateNotice = if (info.available) {
                            val ver = info.latestVersion.ifBlank { "latest" }
                            "Update available (v$ver). Tap Download Update to install."
                        } else {
                            "You are on the latest version."
                        }
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = false,
                        updateNotice = "Could not check for updates right now."
                    )
                }
            }
        }
    }

    fun dismissUpdateNotice() {
        _uiState.update { it.copy(updateNotice = null) }
    }

    fun dismissAlarmNotice() {
        _uiState.update { it.copy(alarmNotice = null) }
    }

    fun saveBackupApiKey(apiKey: String) {
        testAndSaveBackupApiKey(apiKey)
    }

    fun testAndSaveBackupApiKey(apiKey: String) {
        val clean = apiKey.trim()
        viewModelScope.launch {
            preferencesRepo.setBackupApiKey(clean)
            if (clean.isBlank()) {
                _uiState.update {
                    it.copy(
                        isTestingBackupKey = false,
                        backupKeyOk = false,
                        backupKeyStatus = "API token cleared. Using default cloud service.",
                        updateNotice = "API token cleared."
                    )
                }
                return@launch
            }
            _uiState.update {
                it.copy(
                    isTestingBackupKey = true,
                    backupKeyOk = false,
                    backupKeyStatus = "Verifying your API token…"
                )
            }
            val (ok, statusMsg) = directGeminiClient.testApiKey(clean)
            _uiState.update {
                it.copy(
                    isTestingBackupKey = false,
                    backupKeyOk = ok,
                    backupKeyStatus = statusMsg,
                    updateNotice = statusMsg,
                    assistantError = if (ok) null else it.assistantError,
                    translatorError = if (ok) null else it.translatorError
                )
            }
        }
    }

    fun scheduleManualAlarm(hour24: Int, minute: Int, label: String = "Raj Dev Alarm") {
        val req = ParsedAlarmRequest(hour24 = hour24, minute = minute, label = label.ifBlank { "Raj Dev Alarm" })
        val result = DeviceActionHelper.scheduleRealAlarm(getApplication(), req)
        val permHint = when {
            result.needsNotificationPermission -> " Allow Notifications so the alarm can ring loudly."
            result.needsExactAlarmPermission -> " Allow Alarms & Reminders for exact timing."
            else -> ""
        }
        val notice = when {
            result.scheduledLocally && result.openedClockApp ->
                "Alarm set for ${result.formattedTime} IST.$permHint"
            result.scheduledLocally ->
                "Local alarm scheduled for ${result.formattedTime} IST.$permHint"
            result.openedClockApp ->
                "Opened Clock app for ${result.formattedTime} IST."
            else ->
                "Could not schedule alarm for ${result.formattedTime} IST.$permHint"
        }
        _uiState.update {
            it.copy(
                activeAlarmSummary = DeviceActionHelper.getSavedAlarmSummary(getApplication()),
                needsAlarmPermissions = result.needsNotificationPermission || result.needsExactAlarmPermission,
                alarmNotice = notice
            )
        }
    }

    fun clearSavedAlarm() {
        DeviceActionHelper.clearSavedAlarmSummary(getApplication())
        _uiState.update {
            it.copy(
                activeAlarmSummary = null,
                alarmNotice = "Scheduled alarm cleared."
            )
        }
    }

    fun clearAllLocalData() {
        liveJob?.cancel()
        voiceTurnProcessingJob?.cancel()
        textJob?.cancel()
        translateJob?.cancel()
        ttsJob?.cancel()
        userRequestedLiveStop = true
        viewModelScope.launch {
            stopLiveSessionInternal()
            preferencesRepo.clearAllLocalData()
            chatHistory.clear()
            simpleHistory.clear()
            currentDeviceId = preferencesRepo.ensureDeviceId()
            lastSyncedBackendKey = ""
            _uiState.update {
                RajDevUiState(
                    updateNotice = "All local data and cache cleared from this device."
                )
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
                    backendStatusMessage = "Please enter a valid HTTPS server URL."
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTestingBackend = true,
                    backendStatusMessage = "Connecting to cloud service…"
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
                        appUpdate = result.appUpdate,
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

    private fun isRemoteOverloadOrSleepError(raw: String?): Boolean {
        val m = raw.orEmpty().lowercase()
        return "astratoonix" in m ||
            "sleeping mode" in m ||
            "heavy load" in m ||
            "overloaded" in m ||
            "high demand" in m ||
            "unavailable" in m ||
            "quota" in m ||
            "rate limit" in m ||
            "too many requests" in m ||
            "resource_exhausted" in m ||
            "resource exhausted" in m ||
            "429" in m ||
            "503" in m ||
            "504" in m
    }

    private fun enhanceErrorMessage(raw: String?): String {
        val msg = raw.orEmpty()
        val lower = msg.lowercase()
        return when {
            "astratoonix" in lower || "sleeping mode" in lower || "heavy load" in lower ->
                "Cloud service is temporarily busy. Please try again in a moment or switch to Live mode."
            !preferences.value.isRenderBackendActive && "app check" in lower ->
                "$msg — Connect your cloud service in the Raj Dev tab for uninterrupted access."
            else -> msg.ifBlank { "Request failed. Please try again." }
        }
    }

    private suspend fun streamAssistantReplyRouted(
        userPrompt: String,
        image: Bitmap? = null,
        preferFastLatency: Boolean = false,
        onChunk: (accumulated: String) -> Unit
    ): String {
        val prefs = preferences.value
        val localTime = DeviceActionHelper.getFormattedLocalDateTime()
        val userToken = prefs.backupApiKey.trim()

        // Step 1: Always honor the user's pasted API token directly FIRST so it works immediately
        // even if an external backend is sleeping, outdated, or out of quota.
        if (userToken.isNotBlank()) {
            try {
                return directGeminiClient.generateChatReply(
                    apiKey = userToken,
                    history = simpleHistory.toList(),
                    prompt = userPrompt,
                    image = image,
                    localTime = localTime,
                    onChunk = onChunk
                )
            } catch (c: CancellationException) {
                throw c
            } catch (tokenErr: Exception) {
                Log.w(TAG, "Direct user API token chat failed (${tokenErr.message}); falling back...")
                if (!prefs.isRenderBackendActive) {
                    return try {
                        aiEngine.streamAssistantReply(
                            history = chatHistory.toList(),
                            userPrompt = "[Current IST time (Asia/Kolkata): $localTime]\n$userPrompt",
                            image = image,
                            preferFastLatency = preferFastLatency,
                            onChunk = onChunk
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        throw tokenErr
                    }
                }
            }
        }

        // Step 2: Custom Cloud Backend (also receives backupApiKey header with priority)
        if (prefs.isRenderBackendActive) {
            var emittedAny = false
            try {
                return renderClient.streamChat(
                    baseUrl = prefs.backendUrl,
                    accessKey = prefs.backendAccessKey,
                    backupApiKey = userToken,
                    deviceId = currentDeviceId,
                    history = simpleHistory.toList(),
                    prompt = userPrompt,
                    image = image,
                    preferFast = preferFastLatency,
                    localTime = localTime,
                    onChunk = { chunk ->
                        emittedAny = true
                        onChunk(chunk)
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (remoteErr: Exception) {
                if (emittedAny) throw remoteErr
                Log.w(TAG, "Cloud backend chat failed (${remoteErr.message}); trying built-in Cloud fallback...")
                return try {
                    aiEngine.streamAssistantReply(
                        history = chatHistory.toList(),
                        userPrompt = "[Current IST time (Asia/Kolkata): $localTime]\n$userPrompt",
                        image = image,
                        preferFastLatency = preferFastLatency,
                        onChunk = onChunk
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (fallbackErr: Exception) {
                    Log.w(TAG, "Built-in Cloud fallback also failed: ${fallbackErr.message}")
                    if (isRemoteOverloadOrSleepError(remoteErr.message)) {
                        throw IllegalStateException(enhanceErrorMessage(remoteErr.message))
                    }
                    throw remoteErr
                }
            }
        }

        // Step 3: Built-in Cloud AI fallback
        return aiEngine.streamAssistantReply(
            history = chatHistory.toList(),
            userPrompt = "[Current IST time (Asia/Kolkata): $localTime]\n$userPrompt",
            image = image,
            preferFastLatency = preferFastLatency,
            onChunk = onChunk
        )
    }

    /**
     * One-shot online AI helper for the Games, Tournaments & Notes Hub.
     * Reuses the user API token first, then cloud backend, then built-in Cloud failover.
     */
    suspend fun askHubAiOneShot(prompt: String): Result<String> {
        val clean = prompt.trim()
        if (clean.isBlank()) return Result.failure(IllegalArgumentException("Prompt cannot be empty."))
        return try {
            val prefs = preferences.value
            val localTime = DeviceActionHelper.getFormattedLocalDateTime()
            val userToken = prefs.backupApiKey.trim()
            val reply = if (userToken.isNotBlank()) {
                try {
                    directGeminiClient.generateChatReply(
                        apiKey = userToken,
                        history = emptyList(),
                        prompt = clean,
                        image = null,
                        localTime = localTime,
                        onChunk = {}
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (tokenErr: Exception) {
                    Log.w(TAG, "Hub user token failed (${tokenErr.message}); falling back...")
                    try {
                        aiEngine.streamAssistantReply(
                            history = emptyList(),
                            userPrompt = "[Current IST time (Asia/Kolkata): $localTime]\n$clean",
                            image = null,
                            preferFastLatency = false,
                            onChunk = {}
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        throw tokenErr
                    }
                }
            } else if (prefs.isRenderBackendActive) {
                try {
                    renderClient.streamChat(
                        baseUrl = prefs.backendUrl,
                        accessKey = prefs.backendAccessKey,
                        backupApiKey = userToken,
                        deviceId = currentDeviceId,
                        history = emptyList(),
                        prompt = clean,
                        image = null,
                        preferFast = false,
                        localTime = localTime,
                        onChunk = {}
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (remoteErr: Exception) {
                    Log.w(TAG, "Hub cloud call failed (${remoteErr.message}); trying built-in Cloud fallback...")
                    try {
                        aiEngine.streamAssistantReply(
                            history = emptyList(),
                            userPrompt = "[Current IST time (Asia/Kolkata): $localTime]\n$clean",
                            image = null,
                            preferFastLatency = false,
                            onChunk = {}
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        throw remoteErr
                    }
                }
            } else {
                aiEngine.streamAssistantReply(
                    history = emptyList(),
                    userPrompt = "[Current IST time (Asia/Kolkata): $localTime]\n$clean",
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

    /**
     * Coding Workspace AI assistant supporting large (up to 10,000-line) local code files.
     * Uses the user's pasted API token directly first, then cloud backend, then built-in fallback.
     */
    suspend fun assistCodeStudio(
        language: String,
        instruction: String,
        codeContext: String,
        projectMode: Boolean = false
    ): Result<String> {
        val cleanInstruction = instruction.trim()
        if (cleanInstruction.isBlank()) {
            return Result.failure(IllegalArgumentException("Please enter what you want the code assistant to do."))
        }
        val effectiveInstruction = if (projectMode) {
            buildString {
                appendLine(cleanInstruction)
                appendLine()
                appendLine("IMPORTANT: Output EVERY file separately using this EXACT format with NO markdown fences around markers:")
                appendLine("===FILE: filename.ext===")
                appendLine("<complete full file content>")
                appendLine("===END_FILE===")
                appendLine("Use simple relative filenames (e.g. index.html, style.css, app.js, main.py). Avoid placeholders or TODOs.")
            }.trim()
        } else {
            cleanInstruction
        }
        val fallbackPrompt = buildString {
            appendLine("You are a senior software engineer inside Raj Dev Code Studio.")
            appendLine("Language: $language")
            if (projectMode) {
                appendLine("Task (Multi-File Project Mode):")
                appendLine(effectiveInstruction)
            } else {
                appendLine("Task: $cleanInstruction")
                if (codeContext.isNotBlank()) {
                    appendLine("Current file context (trimmed if huge):")
                    appendLine(codeContext.take(120_000))
                }
                appendLine("Return clean, complete, production-ready code with brief comments.")
            }
        }
        _uiState.update { it.copy(isCodeBusy = true) }
        return try {
            val prefs = preferences.value
            val userToken = prefs.backupApiKey.trim()
            val reply = if (userToken.isNotBlank()) {
                try {
                    directGeminiClient.assistCode(
                        apiKey = userToken,
                        language = language,
                        instruction = cleanInstruction,
                        codeContext = codeContext,
                        projectMode = projectMode
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (tokenErr: Exception) {
                    Log.w(TAG, "Code Studio direct user token failed (${tokenErr.message}); falling back...")
                    try {
                        aiEngine.streamAssistantReply(
                            history = emptyList(),
                            userPrompt = fallbackPrompt,
                            image = null,
                            preferFastLatency = false,
                            onChunk = {}
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        throw tokenErr
                    }
                }
            } else if (prefs.isRenderBackendActive) {
                try {
                    renderClient.requestCodeAssist(
                        baseUrl = prefs.backendUrl,
                        accessKey = prefs.backendAccessKey,
                        backupApiKey = userToken,
                        language = language,
                        instruction = effectiveInstruction,
                        codeContext = if (projectMode) "" else codeContext
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (remoteErr: Exception) {
                    Log.w(TAG, "Code Studio cloud call failed (${remoteErr.message}); trying built-in Cloud fallback...")
                    try {
                        aiEngine.streamAssistantReply(
                            history = emptyList(),
                            userPrompt = fallbackPrompt,
                            image = null,
                            preferFastLatency = false,
                            onChunk = {}
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        throw remoteErr
                    }
                }
            } else {
                aiEngine.streamAssistantReply(
                    history = emptyList(),
                    userPrompt = fallbackPrompt,
                    image = null,
                    preferFastLatency = false,
                    onChunk = {}
                )
            }
            if (reply.isBlank()) {
                Result.failure(IllegalStateException("AI returned empty code output."))
            } else {
                Result.success(reply.trim())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(enhanceErrorMessage(e.localizedMessage)))
        } finally {
            _uiState.update { it.copy(isCodeBusy = false) }
        }
    }

    /**
     * Generates or edits an image using Nano Banana models.
     * Uses the user's optional pasted API token first; otherwise automatically routes
     * through the hosted cloud backend's configured API key.
     */
    suspend fun generateNanoBananaImage(
        prompt: String,
        style: String,
        aspectRatio: String,
        referenceImage: Bitmap?
    ): Result<GeneratedImageResult> {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isBlank()) {
            return Result.failure(IllegalArgumentException("Please describe the image you want to create."))
        }
        val prefs = preferences.value
        val userToken = prefs.backupApiKey.trim()
        return try {
            val result = if (userToken.isNotBlank()) {
                try {
                    directGeminiClient.generateImageWithNanoBanana(
                        apiKey = userToken,
                        prompt = cleanPrompt,
                        style = style,
                        aspectRatio = aspectRatio,
                        referenceImage = referenceImage
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (tokenErr: Exception) {
                    if (prefs.isRenderBackendActive) {
                        Log.w(TAG, "Direct Nano Banana token failed (${tokenErr.message}); falling back to hosted backend...")
                        renderClient.generateImage(
                            baseUrl = prefs.backendUrl,
                            accessKey = prefs.backendAccessKey,
                            backupApiKey = "",
                            prompt = cleanPrompt,
                            style = style,
                            aspectRatio = aspectRatio,
                            referenceImage = referenceImage
                        )
                    } else {
                        throw tokenErr
                    }
                }
            } else if (prefs.isRenderBackendActive) {
                renderClient.generateImage(
                    baseUrl = prefs.backendUrl,
                    accessKey = prefs.backendAccessKey,
                    backupApiKey = "",
                    prompt = cleanPrompt,
                    style = style,
                    aspectRatio = aspectRatio,
                    referenceImage = referenceImage
                )
            } else {
                throw IllegalStateException(
                    "Cloud service is not connected. Enable Cloud Backend Sync or add an optional API token in Raj Dev Profile."
                )
            }
            Result.success(result)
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
        val userToken = prefs.backupApiKey.trim()
        if (userToken.isNotBlank()) {
            try {
                return directGeminiClient.translate(
                    apiKey = userToken,
                    text = text,
                    sourceLang = sourceLang,
                    targetLang = targetLang,
                    onChunk = onChunk
                )
            } catch (c: CancellationException) {
                throw c
            } catch (tokenErr: Exception) {
                Log.w(TAG, "Direct user token translation failed (${tokenErr.message}); falling back...")
                if (!prefs.isRenderBackendActive) {
                    return try {
                        aiEngine.streamTranslation(
                            text = text,
                            sourceLang = sourceLang,
                            targetLang = targetLang,
                            onChunk = onChunk
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        throw tokenErr
                    }
                }
            }
        }
        if (prefs.isRenderBackendActive) {
            var emittedAny = false
            try {
                return renderClient.streamTranslation(
                    baseUrl = prefs.backendUrl,
                    accessKey = prefs.backendAccessKey,
                    backupApiKey = userToken,
                    deviceId = currentDeviceId,
                    text = text,
                    sourceLang = sourceLang,
                    targetLang = targetLang,
                    isLiveVoice = isLiveVoice,
                    onChunk = { chunk ->
                        emittedAny = true
                        onChunk(chunk)
                    }
                )
            } catch (c: CancellationException) {
                throw c
            } catch (remoteErr: Exception) {
                if (emittedAny) throw remoteErr
                Log.w(TAG, "Cloud translation failed (${remoteErr.message}); trying built-in Cloud fallback...")
                return try {
                    aiEngine.streamTranslation(
                        text = text,
                        sourceLang = sourceLang,
                        targetLang = targetLang,
                        onChunk = onChunk
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    throw remoteErr
                }
            }
        }
        return aiEngine.streamTranslation(
            text = text,
            sourceLang = sourceLang,
            targetLang = targetLang,
            onChunk = onChunk
        )
    }

    private suspend fun synthesizeSpeechRouted(
        text: String,
        voice: GeminiVoiceOption
    ): GeneratedSpeechAudio {
        val prefs = preferences.value
        if (prefs.isRenderBackendActive) {
            try {
                return renderClient.synthesizeSpeech(
                    baseUrl = prefs.backendUrl,
                    accessKey = prefs.backendAccessKey,
                    backupApiKey = prefs.backupApiKey,
                    text = text,
                    voice = voice
                )
            } catch (c: CancellationException) {
                throw c
            } catch (remoteErr: Exception) {
                Log.w(TAG, "Cloud TTS failed (${remoteErr.message}); trying built-in Cloud fallback...")
                return try {
                    aiEngine.synthesizeSpeech(text, voice)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    throw remoteErr
                }
            }
        }
        return aiEngine.synthesizeSpeech(text, voice)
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
        userRequestedLiveStop = false
        liveReconnectAttempts = 0
        liveJob = viewModelScope.launch {
            stopLiveSessionInternal(resetUserStopFlag = false)
            val voice = currentVoice()
            val localTime = DeviceActionHelper.getFormattedLocalDateTime()
            val instruction = when (mode) {
                LiveSessionMode.ASSISTANT ->
                    "${RajDevProfile.ASSISTANT_SYSTEM_INSTRUCTION}\nCurrent device date and time: $localTime."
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
                commAudioManager.enterCommunicationMode()
                while (!userRequestedLiveStop) {
                    try {
                        renderLiveActive = true
                        voiceTurnFallbackActive = false
                        val refreshTime = DeviceActionHelper.getFormattedLocalDateTime()
                        renderLivePipeline.run(
                            baseUrl = prefs.backendUrl,
                            accessKey = prefs.backendAccessKey,
                            backupApiKey = prefs.backupApiKey,
                            deviceId = currentDeviceId,
                            mode = if (mode == LiveSessionMode.TRANSLATOR) "translator" else "assistant",
                            voice = voice,
                            sourceLang = _uiState.value.sourceLang,
                            targetLang = _uiState.value.targetLang,
                            localTime = refreshTime,
                            onConnected = {
                                liveReconnectAttempts = 0
                                _uiState.update { it.copy(liveState = LiveConnectionState.LIVE_LISTENING) }
                            },
                            callbacks = createLiveAudioCallbacks(mode)
                        )
                        if (userRequestedLiveStop) return@launch
                        // Transparent auto-reconnect for non-stop live conversations
                        liveReconnectAttempts++
                        if (liveReconnectAttempts > 3) {
                            Log.w(TAG, "Live WS closed repeatedly; switching to continuous voice turn mode")
                            switchToVoiceTurnFallback(mode)
                            return@launch
                        }
                        _uiState.update {
                            it.copy(
                                liveState = LiveConnectionState.CONNECTING,
                                outputAudioLevel = 0f,
                                isSpeakingOutput = false
                            )
                        }
                        delay(450L * liveReconnectAttempts)
                    } catch (e: CancellationException) {
                        if (e is TimeoutCancellationException) {
                            liveReconnectAttempts++
                            if (liveReconnectAttempts > 2 || userRequestedLiveStop) {
                                Log.w(TAG, "Cloud Live WebSocket timed out; activating continuous voice mode", e)
                                if (!userRequestedLiveStop) switchToVoiceTurnFallback(mode)
                                return@launch
                            }
                            delay(600L)
                        } else {
                            throw e
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Cloud Live WebSocket error: ${e.message}", e)
                        val msg = e.localizedMessage.orEmpty()
                        if ("401" in msg || "unauthorized" in msg.lowercase()) {
                            setLiveError(mode, msg)
                            stopLiveSessionInternal()
                            return@launch
                        }
                        liveReconnectAttempts++
                        if (liveReconnectAttempts > 2 || userRequestedLiveStop) {
                            if (!userRequestedLiveStop) switchToVoiceTurnFallback(mode)
                            return@launch
                        }
                        delay(700L * liveReconnectAttempts)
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
                    state.copy(outputAudioLevel = 0f, isSpeakingOutput = false)
                } else {
                    state.copy(
                        liveState = if (speaking) {
                            LiveConnectionState.LIVE_SPEAKING
                        } else {
                            LiveConnectionState.LIVE_LISTENING
                        },
                        outputAudioLevel = if (speaking) state.outputAudioLevel else 0f,
                        isSpeakingOutput = speaking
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
            if (userRequestedLiveStop) return
            if (renderLiveActive) {
                // Closing the current socket causes startLiveSession()'s reconnect loop
                // to spin up a fresh session seamlessly without dropping the user.
                renderLivePipeline.stop()
            } else {
                viewModelScope.launch {
                    if (_uiState.value.activeLiveMode == mode && !userRequestedLiveStop) {
                        switchToVoiceTurnFallback(mode)
                    }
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

    private fun tryHandleLocalDeviceAction(prompt: String): Boolean {
        val parsed = DeviceActionHelper.parseAlarmCommand(prompt) ?: return false
        val result = DeviceActionHelper.scheduleRealAlarm(getApplication(), parsed)
        val permHint = when {
            result.needsNotificationPermission -> "\nNote: Please allow Notifications in Raj Dev Profile so the alarm can ring loudly."
            result.needsExactAlarmPermission -> "\nNote: Please allow Alarms & Reminders in Raj Dev Profile for exact-minute alerts."
            else -> ""
        }
        val reply = when {
            result.scheduledLocally && result.openedClockApp ->
                "Alarm set for ${result.formattedTime} IST (Asia/Kolkata) — scheduled locally and sent to your Clock app (${parsed.label}).$permHint"
            result.scheduledLocally ->
                "Alarm scheduled locally for ${result.formattedTime} IST (Asia/Kolkata) (${parsed.label}).$permHint"
            result.openedClockApp ->
                "Opened your Clock app to set an alarm for ${result.formattedTime} IST (Asia/Kolkata) (${parsed.label})."
            else ->
                "Could not schedule alarm for ${result.formattedTime} IST. Please grant Notifications and Alarms & Reminders permissions in Raj Dev Profile."
        }
        _uiState.update { state ->
            state.copy(
                messages = state.messages +
                    ConversationEntry(isUser = true, text = prompt.trim()) +
                    ConversationEntry(isUser = false, text = reply),
                activeAlarmSummary = DeviceActionHelper.getSavedAlarmSummary(getApplication()),
                needsAlarmPermissions = result.needsNotificationPermission || result.needsExactAlarmPermission,
                alarmNotice = if (result.scheduledLocally || result.openedClockApp) {
                    "Alarm set for ${result.formattedTime} IST"
                } else {
                    reply
                },
                assistantError = null
            )
        }
        return true
    }

    private fun processVoiceTurnUtterance(mode: LiveSessionMode, spokenText: String) {
        if (isLikelyEcho(spokenText)) {
            Log.d(TAG, "Ignoring echo transcript: $spokenText")
            listenForNextVoiceTurn(mode)
            return
        }
        if (mode == LiveSessionMode.ASSISTANT && tryHandleLocalDeviceAction(spokenText)) {
            if (voiceTurnFallbackActive && _uiState.value.activeLiveMode == mode) {
                listenForNextVoiceTurn(mode)
            }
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
        var finalizedAlarmPrompt: String? = null
        _uiState.update { state ->
            if (mode == LiveSessionMode.ASSISTANT) {
                var msgs = state.messages
                if (state.liveInputCaption.isNotBlank()) {
                    val userLine = state.liveInputCaption.trim()
                    if (DeviceActionHelper.parseAlarmCommand(userLine) != null) {
                        finalizedAlarmPrompt = userLine
                    }
                    msgs = msgs + ConversationEntry(
                        isUser = true,
                        text = userLine,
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
        finalizedAlarmPrompt?.let { alarmText ->
            val parsed = DeviceActionHelper.parseAlarmCommand(alarmText) ?: return@let
            val result = DeviceActionHelper.scheduleRealAlarm(getApplication(), parsed)
            _uiState.update {
                it.copy(
                    activeAlarmSummary = DeviceActionHelper.getSavedAlarmSummary(getApplication()),
                    needsAlarmPermissions = result.needsNotificationPermission || result.needsExactAlarmPermission,
                    alarmNotice = if (result.scheduledLocally || result.openedClockApp) {
                        "Alarm set for ${result.formattedTime} IST"
                    } else {
                        "Alarm needs permission for ${result.formattedTime} IST"
                    }
                )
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
        userRequestedLiveStop = true
        liveJob?.cancel()
        voiceTurnProcessingJob?.cancel()
        viewModelScope.launch {
            stopLiveSessionInternal()
        }
    }

    private suspend fun stopLiveSessionInternal(resetUserStopFlag: Boolean = true) {
        if (resetUserStopFlag) {
            userRequestedLiveStop = true
        }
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
                audioLevel = 0f,
                outputAudioLevel = 0f,
                isSpeakingOutput = false,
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

    fun analyzePickedPhoto(bitmap: Bitmap, customPrompt: String? = null) {
        val prompt = customPrompt?.takeIf { it.isNotBlank() }
            ?: "Analyze this image in detail in natural Hinglish/English. Read any text or explain any code/UI visible."
        sendAssistantPrompt(prompt = prompt, attachedImage = bitmap)
    }

    // -------------------------------------------------------------------------
    // Multimodal Text & Vision Chat
    // -------------------------------------------------------------------------

    fun sendAssistantPrompt(prompt: String, attachedImage: Bitmap? = null) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return

        if (attachedImage == null && tryHandleLocalDeviceAction(trimmed)) {
            return
        }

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
        userRequestedLiveStop = true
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
