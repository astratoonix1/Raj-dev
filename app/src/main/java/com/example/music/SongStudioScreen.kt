package com.example.music

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

private const val SONGPRESS_EMBED_URL = "https://webml-community-songpress-studio.static.hf.space/"
private const val SONGPRESS_BROWSER_URL = "https://huggingface.co/spaces/webml-community/songpress-studio"
private val SONG_MOODS = listOf(
    "Hindi Romantic",
    "Desi Rap",
    "Sad Ballad",
    "Lo-fi Chill",
    "Punjabi Beat",
    "English Pop"
)

/**
 * Song Studio integrating the live, free client-side Songpress Studio WebGPU app
 * paired with Raj Dev's AI Lyrics Generator so users can create structured lyrics
 * and paste them straight into Songpress to generate full songs.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SongStudioScreen(
    onGenerateLyrics: suspend (prompt: String) -> Result<String>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isPageLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    var showLyricsPanel by rememberSaveable { mutableStateOf(false) }
    var selectedMood by rememberSaveable { mutableStateOf("Hindi Romantic") }
    var songTopic by rememberSaveable { mutableStateOf("") }
    var generatedLyrics by rememberSaveable { mutableStateOf("") }
    var lyricsError by remember { mutableStateOf<String?>(null) }
    var isGeneratingLyrics by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Top Header Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("song_studio_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.song_studio_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.song_studio_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilledTonalButton(
                onClick = { showLyricsPanel = !showLyricsPanel },
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.testTag("song_studio_lyrics_toggle_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Lyrics", style = MaterialTheme.typography.labelMedium)
            }
            IconButton(
                onClick = {
                    loadError = null
                    isPageLoading = true
                    webViewRef?.reload()
                },
                modifier = Modifier.testTag("song_studio_reload_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Reload Song Studio",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            IconButton(
                onClick = { openInExternalBrowser(context, SONGPRESS_EMBED_URL) },
                modifier = Modifier.testTag("song_studio_open_browser_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = stringResource(R.string.song_studio_open_chrome),
                    tint = MaterialTheme.colorScheme.secondary
                )
            }
        }

        // Collapsible AI Lyrics Helper
        AnimatedVisibility(visible = showLyricsPanel) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.song_studio_lyrics_helper_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SONG_MOODS.forEach { mood ->
                            FilterChip(
                                selected = mood == selectedMood,
                                onClick = { selectedMood = mood },
                                label = { Text(mood, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = songTopic,
                            onValueChange = { songTopic = it },
                            placeholder = {
                                Text(
                                    "Song topic (e.g. dosti in Assam)",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("song_lyrics_topic_input")
                        )
                        Button(
                            onClick = {
                                val topic = songTopic.trim()
                                if (topic.isBlank() || isGeneratingLyrics) return@Button
                                isGeneratingLyrics = true
                                lyricsError = null
                                scope.launch {
                                    val prompt = buildString {
                                        appendLine("Write original, catchy song lyrics ready to paste into an AI music generator.")
                                        appendLine("Style / Mood: $selectedMood")
                                        appendLine("Topic: $topic")
                                        appendLine("First give a 1-line Style Prompt in English (genre, mood, instruments, BPM).")
                                        appendLine("Then write short, singable lyrics with [Verse 1], [Chorus], [Verse 2], [Outro] tags.")
                                        appendLine("Keep it concise so it fits a 1-2 minute song. Do not mention any AI brand names.")
                                    }
                                    val res = onGenerateLyrics(prompt)
                                    res.onSuccess { text ->
                                        generatedLyrics = text
                                    }.onFailure { err ->
                                        lyricsError = err.localizedMessage ?: "Could not generate lyrics."
                                    }
                                    isGeneratingLyrics = false
                                }
                            },
                            enabled = !isGeneratingLyrics && songTopic.isNotBlank(),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("song_lyrics_generate_button")
                        ) {
                            if (isGeneratingLyrics) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                            } else {
                                Text("Write")
                            }
                        }
                    }

                    if (!lyricsError.isNullOrBlank()) {
                        Text(
                            text = lyricsError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    if (generatedLyrics.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = generatedLyrics,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(120.dp)
                                        .verticalScroll(rememberScrollState())
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        onClick = {
                                            copyLyricsToClipboard(context, generatedLyrics)
                                            Toast.makeText(context, "Lyrics copied — paste into Song Studio", Toast.LENGTH_SHORT).show()
                                        },
                                        modifier = Modifier.testTag("song_lyrics_copy_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ContentCopy,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Copy Lyrics")
                                    }
                                    TextButton(onClick = { showLyricsPanel = false }) {
                                        Text("Hide")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Info chip noting on-device WebGPU + Chrome fallback
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.song_studio_webgpu_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                TextButton(
                    onClick = { openInExternalBrowser(context, SONGPRESS_EMBED_URL) },
                    modifier = Modifier.testTag("song_studio_hint_chrome_button")
                ) {
                    Text(
                        text = stringResource(R.string.song_studio_open_chrome),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }

        if (isPageLoading && loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(999.dp))
            )
        }

        // Live Songpress Studio WebView Container
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (!loadError.isNullOrBlank()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = loadError.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = {
                                loadError = null
                                isPageLoading = true
                                webViewRef?.loadUrl(SONGPRESS_EMBED_URL)
                            }) {
                                Text("Retry")
                            }
                            FilledTonalButton(
                                onClick = { openInExternalBrowser(context, SONGPRESS_BROWSER_URL) }
                            ) {
                                Text(stringResource(R.string.song_studio_open_chrome))
                            }
                        }
                    }
                }
            } else {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.cacheMode = WebSettings.LOAD_DEFAULT
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false

                            addJavascriptInterface(
                                SongDownloadBridge(ctx) { savedMessage ->
                                    scope.launch(Dispatchers.Main) {
                                        Toast.makeText(ctx, savedMessage, Toast.LENGTH_LONG).show()
                                    }
                                },
                                "RajDevSongBridge"
                            )

                            setDownloadListener { url, _, _, mimeType, _ ->
                                when {
                                    url.startsWith("blob:") -> {
                                        val safeMime = mimeType?.ifBlank { "audio/wav" } ?: "audio/wav"
                                        val ext = when {
                                            safeMime.contains("mpeg") || safeMime.contains("mp3") -> "mp3"
                                            safeMime.contains("ogg") -> "ogg"
                                            safeMime.contains("mp4") || safeMime.contains("m4a") -> "m4a"
                                            else -> "wav"
                                        }
                                        val fileName = "rajdev_song_${System.currentTimeMillis()}.$ext"
                                        val quotedUrl = JSONObject.quote(url)
                                        val quotedName = JSONObject.quote(fileName)
                                        val quotedMime = JSONObject.quote(safeMime)
                                        val js = """
                                            (function() {
                                              fetch($quotedUrl)
                                                .then(function(r) { return r.blob(); })
                                                .then(function(b) {
                                                  var fr = new FileReader();
                                                  fr.onloadend = function() {
                                                    var dataUrl = fr.result || "";
                                                    var base64 = dataUrl.split(",")[1] || "";
                                                    if (base64 && window.RajDevSongBridge) {
                                                      window.RajDevSongBridge.saveBase64Audio(base64, $quotedName, $quotedMime);
                                                    }
                                                  };
                                                  fr.readAsDataURL(b);
                                                })
                                                .catch(function() {});
                                            })();
                                        """.trimIndent()
                                        evaluateJavascript(js, null)
                                    }
                                    url.startsWith("https://") -> {
                                        openInExternalBrowser(ctx, url)
                                    }
                                }
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                    if (newProgress >= 100) isPageLoading = false
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isPageLoading = true
                                    loadError = null
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isPageLoading = false
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        isPageLoading = false
                                        loadError = "Could not load Song Studio. Check your internet connection or open it in Chrome."
                                    }
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val uri = request?.url ?: return true
                                    val scheme = uri.scheme?.lowercase().orEmpty()
                                    if (scheme != "https") return true
                                    val host = uri.host?.lowercase().orEmpty()
                                    val stayInside = host.endsWith("hf.space") || host.endsWith("huggingface.co")
                                    return if (stayInside) {
                                        false
                                    } else {
                                        openInExternalBrowser(ctx, uri.toString())
                                        true
                                    }
                                }
                            }

                            loadUrl(SONGPRESS_EMBED_URL)
                            webViewRef = this
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(18.dp))
                        .testTag("song_studio_webview")
                )
            }
        }
    }
}

private class SongDownloadBridge(
    private val context: Context,
    private val onStatus: (String) -> Unit
) {
    @JavascriptInterface
    fun saveBase64Audio(base64: String, fileName: String, mimeType: String) {
        if (base64.isBlank()) return
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val safeName = fileName.replace(Regex("""[^a-zA-Z0-9._-]"""), "_").take(64)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/RajDevSongs")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) }
                    onStatus("Saved to Downloads/RajDevSongs/$safeName")
                } else {
                    onStatus("Could not save audio file.")
                }
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "songs")
                dir.mkdirs()
                val out = File(dir, safeName)
                out.writeBytes(bytes)
                onStatus("Saved song: $safeName")
            }
        } catch (_: Exception) {
            onStatus("Could not save generated song.")
        }
    }
}

private fun copyLyricsToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("Raj Dev Song Lyrics", text))
}

private fun openInExternalBrowser(context: Context, url: String) {
    val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return
    if (!parsed.scheme.equals("https", ignoreCase = true)) return
    val intent = Intent(Intent.ACTION_VIEW, parsed).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
        .onFailure {
            Toast.makeText(context, "Could not open browser.", Toast.LENGTH_SHORT).show()
        }
}
