package com.example.hub.ui

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import com.example.hub.AndroidHubBridge
import com.example.hub.HubUiState
import com.example.hub.HubViewModel
import org.json.JSONObject

private const val STUDIO_ASSET_URL = "file:///android_asset/match_studio/index.html"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PosterStudioTab(
    uiState: HubUiState,
    hubViewModel: HubViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val bridge = remember(context, hubViewModel) {
        AndroidHubBridge(
            context = context,
            provideStudioJson = { hubViewModel.buildStudioPayloadJson() },
            onShowInterstitial = { hubViewModel.triggerInterstitialHook() },
            onShowRewardedAd = { featureKey ->
                val (title, desc) = when (featureKey) {
                    "poster_themes" -> "Unlock Pro Poster Themes" to "Unlock Royal Gold, Neon Violet & Pro Obsidian match poster themes."
                    "premium_badges" -> "Unlock Premium Poster Badges" to "Unlock MVP Edition, Pro League & Champion ribbon badges."
                    else -> "Unlock 16-Player Brackets" to "Unlock 16-player knockout tournament brackets."
                }
                hubViewModel.requestRewardedAd(featureKey, title, desc)
            },
            onStatusMessage = { msg -> hubViewModel.showNotice(msg) }
        )
    }

    // Push updated scoreboard & unlock states to the HTML5 Canvas Studio whenever state changes
    LaunchedEffect(uiState.studioSyncRevision) {
        val wv = webViewRef ?: return@LaunchedEffect
        val escapedJson = JSONObject.quote(hubViewModel.buildStudioPayloadJson())
        wv.evaluateJavascript("window.syncFromAndroid && window.syncFromAndroid($escapedJson);", null)
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                removeJavascriptInterface("AndroidBridge")
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("poster_studio_webview_container")
    ) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = false
                    settings.allowFileAccess = true
                    @Suppress("DEPRECATION")
                    settings.allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    settings.allowUniversalAccessFromFileURLs = false
                    settings.allowContentAccess = false
                    settings.setSupportZoom(false)

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val url = request?.url?.toString().orEmpty()
                            // Strictly confine WebView to bundled offline studio asset
                            return url != STUDIO_ASSET_URL
                        }
                    }

                    addJavascriptInterface(bridge, "AndroidBridge")
                    loadUrl(STUDIO_ASSET_URL)
                    webViewRef = this
                }
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}
