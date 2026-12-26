package com.grimm.gryshelf

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

@Composable
fun ReaderScreen(db: Db, doc: Doc, onBack: () -> Unit, onEdit: () -> Unit = {}) {
    val ctx = LocalContext.current
    var file by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf("") }
    var position by remember { mutableStateOf(doc.progress) }
    var showMarks by remember { mutableStateOf(false) }
    var marks by remember { mutableStateOf(db.bookmarks(doc.uri)) }
    var jumpTo by remember { mutableStateOf<Int?>(null) }
    // Reader chrome: auto-hide 1.2s, scroll hides, center-tap toggles (JS bridge
    // for WebView readers). Tiny handle remains so chrome is always recoverable.
    var chromeVisible by remember { mutableStateOf(true) }
    var chromeTick by remember { mutableStateOf(0) }
    LaunchedEffect(chromeVisible, chromeTick, showMarks) {
        if (chromeVisible && !showMarks) { kotlinx.coroutines.delay(1200); chromeVisible = false }
    }
    fun pokeChrome() { chromeVisible = true; chromeTick++ }
    var jumpKey by remember { mutableStateOf(0) }
    DisposableEffect(Unit) {
        val act = ctx as? android.app.Activity
        act?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { act?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(doc.uri) {
        file = withContext(Dispatchers.IO) { copyToCache(ctx, doc.uri, doc.ext.ifBlank { "bin" }) }
        if (file == null) error = "Could not open this file. It may have moved; rescan from Home."
        else if (doc.type in setOf("DOCX","XLSX","PPTX","EPUB")) {
            val bad = withContext(Dispatchers.IO) { zipPreflight(file!!) }
            if (bad != null) error = bad
        }
    }
    Box(Modifier.fillMaxSize().background(T.bg)) {
      if (doc.type == "PDF") Box(
          Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 64.dp)
              .background(T.accent, RoundedCornerShape(999.dp))
              .clickable { onEdit() }
              .semantics { role = Role.Button; contentDescription = "Edit PDF, redact and form tools" }
              .padding(horizontal = 18.dp, vertical = 12.dp)) {
          Txt("Edit PDF", 15, T.onAccent, bold = true)
      }
      Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (chromeVisible) Row(verticalAlignment = Alignment.CenterVertically) {
            IconBtn(GIcon.Back, "Back") { onBack() }
            Icon(typeIcon(doc.type), T.icon, 20); Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Txt(doc.displayTitle, 14, Paper, bold = true, maxLines = 1)
                Txt(doc.type, 10, Dim)
            }
            IconBtn(GIcon.List, "Marks") { marks = db.bookmarks(doc.uri); showMarks = !showMarks }
            Spacer(Modifier.width(8.dp))
            IconBtn(GIcon.Bookmark, "Mark",
                tint = if (marks.any { it.position == position && position.isNotBlank() }) T.text else T.text2) {
                val cur = position.substringBefore("/").toIntOrNull() ?: 0
                val label = when (doc.type) {
                    "EPUB" -> "Chapter ${cur + 1}"; "PPTX" -> "Slide ${cur + 1}"
                    "XLSX" -> "Sheet ${cur + 1}"; else -> "Page ${cur + 1}"
                }
                if (marks.any { it.position == position }) {
                    Toast.makeText(ctx, "Already bookmarked $label", Toast.LENGTH_SHORT).show()
                } else {
                    db.addBookmark(doc.uri, doc.displayTitle, label, position)
                    marks = db.bookmarks(doc.uri)
                    Toast.makeText(ctx, "Bookmarked $label", Toast.LENGTH_SHORT).show()
                }
            }
            Spacer(Modifier.width(8.dp))
            IconBtn(GIcon.Share, "Open in") {
                try {
                    val parsed = Uri.parse(doc.uri)
                    val shareUri = if (parsed.scheme == "file") androidx.core.content.FileProvider.getUriForFile(ctx, "com.grimm.gryshelf.files", File(parsed.path!!)) else parsed
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(shareUri, mimeOf(doc.type))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(intent, "Open with"))
                } catch (t: Throwable) {
                    ErrLog.add("open-external", t)
                    Toast.makeText(ctx, "No other app can open this", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (showMarks && chromeVisible) {
            Column(Modifier.fillMaxWidth()) {
                Hairline()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(GIcon.Bookmark, T.icon, 18); Spacer(Modifier.width(8.dp))
                    Txt("Bookmarks", 13, Paper, bold = true)
                    Spacer(Modifier.weight(1f))
                    IconBtn(GIcon.Close, "Close bookmarks") { showMarks = false }
                }
                if (marks.isEmpty()) Txt("None yet.", 12, Dim)
                marks.forEachIndexed { mi, b ->
                    if (mi > 0) Hairline()
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable {
                            val idx = b.position.substringBefore("/").toIntOrNull() ?: 0
                            jumpTo = idx; jumpKey++
                            db.setProgress(doc.uri, b.position); position = b.position
                            showMarks = false
                            Toast.makeText(ctx, "Jumped to ${b.label}", Toast.LENGTH_SHORT).show()
                        }.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(GIcon.Bookmark, T.icon, 18); Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Txt(b.label.ifBlank { "Bookmark" }, 13, Paper, bold = true, maxLines = 1)
                            Txt(timeAgo(b.created), 11, Dim)
                        }
                        IconBtn(GIcon.Close, "Delete bookmark") {
                            db.deleteBookmark(b.id); marks = db.bookmarks(doc.uri)
                        }
                    }
                }
                Hairline()
            }
            Spacer(Modifier.height(8.dp))
        }
        when {
            error.isNotBlank() -> Txt(error, 14, Dim)
            file == null -> Txt("Opening...", 14, Dim)
            else -> Box(Modifier.weight(1f).fillMaxWidth()) {
              key(jumpKey, doc.type) { when (doc.type) {
                "DOCX", "XLSX", "PPTX" -> {
                    val parsed = Uri.parse(doc.uri)
                    val officeFile = if (parsed.scheme == "file" && parsed.path != null) File(parsed.path!!) else file!!
                    OfficeLauncher(db, doc.copy(progress = position), officeFile, jumpTo,
                        onDone = onBack) { position = it }
                }
                "PDF" -> WebDocReader(db, doc.copy(progress = position), file!!, jumpTo, chromeVisible,
                    onChrome = { v -> if (v) pokeChrome() else chromeVisible = false }) { position = it }
                "EPUB" -> EpubReader(db, doc.copy(progress = position), file!!,
                    onScrollHide = { chromeVisible = false }) { position = it }
                else -> TextReader(db, doc, file!!,
                    onScrollHide = { chromeVisible = false }) { position = it }
              } }
            }
        }
      }
      if (!chromeVisible) Box(Modifier.align(Alignment.TopCenter).width(120.dp).height(48.dp)
          .clickable { pokeChrome() }
          .semantics { role = Role.Button; contentDescription = "Show reader controls" }, contentAlignment = Alignment.Center) {
          Box(Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(999.dp)).background(T.s4))
      }
    }
}

@Composable
fun PdfReader(db: Db, doc: Doc, file: File, onPosition: (String) -> Unit = {}) {
    var page by remember { mutableStateOf(doc.progress.substringBefore("/").toIntOrNull() ?: 0) }
    var count by remember { mutableStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var zoom by remember { mutableStateOf(1f) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(file, page, zoom) {
        val result = withContext(Dispatchers.IO) {
            try {
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(fd)
                count = renderer.pageCount
                val p = page.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))
                val pg = renderer.openPage(p)
                val w = (1080 * zoom).toInt().coerceAtMost(2160)
                val h = (w.toFloat() * pg.height / pg.width).toInt().coerceAtMost(3200)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                pg.close(); renderer.close(); fd.close()
                bmp
            } catch (t: Throwable) { ErrLog.add("pdf", t); error = "${t.javaClass.simpleName}: ${t.message}"; null }
        }
        bitmap = result
        val prog = if (count > 0) "$page/$count" else page.toString()
        db.setProgress(doc.uri, prog); onPosition(prog)
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconAction(GIcon.Back, "Prev", caption = false, enabled = page > 0) { if (page > 0) page-- }
            Txt("Page ${page + 1} / $count", 13, Dim)
            IconAction(GIcon.Chevron, "Next", caption = false, enabled = page < count - 1) { if (page < count - 1) page++ }
            IconAction(GIcon.ZoomOut, "Zoom out", caption = false, enabled = zoom > 0.5f) { zoom = (zoom - 0.25f).coerceAtLeast(0.5f) }
            IconAction(GIcon.ZoomIn, "Zoom in", caption = false, enabled = zoom < 2f) { zoom = (zoom + 0.25f).coerceAtMost(2f) }
        }
        Spacer(Modifier.height(8.dp))
        if (error.isNotBlank()) Txt(error, 14, Dim)
        bitmap?.let { bmp ->
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                Image(bmp.asImageBitmap(), "page ${page + 1}",
                    Modifier.width((360 * zoom).dp), contentScale = ContentScale.FillWidth)
            }
        }
    }
}

@Composable
fun EpubReader(db: Db, doc: Doc, file: File, onScrollHide: () -> Unit = {}, onPosition: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    var spine by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var chapter by remember { mutableStateOf(doc.progress.substringBefore("/").toIntOrNull() ?: 0) }
    var html by remember { mutableStateOf("") }
    var fontSize by remember { mutableStateOf(18) }
    var theme by remember { mutableStateOf(0) } // 0 dark, 1 light, 2 sepia
    var showToc by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            try {
                val meta = JSONObject(Native.nativeEpubMeta(file.absolutePath))
                if (meta.has("error")) error = meta.optString("error")
                else {
                    val arr = meta.optJSONArray("spine")
                    val list = mutableListOf<Pair<String, String>>()
                    if (arr != null) for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        list.add(o.optString("href") to o.optString("title"))
                    }
                    spine = list
                    if (chapter >= list.size) chapter = 0
                }
            } catch (t: Throwable) { ErrLog.add("epub-open", t); error = "${t.javaClass.simpleName}: ${t.message}" }
        }
    }
    LaunchedEffect(file, chapter, spine) {
        if (spine.isEmpty()) return@LaunchedEffect
        val href = spine[chapter.coerceIn(0, spine.size - 1)].first
        html = withContext(Dispatchers.IO) {
            var body = Native.nativeEpubChapter(file.absolutePath, href)
            // extract + rewrite images
            val imgDir = File(ctx.cacheDir, "epub-${hash(doc.uri)}").apply { mkdirs() }
            val regex = Regex("""(src\s*=\s*["'])([^"']+)(["'])""")
            body = regex.replace(body) { m ->
                val src = m.groupValues[2]
                if (src.startsWith("http") || src.startsWith("data:")) m.value
                else {
                    val entry = resolveEntry(href.substringBeforeLast('/', ""), src)
                    val out = File(imgDir, hash(entry) + "." + entry.substringAfterLast('.', "img"))
                    if (!out.exists()) Native.nativeExtractEntry(file.absolutePath, entry, out.absolutePath)
                    m.groupValues[1] + "file://" + out.absolutePath + m.groupValues[3]
                }
            }
            body
        }
        db.setProgress(doc.uri, "$chapter/${spine.size}"); onPosition("$chapter/${spine.size}")
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(GIcon.Back, "Prev", caption = false, enabled = chapter > 0) { if (chapter > 0) chapter-- }
            Txt("${chapter + 1} / ${spine.size}", 13, Dim)
            IconAction(GIcon.Chevron, "Next", caption = false, enabled = chapter < spine.size - 1) { if (chapter < spine.size - 1) chapter++ }
            IconAction(GIcon.List, "Chapters", selected = showToc, selectable = true) { showToc = !showToc }
            Spacer(Modifier.weight(1f))
            IconAction(GIcon.Minus, "A-", enabled = fontSize > 13) { fontSize = (fontSize - 1).coerceAtLeast(13) }
            IconAction(GIcon.Plus, "A+", enabled = fontSize < 28) { fontSize = (fontSize + 1).coerceAtMost(28) }
            IconAction(GIcon.Sun, when (theme) { 0 -> "Dark"; 1 -> "Light"; else -> "Sepia" }) { theme = (theme + 1) % 3 }
        }
        Spacer(Modifier.height(12.dp)); ProgressBar(if (spine.isEmpty()) 0 else (chapter + 1) * 100 / spine.size); Spacer(Modifier.height(12.dp))
        if (error.isNotBlank()) { Txt(error, 14, Dim); Spacer(Modifier.height(8.dp)) }
        if (showToc) {
            Hairline()
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                items(spine.size) { i ->
                    Column {
                        if (i > 0) Hairline()
                        Txt("${i + 1}. ${spine[i].second}", 14, if (i == chapter) Paper else Dim,
                            bold = i == chapter,
                            modifier = Modifier.fillMaxWidth().clickable { chapter = i; showToc = false }.heightIn(min = 48.dp).padding(vertical = 12.dp))
                    }
                }
            }
            Hairline()
            Spacer(Modifier.height(8.dp))
        }
        val (bg, fg) = when (theme) { 0 -> "#000000" to "#FFFFFF"; 1 -> "#FAFAF7" to "#1A1A1A"; else -> "#F3E9D2" to "#2B2118" }
        val wrapped = remember(html, fontSize, theme) {
            """<html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src file: data:; style-src 'unsafe-inline'"><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{background:$bg;color:$fg;font-family:serif;font-size:${fontSize}px;line-height:1.67;padding:20px;margin:0}
            img{max-width:100%;height:auto} a{color:$fg} h1,h2,h3{line-height:1.3}</style></head><body>$html</body></html>"""
        }
        AndroidView(factory = { c ->
            WebView(c).apply {
                setOnScrollChangeListener { _, _, y, _, oldY -> if (kotlin.math.abs(y - oldY) > 8) onScrollHide() }
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                settings.domStorageEnabled = false
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                        val path = req.url.path ?: ""
                        val allowed = req.url.scheme == "file" && path.contains("/cache/epub-")
                        return if (allowed) try {
                            WebResourceResponse("image/*", null, File(path).inputStream())
                        } catch (t: Throwable) { WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))) }
                        else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                    override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean = true
                }
            }
        }, update = { wv ->
            if (wv.tag != wrapped) { wv.tag = wrapped; wv.loadDataWithBaseURL("file:///android_asset/", wrapped, "text/html", "utf-8", null) }
        }, onRelease = { wv -> wv.stopLoading(); wv.loadUrl("about:blank"); wv.destroy() },
            modifier = Modifier.fillMaxSize())
    }
}
fun resolveEntry(baseDir: String, href: String): String {
    val clean = href.substringBefore('#').substringBefore('?')
    val parts = mutableListOf<String>()
    if (baseDir.isNotBlank()) parts.addAll(baseDir.split('/'))
    for (p in clean.split('/')) when (p) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); else -> parts.add(p) }
    return parts.joinToString("/")
}

@Composable
fun DocxReader(file: File) {
    var blocks by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            try {
                val r = JSONObject(Native.nativeDocx(file.absolutePath))
                if (r.has("error")) error = r.optString("error")
                else {
                    val arr = r.optJSONArray("blocks"); val list = mutableListOf<JSONObject>()
                    if (arr != null) for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
                    blocks = list
                }
            } catch (t: Throwable) { ErrLog.add("docx", t); error = "${t.javaClass.simpleName}: ${t.message}" }
        }
    }
    if (error.isNotBlank()) { Txt(error, 14, Dim); return }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(blocks.size) { i ->
            val b = blocks[i]
            when (b.optString("kind")) {
                "table" -> {
                    val rows = b.optJSONArray("rows")
                    Column {
                        if (rows != null) for (r in 0 until rows.length()) {
                            if (r > 0) Hairline()
                            val cells = rows.getJSONArray(r)
                            Row(Modifier.fillMaxWidth()) {
                                for (c in 0 until cells.length()) {
                                    Box(Modifier.weight(1f).padding(8.dp)) {
                                        Txt(cells.optString(c), 13, Paper)
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    val kind = b.optString("kind")
                    val base = when (kind) { "h1" -> 24; "h2" -> 20; "h3" -> 17; else -> 15 }
                    val runs = b.optJSONArray("runs")
                    val text = buildAnnotatedString {
                        if (kind == "li") append("•  ")
                        if (runs != null) for (r in 0 until runs.length()) {
                            val run = runs.getJSONObject(r)
                            withStyle(SpanStyle(
                                fontWeight = if (run.optBoolean("b") || kind.startsWith("h")) FontWeight.Bold else FontWeight.Normal,
                                fontStyle = if (run.optBoolean("i")) FontStyle.Italic else FontStyle.Normal,
                                textDecoration = if (run.optBoolean("u")) TextDecoration.Underline else TextDecoration.None,
                                fontSize = base.sp, color = Paper)) { append(run.optString("text")) }
                        }
                    }
                    BasicText(text, style = TextStyle(color = Paper, fontSize = base.sp, lineHeight = (base * 1.45).sp))
                }
            }
        }
    }
}

@Composable
fun XlsxReader(file: File) {
    var sheets by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var sheetIdx by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            try {
                val r = JSONObject(Native.nativeXlsx(file.absolutePath))
                if (r.has("error")) error = r.optString("error")
                else {
                    val arr = r.optJSONArray("sheets"); val list = mutableListOf<JSONObject>()
                    if (arr != null) for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
                    sheets = list
                }
            } catch (t: Throwable) { ErrLog.add("xlsx", t); error = "${t.javaClass.simpleName}: ${t.message}" }
        }
    }
    if (error.isNotBlank()) { Txt(error, 14, Dim); return }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sheets.forEachIndexed { i, s -> IconAction(GIcon.Sheet, s.optString("name"), selected = i == sheetIdx, selectable = true) { sheetIdx = i } }
        }
        Spacer(Modifier.height(8.dp))
        val rows = sheets.getOrNull(sheetIdx)?.optJSONArray("rows")
        if (rows == null || rows.length() == 0) Txt("Empty sheet.", 14, Dim)
        else Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) { LazyColumn(Modifier.width(1400.dp).fillMaxHeight()) {
            items(rows.length()) { r ->
                val cells = rows.getJSONArray(r)
                Column {
                    if (r > 0) Hairline()
                    Row {
                        Box(Modifier.width(44.dp).padding(8.dp)) { Txt("${r + 1}", 11, Dim) }
                        for (c in 0 until cells.length()) {
                            Box(Modifier.width(130.dp).padding(8.dp)) {
                                Txt(cells.optString(c), 13, Paper)
                            }
                        }
                    }
                }
            }
        } }
    }
}

@Composable
fun PptxReader(file: File) {
    val ctx = LocalContext.current
    var slides by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var idx by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            try {
                val r = JSONObject(Native.nativePptx(file.absolutePath))
                if (r.has("error")) error = r.optString("error")
                else {
                    val arr = r.optJSONArray("slides"); val list = mutableListOf<JSONObject>()
                    if (arr != null) for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
                    slides = list
                }
            } catch (t: Throwable) { ErrLog.add("pptx", t); error = "${t.javaClass.simpleName}: ${t.message}" }
        }
    }
    if (error.isNotBlank()) { Txt(error, 14, Dim); return }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(GIcon.Back, "Prev", caption = false, enabled = idx > 0) { if (idx > 0) idx-- }
            Txt("Slide ${idx + 1} / ${slides.size}", 13, Dim)
            IconAction(GIcon.Chevron, "Next", caption = false, enabled = idx < slides.size - 1) { if (idx < slides.size - 1) idx++ }
        }
        Spacer(Modifier.height(10.dp))
        val slide = slides.getOrNull(idx)
        Column(Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState())) {
            val texts = slide?.optJSONArray("texts")
            if (texts != null) for (i in 0 until texts.length()) {
                Txt(texts.optString(i), if (i == 0) 24 else 16, Paper, bold = i == 0)
                Spacer(Modifier.height(10.dp))
            }
            val images = slide?.optJSONArray("images")
            if (images != null) for (i in 0 until images.length()) {
                val entry = images.optString(i)
                val bmp = remember(file, entry) {
                    val out = File(ctx.cacheDir, "pptx-${hash(file.absolutePath + entry)}.img")
                    if (!out.exists()) Native.nativeExtractEntry(file.absolutePath, entry, out.absolutePath)
                    decodeSampled(out.absolutePath, 900)
                }
                bmp?.let {
                    Image(it.asImageBitmap(), "slide image", Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.FillWidth)
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }
}

@Composable
fun TextReader(db: Db, doc: Doc, file: File, onScrollHide: () -> Unit = {}, onPosition: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var editable by remember { mutableStateOf(false) }
    var original by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(file) {
        val result = withContext(Dispatchers.IO) {
            try {
                if (file.length() > 5 * 1024 * 1024) ("[File over 5MB, showing first part. Editing disabled so the rest is never overwritten.]\n" +
                    file.inputStream().use { val b = ByteArray(5 * 1024 * 1024); val n = it.read(b); String(b, 0, maxOf(n,0), Charsets.UTF_8) }) to false
                else try { val dec = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        dec.decode(java.nio.ByteBuffer.wrap(file.readBytes())).toString() to true }
                    catch (t: Throwable) { "[Not valid UTF-8 text. Editing disabled so original bytes are preserved.]\n" + file.readText(Charsets.UTF_8) to false }
            } catch (t: Throwable) { ErrLog.add("text-read", t); "Could not read: ${t.message}" to false }
        }
        text = result.first; original = result.first; editable = result.second
        loaded = true; onPosition(doc.progress.ifBlank { "0" })
    }
    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!editing) { if (editable) IconAction(GIcon.Pencil, "Edit", tint = T.accent) { editing = true } else Txt("Read-only (large or unreadable file)", 12, Dim) }
            else {
                IconAction(GIcon.Save, "Save", tint = T.accent) {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            try {
                                val uri = Uri.parse(doc.uri)
                                if (uri.scheme == "file") { val target = File(uri.path!!); val tmpF = File.createTempFile(target.name, ".tmp", target.parentFile)
                                    tmpF.writeText(text, Charsets.UTF_8)
                                    if (!tmpF.renameTo(target)) { target.writeText(text, Charsets.UTF_8); tmpF.delete() } }
                                else ctx.contentResolver.openOutputStream(uri, "wt")?.use {
                                    it.write(text.toByteArray(Charsets.UTF_8))
                                } ?: throw IllegalStateException("no output stream (folder grant is read-only?)")
                                true
                            } catch (t: Throwable) { ErrLog.add("text-save", t); msg = "Save failed: ${t.javaClass.simpleName}: ${t.message}"; false }
                        }
                        if (ok) { original = text; editing = false; msg = "Saved."; Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show() }
                    }
                }
                IconAction(GIcon.Close, "Cancel") { text = original; editing = false }
            }
            if (msg.isNotBlank()) Txt(msg, 12, Dim)
        }
        Spacer(Modifier.height(10.dp))
        if (!loaded) Txt("Loading...", 14, Dim)
        else if (editing) {
            Box(Modifier.fillMaxSize().padding(horizontal = 4.dp)
                .verticalScroll(rememberScrollState())) {
                BasicTextField(text, { text = it }, Modifier.fillMaxWidth(),
                    textStyle = TextStyle(color = Paper, fontSize = 15.sp, lineHeight = 22.sp),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(T.text))
            }
        } else {
            val scrollState = rememberScrollState()
            LaunchedEffect(scrollState) {
                var last = 0
                snapshotFlow { scrollState.value }.collect { v ->
                    if (kotlin.math.abs(v - last) > 24) onScrollHide(); last = v }
            }
            Column(Modifier.fillMaxSize().verticalScroll(scrollState)) {
                Txt(text, 15, Paper)
            }
        }
    }
}

// DOCX/XLSX/PPTX open in the :office process and auto-launch. Closing or
// backing out returns straight to the previous list (no return window, no
// fallback engine). A crash marker distinguishes death from clean close.
@Composable
fun OfficeLauncher(db: Db, doc: Doc, file: File, jumpTo: Int? = null,
                   edit: Boolean = false, onDone: () -> Unit,
                   onPosition: (String) -> Unit) {
    val ctx = LocalContext.current
    var launched by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun syncProgress() {
        try {
            val lines = File(ctx.filesDir, "office-progress.txt").readText().trim().lines()
            if (lines.size >= 2 && lines[0] == doc.uri && lines[1].matches(Regex("\\d+(/\\d+)?"))) {
                db.setProgress(doc.uri, lines[1]); onPosition(lines[1])
            }
        } catch (_: Throwable) {}
    }
    val scope = rememberCoroutineScope()
    var launchedAt by remember { mutableStateOf(0L) }
    val officeLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        syncProgress()
        val parsed = Uri.parse(doc.uri)
        // Immediate write-back in the editor already saved this exact
        // cache file to the original; do not rewrite it on close.
        val alreadyWritten = try {
            val marker = File(ctx.filesDir, "office-writeback.ok").readText().trim().lines()
            marker.size >= 3 && marker[0] == doc.uri &&
                marker[1].toLongOrNull() == file.lastModified() &&
                marker[2].toLongOrNull() == file.length()
        } catch (_: Throwable) { false }
        if (!alreadyWritten && parsed.scheme != "file" && file.lastModified() > launchedAt && launchedAt > 0) {
            AppScope.launch {
                val ok = try {
                        ctx.contentResolver.openOutputStream(parsed, "wt")?.use { out ->
                            file.inputStream().use { it.copyTo(out) }
                        } ?: throw IllegalStateException("no output stream")
                        true
                    } catch (t: Throwable) { ErrLog.add("office-copyback", t); false }
                BgLog.log(ctx, "office", "copyback ok=$ok")
                if (!ok) withContext(Dispatchers.Main) { Toast.makeText(ctx,
                    "Saved copy could not be written back to the original file.",
                    Toast.LENGTH_LONG).show() }
            }
        }
        // Native death / OOM / early finish: no marker, but clean close is
        // the only path that sets RESULT_OK.
        val crashed = File(ctx.filesDir, "office-crash.marker").exists() ||
            result.resultCode != android.app.Activity.RESULT_OK
        if (crashed) {
            // Last sync save breadcrumb pins the native-death stage
            // (saveAs start/done, replace, ops, writeback).
            val lastSave = try {
                File(ctx.filesDir, "bg.log").readLines()
                    .lastOrNull { it.contains("[save]") } ?: "none"
            } catch (_: Throwable) { "unreadable" }
            BgLog.log(ctx, "office",
                "returned after crash ext=${doc.type} lastSave=$lastSave")
            Toast.makeText(ctx, "The editor closed unexpectedly. Your file is unchanged unless you saved.",
                Toast.LENGTH_LONG).show()
            try { File(ctx.filesDir, "office-crash.marker").delete() } catch (_: Throwable) {}
        }
        onDone()
    }
    fun launchOffice() {
        launched = true; failed = false; launchedAt = System.currentTimeMillis()
        BgLog.log(ctx, "main", "launch office ext=${doc.type} edit=$edit")
        try {
            officeLauncher.launch(Intent(ctx, OfficeActivity::class.java)
                .putExtra("file", file.absolutePath).putExtra("title", doc.displayTitle)
                .putExtra("uri", doc.uri).putExtra("edit", edit)
                .putExtra("startPos", jumpTo ?: (doc.progress.substringBefore("/").toIntOrNull() ?: 0)))
        } catch (t: Throwable) { ErrLog.add("office-launch", t); failed = true }
    }
    LaunchedEffect(doc.uri, jumpTo) { if (!launched) launchOffice() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (failed) {
            Txt("Could not open this document.", 15, Paper, bold = true)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconAction(GIcon.Refresh, "Retry", tint = T.accent) { launchOffice() }
                IconAction(GIcon.Back, "Back") { onDone() }
            }
        } else Txt("Opening...", 14, Dim)
    }
}
