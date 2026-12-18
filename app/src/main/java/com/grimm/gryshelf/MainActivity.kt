package com.grimm.gryshelf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

val Ink = Color(0xFF000000); val Paper = Color(0xFFFFFFFF)
val Dim = Color(0xFF9A9A9A); val Panel = Color(0xFF141414); val Line = Color(0xFF333333)

fun hash(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

class MainActivity : ComponentActivity() {
    lateinit var db: Db
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        val viewUri = intent?.data?.toString()
        setContent { App(db, viewUri) }
    }
}

sealed class Screen {
    object Tabs : Screen()
    data class TypeList(val type: String) : Screen()
    data class Reader(val doc: Doc) : Screen()
}

@Composable fun Txt(s: String, size: Int = 15, color: Color = Paper, bold: Boolean = false, modifier: Modifier = Modifier) {
    androidx.compose.foundation.text.BasicText(s, modifier,
        style = TextStyle(color = color, fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
}
@Composable fun Btn(label: String, modifier: Modifier = Modifier, fill: Boolean = false, onClick: () -> Unit) {
    Box(modifier.border(1.dp, Paper).background(if (fill) Paper else Ink)
        .clickable { onClick() }.padding(horizontal = 14.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Txt(label, 14, if (fill) Ink else Paper, bold = fill)
    }
}
@Composable fun Field(value: String, hint: String, modifier: Modifier = Modifier, minLines: Int = 1, onChange: (String) -> Unit) {
    Box(modifier.border(1.dp, Line).background(Panel).padding(10.dp)) {
        if (value.isEmpty()) Txt(hint, 14, Dim)
        BasicTextField(value, onChange, Modifier.fillMaxWidth().heightIn(min = (minLines * 22).dp),
            textStyle = TextStyle(color = Paper, fontSize = 15.sp))
    }
}

@Composable
fun App(db: Db, viewUri: String?) {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Tabs) }
    var tab by remember { mutableStateOf(0) }
    var refresh by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun openDoc(doc: Doc) { db.touch(doc.uri); screen = Screen.Reader(doc.copy(lastOpened = System.currentTimeMillis())) }

    LaunchedEffect(viewUri) {
        if (viewUri != null) {
            val name = queryName(ctx, Uri.parse(viewUri)) ?: "document"
            val type = typeOf(name) ?: "TXT"
            val doc = Doc(viewUri, name, name.substringAfterLast('.', ""), type, 0, 0, "", "", "", "", 0, "")
            db.upsert(doc); openDoc(doc)
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (t: Throwable) {
                // some providers offer read-only; persist read rather than losing the grant entirely
                try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                catch (t2: Throwable) { ErrLog.add("saf-grant", t2) }
            }
            status = "Scanning folder..."
            scope.launch {
                val n = withContext(Dispatchers.IO) { scanTree(ctx, db, uri) }
                status = "Indexed $n documents"; refresh++
            }
        }
    }

    BackHandler(enabled = screen !is Screen.Tabs) { screen = Screen.Tabs; refresh++ }
    Box(Modifier.fillMaxSize().background(Ink)) {
        when (val s = screen) {
            is Screen.Reader -> ReaderScreen(db, s.doc, onBack = { screen = Screen.Tabs; refresh++ })
            is Screen.TypeList -> Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Btn("< Back") { screen = Screen.Tabs }
                    Spacer(Modifier.width(12.dp)); Txt(s.type, 24, Paper, bold = true)
                }
                Spacer(Modifier.height(12.dp))
                val docs = remember(refresh, s.type) { db.byType(s.type) }
                if (docs.isEmpty()) Txt("Nothing indexed yet. Add a folder from Home.", 14, Dim)
                LazyColumn { items(docs) { d -> DocRow(d) { openDoc(d) } } }
            }
            is Screen.Tabs -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).padding(16.dp)) {
                    when (tab) {
                        0 -> HomeTab(db, refresh, status,
                            onAddFolder = { folderLauncher.launch(null) },
                            onRescan = {
                                status = "Rescanning..."
                                scope.launch {
                                    var total = 0
                                    for (p in ctx.contentResolver.persistedUriPermissions) {
                                        total += withContext(Dispatchers.IO) { scanTree(ctx, db, p.uri) }
                                    }
                                    status = "Indexed $total documents"; refresh++
                                }
                            },
                            onType = { screen = Screen.TypeList(it) },
                            onDoc = { openDoc(it) })
                        1 -> FilesTab(db, onDoc = { openDoc(it) }, onAddFolder = { folderLauncher.launch(null) })
                        2 -> LibraryTab(db, refresh, onDoc = { openDoc(it) })
                        else -> MakeTab(db, onCreated = { refresh++; tab = 2 })
                    }
                }
                Row(Modifier.fillMaxWidth().border(1.dp, Line).background(Ink)) {
                    listOf("Home", "Files", "Library", "Make").forEachIndexed { i, label ->
                        Box(Modifier.weight(1f).background(if (tab == i) Paper else Ink)
                            .clickable { tab = i }.padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                            Txt(label, 14, if (tab == i) Ink else Paper, bold = tab == i)
                        }
                    }
                }
            }
        }
    }
}

@Composable fun DocRow(d: Doc, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 10.dp)) {
        Txt(d.displayTitle, 16, Paper, bold = true)
        Txt("${d.type}  ·  ${fmtSize(d.size)}${if (d.author.isNotBlank()) "  ·  ${d.author}" else ""}", 12, Dim)
        Spacer(Modifier.height(6.dp)); Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
    }
}
fun fmtSize(n: Long): String = when {
    n <= 0 -> ""; n < 1024 -> "$n B"; n < 1024 * 1024 -> "${n / 1024} KB"
    else -> "%.1f MB".format(n / 1048576.0)
}

@Composable
fun HomeTab(db: Db, refresh: Int, status: String, onAddFolder: () -> Unit, onRescan: () -> Unit,
            onType: (String) -> Unit, onDoc: (Doc) -> Unit) {
    val ctx = LocalContext.current
    val counts = remember(refresh) { db.counts() }
    val recent = remember(refresh) { db.recent() }
    var showDiag by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Txt("GryShelf", 32, Paper, bold = true)
            Txt(Native.version() + "  ·  no internet, no account", 12, Dim)
            Spacer(Modifier.height(16.dp))
            // type tiles, two per row
            DOC_TYPES.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { t ->
                        Box(Modifier.weight(1f).border(1.dp, Paper).clickable { onType(t) }.padding(16.dp)) {
                            Column { Txt(t, 20, Paper, bold = true); Txt("${counts[t] ?: 0} files", 12, Dim) }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn("Add folder", fill = true) { onAddFolder() }
                Btn("Rescan") { onRescan() }
                Btn("Diagnostics") { showDiag = true }
            }
            if (status.isNotBlank()) { Spacer(Modifier.height(8.dp)); Txt(status, 13, Dim) }
            Spacer(Modifier.height(8.dp))
            Txt("Tip: Android cannot grant the Download folder itself. Pick a subfolder inside it, like Download/Books.", 12, Dim)
            Spacer(Modifier.height(20.dp))
            Txt("Recent", 20, Paper, bold = true)
            if (recent.isEmpty()) Txt("Nothing opened yet.", 14, Dim)
        }
        items(recent) { d -> DocRow(d) { onDoc(d) } }
    }
    if (showDiag) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showDiag = false }) {
            Column(Modifier.background(Panel).border(1.dp, Paper).padding(16.dp).verticalScroll(rememberScrollState())) {
                Txt("Diagnostics (${ErrLog.count()} errors)", 18, Paper, bold = true)
                Spacer(Modifier.height(8.dp)); Txt(ErrLog.all(), 12, Paper)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("Copy all", fill = true) {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("gryshelf-diagnostics", ErrLog.all()))
                        Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
                    }
                    Btn("Close") { showDiag = false }
                }
            }
        }
    }
}

data class FileEntry(val uri: Uri, val docId: String, val name: String, val isDir: Boolean, val size: Long, val mtime: Long)

fun listChildren(ctx: Context, treeUri: Uri, parentDocId: String): List<FileEntry> {
    val out = mutableListOf<FileEntry>()
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
    try {
        ctx.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2) ?: ""
                out.add(FileEntry(DocumentsContract.buildDocumentUriUsingTree(treeUri, id), id, name,
                    mime == DocumentsContract.Document.MIME_TYPE_DIR,
                    if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4)))
            }
        }
    } catch (t: Throwable) { ErrLog.add("list-children", t) }
    return out.sortedWith(compareByDescending<FileEntry> { it.isDir }.thenBy { it.name.lowercase() })
}

@Composable
fun FilesTab(db: Db, onDoc: (Doc) -> Unit, onAddFolder: () -> Unit) {
    val ctx = LocalContext.current
    val trees = remember { ctx.contentResolver.persistedUriPermissions.map { it.uri } }
    var tree by remember { mutableStateOf<Uri?>(trees.firstOrNull()) }
    var stack by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) } // docId to name
    var entries by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    val scope = rememberCoroutineScope()
    fun load() {
        val t = tree ?: return
        scope.launch {
            entries = withContext(Dispatchers.IO) {
                val parent = stack.lastOrNull()?.first ?: DocumentsContract.getTreeDocumentId(t)
                listChildren(ctx, t, parent)
            }
        }
    }
    LaunchedEffect(tree, stack) { load() }
    Column(Modifier.fillMaxSize()) {
        Txt("Files", 28, Paper, bold = true)
        if (trees.isEmpty()) {
            Spacer(Modifier.height(12.dp)); Txt("No folders granted yet.", 14, Dim)
            Spacer(Modifier.height(12.dp)); Btn("Add folder", fill = true) { onAddFolder() }
        } else {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                trees.forEach { t ->
                    Btn(Uri.decode(t.toString()).substringAfterLast(':').ifBlank { "folder" }, fill = t == tree) {
                        tree = t; stack = emptyList()
                    }
                }
            }
            if (stack.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Btn("< ${stack.dropLast(1).lastOrNull()?.second ?: "root"}") { stack = stack.dropLast(1) }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn {
                items(entries) { e ->
                    val type = if (e.isDir) null else typeOf(e.name)
                    Column(Modifier.fillMaxWidth().clickable {
                        if (e.isDir) stack = stack + (e.docId to e.name)
                        else if (type != null) {
                            val doc = Doc(e.uri.toString(), e.name, e.name.substringAfterLast('.', ""), type,
                                e.size, e.mtime, tree.toString(), "", "", "", 0, "")
                            db.upsert(doc); onDoc(db.get(doc.uri) ?: doc)
                        } else Toast.makeText(ctx, "Unsupported type", Toast.LENGTH_SHORT).show()
                    }.padding(vertical = 10.dp)) {
                        Txt((if (e.isDir) "▸ " else "") + e.name, 15, if (e.isDir || type != null) Paper else Dim)
                        if (!e.isDir) Txt(fmtSize(e.size), 12, Dim)
                        Spacer(Modifier.height(6.dp)); Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryTab(db: Db, refresh: Int, onDoc: (Doc) -> Unit) {
    val books = remember(refresh) { db.library() }
    Column(Modifier.fillMaxSize()) {
        Txt("Library", 28, Paper, bold = true)
        Txt("${books.size} books", 12, Dim)
        Spacer(Modifier.height(12.dp))
        if (books.isEmpty()) Txt("No EPUBs indexed yet. Add a folder from Home, or make a book in Make.", 14, Dim)
        LazyVerticalGrid(GridCells.Fixed(3), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(books) { b ->
                Column(Modifier.clickable { onDoc(b) }) {
                    val bmp = remember(b.coverPath) { decodeSampled(b.coverPath, 300) }
                    Box(Modifier.fillMaxWidth().aspectRatio(0.68f).border(1.dp, Line).background(Panel),
                        contentAlignment = Alignment.Center) {
                        if (bmp != null) Image(bmp.asImageBitmap(), b.displayTitle,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Txt(b.displayTitle.take(24), 13, Paper, bold = true, modifier = Modifier.padding(8.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                    Txt(b.displayTitle, 12, Paper, bold = true)
                    if (b.author.isNotBlank()) Txt(b.author, 11, Dim)
                    val pct = progressPct(b.progress)
                    if (pct > 0) Txt("$pct% read", 11, Dim)
                }
            }
        }
    }
}
fun progressPct(progress: String): Int {
    // epub progress "chapter/total"
    val parts = progress.split("/")
    if (parts.size == 2) {
        val c = parts[0].toIntOrNull() ?: 0; val t = parts[1].toIntOrNull() ?: 0
        if (t > 0) return ((c + 1) * 100 / t).coerceIn(0, 100)
    }
    return 0
}
fun decodeSampled(path: String, maxDim: Int): Bitmap? {
    if (path.isBlank()) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (t: Throwable) { ErrLog.add("decode-cover", t); null }
}

@Composable
fun MakeTab(db: Db, onCreated: () -> Unit) {
    val ctx = LocalContext.current
    var title by remember { mutableStateOf("") }
    var author by remember { mutableStateOf("") }
    var chapters by remember { mutableStateOf(listOf("" to "")) }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Txt("Bookmaker", 28, Paper, bold = true)
            Txt("Turn text into an EPUB on your Library shelf.", 12, Dim)
            Spacer(Modifier.height(12.dp))
            Field(title, "Book title", Modifier.fillMaxWidth()) { title = it }
            Spacer(Modifier.height(8.dp))
            Field(author, "Author", Modifier.fillMaxWidth()) { author = it }
        }
        items(chapters.indices.toList()) { i ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("Chapter ${i + 1}", 15, Paper, bold = true)
                    Spacer(Modifier.weight(1f))
                    if (chapters.size > 1) Btn("Remove") { chapters = chapters.filterIndexed { j, _ -> j != i } }
                }
                Spacer(Modifier.height(6.dp))
                Field(chapters[i].first, "Chapter title", Modifier.fillMaxWidth()) { v ->
                    chapters = chapters.mapIndexed { j, c -> if (j == i) v to c.second else c }
                }
                Spacer(Modifier.height(6.dp))
                Field(chapters[i].second, "Chapter text. Blank line = new paragraph.", Modifier.fillMaxWidth(), minLines = 6) { v ->
                    chapters = chapters.mapIndexed { j, c -> if (j == i) c.first to v else c }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn("+ Chapter") { chapters = chapters + ("" to "") }
                Btn("Create EPUB", fill = true) {
                    if (title.isBlank()) { msg = "Give the book a title first."; return@Btn }
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            try {
                                val dir = File(ctx.filesDir, "library").apply { mkdirs() }
                                val safe = title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifBlank { "book" }
                                val out = File(dir, "$safe.epub")
                                val spec = JSONObject().apply {
                                    put("title", title); put("author", author); put("coverPath", "")
                                    put("chapters", JSONArray().apply {
                                        chapters.forEach { (t, b) ->
                                            put(JSONObject().apply {
                                                put("title", t.ifBlank { "Chapter" }); put("body", b)
                                            })
                                        }
                                    })
                                }
                                val r = JSONObject(Native.nativeMakeEpub(spec.toString(), out.absolutePath))
                                if (r.has("error")) "Failed: ${r.optString("error")}"
                                else {
                                    val uri = Uri.fromFile(out).toString()
                                    db.upsert(Doc(uri, out.name, "epub", "EPUB", out.length(),
                                        out.lastModified(), "", title, author, "", 0, ""))
                                    "Created ${out.name}"
                                }
                            } catch (t: Throwable) { ErrLog.add("bookmaker", t); "Failed: ${t.javaClass.simpleName}: ${t.message}" }
                        }
                        msg = result
                        if (result.startsWith("Created")) onCreated()
                    }
                }
            }
            if (msg.isNotBlank()) { Spacer(Modifier.height(8.dp)); Txt(msg, 13, Dim) }
        }
    }
}

// ---------- scanning ----------
fun queryName(ctx: Context, uri: Uri): String? = try {
    ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
} catch (t: Throwable) { ErrLog.add("query-name", t); null }

fun scanTree(ctx: Context, db: Db, treeUri: Uri): Int {
    val seen = mutableSetOf<String>()
    var count = 0
    fun walk(docId: String, depth: Int) {
        if (depth > 12) return
        for (e in listChildren(ctx, treeUri, docId)) {
            if (e.isDir) { if (!e.name.startsWith(".")) walk(e.docId, depth + 1); continue }
            val type = typeOf(e.name) ?: continue
            val uri = e.uri.toString()
            seen.add(uri); count++
            val old = db.get(uri)
            db.upsert(Doc(uri, e.name, e.name.substringAfterLast('.', ""), type, e.size, e.mtime,
                treeUri.toString(), "", "", "", 0, ""))
            if (type == "EPUB" && (old == null || old.coverPath.isBlank() || old.mtime != e.mtime)) {
                enrichEpub(ctx, db, uri)
            }
        }
    }
    try {
        walk(DocumentsContract.getTreeDocumentId(treeUri), 0)
        db.pruneTree(treeUri.toString(), seen)
    } catch (t: Throwable) { ErrLog.add("scan", t) }
    return count
}

fun copyToCache(ctx: Context, uriStr: String, ext: String): File? {
    val uri = Uri.parse(uriStr)
    val dir = File(ctx.cacheDir, "docs").apply { mkdirs() }
    val out = File(dir, "${hash(uriStr)}.$ext")
    return try {
        if (uri.scheme == "file") {
            val src = File(uri.path ?: return null)
            if (out.exists() && out.length() == src.length() && out.lastModified() >= src.lastModified()) return out
            src.inputStream().use { input -> out.outputStream().use { input.copyTo(it) } }
        } else {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024); var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > 512L * 1024 * 1024) throw IllegalStateException("file over 512MB cap")
                        output.write(buf, 0, n)
                    }
                }
            } ?: return null
        }
        out
    } catch (t: Throwable) { ErrLog.add("copy-cache", t); null }
}

fun enrichEpub(ctx: Context, db: Db, uri: String) {
    try {
        val f = copyToCache(ctx, uri, "epub") ?: return
        val meta = JSONObject(Native.nativeEpubMeta(f.absolutePath))
        if (meta.has("error")) { ErrLog.add("epub-meta", meta.optString("error")); return }
        var coverPath = ""
        val cover = meta.optString("cover")
        if (cover.isNotBlank()) {
            val dir = File(ctx.filesDir, "covers").apply { mkdirs() }
            val out = File(dir, "${hash(uri)}.img")
            if (Native.nativeExtractEntry(f.absolutePath, cover, out.absolutePath)) coverPath = out.absolutePath
        }
        db.setMeta(uri, meta.optString("title"), meta.optString("author"), coverPath)
    } catch (t: Throwable) { ErrLog.add("enrich-epub", t) }
}
