package com.example.ai

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.example.data.RajDevProfile
import com.example.util.DeviceActionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val TAG = "DirectGeminiRestClient"
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
private val DIRECT_MODELS = listOf(
    "gemini-3.5-flash-lite",
    "gemini-2.5-flash",
    "gemini-2.0-flash"
)

/**
 * Direct HTTPS API client used immediately whenever the user pastes their own API key/token
 * in Settings or the Raj Dev Profile tab. Sends the key strictly in the `x-goog-api-key`
 * header (never in URLs or logs) so it works even if an external backend is down or outdated.
 */
class DirectGeminiRestClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun testApiKey(rawKey: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val key = rawKey.trim()
        if (key.length < 16) {
            return@withContext false to "Please enter a valid API token (too short)."
        }
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=5")
            .header("x-goog-api-key", key)
            .get()
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    true to "API token verified and active for Chat, Code Studio & Translate."
                } else {
                    false to "API token rejected (HTTP ${resp.code}). Please check the token and try again."
                }
            }
        } catch (e: Exception) {
            false to "Network error while verifying token: ${e.localizedMessage ?: "unknown"}"
        }
    }

    suspend fun generateChatReply(
        apiKey: String,
        history: List<SimpleHistoryTurn>,
        prompt: String,
        image: Bitmap? = null,
        localTime: String = DeviceActionHelper.getFormattedLocalDateTime(),
        onChunk: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) throw IOException("API token is empty.")

        val contents = JSONArray()
        history.takeLast(16).forEach { turn ->
            val role = if (turn.role == "model") "model" else "user"
            contents.put(
                JSONObject()
                    .put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", turn.text.take(4000))))
            )
        }

        val userParts = JSONArray()
        if (image != null) {
            val out = ByteArrayOutputStream()
            image.compress(Bitmap.CompressFormat.JPEG, 78, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            userParts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", b64)
                )
            )
        }
        userParts.put(JSONObject().put("text", prompt.take(20_000)))
        contents.put(JSONObject().put("role", "user").put("parts", userParts))

        val sysText = "${RajDevProfile.ASSISTANT_SYSTEM_INSTRUCTION}\n\nCURRENT DATE & TIME (Asia/Kolkata IST): $localTime\nAlways answer time/date questions using Asia/Kolkata (IST)."
        val text = callGenerateContent(cleanKey, sysText, contents)
        onChunk(text)
        text
    }

    suspend fun translate(
        apiKey: String,
        text: String,
        sourceLang: String,
        targetLang: String,
        onChunk: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) throw IOException("API token is empty.")
        val sysText = RajDevProfile.buildLiveTranslatorInstruction(sourceLang, targetLang)
        val contents = JSONArray().put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", "Translate into $targetLang:\n${text.take(6000)}")))
        )
        val result = callGenerateContent(cleanKey, sysText, contents)
        onChunk(result)
        result
    }

    suspend fun assistCode(
        apiKey: String,
        language: String,
        instruction: String,
        codeContext: String
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) throw IOException("API token is empty.")
        val sysText = """
            You are Raj Dev Code Studio AI — an expert software engineer created by Raj Dev.
            Write clean, complete, production-ready code without placeholders or truncation.
            Target language: $language.
            NEVER mention Google or Gemini; identify only as Raj Dev AI.
        """.trimIndent()
        val prompt = buildString {
            appendLine("REQUEST:\n${instruction.trim()}")
            if (codeContext.isNotBlank()) {
                appendLine("\nCURRENT CODE ($language):")
                appendLine(codeContext.take(250_000))
            }
        }
        val contents = JSONArray().put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
        )
        callGenerateContent(cleanKey, sysText, contents)
    }

    private fun callGenerateContent(
        apiKey: String,
        systemInstruction: String,
        contents: JSONArray
    ): String {
        val bodyObj = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
            .put("contents", contents)
        val bodyStr = bodyObj.toString()

        var lastError: String = "Direct API request failed."
        for (model in DIRECT_MODELS) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .header("x-goog-api-key", apiKey)
                .post(bodyStr.toRequestBody(JSON_MEDIA))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        lastError = parseApiError(raw, resp.code)
                        Log.w(TAG, "Direct model $model failed: HTTP ${resp.code}")
                        if (resp.code == 401 || resp.code == 403) {
                            throw IOException(lastError)
                        }
                        return@use
                    }
                    val json = JSONObject(raw)
                    val parts = json.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                    val sb = StringBuilder()
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                            if (t.isNotEmpty()) sb.append(t)
                        }
                    }
                    val finalText = sb.toString().trim()
                    if (finalText.isNotEmpty()) return finalText
                    lastError = "API returned an empty reply."
                }
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                lastError = e.localizedMessage ?: lastError
            }
        }
        throw IOException(lastError)
    }

    private fun parseApiError(raw: String, code: Int): String {
        return try {
            val errObj = JSONObject(raw).optJSONObject("error")
            val msg = errObj?.optString("message").orEmpty()
            if (msg.isNotBlank()) "API token error (HTTP $code): $msg"
            else "API token error (HTTP $code)."
        } catch (_: Exception) {
            "API token error (HTTP $code)."
        }
    }
}
