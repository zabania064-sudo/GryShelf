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
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.Settings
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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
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
        .clip(RoundedCornerShape(12.dp)).background(if (fill) T.text else T.s2).border(1.dp, if (fill) T.text else T.outline, RoundedCornerShape(12.dp))
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Button }
        .padding(horizontal = 18.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        Txt(label, 14, if (fill) T.bg else T.text, bold = true)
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
    fun openBookmark(b: Bookmark) {
        val doc = db.get(b.uri) ?: return
        db.setProgress(b.uri, b.position); openDoc(doc.copy(progress = b.position))
    }
    fun rescanAll() {
        status = "Scanning storage..."
        scope.launch {
            val n = withContext(Dispatchers.IO) {
                var total = 0; var complete = true
                val all = android.os.Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
                if (all) { val r=scanAllFiles(ctx, db); total+=r.count; complete=r.complete }
                else for (perm in ctx.contentResolver.persistedUriPermissions) { val r=scanTree(ctx, db, perm.uri); total+=r.count; complete=complete&&r.complete }
                total to complete
            }
            status = "Indexed ${n.first} documents" + if (n.second) "" else " (partial scan, some folders unreadable; nothing removed)"; refresh++
        }
    }
    LaunchedEffect(Unit) { if (db.counts().isEmpty()) rescanAll() }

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
                status = "Indexed ${n.count} documents" + if (n.complete) "" else " (partial scan; nothing removed)"; refresh++
            }
        }
    }

    var pendingGroupId by remember { mutableStateOf<Long?>(null) }
    var pendingGroupLabel by remember { mutableStateOf("") }
    val bookLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            status = "Adding ${uris.size} book(s)..."
            scope.launch {
                var added = 0; val skipped = mutableListOf<String>(); val failed = mutableListOf<String>()
                withContext(Dispatchers.IO) {
                    for (uri in uris) {
                        val name = queryName(ctx, uri) ?: "book"
                        try {
                            val type = typeOf(name)
                            if (type == null) { skipped.add(name); continue }
                            try { ctx.contentResolver.takePersistableUriPermission(uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            catch (t: Throwable) { failed.add("$name (access may not survive restart)") }
                            db.upsert(Doc(uri.toString(), name, name.substringAfterLast('.', ""), type,
                                0, 0, "", "", "", "", 0, ""))
                            db.setInLibrary(uri.toString()); added++
                            pendingGroupId?.let { db.addToGroup(it, uri.toString()) }
                            if (type == "EPUB") enrichEpub(ctx, db, uri.toString())
                        } catch (t: Throwable) { ErrLog.add("library-add", t); failed.add(name) }
                    }
                }
                status = "Added $added to " + (if (pendingGroupId != null) "group $pendingGroupLabel" else "Library") +
                    (if (skipped.isEmpty()) "" else " · skipped ${skipped.size} unsupported: ${skipped.take(3).joinToString(", ")}" + if (skipped.size > 3) " +${skipped.size - 3} more" else "") +
                    (if (failed.isEmpty()) "" else " · problems: ${failed.take(3).joinToString(", ")}")
                pendingGroupId = null; pendingGroupLabel = ""
                refresh++
            }
        }
    }
    BackHandler(enabled = screen !is Screen.Tabs) { screen = Screen.Tabs; refresh++ }
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
        listOf(Color(0xFF1A212C), T.bg, T.bg)))) {
        when (val s = screen) {
            is Screen.Reader -> ReaderScreen(db, s.doc, onBack = { screen = Screen.Tabs; refresh++ })
            is Screen.TypeList -> Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Btn("Back") { screen = Screen.Tabs }
                    Spacer(Modifier.width(12.dp)); Icon(typeIcon(s.type), T.icon, 22); Spacer(Modifier.width(8.dp)); SerifTxt(s.type, 18, T.text)
                }
                Spacer(Modifier.height(12.dp))
                val docs = remember(refresh, s.type) { db.byType(s.type) }
                if (docs.isEmpty()) Txt("Nothing indexed yet. Tap refresh on Home after allowing all-files access in Files.", 14, Dim)
                LazyColumn { items(docs) { d -> DocRow(d) { openDoc(d) } } }
            }
            is Screen.Tabs -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).padding(horizontal = 20.dp, vertical = 16.dp)) {
                    when (tab) {
                        0 -> HomeTab(db, refresh, status, onRescan = { rescanAll() },
                            onType = { screen = Screen.TypeList(it) }, onDoc = { openDoc(it) })
                        1 -> FilesTab(db, refresh, onDoc = { openDoc(it) },
                            onAddFolder = { folderLauncher.launch(null) }, onRescan = { rescanAll() })
                        else -> LibraryTab(db, refresh, status, onDoc = { openDoc(it) },
                            onAdd = { gid, label -> pendingGroupId = gid; pendingGroupLabel = label; bookLauncher.launch(arrayOf("*/*")) })
                    }
                }
                Row(Modifier.fillMaxWidth().background(T.s1).border(1.dp, T.outline).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    val tabs = listOf("Home" to GIcon.Home, "Files" to GIcon.Folder, "Library" to GIcon.Book)
                    tabs.forEachIndexed { i, (label, icon) ->
                        val sel = tab == i
                        Column(Modifier.weight(1f).heightIn(min = 56.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { tab = i }
                            .semantics { role = Role.Tab; selected = sel }
                            .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(icon, if (sel) T.text else T.text3, 24)
                            Spacer(Modifier.height(4.dp))
                            Txt(label, 11, if (sel) T.text else T.text3, bold = sel)
                            Spacer(Modifier.height(3.dp))
                            Box(Modifier.size(5.dp).clip(RoundedCornerShape(999.dp))
                                .background(if (sel) T.accent else Color.Transparent))
                        }
                    }
                }
            }
        }
    }
}

fun progressLabel(d: Doc): String {
    val parts = d.progress.split("/")
    val cur = parts.getOrNull(0)?.toIntOrNull()
    val total = parts.getOrNull(1)?.toIntOrNull()
    val where = when {
        cur != null && total != null && total > 0 ->
            (if (d.type == "EPUB") "Chapter ${cur + 1} of $total" else "Page ${cur + 1} of $total")
        cur != null && d.type == "PDF" -> "Page ${cur + 1}"
        else -> d.type
    }
    val ago = if (d.lastOpened > 0) "  ·  " + timeAgo(d.lastOpened) else ""
    return where + ago
}
fun timeAgo(t: Long): String {
    val mins = (System.currentTimeMillis() - t) / 60000
    return when {
        mins < 1 -> "just now"; mins < 60 -> "${mins}m ago"
        mins < 1440 -> "${mins / 60}h ago"; mins < 10080 -> "${mins / 1440}d ago"
        else -> "${mins / 10080}w ago"
    }
}
@OptIn(ExperimentalFoundationApi::class)
@Composable fun DocRow(d: Doc, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Row(Modifier.fillMaxWidth().graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(12.dp)).background(T.s1).border(1.dp, T.outline, RoundedCornerShape(12.dp))
        .combinedClickable(interactionSource = src, indication = null,
            onClick = onClick, onLongClick = onLongClick)
        .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        // cover spine detail
        Box(Modifier.width(3.dp).height(68.dp).clip(RoundedCornerShape(2.dp)).background(T.s4))
        Spacer(Modifier.width(10.dp))
        val ctx2 = LocalContext.current
        val thumbPath by produceState(d.coverPath, d.uri, d.mtime) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx2, d) } }
        val bmp = remember(thumbPath) { decodeSampled(thumbPath, 160) }
        // thumbnail always when one exists; badge only as no-thumbnail fallback
        if (bmp != null) Image(bmp.asImageBitmap(), d.displayTitle,
            Modifier.size(48.dp, 68.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
        else TypeBadge(d.type)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            SerifTxt(d.displayTitle, 16, T.text, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            Txt(progressLabel(d), 12, T.text2, maxLines = 1)
            val pct = progressPct(d.progress)
            if (pct > 0) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProgressBar(pct, Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                Txt("$pct%", 12, T.text2, bold = true)
            }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}
fun fmtSize(n: Long): String = when {
    n <= 0 -> ""; n < 1024 -> "$n B"; n < 1024 * 1024 -> "${n / 1024} KB"
    else -> "%.1f MB".format(n / 1048576.0)
}

@Composable
fun HomeTab(db: Db, refresh: Int, status: String, onRescan: () -> Unit,
            onType: (String) -> Unit, onDoc: (Doc) -> Unit) {
    val recent = remember(refresh) { db.recent() }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SerifTxt("GryShelf", 24, T.text)
                Spacer(Modifier.weight(1f))
                IconBtn(GIcon.Refresh, "Rescan") { onRescan() }
            }
            if (status.isNotBlank()) Txt(status, 12, T.text2)
            Spacer(Modifier.height(18.dp))
            SectionLabel("History")
            Spacer(Modifier.height(10.dp))
            if (recent.isEmpty()) Txt("Nothing read yet. Open a document from Files or Library.", 14, T.text2)
        }
        items(recent) { d -> DocRow(d) { onDoc(d) } }
        item {
            Spacer(Modifier.height(16.dp))
            SectionLabel("Browse by type")
            Spacer(Modifier.height(10.dp))
            // type grid stacked 3-wide, icons + names, never side-scroll
            DOC_TYPES.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { t ->
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(T.s1)
                            .border(1.dp, T.outline, RoundedCornerShape(12.dp))
                            .clickable { onType(t) }
                            .semantics { role = Role.Button }
                            .padding(vertical = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(typeIcon(t), T.icon, 30)
                            Spacer(Modifier.height(8.dp))
                            Txt(t, 11, T.text2, bold = true)
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

data class FileEntry(val uri: Uri, val docId: String, val name: String, val isDir: Boolean, val size: Long, val mtime: Long)

var lastListFailed=false
fun listChildren(ctx: Context, treeUri: Uri, parentDocId: String): List<FileEntry> { lastListFailed=false
    val out = mutableListOf<FileEntry>()
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
    try {
        val cur = ctx.contentResolver.query(childrenUri, cols, null, null, null)
        if (cur == null) lastListFailed = true
        cur?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2) ?: ""
                out.add(FileEntry(DocumentsContract.buildDocumentUriUsingTree(treeUri, id), id, name,
                    mime == DocumentsContract.Document.MIME_TYPE_DIR,
                    if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4)))
            }
        }
    } catch (t: Throwable) { ErrLog.add("list-children", t); lastListFailed=true }
    return out.sortedWith(compareByDescending<FileEntry> { it.isDir }.thenBy { it.name.lowercase() })
}

@Composable
fun FilesTab(db: Db, refresh: Int, onDoc: (Doc) -> Unit, onAddFolder: () -> Unit, onRescan: () -> Unit) {
    val ctx = LocalContext.current
    val allFiles = remember(refresh) { android.os.Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager() }
    var dir by remember { mutableStateOf<File?>(null) }
    var showDiag by remember { mutableStateOf(false) }
    val root = remember { Environment.getExternalStorageDirectory() }
    val cur = dir ?: root
    val entries = remember(cur, refresh, allFiles) {
        if (!allFiles) emptyList() else (cur.listFiles()?.filter { !it.name.startsWith(".") }
            ?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            ?: emptyList())
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SerifTxt("Files", 22, T.text)
            Spacer(Modifier.weight(1f))
            IconBtn(GIcon.Refresh, "Rescan storage") { onRescan() }
            IconBtn(GIcon.Plus, "Add folder") { onAddFolder() }
        }
        if (!allFiles) {
            Spacer(Modifier.height(12.dp))
            Txt("Allow all-files access so GryShelf can scan your whole storage, like WPS. One toggle, no internet involved.", 14, T.text2)
            Spacer(Modifier.height(12.dp))
            Btn("Allow all-files access", fill = true) {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + ctx.packageName)))
                } catch (t: Throwable) {
                    ErrLog.add("allfiles-settings", t)
                    try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    catch (t2: Throwable) { ErrLog.add("allfiles-settings2", t2) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Txt("Or grant folders one by one with the plus icon. Granted folders are scanned too.", 13, T.text3)
        } else {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (cur.absolutePath != root.absolutePath) {
                    IconBtn(GIcon.Back, "Up one folder") { dir = cur.parentFile }
                }
                Txt(cur.absolutePath.removePrefix(root.absolutePath).ifBlank { "/" }, 13, T.text2, maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn {
                items(entries) { f ->
                    val type = if (f.isDirectory) null else typeOf(f.name)
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(T.s1).clickable {
                        if (f.isDirectory) dir = f
                        else if (type != null) {
                            val doc = Doc(Uri.fromFile(f).toString(), f.name,
                                f.name.substringAfterLast('.', ""), type, f.length(), f.lastModified(),
                                "allfiles", "", "", "", 0, "")
                            db.upsert(doc); onDoc(db.get(doc.uri) ?: doc)
                        } else Toast.makeText(ctx, "Unsupported type", Toast.LENGTH_SHORT).show()
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (f.isDirectory) Icon(GIcon.Folder, T.icon, 28)
                        else if (type != null) {
                            val fdoc = remember(f.absolutePath, f.lastModified()) {
                                db.get(Uri.fromFile(f).toString()) ?: Doc(Uri.fromFile(f).toString(), f.name,
                                    f.name.substringAfterLast('.', ""), type, f.length(), f.lastModified(), "allfiles", "", "", "", 0, "") }
                            val tp by produceState("", fdoc.uri, fdoc.mtime) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx, fdoc) } }
                            val fb = remember(tp) { decodeSampled(tp, 160) }
                            if (fb != null) Image(fb.asImageBitmap(), f.name,
                                Modifier.size(40.dp, 56.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                            else TypeBadge(type)
                        } else TypeBadge("FILE")
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Txt(f.name, 15, if (f.isDirectory || type != null) T.text else T.text3,
                                bold = f.isDirectory, maxLines = 1)
                            if (f.isFile && f.length() > 0) Txt(fmtSize(f.length()), 12, T.text3)
                        }
                        if (f.isDirectory) Icon(GIcon.Chevron, T.text3, 20)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Txt("Diagnostics (${ErrLog.count()})", 12, T.text3,
            modifier = Modifier.clickable { showDiag = true }.heightIn(min=48.dp).padding(vertical = 10.dp))
    }
    if (showDiag) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showDiag = false }) {
            Column(Modifier.clip(RoundedCornerShape(16.dp)).background(T.s2).padding(20.dp)
                .verticalScroll(rememberScrollState())) {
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

@OptIn(ExperimentalFoundationApi::class)
@Composable fun BookCard(b: Doc, onLongClick: () -> Unit, onClick: () -> Unit) {
    Column(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        val ctx2 = LocalContext.current
        val thumbPath by produceState(b.coverPath, b.uri, b.mtime) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx2, b) } }
        val bmp = remember(thumbPath) { decodeSampled(thumbPath, 300) }
        Box(Modifier.fillMaxWidth().aspectRatio(0.68f).clip(RoundedCornerShape(12.dp))
            .background(T.s2).border(1.dp, T.outline, RoundedCornerShape(12.dp))) {
            // thumbnail ALWAYS when one exists, incl. inside groups
            if (bmp != null) Image(bmp.asImageBitmap(), b.displayTitle,
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Column(Modifier.fillMaxSize().padding(12.dp)) {
                Icon(typeIcon(b.type), T.icon, 30)
                Spacer(Modifier.height(8.dp)); SerifTxt(b.displayTitle, 14, T.text, maxLines = 3)
            }
            Box(Modifier.align(Alignment.CenterStart).width(3.dp).fillMaxHeight().background(T.s4))
            val pct = progressPct(b.progress)
            if (pct in 1..99) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Color(0xB3101216)).padding(6.dp)) { ProgressBar(pct) }
            Box(Modifier.align(Alignment.TopEnd)) { MenuBtn("Options for ${b.displayTitle}") { onLongClick() } }
            if (pct >= 100) Box(Modifier.align(Alignment.TopStart).padding(8.dp)
                .clip(RoundedCornerShape(999.dp)).background(T.s4).padding(6.dp)) {
                Icon(GIcon.Check, T.text, 14)
            }
        }
        Spacer(Modifier.height(8.dp))
        SerifTxt(b.displayTitle, 14, T.text, maxLines = 2)
        Txt(listOf(b.author, b.type, if (progressPct(b.progress) > 0) "${progressPct(b.progress)}%" else "")
            .filter { it.isNotBlank() }.joinToString("  ·  "), 11, T.text3, maxLines = 1)
    }
}

@Composable fun MenuDialog(title: String, items: List<Pair<String, () -> Unit>>, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(T.s1)
            .border(1.dp, T.outline, RoundedCornerShape(16.dp)).padding(16.dp)
            .verticalScroll(rememberScrollState())) {
            SerifTxt(title, 17, T.text, maxLines = 2)
            Spacer(Modifier.height(8.dp))
            items.forEach { (label, act) ->
                Txt(label, 15, T.text, modifier = Modifier.fillMaxWidth()
                    .clickable { act() }.heightIn(min = 48.dp).padding(vertical = 13.dp))
            }
            Spacer(Modifier.height(4.dp))
            Btn("Cancel") { onDismiss() }
        }
    }
}

@Composable fun NameDialog(title: String, initial: String, confirm: String,
                        onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(T.s1)
            .border(1.dp, T.outline, RoundedCornerShape(16.dp)).padding(20.dp)) {
            SerifTxt(title, 18, T.text, maxLines = 2)
            Spacer(Modifier.height(14.dp))
            Field(value, "Group name", Modifier.fillMaxWidth()) { value = it }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn(confirm, fill = true) { if (value.isNotBlank()) onConfirm(value.trim()) }
                Btn("Cancel") { onDismiss() }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryTab(db: Db, refresh: Int, status: String = "", onDoc: (Doc) -> Unit, onAdd: (Long?, String) -> Unit) {
    val ctx = LocalContext.current
    var localRefresh by remember { mutableStateOf(0) }
    val books = remember(refresh, localRefresh) { db.library() }
    val groups = remember(refresh, localRefresh) { db.groups() }
    var tab by remember { mutableStateOf("All") } // All | Groups (no Ungrouped: All covers it)
    var openGroup by remember { mutableStateOf<Group?>(null) }
    var menuDoc by remember { mutableStateOf<Doc?>(null) }
    var menuGroup by remember { mutableStateOf<Group?>(null) }
    var newGroupFor by remember { mutableStateOf<Doc?>(null) }
    var creatingGroup by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Group?>(null) }
    var deleting by remember { mutableStateOf<Group?>(null) }
    var removing by remember { mutableStateOf<Doc?>(null) }
    BackHandler(enabled = openGroup != null) { openGroup = null }
    fun bump(msg: String? = null) { localRefresh++; if (msg != null) Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }

    val g = openGroup
    if (g != null) {
        val gdocs = remember(refresh, localRefresh, g.id) { db.groupDocs(g.id) }
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBtn(GIcon.Back, "Back") { openGroup = null }
                Column(Modifier.weight(1f)) {
                    SerifTxt(g.label, 20, T.text, maxLines = 1)
                    Txt("${gdocs.size} book${if (gdocs.size == 1) "" else "s"}", 12, T.text2)
                }
                IconBtn(GIcon.Plus, "Add books to ${g.label}") { onAdd(g.id, g.label) }
            }
            Spacer(Modifier.height(14.dp))
            if (gdocs.isEmpty()) EmptyState("No books in this group yet",
                "Long-press a book in All, then Add to group.")
            LazyVerticalGrid(GridCells.Adaptive(104.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                items(gdocs) { b -> BookCard(b, onLongClick = { menuDoc = b }) { onDoc(b) } }
            }
        }
    } else Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SerifTxt("Library", 22, T.text)
            Spacer(Modifier.weight(1f))
            if (tab == "Groups") IconBtn(GIcon.Plus, "New group") { creatingGroup = true }
            IconBtn(GIcon.Plus, "Add books") { onAdd(null, "") }
        }
        if (status.isNotBlank()) Txt(status, 12, T.text2)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Groups").forEach { f -> Chip(f, tab == f) { tab = f } }
        }
        Spacer(Modifier.height(16.dp))
        if (tab == "All") {
            if (books.isEmpty()) EmptyState("No books here yet", "Tap the plus to add novels, or rescan from Home.")
            LazyVerticalGrid(GridCells.Adaptive(104.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                items(books) { b -> BookCard(b, onLongClick = { menuDoc = b }) { onDoc(b) } }
            }
        } else {
            if (groups.isEmpty()) EmptyState("No groups yet",
                "Create a group, or long-press a book in All and choose New group with this book.",
                "New group") { creatingGroup = true }
            LazyVerticalGrid(GridCells.Adaptive(104.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                items(groups) { grp ->
                    Column(Modifier.combinedClickable(onClick = { openGroup = grp },
                        onLongClick = { menuGroup = grp })) {
                        val cover = remember(grp.coverUri, localRefresh) { db.get(grp.coverUri) }
                        val thumbPath by produceState("", grp.coverUri, localRefresh) {
                            value = if (cover == null) "" else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx, cover) } }
                        val bmp = remember(thumbPath) { decodeSampled(thumbPath, 300) }
                        Box(Modifier.fillMaxWidth().aspectRatio(0.68f).clip(RoundedCornerShape(12.dp))
                            .background(T.s2).border(1.dp, T.outline, RoundedCornerShape(12.dp))) {
                            // group cover = first book added, thumbnail always when it exists
                            if (bmp != null) Image(bmp.asImageBitmap(), grp.label,
                                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else Column(Modifier.fillMaxSize().padding(12.dp)) {
                                Icon(GIcon.Folder, T.icon, 30)
                                Spacer(Modifier.height(8.dp)); SerifTxt(grp.label, 14, T.text, maxLines = 3)
                            }
                            Box(Modifier.align(Alignment.CenterStart).width(3.dp).fillMaxHeight().background(T.s4))
                            Box(Modifier.align(Alignment.TopEnd)) { MenuBtn("Options for group ${grp.label}") { menuGroup = grp } }
                        }
                        Spacer(Modifier.height(8.dp))
                        SerifTxt(grp.label, 14, T.text, maxLines = 2)
                        Txt("${grp.count} book${if (grp.count == 1) "" else "s"}", 11, T.text3)
                    }
                }
            }
        }
    }

    menuDoc?.let { b ->
        val inGroup = openGroup
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items.add("Open" to { menuDoc = null; onDoc(b) })
        groups.forEach { grp ->
            items.add("Add to group: ${grp.label}" to {
                db.addToGroup(grp.id, b.uri); menuDoc = null; bump("Added to ${grp.label}") })
        }
        items.add("New group with this book" to { menuDoc = null; newGroupFor = b })
        if (inGroup != null) items.add("Remove from group" to {
            db.removeFromGroup(inGroup.id, b.uri); menuDoc = null; bump("Removed from ${inGroup.label}") })
        items.add("Remove from Library" to { menuDoc = null; removing = b })
        MenuDialog(b.displayTitle, items) { menuDoc = null }
    }
    menuGroup?.let { grp ->
        MenuDialog(grp.label, listOf(
            "Open" to { menuGroup = null; openGroup = grp },
            "Rename group" to { menuGroup = null; renaming = grp },
            "Delete group" to { menuGroup = null; deleting = grp }
        )) { menuGroup = null }
    }
    if (creatingGroup) NameDialog("New group", "", "Create",
        onDismiss = { creatingGroup = false }) { name ->
        db.createGroup(name); creatingGroup = false; tab = "Groups"; bump("Group created") }
    newGroupFor?.let { b ->
        NameDialog("New group with this book", "", "Create",
            onDismiss = { newGroupFor = null }) { name ->
            db.createGroup(name, b.uri); newGroupFor = null; bump("Group created") }
    }
    renaming?.let { grp ->
        NameDialog("Rename group", grp.label, "Rename",
            onDismiss = { renaming = null }) { name ->
            db.renameGroup(grp.id, name); renaming = null; bump("Renamed") }
    }
    deleting?.let { grp ->
        MenuDialog("Delete group \"${grp.label}\"? Books stay in Library.", listOf(
            "Delete group" to { db.deleteGroup(grp.id); deleting = null; bump("Group deleted") }
        )) { deleting = null }
    }
    removing?.let { b ->
        MenuDialog("Remove \"${b.displayTitle}\" from Library All list? Group memberships, progress and bookmarks are kept; the file is not deleted.", listOf(
            "Remove from All list" to { db.removeFromLibrary(b.uri); removing = null; bump("Removed from Library All list") }
        )) { removing = null }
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

// ---------- scanning ----------
fun queryName(ctx: Context, uri: Uri): String? = try {
    ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
} catch (t: Throwable) { ErrLog.add("query-name", t); null }

data class ScanResult(val count:Int,val complete:Boolean)
fun scanAllFiles(ctx: Context, db: Db): ScanResult {
    val seen = mutableSetOf<String>(); var count = 0; var complete = true
    val root = Environment.getExternalStorageDirectory()
    fun walk(dir: File, depth: Int) {
        if (depth > 10 || count > 20000) { complete = false; return }
        val kids = try { dir.listFiles() } catch (t: Throwable) { ErrLog.add("scan-all-list", t); null }
        if (kids == null) { complete = false; return }
        for (f in kids) {
            if (f.name.startsWith(".")) continue
            val rel = f.absolutePath.removePrefix(root.absolutePath)
            if (rel.startsWith("/Android/data") || rel.startsWith("/Android/obb")) continue
            if (f.isDirectory) { walk(f, depth + 1); continue }
            val type = typeOf(f.name) ?: continue
            val uri = Uri.fromFile(f).toString()
            seen.add(uri); count++
            val old = db.get(uri)
            db.upsert(Doc(uri, f.name, f.name.substringAfterLast('.', ""), type,
                f.length(), f.lastModified(), "allfiles", "", "", "", 0, ""))
            if (type == "EPUB" && (old == null || old.coverPath.isBlank() || old.mtime != f.lastModified()))
                enrichEpub(ctx, db, uri)
        }
    }
    try { walk(root, 0); if (complete && seen.isNotEmpty()) db.pruneTree("allfiles", seen) else { complete = false; ErrLog.add("scan-all", "truncated/empty walk, prune skipped") } }
    catch (t: Throwable) { ErrLog.add("scan-all", t); complete=false }
    return ScanResult(count, complete)
}

val scanLock = Any()
fun scanTree(ctx: Context, db: Db, treeUri: Uri): ScanResult = synchronized(scanLock) { scanTreeInner(ctx, db, treeUri) }
fun scanTreeInner(ctx: Context, db: Db, treeUri: Uri): ScanResult {
    val seen = mutableSetOf<String>()
    var count = 0; var complete = true
    fun walk(docId: String, depth: Int) {
        if (depth > 12) { complete=false; return }
        val kids=listChildren(ctx, treeUri, docId); if (lastListFailed) complete=false
        for (e in kids) {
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
        if (complete && seen.isNotEmpty()) db.pruneTree(treeUri.toString(), seen)
        else ErrLog.add("scan", "incomplete/empty SAF walk, prune skipped")
    } catch (t: Throwable) { ErrLog.add("scan", t); complete=false }
    return ScanResult(count, complete)
}

fun copyToCache(ctx: Context, uriStr: String, ext: String): File? {
    val uri = Uri.parse(uriStr)
    val dir = File(ctx.cacheDir, "docs").apply { mkdirs() }
    val safeExt = ext.filter { it.isLetterOrDigit() }.take(8).ifBlank { "bin" }
    val out = File(dir, "${hash(uriStr)}.$safeExt")
    return try {
        if (uri.scheme == "file") {
            val src = File(uri.path ?: return null)
            if (out.exists() && out.length() == src.length() && out.lastModified() >= src.lastModified()) return out
            val tmp = File.createTempFile(out.name, ".tmp", dir); src.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }; if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite=true); tmp.delete() }
        } else {
            val tmp = File.createTempFile(out.name, ".tmp", dir)
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024); var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > 512L * 1024 * 1024) throw IllegalStateException("file over 512MB cap")
                        output.write(buf, 0, n)
                    }
                }
            } ?: return null
            if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite=true); tmp.delete() }
        }
        out
    } catch (t: Throwable) { ErrLog.add("copy-cache", t); null }
}

fun enrichEpub(ctx: Context, db: Db, uri: String) {
    try {
        val f = copyToCache(ctx, uri, "epub") ?: return
        if (zipPreflight(f) != null) { ErrLog.add("epub-meta","preflight rejected"); return }
        val meta = JSONObject(Native.nativeEpubMeta(f.absolutePath))
        if (meta.has("error")) { ErrLog.add("epub-meta", meta.optString("error")); return }
        var coverPath = ""
        val cover = meta.optString("cover")
        if (cover.isNotBlank()) {
            val dir = File(ctx.filesDir, "covers").apply { mkdirs() }
            val out = File(dir, "${hash(uri)}.img")
            if (Native.nativeExtractEntry(f.absolutePath, cover, out.absolutePath)) coverPath = out.absolutePath
        }
        val oldCover = db.get(uri)?.coverPath ?: ""
        db.setMeta(uri, meta.optString("title"), meta.optString("author"), coverPath.ifBlank { oldCover })
    } catch (t: Throwable) { ErrLog.add("enrich-epub", t) }
}
