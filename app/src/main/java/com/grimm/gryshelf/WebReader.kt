package com.grimm.gryshelf

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile

// Sandboxed offline WebView reader (DOCX/XLSX/PPTX/PDF).
// Only https://gryshelf.local/{viewer assets,doc} is served; everything else empty.
// No network permission in manifest; blockNetworkLoads + CSP in viewer.html.
fun zipPreflight(file: File): String? = try {
    ZipFile(file).use { z ->
        if (z.size() > 4000) return "Too many entries in this file."
        var total = 0L; var comp = 0L
        val e = z.entries()
        while (e.hasMoreElements()) { val en = e.nextElement()
            if (en.size < 0) return "This file hides its expanded size; not opened."
            total += en.size; if (en.compressedSize > 0) comp += en.compressedSize
            if (en.size > 200L * 1024 * 1024) return "A part of this file is too large."
        }
        if (comp > 0 && total / comp > 200) return "This file expands suspiciously; not opened."
        if (total > 600L * 1024 * 1024) "This file expands too large to open safely." else null
    }
} catch (t: Throwable) { if (file.name.substringAfterLast(".","").lowercase() in setOf("docx","xlsx","pptx","epub")) "This file is damaged or not a real document." else null }

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebDocReader(db: Db, doc: Doc, file: File, jumpTo: Int?, chromeVisible: Boolean = true,
                 onChrome: (Boolean) -> Unit = {}, onPosition: (String) -> Unit) {
    val ctx = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    val startPos = doc.progress.substringBefore("/").toIntOrNull() ?: 0
    LaunchedEffect(jumpTo) {
        if (jumpTo != null) webView?.evaluateJavascript("window.GS && GS.goTo($jumpTo)", null)
    }
    // Kotlin top bar and JS bottom bar hide/show together
    LaunchedEffect(chromeVisible) {
        webView?.evaluateJavascript("window.GS && GS.setChrome($chromeVisible)", null)
    }
    DisposableEffect(Unit) {
        onDispose {
            webView?.apply { stopLoading(); loadUrl("about:blank"); removeAllViews(); destroy() }
            webView = null
        }
    }
    AndroidView(factory = { c ->
        WebView(c).apply {
            webView = this
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.builtInZoomControls = false // JS pinch transform-preview owns zoom (viewer.js)
            settings.setSupportZoom(false)
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            addJavascriptInterface(object {
                @JavascriptInterface fun event(json: String) {
                    try {
                        val o = JSONObject(json)
                        if (o.optString("kind") == "chrome") {
                            onChrome(o.optBoolean("visible", true))
                        } else if (o.optString("kind") == "position") {
                            val pos = o.optString("pos")
                            if (pos.length <= 24 && pos.matches(Regex("[0-9]+(/[0-9]+)?"))) { db.setProgress(doc.uri, pos); onPosition(pos) }
                        }
                    } catch (t: Throwable) { ErrLog.add("viewer-event", t) }
                }
            }, "GryShelf")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                    val url = req.url
                    if (url.host != "gryshelf.local") {
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                    val path = (url.path ?: "").trimStart('/')
                    return try {
                        when {
                            path == "doc" -> WebResourceResponse(mimeOf(doc.type), null, file.inputStream())
                            path.startsWith("viewer/") && !path.contains("..") -> {
                                val mime = when {
                                    path.endsWith(".html") -> "text/html"
                                    path.endsWith(".js") || path.endsWith(".mjs") -> "text/javascript"
                                    path.endsWith(".css") -> "text/css"
                                    else -> "application/octet-stream"
                                }
                                WebResourceResponse(mime, "utf-8", ctx.assets.open(path))
                            }
                            else -> WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        }
                    } catch (t: Throwable) {
                        ErrLog.add("viewer-serve", t)
                        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean = true
            }
            setBackgroundColor(android.graphics.Color.BLACK)
            loadUrl("https://gryshelf.local/viewer/viewer.html?type=${doc.type}&pos=$startPos")
        }
    }, modifier = Modifier.fillMaxSize())
}

