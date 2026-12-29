package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.music.bitchord.data.web.QuietWebChromeClient
import java.net.URLDecoder

private const val APPLE_MUSIC_LOGIN_URL = "https://music.apple.com/login"

private val APPLE_COOKIE_URLS = listOf(
    "https://music.apple.com",
    "https://amp-api.music.apple.com",
    "https://play.itunes.apple.com",
    "https://apple.com",
)

private val APPLE_LOGIN_HOST_SUFFIXES = listOf(
    "apple.com",
    "icloud.com",
    "mzstatic.com",
)

private fun isAppleLoginHost(uri: Uri?): Boolean {
    if (uri?.scheme != "https") return false
    val host = uri.host?.lowercase() ?: return false
    return APPLE_LOGIN_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
}

fun clearAppleMusicWebSession() {
    val cookies = CookieManager.getInstance()
    for (url in APPLE_COOKIE_URLS) {
        val names = cookies.getCookie(url)?.split(";")
            ?.map { it.substringBefore("=").trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        for (name in names) {
            val expired = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
            cookies.setCookie(url, expired)
            cookies.setCookie(url, "$expired; Domain=.apple.com")
        }
    }
    cookies.flush()
    runCatching {
        val storage = WebStorage.getInstance()
        APPLE_COOKIE_URLS.forEach { storage.deleteOrigin(it) }
    }
}

private fun extractMediaUserToken(): String? {
    val cookies = CookieManager.getInstance()
    for (url in APPLE_COOKIE_URLS) {
        val raw = cookies.getCookie(url) ?: continue
        val pair = raw.split(";")
            .map { it.trim() }
            .firstOrNull { it.startsWith("media-user-token=") }
            ?: continue
        val value = pair.substringAfter("media-user-token=").trim()
        if (value.isNotEmpty()) {
            return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }
    }
    return null
}

/**
 * In-app Apple Music sign-in. Captures `media-user-token` from music.apple.com cookies
 * once the subscriber completes sign-in.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AppleMusicLoginScreen(
    onConnected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = browserUserAgent(settings.userAgentString)
                setBackgroundColor(0xFF121212.toInt())
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                webChromeClient = QuietWebChromeClient()
                var sent = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val url = request?.url ?: return false
                        return !isAppleLoginHost(url)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        canGoBack = view?.canGoBack() == true
                        if (sent) return
                        val token = extractMediaUserToken()
                        if (!token.isNullOrBlank()) {
                            sent = true
                            onConnected(token)
                        }
                    }
                }
                loadUrl(APPLE_MUSIC_LOGIN_URL)
                webView = this
            }
        },
        onRelease = { it.destroy() },
    )

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }
}
