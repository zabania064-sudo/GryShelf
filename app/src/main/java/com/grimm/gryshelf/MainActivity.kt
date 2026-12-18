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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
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

@Composable fun Txt(s: String, size: Int = 15, color: Color = Paper, bold: Boolean = false, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    androidx.compose.foundation.text.BasicText(s, modifier,
         maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size*1.4).sp, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal))
}
@Composable fun Btn(label: String, modifier: Modifier = Modifier, fill: Boolean = false, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Box(modifier.heightIn(min = 48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(12.dp)).background(if (fill) T.accent else T.s3)
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Button }
        .padding(horizontal = 18.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        Txt(label, 14, if (fill) T.onAccent else T.text, bold = true)
    }
}
@Composable fun Field(value: String, hint: String, modifier: Modifier = Modifier, minLines: Int = 1, onChange: (String) -> Unit) {
    Box(modifier.heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).background(T.s3).padding(14.dp)) {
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
            is Screen.TypeList -> Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Btn("Back") { screen = Screen.Tabs }
                    Spacer(Modifier.width(12.dp)); Txt(s.type, 24, Paper, bold = true)
                }
                Spacer(Modifier.height(12.dp))
                val docs = remember(refresh, s.type) { db.byType(s.type) }
                if (docs.isEmpty()) Txt("Nothing indexed yet. Add a folder from Home.", 14, Dim)
                LazyColumn { items(docs) { d -> DocRow(d) { openDoc(d) } } }
            }
            is Screen.Tabs -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).padding(horizontal = 20.dp, vertical = 16.dp)) {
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
                Row(Modifier.fillMaxWidth().background(T.s2).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    val tabs = listOf("Home" to GIcon.Home, "Files" to GIcon.Folder, "Library" to GIcon.Book, "Make" to GIcon.Plus)
                    tabs.forEachIndexed { i, (label, icon) ->
                        val sel = tab == i
                        Column(Modifier.weight(1f).heightIn(min = 56.dp)
                            .clip(RoundedCornerShape(16.dp)).background(if (sel) T.accentDim else Color.Transparent)
                            .clickable { tab = i }
                            .semantics { role = Role.Tab; selected = sel }
                            .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(icon, if (sel) T.accent else T.text3, 24)
                            Spacer(Modifier.height(4.dp))
                            Txt(label, 11, if (sel) T.accent else T.text3, bold = sel)
                        }
                    }
                }
            }
        }
    }
}

@Composable fun DocRow(d: Doc, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Row(Modifier.fillMaxWidth().graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(12.dp)).background(T.s1)
        .clickable(interactionSource = src, indication = null) { onClick() }
        .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val bmp = remember(d.coverPath) { decodeSampled(d.coverPath, 160) }
        if (bmp != null) Image(bmp.asImageBitmap(), d.displayTitle,
            Modifier.size(44.dp, 60.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
        else TypeBadge(d.type)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(d.displayTitle, 16, T.text, bold = true, maxLines = 2)
            Txt("${d.type}${if (d.size>0) "  ·  ${fmtSize(d.size)}" else ""}${if (d.author.isNotBlank()) "  ·  ${d.author}" else ""}", 12, T.text2)
            val pct = progressPct(d.progress)
            if (pct in 1..99) { Spacer(Modifier.height(8.dp)); ProgressBar(pct); Spacer(Modifier.height(4.dp)); Txt("$pct% read", 11, T.text3) }
        }
        Icon(GIcon.Chevron, T.text3, 20)
    }
    Spacer(Modifier.height(8.dp))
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
            Txt("GRYSHELF", 11, T.accent, bold = true)
            Spacer(Modifier.height(4.dp))
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            Txt(when { hour < 12 -> "Good morning"; hour < 18 -> "Good afternoon"; else -> "Good evening" }, 28, T.text, bold = true)
            Txt("Your shelf. No internet, no account.", 13, T.text2)
            Spacer(Modifier.height(20.dp))
            val hero = recent.firstOrNull()
            if (hero != null) {
                Txt("CONTINUE READING", 11, T.text3, bold = true)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.s2)
                    .clickable { onDoc(hero) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    val bmp = remember(hero.coverPath) { decodeSampled(hero.coverPath, 240) }
                    if (bmp != null) Image(bmp.asImageBitmap(), hero.displayTitle,
                        Modifier.size(64.dp, 92.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                    else TypeBadge(hero.type)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Txt(hero.displayTitle, 17, T.text, bold = true, maxLines = 2)
                        if (hero.author.isNotBlank()) Txt(hero.author, 13, T.text2)
                        val pct = progressPct(hero.progress)
                        Spacer(Modifier.height(12.dp)); ProgressBar(pct)
                        Spacer(Modifier.height(6.dp))
                        Txt(if (pct > 0) "$pct% read  ·  ${hero.type}" else hero.type, 12, T.text3)
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
            Row(Modifier.fillMaxWidth()) {
                val total = counts.values.sum()
                listOf("$total" to "Documents", "${counts["EPUB"] ?: 0}" to "In Library",
                    "${ctx.contentResolver.persistedUriPermissions.size}" to "Folders").forEach { (n, l) ->
                    Column(Modifier.weight(1f)) { Txt(n, 22, T.text, bold = true); Txt(l, 12, T.text3) }
                }
            }
            Spacer(Modifier.height(24.dp))
            Txt("BROWSE BY TYPE", 11, T.text3, bold = true)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DOC_TYPES.forEach { t ->
                    Column(Modifier.width(104.dp).clip(RoundedCornerShape(12.dp)).background(T.s1)
                        .clickable { onType(t) }.padding(16.dp)) {
                        TypeBadge(t); Spacer(Modifier.height(12.dp))
                        Txt(t, 15, T.text, bold = true); Txt("${counts[t] ?: 0} files", 12, T.text3)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Btn("Add folder", fill = true) { onAddFolder() }
                Btn("Rescan") { onRescan() }
                Btn("Diagnostics") { showDiag = true }
            }
            if (status.isNotBlank()) { Spacer(Modifier.height(12.dp)); Txt(status, 13, T.accent) }
            Spacer(Modifier.height(8.dp))
            Txt("Tip: Android cannot grant the Download folder itself. Pick a subfolder inside it, like Download/Books.", 12, T.text3)
            Spacer(Modifier.height(24.dp))
            Txt("RECENT", 11, T.text3, bold = true)
            Spacer(Modifier.height(8.dp))
            if (recent.isEmpty()) EmptyState("Your shelf is empty", "Add a folder and GryShelf will index your documents.", "Add folder") { onAddFolder() }
        }
        items(recent) { d -> DocRow(d) { onDoc(d) } }
    }
    if (showDiag) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showDiag = false }) {
            Column(Modifier.clip(RoundedCornerShape(16.dp)).background(T.s2).padding(20.dp).verticalScroll(rememberScrollState())) {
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
        Txt("FILES", 11, T.accent, bold = true); Spacer(Modifier.height(4.dp)); Txt("Files", 28, T.text, bold = true)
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
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(T.s1).clickable {
                        if (e.isDir) stack = stack + (e.docId to e.name)
                        else if (type != null) {
                            val doc = Doc(e.uri.toString(), e.name, e.name.substringAfterLast('.', ""), type,
                                e.size, e.mtime, tree.toString(), "", "", "", 0, "")
                            db.upsert(doc); onDoc(db.get(doc.uri) ?: doc)
                        } else Toast.makeText(ctx, "Unsupported type", Toast.LENGTH_SHORT).show()
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (e.isDir) Icon(GIcon.Folder, T.accent, 28) else TypeBadge(type ?: "FILE")
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Txt(e.name, 15, if (e.isDir || type != null) T.text else T.text3, bold = e.isDir)
                            if (!e.isDir && e.size > 0) Txt(fmtSize(e.size), 12, T.text3)
                        }
                        if (e.isDir) Icon(GIcon.Chevron, T.text3, 20)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
fun LibraryTab(db: Db, refresh: Int, onDoc: (Doc) -> Unit) {
    val books = remember(refresh) { db.library() }
    var filter by remember { mutableStateOf("All") }
    val shown = when (filter) {
        "Reading" -> books.filter { progressPct(it.progress) in 1..99 }
        "Finished" -> books.filter { progressPct(it.progress) >= 100 }
        "Unread" -> books.filter { progressPct(it.progress) == 0 }
        else -> books
    }
    Column(Modifier.fillMaxSize()) {
        Txt("LIBRARY", 11, T.accent, bold = true); Spacer(Modifier.height(4.dp))
        Txt("Library", 28, T.text, bold = true)
        Txt("${books.size} books", 13, T.text2)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Reading", "Unread", "Finished").forEach { f -> Chip(f, filter == f) { filter = f } }
        }
        Spacer(Modifier.height(16.dp))
        if (shown.isEmpty()) EmptyState("No books here yet", "Add a folder from Home, or make a book in Make.")
        LazyVerticalGrid(GridCells.Adaptive(104.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            items(shown) { b ->
                Column(Modifier.clickable { onDoc(b) }) {
                    val bmp = remember(b.coverPath) { decodeSampled(b.coverPath, 300) }
                    Box(Modifier.fillMaxWidth().aspectRatio(0.68f).clip(RoundedCornerShape(12.dp)).background(T.s2)) {
                        if (bmp != null) Image(bmp.asImageBitmap(), b.displayTitle,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Column(Modifier.fillMaxSize().padding(12.dp)) {
                            Txt(b.displayTitle.take(1).uppercase(), 28, T.accent, bold = true)
                            Spacer(Modifier.height(8.dp)); Txt(b.displayTitle, 13, T.text, bold = true, maxLines = 2)
                        }
                        val pct = progressPct(b.progress)
                        if (pct in 1..99) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .background(Color(0xB3000000)).padding(6.dp)) { ProgressBar(pct) }
                        if (pct >= 100) Box(Modifier.align(Alignment.TopEnd).padding(8.dp)
                            .clip(RoundedCornerShape(999.dp)).background(T.accent).padding(6.dp)) {
                            Icon(GIcon.Check, T.onAccent, 14)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Txt(b.displayTitle, 13, T.text, bold = true, maxLines = 2)
                    Txt(listOf(b.author, if (progressPct(b.progress) > 0) "${progressPct(b.progress)}%" else "")
                        .filter { it.isNotBlank() }.joinToString("  ·  ").ifBlank { "EPUB" }, 11, T.text3)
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
            Txt("MAKE", 11, T.accent, bold = true); Spacer(Modifier.height(4.dp)); Txt("Bookmaker", 28, T.text, bold = true)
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
