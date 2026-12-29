package com.example.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.example.data.GeminiVoiceOption
import com.example.data.VoicePreferencesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

private const val TAG = "RenderBackendClient"
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

data class AppUpdateInfo(
    val available: Boolean = false,
    val url: String = "",
    val latestVersion: String = "",
    val notes: String = ""
)

data class BackendHealthResult(
    val ok: Boolean,
    val aiConfigured: Boolean,
    val mongoStatus: String,
    val message: String,
    val appUpdate: AppUpdateInfo = AppUpdateInfo()
)

data class PersistedChatMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val hasVisionTag: Boolean,
    val isLiveTranscript: Boolean
)

data class PersistedTranslation(
    val id: String,
    val sourceLang: String,
    val targetLang: String,
    val sourceText: String,
    val translatedText: String,
    val isLiveVoice: Boolean
)

data class SimpleHistoryTurn(
    val role: String,
    val text: String
)

/**
 * Connects the Raj Dev Android app directly to Raj Dev's self-hosted Render + MongoDB backend.
 * Zero Firebase App Check required; keeps all API keys and MongoDB credentials strictly on the server.
 */
class RenderBackendClient {

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private fun Request.Builder.withAuth(accessKey: String, backupApiKey: String = ""): Request.Builder {
        if (accessKey.isNotBlank()) {
            header("Authorization", "Bearer ${accessKey.trim()}")
        }
        if (backupApiKey.isNotBlank()) {
            header("x-gemini-api-key", backupApiKey.trim())
        }
        return this
    }

    private fun parseAppUpdate(obj: JSONObject?): AppUpdateInfo {
        if (obj == null) return AppUpdateInfo()
        val url = obj.optString("url").trim()
        val safeUrl = if (url.startsWith("https://", ignoreCase = true)) url else ""
        return AppUpdateInfo(
            available = obj.optBoolean("available", false) && safeUrl.isNotBlank(),
            url = safeUrl,
            latestVersion = obj.optString("latestVersion").trim(),
            notes = obj.optString("notes").trim()
        )
    }

    private fun looksLikeHtml(raw: String?): Boolean {
        val trimmed = raw?.trimStart().orEmpty().lowercase()
        return trimmed.startsWith("<!doctype") || trimmed.startsWith("<html") || trimmed.startsWith("<head")
    }

    private fun parseErrorBody(raw: String?, httpCode: Int, fallback: String): String {
        if (httpCode == 404) {
            return "Cloud API route not found (HTTP 404). Make sure Koyeb is deployed from the backend/ folder (Start Command: npm start)."
        }
        if (looksLikeHtml(raw)) {
            return "This URL returned an HTML webpage instead of the Raj Dev API (HTTP $httpCode). Check your Koyeb server deployment."
        }
        if (raw.isNullOrBlank()) return fallback
        return try {
            val obj = JSONObject(raw)
            obj.optString("error").ifBlank { fallback }
        } catch (_: Exception) {
            fallback
        }
    }

    /**
     * Lightweight pre-warm call to wake the Koyeb container and keep TLS/HTTP2 hot
     * so the very first voice or chat turn gets an instant reply.
     */
    suspend fun warmUpConnection(rawUrl: String): Boolean = withContext(Dispatchers.IO) {
        val baseUrl = VoicePreferencesRepository.normalizeBaseUrl(rawUrl)
        if (baseUrl.isBlank()) return@withContext false
        return@withContext try {
            val req = Request.Builder().url("$baseUrl/health").get().build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun fetchAppUpdate(rawUrl: String): AppUpdateInfo = withContext(Dispatchers.IO) {
        val baseUrl = VoicePreferencesRepository.normalizeBaseUrl(rawUrl)
        if (baseUrl.isBlank()) return@withContext AppUpdateInfo()
        return@withContext try {
            val req = Request.Builder().url("$baseUrl/api/app-update").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use AppUpdateInfo()
                val body = resp.body?.string().orEmpty()
                if (!body.trimStart().startsWith("{")) return@use AppUpdateInfo()
                parseAppUpdate(JSONObject(body))
            }
        } catch (e: Exception) {
            Log.w(TAG, "App update check skipped: ${e.message}")
            AppUpdateInfo()
        }
    }

    suspend fun testConnection(rawUrl: String, accessKey: String): BackendHealthResult =
        withContext(Dispatchers.IO) {
            val baseUrl = VoicePreferencesRepository.normalizeBaseUrl(rawUrl)
            if (baseUrl.isBlank()) {
                return@withContext BackendHealthResult(
                    ok = false,
                    aiConfigured = false,
                    mongoStatus = "not_configured",
                    message = "Cloud service is not configured."
                )
            }
            var lastError: Exception? = null
            for (attempt in 0..1) {
                try {
                    val request = Request.Builder()
                        .url("$baseUrl/api/status")
                        .withAuth(accessKey)
                        .get()
                        .build()

                    httpClient.newCall(request).execute().use { response ->
                        val bodyStr = response.body?.string().orEmpty()
                        val contentType = response.header("Content-Type").orEmpty().lowercase()
                        if (!response.isSuccessful) {
                            if (attempt == 0 && response.code in listOf(502, 503, 504)) {
                                delay(900L)
                                return@use
                            }
                            val err = parseErrorBody(bodyStr, response.code, "Cloud service returned HTTP ${response.code}")
                            return@withContext BackendHealthResult(
                                ok = false,
                                aiConfigured = false,
                                mongoStatus = "error",
                                message = err
                            )
                        }
                        if (contentType.contains("text/html") || looksLikeHtml(bodyStr) || !bodyStr.trimStart().startsWith("{")) {
                            return@withContext BackendHealthResult(
                                ok = false,
                                aiConfigured = false,
                                mongoStatus = "error",
                                message = "Cloud endpoint returned an unexpected response. Please verify server deployment."
                            )
                        }
                        val json = JSONObject(bodyStr)
                        val aiReady = json.optBoolean("aiConfigured", false)
                        val mongo = json.optString("mongodb", "not_configured")
                        val updateInfo = parseAppUpdate(json.optJSONObject("appUpdate"))
                        val statusMsg = buildString {
                            append("Connected · Cloud Active")
                            if (mongo == "connected") append(" · Sync Ready")
                            if (!aiReady) append(" · Add Backup API Key")
                        }
                        return@withContext BackendHealthResult(
                            ok = true,
                            aiConfigured = aiReady,
                            mongoStatus = mongo,
                            message = statusMsg,
                            appUpdate = updateInfo
                        )
                    }
                } catch (e: Exception) {
                    lastError = e
                    Log.w(TAG, "Connection check attempt ${attempt + 1} failed", e)
                    if (attempt == 0) delay(900L)
                }
            }
            BackendHealthResult(
                ok = false,
                aiConfigured = false,
                mongoStatus = "error",
                message = lastError?.localizedMessage ?: "Could not reach Cloud service."
            )
        }

    suspend fun fetchMessages(
        baseUrl: String,
        accessKey: String,
        deviceId: String
    ): List<PersistedChatMessage> = withContext(Dispatchers.IO) {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val encodedId = URLEncoder.encode(deviceId, "UTF-8")
        val request = Request.Builder()
            .url("$cleanBase/api/messages?deviceId=$encodedId")
            .withAuth(accessKey)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException(parseErrorBody(bodyStr, response.code, "Failed to load MongoDB messages (HTTP ${response.code})"))
            }
            if (looksLikeHtml(bodyStr) || !bodyStr.trimStart().startsWith("{")) {
                throw IOException("Render URL returned HTML instead of API JSON.")
            }
            val arr = JSONObject(bodyStr).optJSONArray("messages") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("text")
                    if (text.isNotBlank()) {
                        add(
                            PersistedChatMessage(
                                id = obj.optString("id"),
                                isUser = obj.optBoolean("isUser", false),
                                text = text,
                                hasVisionTag = obj.optBoolean("hasVisionTag", false),
                                isLiveTranscript = obj.optBoolean("isLiveTranscript", false)
                            )
                        )
                    }
                }
            }
        }
    }

    suspend fun clearMessages(
        baseUrl: String,
        accessKey: String,
        deviceId: String
    ) = withContext(Dispatchers.IO) {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val encodedId = URLEncoder.encode(deviceId, "UTF-8")
        val request = Request.Builder()
            .url("$cleanBase/api/messages?deviceId=$encodedId")
            .withAuth(accessKey)
            .delete()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.w(TAG, "clearMessages returned HTTP ${response.code}")
            }
        }
    }

    suspend fun fetchTranslations(
        baseUrl: String,
        accessKey: String,
        deviceId: String
    ): List<PersistedTranslation> = withContext(Dispatchers.IO) {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val encodedId = URLEncoder.encode(deviceId, "UTF-8")
        val request = Request.Builder()
            .url("$cleanBase/api/translations?deviceId=$encodedId")
            .withAuth(accessKey)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException(parseErrorBody(bodyStr, response.code, "Failed to load MongoDB translations (HTTP ${response.code})"))
            }
            if (looksLikeHtml(bodyStr) || !bodyStr.trimStart().startsWith("{")) {
                throw IOException("Render URL returned HTML instead of API JSON.")
            }
            val arr = JSONObject(bodyStr).optJSONArray("translations") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        PersistedTranslation(
                            id = obj.optString("id"),
                            sourceLang = obj.optString("sourceLang", "Auto Detect"),
                            targetLang = obj.optString("targetLang", "Hindi"),
                            sourceText = obj.optString("sourceText"),
                            translatedText = obj.optString("translatedText"),
                            isLiveVoice = obj.optBoolean("isLiveVoice", false)
                        )
                    )
                }
            }
        }
    }

    suspend fun streamChat(
        baseUrl: String,
        accessKey: String,
        backupApiKey: String = "",
        deviceId: String,
        history: List<SimpleHistoryTurn>,
        prompt: String,
        localTime: String = "",
        image: Bitmap? = null,
        preferFast: Boolean = false,
        onChunk: (accumulated: String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val historyJson = JSONArray()
        for (turn in history.takeLast(20)) {
            historyJson.put(
                JSONObject()
                    .put("role", turn.role)
                    .put("text", turn.text)
            )
        }

        val payload = JSONObject()
            .put("deviceId", deviceId)
            .put("prompt", prompt)
            .put("preferFast", preferFast)
            .put("history", historyJson)

        if (localTime.isNotBlank()) {
            payload.put("localTime", localTime)
        }

        if (image != null) {
            val stream = ByteArrayOutputStream()
            image.compress(Bitmap.CompressFormat.JPEG, 78, stream)
            val b64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            payload.put("imageBase64", b64)
        }

        val request = Request.Builder()
            .url("$cleanBase/api/chat/stream")
            .withAuth(accessKey, backupApiKey)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        readSseStreamWithRetry(request, onChunk)
    }

    suspend fun streamTranslation(
        baseUrl: String,
        accessKey: String,
        backupApiKey: String = "",
        deviceId: String,
        text: String,
        sourceLang: String,
        targetLang: String,
        isLiveVoice: Boolean = false,
        onChunk: (accumulated: String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val payload = JSONObject()
            .put("deviceId", deviceId)
            .put("text", text)
            .put("sourceLang", sourceLang)
            .put("targetLang", targetLang)
            .put("isLiveVoice", isLiveVoice)

        val request = Request.Builder()
            .url("$cleanBase/api/translate/stream")
            .withAuth(accessKey, backupApiKey)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        readSseStreamWithRetry(request, onChunk)
    }

    suspend fun requestCodeAssist(
        baseUrl: String,
        accessKey: String,
        backupApiKey: String = "",
        language: String,
        instruction: String,
        codeContext: String
    ): String = withContext(Dispatchers.IO) {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val payload = JSONObject()
            .put("language", language)
            .put("instruction", instruction)
            .put("codeContext", codeContext.take(250_000))

        val request = Request.Builder()
            .url("$cleanBase/api/code/assist")
            .withAuth(accessKey, backupApiKey)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException(parseErrorBody(body, response.code, "Code Studio request failed (HTTP ${response.code})"))
            }
            val json = JSONObject(body)
            json.optString("result").trim().ifBlank {
                throw IOException("AI returned empty code output.")
            }
        }
    }

    suspend fun generateImage(
        baseUrl: String,
        accessKey: String,
        backupApiKey: String = "",
        prompt: String,
        style: String,
        aspectRatio: String,
        referenceImage: Bitmap? = null
    ): GeneratedImageResult = withContext(Dispatchers.IO) {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val payload = JSONObject()
            .put("prompt", prompt)
            .put("style", style)
            .put("aspectRatio", aspectRatio)

        if (referenceImage != null) {
            val safeBitmap = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                referenceImage.config == Bitmap.Config.HARDWARE
            ) {
                referenceImage.copy(Bitmap.Config.ARGB_8888, false) ?: referenceImage
            } else {
                referenceImage
            }
            val largest = maxOf(safeBitmap.width, safeBitmap.height)
            val maxSide = 1024
            val scaled = if (largest > maxSide) {
                val factor = maxSide.toFloat() / largest.toFloat()
                Bitmap.createScaledBitmap(
                    safeBitmap,
                    (safeBitmap.width * factor).toInt().coerceAtLeast(1),
                    (safeBitmap.height * factor).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                safeBitmap
            }
            val stream = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 84, stream)
            if (scaled !== safeBitmap && scaled !== referenceImage) scaled.recycle()
            if (safeBitmap !== referenceImage) safeBitmap.recycle()
            payload.put("referenceImageBase64", Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP))
        }

        val request = Request.Builder()
            .url("$cleanBase/api/image/generate")
            .withAuth(accessKey, backupApiKey)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                if (response.code == 404) {
                    throw IOException(
                        "Image generation route (/api/image/generate) is not live on your cloud backend yet. Add it to your Koyeb server and redeploy, or paste an optional API token in Raj Dev Profile."
                    )
                }
                throw IOException(
                    parseErrorBody(
                        body,
                        response.code,
                        "Image generation failed (HTTP ${response.code}). Try adding an optional API token in Raj Dev Profile."
                    )
                )
            }
            if (looksLikeHtml(body) || !body.trimStart().startsWith("{")) {
                throw IOException("Cloud server returned an unexpected response for image generation.")
            }
            val json = JSONObject(body)
            val b64 = json.optString("imageBase64")
            if (b64.isBlank()) {
                throw IOException(json.optString("error").ifBlank { "Server returned no image data." })
            }
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IOException("Could not decode generated image.")
            GeneratedImageResult(
                bitmap = bmp,
                bytes = bytes,
                mimeType = json.optString("mimeType").ifBlank { "image/png" },
                caption = json.optString("caption").trim(),
                modelUsed = json.optString("model").ifBlank { "nano-banana" }
            )
        }
    }

    private fun isOverloadOrSleepError(message: String): Boolean {
        val m = message.lowercase()
        return "heavy load" in m ||
            "sleeping" in m ||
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

    private suspend fun readSseStreamWithRetry(
        request: Request,
        onChunk: (accumulated: String) -> Unit
    ): String {
        var lastError: IOException? = null
        for (attempt in 0..1) {
            var emittedAny = false
            try {
                return readSseStream(request) { chunk ->
                    emittedAny = true
                    onChunk(chunk)
                }
            } catch (e: IOException) {
                lastError = e
                val msg = e.message.orEmpty().lowercase()
                val isAuthOrConfig = "unauthorized" in msg || "401" in msg || "404" in msg || "gemini_api_key" in msg
                val isOverloaded = isOverloadOrSleepError(msg)
                if (attempt == 0 && !emittedAny && !isAuthOrConfig && !isOverloaded) {
                    Log.w(TAG, "Transient SSE failure on attempt 1 (${e.message}); retrying immediately...")
                    delay(500L)
                    continue
                }
                throw e
            }
        }
        throw lastError ?: IOException("Stream failed on Cloud server.")
    }

    private fun readSseStream(
        request: Request,
        onChunk: (accumulated: String) -> Unit
    ): String {
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string()
                throw IOException(parseErrorBody(errBody, response.code, "Cloud server error (HTTP ${response.code})"))
            }
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.contains("text/html")) {
                throw IOException("Server URL returned an HTML webpage instead of the Raj Dev API. Deploy the backend/ folder.")
            }
            val source = response.body?.source() ?: throw IOException("Empty response stream from server.")
            val accumulated = StringBuilder()

            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val dataStr = line.removePrefix("data:").trim()
                if (dataStr.isEmpty() || dataStr == "[DONE]") continue

                val json = try {
                    JSONObject(dataStr)
                } catch (_: Exception) {
                    continue
                }
                if (json.has("error")) {
                    throw IOException(json.optString("error", "AI request failed on Cloud server."))
                }
                val delta = json.optString("delta")
                if (delta.isNotEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString())
                }
                if (json.optBoolean("done", false)) {
                    val full = json.optString("fullText")
                    if (full.isNotBlank() && accumulated.isEmpty()) {
                        accumulated.append(full)
                        onChunk(full)
                    }
                    break
                }
            }
            return accumulated.toString()
        }
    }

    suspend fun synthesizeSpeech(
        baseUrl: String,
        accessKey: String,
        backupApiKey: String = "",
        text: String,
        voice: GeminiVoiceOption
    ): GeneratedSpeechAudio = withContext(Dispatchers.IO) {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val payload = JSONObject()
            .put("text", text)
            .put("voice", voice.id)

        val request = Request.Builder()
            .url("$cleanBase/api/tts")
            .withAuth(accessKey, backupApiKey)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string()
                throw IOException(parseErrorBody(errBody, response.code, "Speech synthesis failed (HTTP ${response.code})"))
            }
            val bytes = response.body?.bytes() ?: throw IOException("Empty audio response from server.")
            val mimeType = response.header("Content-Type") ?: "audio/pcm;rate=24000"
            GeneratedSpeechAudio(bytes = bytes, mimeType = mimeType)
        }
    }

    fun openLiveWebSocket(
        baseUrl: String,
        accessKey: String,
        backupApiKey: String = "",
        deviceId: String,
        mode: String,
        voice: GeminiVoiceOption,
        sourceLang: String,
        targetLang: String,
        localTime: String = "",
        listener: WebSocketListener
    ): WebSocket {
        val cleanBase = VoicePreferencesRepository.normalizeBaseUrl(baseUrl)
        val wsBase = when {
            cleanBase.startsWith("https://", ignoreCase = true) ->
                "wss://" + cleanBase.removePrefix("https://").removePrefix("HTTPS://")
            cleanBase.startsWith("http://", ignoreCase = true) ->
                "ws://" + cleanBase.removePrefix("http://").removePrefix("HTTP://")
            else -> "wss://$cleanBase"
        }

        val qs = buildString {
            append("mode=").append(URLEncoder.encode(mode, "UTF-8"))
            append("&voice=").append(URLEncoder.encode(voice.id, "UTF-8"))
            append("&sourceLang=").append(URLEncoder.encode(sourceLang, "UTF-8"))
            append("&targetLang=").append(URLEncoder.encode(targetLang, "UTF-8"))
            append("&deviceId=").append(URLEncoder.encode(deviceId, "UTF-8"))
            if (localTime.isNotBlank()) {
                append("&localTime=").append(URLEncoder.encode(localTime, "UTF-8"))
            }
        }

        val request = Request.Builder()
            .url("$wsBase/ws/live?$qs")
            .withAuth(accessKey, backupApiKey)
            .build()

        return httpClient.newWebSocket(request, listener)
    }
}
