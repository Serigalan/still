package com.kongeskog.still.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mudita.mmd.components.text.TextMMD

/** What a web screen shows: a page from the web, or an HTML file someone sent. */
sealed interface WebContent {
    data class Page(val url: String) : WebContent

    /** Shown without scripts and without loading anything from the network; a link opens as a [Page]. */
    data class File(val name: String, val html: String) : WebContent
}

/**
 * A web page inside Still. Back goes back a page while there is one. The volume keys page through
 * it like the other screens. Pages from the web may run scripts; a sent HTML file may not, and
 * cannot reach the network, so opening one tells nobody that it was read.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen(content: WebContent, onBack: () -> Unit, onLink: (String) -> Unit) {
    val start = when (content) {
        is WebContent.Page -> hostOf(content.url)
        is WebContent.File -> content.name
    }
    var title by remember(content) { mutableStateOf(start) }
    var label by remember(content) { mutableStateOf<String?>(null) }
    var failed by remember(content) { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val back: () -> Unit = {
        val view = web
        if (view != null && view.canGoBack()) view.goBack() else onBack()
    }
    BackHandler(onBack = back)
    PagedByKeys { forward -> web?.let { if (forward) it.pageDown(false) else it.pageUp(false) } }
    Screen(title, back, label) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { context ->
                    // A phone without Android's web engine gets the message below instead of a crash.
                    runCatching { WebView(context) }.getOrElse {
                        failed = true
                        return@AndroidView android.view.View(context)
                    }.apply {
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.setGeolocationEnabled(false)
                        settings.mediaPlaybackRequiresUserGesture = true
                        when (content) {
                            is WebContent.Page -> {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                            }
                            is WebContent.File -> {
                                settings.javaScriptEnabled = false
                                settings.blockNetworkLoads = true
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val uri = request.url
                                return when (uri.scheme?.lowercase()) {
                                    "http", "https" -> if (content is WebContent.File) {
                                        onLink(uri.toString())
                                        true
                                    } else {
                                        false
                                    }
                                    // Mail, phone numbers and places belong to the apps for them.
                                    "mailto", "tel", "sms", "geo" -> {
                                        runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                        true
                                    }
                                    else -> true
                                }
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                failed = false
                                if (content is WebContent.Page && url != null) title = hostOf(url)
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                if (content !is WebContent.Page || url == null) return
                                val host = hostOf(url)
                                val named = view.title?.takeIf { it.isNotBlank() && !url.contains(it) }
                                title = named ?: host
                                label = if (named != null) host else null
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) failed = true
                            }
                        }
                        when (content) {
                            is WebContent.Page -> loadUrl(content.url)
                            is WebContent.File -> loadDataWithBaseURL(null, content.html, "text/html", "utf-8", null)
                        }
                        web = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { view ->
                    if (view is WebView) {
                        view.stopLoading()
                        view.destroy()
                        if (web === view) web = null
                    }
                },
            )
            if (failed) {
                TextMMD(
                    stringResource(R.string.page_not_loaded),
                    Modifier.fillMaxSize().background(Color.White).padding(16.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

/** The site a link leads to, as the title of a page that has none yet. */
fun hostOf(url: String): String =
    runCatching { Uri.parse(url).host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotBlank() } ?: url

private val LinkPattern = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"]+""")
private const val TRAILING = ".,;:!?'\")]}>"

/**
 * The web links in a message, with what each opens: written out with "http", or starting with
 * "www.". A full stop or bracket closing the sentence is not part of the link.
 */
fun findLinks(text: String): List<Pair<IntRange, String>> = LinkPattern.findAll(text).mapNotNull { match ->
    val first = match.range.first
    var end = match.range.last + 1
    while (end > first && text[end - 1] in TRAILING) {
        val part = text.substring(first, end)
        // "(see https://x.org/a_(b))": the last bracket closes one opened inside the link.
        if (text[end - 1] == ')' && part.count { it == '(' } >= part.count { it == ')' }) break
        end--
    }
    val raw = text.substring(first, end)
    val url = if (raw.startsWith("www.", ignoreCase = true)) "https://$raw" else raw
    if (raw.length < 8 || hostOf(url) == url) null else (first until end) to url
}.toList()
