package com.example.hub

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

private const val TAG = "AndroidHubBridge"
private const val MAX_PNG_BYTES = 10 * 1024 * 1024 // 10 MB safety cap

/**
 * Secure JavaScript bridge exposed to the bundled local HTML5 Canvas Match & Poster Studio
 * as `window.AndroidBridge`.
 *
 * Exposes:
 * - AndroidBridge.showInterstitial()
 * - AndroidBridge.showRewardedAd(featureKey)
 * - AndroidBridge.savePosterPng(base64Data, filename)
 * - AndroidBridge.sharePosterPng(base64Data, filename, title)
 * - AndroidBridge.getStudioStateJson()
 */
class AndroidHubBridge(
    private val context: Context,
    private val provideStudioJson: () -> String,
    private val onShowInterstitial: () -> Unit,
    private val onShowRewardedAd: (featureKey: String) -> Unit,
    private val onStatusMessage: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun getStudioStateJson(): String {
        return try {
            provideStudioJson()
        } catch (e: Exception) {
            Log.e(TAG, "getStudioStateJson failed", e)
            "{}"
        }
    }

    @JavascriptInterface
    fun showInterstitial() {
        mainHandler.post {
            onShowInterstitial()
        }
    }

    @JavascriptInterface
    fun showRewardedAd(featureKey: String?) {
        val safeKey = when (featureKey?.trim()) {
            "bracket_16", "poster_themes", "premium_badges" -> featureKey.trim()
            else -> "poster_themes"
        }
        mainHandler.post {
            onShowRewardedAd(safeKey)
        }
    }

    @JavascriptInterface
    fun savePosterPng(base64Data: String?, rawFilename: String?) {
        val pngBytes = decodeAndValidatePng(base64Data)
        if (pngBytes == null) {
            postMessage("Could not save poster: invalid image data.")
            return
        }
        val safeName = sanitizeFilename(rawFilename)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/RajDevStudio")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore insert returned null.")
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(pngBytes)
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                postMessage("Poster saved to Pictures/RajDevStudio/$safeName")
            } else {
                val outDir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "RajDevStudio")
                if (!outDir.exists()) outDir.mkdirs()
                val outFile = resolveSafeChild(outDir, safeName)
                    ?: throw SecurityException("Unsafe filename")
                FileOutputStream(outFile).use { it.write(pngBytes) }
                postMessage("Poster saved: ${outFile.name}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save PNG poster", e)
            postMessage("Failed to save poster: ${e.localizedMessage ?: "unknown error"}")
        }
    }

    @JavascriptInterface
    fun sharePosterPng(base64Data: String?, rawFilename: String?, shareTitle: String?) {
        val pngBytes = decodeAndValidatePng(base64Data)
        if (pngBytes == null) {
            postMessage("Could not share poster: invalid image data.")
            return
        }
        val safeName = sanitizeFilename(rawFilename)
        val safeTitle = (shareTitle ?: "Raj Dev Match Poster").trim().take(80)

        try {
            val postersDir = File(context.cacheDir, "posters")
            if (!postersDir.exists()) postersDir.mkdirs()
            val outFile = resolveSafeChild(postersDir, safeName)
                ?: throw SecurityException("Unsafe filename")
            FileOutputStream(outFile).use { it.write(pngBytes) }

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, safeTitle)
                putExtra(Intent.EXTRA_TEXT, safeTitle)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Share Match Poster").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            mainHandler.post {
                context.startActivity(chooser)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to share PNG poster", e)
            postMessage("Failed to share poster: ${e.localizedMessage ?: "unknown error"}")
        }
    }

    private fun decodeAndValidatePng(rawBase64: String?): ByteArray? {
        if (rawBase64.isNullOrBlank()) return null
        val cleaned = rawBase64.substringAfter("base64,", rawBase64).trim()
        if (cleaned.length > MAX_PNG_BYTES * 2) return null
        return try {
            val bytes = Base64.decode(cleaned, Base64.DEFAULT)
            if (bytes.size < 8 || bytes.size > MAX_PNG_BYTES) return null
            // Verify PNG magic signature: 89 50 4E 47 0D 0A 1A 0A
            val isPng = bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte()
            if (isPng) bytes else null
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeFilename(raw: String?): String {
        val base = (raw ?: "rajdev_poster")
            .lowercase()
            .replace(Regex("[^a-z0-9_-]"), "_")
            .trim('_')
            .take(40)
            .ifBlank { "rajdev_poster" }
        return "${base}_${System.currentTimeMillis() % 100000}.png"
    }

    private fun resolveSafeChild(baseDir: File, fileName: String): File? {
        val canonicalBase = baseDir.canonicalFile
        val target = File(canonicalBase, fileName).canonicalFile
        val prefix = canonicalBase.path + File.separator
        return if (target.path.startsWith(prefix)) target else null
    }

    private fun postMessage(msg: String) {
        mainHandler.post {
            onStatusMessage(msg)
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }
}
