package com.example.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
private val VISION_MODELS = listOf(
    "gemini-2.5-flash",
    "gemini-3.5-flash-lite",
    "gemini-2.0-flash"
)
private val NANO_BANANA_MODELS = listOf(
    "gemini-3.1-flash-image",
    "gemini-2.5-flash-image",
    "gemini-2.5-flash-image-preview",
    "gemini-nano-banana-2.1",
    "gemini-nano-banana-3"
)

data class GeneratedImageResult(
    val bitmap: Bitmap,
    val bytes: ByteArray,
    val mimeType: String,
    val caption: String,
    val modelUsed: String
)

/**
 * Direct HTTPS API client used immediately whenever the user pastes their own API key/token
 * in Settings or the Raj Dev Profile tab. Sends the key strictly in the `x-goog-api-key`
 * header (never in URLs or logs) so Chat, Vision, Code Studio, Translate, and Nano Banana
 * Image Generation work reliably even if an external backend is down or outdated.
 */
class DirectGeminiRestClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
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
                    true to "API token verified — active for Chat, Vision, Code Studio & Nano Banana."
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
            val b64 = encodeBitmapJpegBase64(image, maxSide = 1024, quality = 84)
            userParts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", b64)
                )
            )
        }
        userParts.put(JSONObject().put("text", prompt.take(20_000)))
        contents.put(JSONObject().put("role", "user").put("parts", userParts))

        val sysText = "${RajDevProfile.ASSISTANT_SYSTEM_INSTRUCTION}\n\nCURRENT DATE & TIME (Asia/Kolkata IST): $localTime\nAlways answer time/date questions using Asia/Kolkata (IST). When an image is attached, examine it carefully and follow the user's exact analysis mode and language request."
        val models = if (image != null) VISION_MODELS else DIRECT_MODELS
        val text = callGenerateContent(cleanKey, sysText, contents, models)
        onChunk(text)
        text
    }

    /**
     * Generates or edits an image using Nano Banana models via the user's API token.
     */
    suspend fun generateImageWithNanoBanana(
        apiKey: String,
        prompt: String,
        style: String = "Realistic",
        aspectRatio: String = "1:1",
        referenceImage: Bitmap? = null
    ): GeneratedImageResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            throw IOException("Please add your API token in Raj Dev Profile first to generate images.")
        }

        val fullPrompt = buildString {
            append(prompt.trim())
            if (style.isNotBlank() && !style.equals("None", ignoreCase = true)) {
                append(". Style: $style, high detail, crisp lighting, clean composition.")
            }
        }

        val parts = JSONArray()
        if (referenceImage != null) {
            val b64 = encodeBitmapJpegBase64(referenceImage, maxSide = 1024, quality = 85)
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", b64)
                )
            )
        }
        parts.put(JSONObject().put("text", fullPrompt))

        val bodyObj = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", parts)
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
                    .put(
                        "imageConfig",
                        JSONObject().put("aspectRatio", aspectRatio.ifBlank { "1:1" })
                    )
            )
        val bodyStr = bodyObj.toString()

        var lastError = "Image generation failed. Please try again."
        for (model in NANO_BANANA_MODELS) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .header("x-goog-api-key", cleanKey)
                .post(bodyStr.toRequestBody(JSON_MEDIA))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        lastError = parseApiError(raw, resp.code)
                        Log.w(TAG, "Nano Banana model $model failed: HTTP ${resp.code}")
                        if (resp.code == 401 || resp.code == 403) {
                            throw IOException(lastError)
                        }
                        return@use
                    }
                    val json = JSONObject(raw)
                    val respParts = json.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                    var caption = ""
                    var imgBytes: ByteArray? = null
                    var imgMime = "image/png"
                    if (respParts != null) {
                        for (i in 0 until respParts.length()) {
                            val p = respParts.optJSONObject(i) ?: continue
                            val txt = p.optString("text")
                            if (txt.isNotBlank()) {
                                caption = if (caption.isBlank()) txt.trim() else "$caption\n${txt.trim()}"
                            }
                            val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data")
                            if (inline != null) {
                                val data = inline.optString("data")
                                val mime = inline.optString("mimeType").ifBlank { inline.optString("mime_type") }
                                if (data.isNotBlank() && imgBytes == null) {
                                    imgBytes = Base64.decode(data, Base64.DEFAULT)
                                    if (mime.isNotBlank()) imgMime = mime
                                }
                            }
                        }
                    }
                    if (imgBytes != null && imgBytes.isNotEmpty()) {
                        val bmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.size)
                        if (bmp != null) {
                            return@withContext GeneratedImageResult(
                                bitmap = bmp,
                                bytes = imgBytes,
                                mimeType = imgMime,
                                caption = caption,
                                modelUsed = model
                            )
                        }
                    }
                    lastError = if (caption.isNotBlank()) caption else "Model returned text only without an image."
                }
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                lastError = e.localizedMessage ?: lastError
            }
        }
        throw IOException(lastError)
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
        val result = callGenerateContent(cleanKey, sysText, contents, DIRECT_MODELS)
        onChunk(result)
        result
    }

    suspend fun assistCode(
        apiKey: String,
        language: String,
        instruction: String,
        codeContext: String,
        projectMode: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) throw IOException("API token is empty.")
        val sysText = if (projectMode) {
            """
            You are Raj Dev Code Studio AI — an expert software architect created by Raj Dev.
            Generate a complete, ready-to-run project broken into separate files.
            ALWAYS output EVERY file using this EXACT delimiter format with NO markdown backticks around the markers:
            ===FILE: filename.ext===
            <full complete file content>
            ===END_FILE===
            Rules:
            - Create clean, complete, working files with zero placeholders or TODOs.
            - Use simple relative filenames (e.g. index.html, style.css, app.js, main.py, requirements.txt).
            - After the last ===END_FILE===, you may write a short 1-2 line summary.
            - Primary language/stack preference: $language.
            - NEVER mention Google or Gemini; identify only as Raj Dev AI.
            """.trimIndent()
        } else {
            """
            You are Raj Dev Code Studio AI — an expert software engineer created by Raj Dev.
            Write clean, complete, production-ready code without placeholders or truncation.
            If the user asks to create multiple files, output each file strictly using:
            ===FILE: filename.ext===
            <complete file content>
            ===END_FILE===
            Target language: $language.
            NEVER mention Google or Gemini; identify only as Raj Dev AI.
            """.trimIndent()
        }
        val prompt = buildString {
            appendLine("REQUEST:\n${instruction.trim()}")
            if (codeContext.isNotBlank() && !projectMode) {
                appendLine("\nCURRENT CODE ($language):")
                appendLine(codeContext.take(250_000))
            }
        }
        val contents = JSONArray().put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
        )
        callGenerateContent(cleanKey, sysText, contents, DIRECT_MODELS)
    }

    private fun encodeBitmapJpegBase64(bitmap: Bitmap, maxSide: Int, quality: Int): String {
        val safeBitmap = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.HARDWARE
        ) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
        } else {
            bitmap
        }
        val largest = maxOf(safeBitmap.width, safeBitmap.height)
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
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== safeBitmap && scaled !== bitmap) scaled.recycle()
        if (safeBitmap !== bitmap) safeBitmap.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun callGenerateContent(
        apiKey: String,
        systemInstruction: String,
        contents: JSONArray,
        models: List<String>
    ): String {
        val bodyObj = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
            .put("contents", contents)
        val bodyStr = bodyObj.toString()

        var lastError = "Direct API request failed."
        for (model in models) {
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
