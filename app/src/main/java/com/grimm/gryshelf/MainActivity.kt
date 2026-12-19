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
import androidx.compose.ui.semantics.contentDescription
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


// Survives composition disposal: SAF copy-back must finish after navigation.
val AppScope = kotlinx.coroutines.CoroutineScope(
    kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

fun hash(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

class MainActivity : ComponentActivity() {
    lateinit var db: Db
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        BgLog.log(this, "app", "start")
        val viewUri = intent?.data?.toString()
        setContent { App(db, viewUri) }
    }
}

sealed class Screen {
    object Tabs : Screen()
    object Settings : Screen()
    data class TypeList(val type: String) : Screen()
    data class Reader(val doc: Doc) : Screen()
    data class Editor(val doc: Doc) : Screen()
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
        .padding(horizontal = 16.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Txt(label, 13, if (fill) T.bg else T.text, bold = true)
    }
}
@Composable fun Field(value: String, hint: String, modifier: Modifier = Modifier, minLines: Int = 1, onChange: (String) -> Unit) {
    Box(modifier.heightIn(min = 46.dp).clip(RoundedCornerShape(Tok.searchRadius)).background(T.s3)
        .border(1.dp, T.outline, RoundedCornerShape(Tok.searchRadius))
        .padding(horizontal = 14.dp, vertical = Tok.searchPadV)) {
        if (value.isEmpty()) Txt(hint, Tok.searchText, Dim)
        BasicTextField(value, onChange, Modifier.fillMaxWidth().heightIn(min = (minLines * 20).dp),
            textStyle = TextStyle(color = Paper, fontSize = Tok.searchText.sp))
    }
}

@Composable
fun App(db: Db, viewUri: String?) {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Tabs) }
    var tab by remember { mutableStateOf(0) }
    var librarySelecting by remember { mutableStateOf(false) }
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
                            if (type == "EPUB") enrichEpub(ctx, db, uri.toString())
                        } catch (t: Throwable) { ErrLog.add("library-add", t); failed.add(name) }
                    }
                }
                status = "Added $added to Library" +
                    (if (skipped.isEmpty()) "" else " · skipped ${skipped.size} unsupported: ${skipped.take(3).joinToString(", ")}" + if (skipped.size > 3) " +${skipped.size - 3} more" else "") +
                    (if (failed.isEmpty()) "" else " · problems: ${failed.take(3).joinToString(", ")}")
                refresh++
            }
        }
    }
    BackHandler(enabled = screen !is Screen.Tabs) { screen = Screen.Tabs; refresh++ }
    Box(Modifier.fillMaxSize().background(T.bg)) {
        when (val s = screen) {
            is Screen.Reader -> ReaderScreen(db, s.doc, onBack = { screen = Screen.Tabs; refresh++ })
            is Screen.Editor -> EditorScreen(db, s.doc, onDone = { tab = 2; screen = Screen.Tabs; refresh++ })
            is Screen.Settings -> SettingsScreen(
                onBack = { screen = Screen.Tabs },
                onAddFolder = { folderLauncher.launch(null) },
                onRescan = { rescanAll() })
            is Screen.TypeList -> Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(GIcon.Back, "Back") { screen = Screen.Tabs }
                    Spacer(Modifier.width(8.dp)); TypeBadge(s.type, compact = true, w = 34.dp, h = 42.dp); Spacer(Modifier.width(12.dp)); SerifTxt(s.type, Tok.screenTitle, T.text)
                }
                Spacer(Modifier.height(12.dp))
                val docs = remember(refresh, s.type) { db.byType(s.type) }
                if (docs.isEmpty()) Txt("Nothing indexed yet.", 14, Dim)
                LazyColumn { items(docs) { d -> DocRow(d) { openDoc(d) } } }
            }
            is Screen.Tabs -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).padding(horizontal = 20.dp, vertical = 16.dp)) {
                    when (tab) {
                        0 -> HomeTab(db, refresh, status, onRescan = { rescanAll() },
                            onType = { screen = Screen.TypeList(it) }, onDoc = { openDoc(it) },
                            onSettings = { screen = Screen.Settings })
                        1 -> LibraryTab(db, refresh, status, onDoc = { openDoc(it) },
                            onAdd = { bookLauncher.launch(arrayOf("*/*")) },
                            onSelecting = { librarySelecting = it })
                        else -> EditingTab(db, refresh, onEdit = { d ->
                            db.touch(d.uri); screen = Screen.Editor(d) })
                    }
                }
                if (!librarySelecting) Box(Modifier.fillMaxWidth()
                    .padding(horizontal = Tok.navMargin, vertical = 10.dp)) {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Tok.navRadius))
                        .background(Color(0xF50A0A0B)).border(1.dp, T.outline, RoundedCornerShape(Tok.navRadius))
                        .padding(horizontal = 6.dp, vertical = 8.dp)) {
                    val tabs = listOf("Home" to GIcon.Home, "Library" to GIcon.Book, "Editing" to GIcon.Pencil)
                    tabs.forEachIndexed { i, (label, icon) ->
                        val sel = tab == i
                        Column(Modifier.weight(1f)
                            .clip(RoundedCornerShape(15.dp))
                            .background(if (sel) Color(0xFF2E2E33) else Color.Transparent)
                            .clickable { tab = i }
                            .semantics { role = Role.Tab; selected = sel }
                            .padding(vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(icon, if (sel) T.text else T.text3, Tok.navIcon)
                            Spacer(Modifier.height(3.dp))
                            Txt(label, Tok.navLabel, if (sel) T.text else T.text3, bold = sel)
                            Spacer(Modifier.height(2.dp))
                            Box(Modifier.size(4.dp).clip(RoundedCornerShape(999.dp))
                                .background(if (sel) T.text else Color.Transparent))
                        }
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
        .clip(RoundedCornerShape(Tok.radius)).background(T.s1).border(1.dp, T.outline, RoundedCornerShape(Tok.radius))
        .combinedClickable(interactionSource = src, indication = null,
            onClick = onClick, onLongClick = onLongClick)
        .padding(Tok.histPad), verticalAlignment = Alignment.CenterVertically) {
        val ctx2 = LocalContext.current
        val thumbPath by produceState(d.coverPath, d.uri, d.mtime) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx2, d) } }
        val bmp = remember(thumbPath) { decodeSampled(thumbPath, 160) }
        // thumbnail always when one exists; badge only as no-thumbnail fallback
        if (bmp != null) Image(bmp.asImageBitmap(), d.displayTitle,
            Modifier.size(Tok.histCoverW, Tok.histCoverH).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
        else TypeBadge(d.type, compact = true, w = Tok.histCoverW, h = Tok.histCoverH)
        Spacer(Modifier.width(Tok.histGap))
        Column(Modifier.weight(1f)) {
            SerifTxt(d.displayTitle, Tok.histTitle, T.text, maxLines = 1)
            Spacer(Modifier.height(3.dp))
            Txt(progressLabel(d), Tok.histMeta, T.text3, maxLines = 1)
            val pct = progressPct(d.progress)
            if (pct > 0) {
                // single progress indicator: bar only, no percent text
                Spacer(Modifier.height(7.dp))
                ProgressBar(pct)
            }
        }
    }
    Spacer(Modifier.height(10.dp))
}
fun fmtSize(n: Long): String = when {
    n <= 0 -> ""; n < 1024 -> "$n B"; n < 1024 * 1024 -> "${n / 1024} KB"
    else -> "%.1f MB".format(n / 1048576.0)
}

@Composable
fun HomeTab(db: Db, refresh: Int, status: String, onRescan: () -> Unit,
            onType: (String) -> Unit, onDoc: (Doc) -> Unit, onSettings: () -> Unit = {}) {
    val recent = remember(refresh) { db.recent() }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(Tok.brandMark).clip(RoundedCornerShape(Tok.brandMarkRadius))
                    .background(Color(0xFF2E2E33)), contentAlignment = Alignment.Center) {
                    Icon(GIcon.Book, T.text, 18)
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    SerifTxt("GryShelf", Tok.brandTitle, T.text)
                    Txt("YOUR SHELF", Tok.brandSub, T.text3, bold = true)
                }
                Spacer(Modifier.weight(1f))
                IconBtn(GIcon.Refresh, "Rescan") { onRescan() }
                IconBtn(GIcon.Gear, "Settings") { onSettings() }
            }
            if (status.isNotBlank()) Txt(status, 11, T.text3)
            Spacer(Modifier.height(14.dp))
            // doc-type grid on top (Director swap), colored file icons
            DOC_TYPES.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tok.tileGap)) {
                    row.forEach { t ->
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(Tok.radius)).background(T.s1)
                            .border(1.dp, T.outline, RoundedCornerShape(Tok.radius))
                            .clickable { onType(t) }
                            .semantics { role = Role.Button; contentDescription = "$t files" }
                            .padding(vertical = Tok.tilePadV),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            // icon-only badge: type name appears once, as the tile label
                            TypeBadge(t, compact = true, w = 34.dp, h = 42.dp)
                            Spacer(Modifier.height(7.dp))
                            Txt(t, Tok.tileLabel, T.text2, bold = true)
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(Tok.tileGap))
            }
            Spacer(Modifier.height(12.dp))
            SectionLabel("History")
            Spacer(Modifier.height(12.dp))
            if (recent.isEmpty()) Txt("Nothing read yet.", 14, T.text2)
        }
        items(recent) { d -> DocRow(d) { onDoc(d) } }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable fun BookCard(b: Doc, onLongClick: () -> Unit, selected: Boolean = false, selecting: Boolean = false, onMenu: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
        .semantics(mergeDescendants = true) {
            role = Role.Button
            contentDescription = b.displayTitle +
                if (selecting) (if (selected) ", selected" else ", not selected") else ""
            this.selected = selected
        }) {
        val ctx2 = LocalContext.current
        val thumbPath by produceState(b.coverPath, b.uri, b.mtime) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx2, b) } }
        val bmp = remember(thumbPath) { decodeSampled(thumbPath, 300) }
        Box(Modifier.fillMaxWidth().aspectRatio(0.73f).clip(RoundedCornerShape(Tok.radiusSm))
            .background(T.s2).border(if (selected) 2.dp else 1.dp,
                if (selected) T.text else T.outline, RoundedCornerShape(Tok.radiusSm))) {
            // thumbnail ALWAYS when one exists, incl. inside groups
            if (bmp != null) Image(bmp.asImageBitmap(), b.displayTitle,
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Column(Modifier.fillMaxSize().padding(12.dp)) {
                Icon(typeIcon(b.type), T.icon, 30)
                Spacer(Modifier.height(8.dp)); SerifTxt(b.displayTitle, 14, T.text, maxLines = 3)
            }
            if (bmp != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(Color.Transparent, Color(0xE6000000))))
                .padding(horizontal = 12.dp, vertical = 12.dp)) {
                Txt(b.displayTitle, Tok.coverTitle, T.text, bold = true, maxLines = 2)
            }
            val pct = progressPct(b.progress)
            if (pct in 1..99) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Color(0xB3000000)).padding(6.dp)) { ProgressBar(pct) }
            if (selecting) Box(Modifier.align(Alignment.TopStart).padding(8.dp).size(28.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (selected) T.text else Color(0xB3000000))
                .border(1.dp, T.text, RoundedCornerShape(999.dp)),
                contentAlignment = Alignment.Center) {
                if (selected) Icon(GIcon.Check, T.bg, 16)
            } else if (onMenu != null) Box(Modifier.align(Alignment.TopEnd)) {
                MenuBtn("Book options") { onMenu() }
            }
            if (pct >= 100 && !selecting) Box(Modifier.align(Alignment.TopEnd).padding(8.dp)
                .clip(RoundedCornerShape(999.dp)).background(T.s4).padding(6.dp)) {
                Icon(GIcon.Check, T.text, 14)
            }
        }
        // title lives on the cover overlay only (AniTail); nothing below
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
fun LibraryTab(db: Db, refresh: Int, status: String = "", onDoc: (Doc) -> Unit, onAdd: () -> Unit, onSelecting: (Boolean) -> Unit = {}) {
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
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember { mutableStateOf(false) }
    var addSheet by remember { mutableStateOf(false) }
    var newGroupForSelection by remember { mutableStateOf(false) }
    fun exitSelect() { selecting = false; selected = emptySet() }
    LaunchedEffect(selecting) { onSelecting(selecting) }
    DisposableEffect(Unit) { onDispose { onSelecting(false) } }
    fun toggleSelect(b: Doc) {
        selected = if (b.uri in selected) selected - b.uri else selected + b.uri
    }
    fun bump(msg: String? = null) { localRefresh++; if (msg != null) Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }

    val g = openGroup
    Column(Modifier.fillMaxSize()) {
    Box(Modifier.weight(1f)) {
    BackHandler(enabled = selecting || g != null) {
        if (selecting) exitSelect() else openGroup = null
    }
    if (g != null) {
        val gdocs = remember(refresh, localRefresh, g.id) { db.groupDocs(g.id) }
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBtn(GIcon.Back, "Back") { openGroup = null }
                Column(Modifier.weight(1f)) {
                    SerifTxt(g.label, Tok.screenTitle, T.text, maxLines = 1)
                    Txt("${gdocs.size} book${if (gdocs.size == 1) "" else "s"}", 12, T.text2)
                }
                IconBtn(GIcon.Plus, "Add books") { onAdd() }
            }
            Spacer(Modifier.height(14.dp))
            if (gdocs.isEmpty()) EmptyState("No books in this group yet", "")
            LazyVerticalGrid(GridCells.Fixed(2), horizontalArrangement = Arrangement.spacedBy(Tok.libGapX),
                verticalArrangement = Arrangement.spacedBy(Tok.libGapY)) {
                items(gdocs) { b -> BookCard(b,
                    onLongClick = { selecting = true; selected = setOf(b.uri) },
                    selected = b.uri in selected, selecting = selecting,
                    onMenu = { menuDoc = b }) {
                    if (selecting) toggleSelect(b) else onDoc(b) } }
            }
        }
    } else Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SerifTxt("Library", Tok.screenTitle, T.text)
            Spacer(Modifier.weight(1f))
            if (tab == "Groups") IconBtn(GIcon.Plus, "New group") { creatingGroup = true }
            IconBtn(GIcon.Plus, "Add books") { onAdd() }
        }
        if (status.isNotBlank()) Txt(status, 12, T.text2)
        Spacer(Modifier.height(14.dp))
        SegRow(Modifier.fillMaxWidth()) {
            listOf("All", "Groups").forEach { f ->
                Box(Modifier.weight(1f)) { Chip(f, tab == f) { tab = f } }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (tab == "All") {
            if (books.isEmpty()) EmptyState("No books here yet", "")
            LazyVerticalGrid(GridCells.Fixed(2), horizontalArrangement = Arrangement.spacedBy(Tok.libGapX),
                verticalArrangement = Arrangement.spacedBy(Tok.libGapY)) {
                items(books) { b -> BookCard(b,
                    onLongClick = { selecting = true; selected = setOf(b.uri) },
                    selected = b.uri in selected, selecting = selecting,
                    onMenu = { menuDoc = b }) {
                    if (selecting) toggleSelect(b) else onDoc(b) } }
            }
        } else {
            if (groups.isEmpty()) EmptyState("No groups yet", "", "New group") { creatingGroup = true }
            LazyVerticalGrid(GridCells.Fixed(2), horizontalArrangement = Arrangement.spacedBy(Tok.libGapX),
                verticalArrangement = Arrangement.spacedBy(Tok.libGapY)) {
                items(groups) { grp ->
                    Column(Modifier.combinedClickable(onClick = { openGroup = grp },
                        onLongClick = { menuGroup = grp })) {
                        val cover = remember(grp.coverUri, localRefresh) { db.get(grp.coverUri) }
                        val thumbPath by produceState("", grp.coverUri, localRefresh) {
                            value = if (cover == null) "" else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx, cover) } }
                        val bmp = remember(thumbPath) { decodeSampled(thumbPath, 300) }
                        Box(Modifier.fillMaxWidth().aspectRatio(0.73f).clip(RoundedCornerShape(Tok.radiusSm))
                            .background(T.s2).border(1.dp, T.outline, RoundedCornerShape(Tok.radiusSm))) {
                            // group cover = first book added, thumbnail always when it exists
                            if (bmp != null) Image(bmp.asImageBitmap(), grp.label,
                                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else Column(Modifier.fillMaxSize().padding(12.dp)) {
                                Icon(GIcon.Folder, T.icon, 30)
                                Spacer(Modifier.height(8.dp)); SerifTxt(grp.label, 14, T.text, maxLines = 3)
                            }
                            Box(Modifier.align(Alignment.TopEnd)) { MenuBtn("Group options") { menuGroup = grp } }
                        }
                        Spacer(Modifier.height(8.dp))
                        SerifTxt(grp.label, 13, T.text, maxLines = 2)
                        Txt("${grp.count} book${if (grp.count == 1) "" else "s"}", 11, T.text3)
                    }
                }
            }
        }
    }

    } // content Box
    if (selecting) {
        Column(Modifier.fillMaxWidth().background(T.s2).border(1.dp, T.outline)
            .padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("${selected.size} selected", 15, T.text, bold = true)
                Spacer(Modifier.weight(1f))
                Btn("Select all") {
                    val pool = if (openGroup != null) db.groupDocs(openGroup!!.id) else books
                    selected = pool.map { it.uri }.toSet()
                }
                Spacer(Modifier.width(8.dp))
                Btn("Cancel") { exitSelect() }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("Add to group", fill = selected.isNotEmpty()) {
                    if (selected.isNotEmpty()) addSheet = true
                }
                Btn("Done") { exitSelect() }
            }
        }
    }
    } // root Column: select bar sits at bottom, nav hidden by App
    if (addSheet) {
        val items = groups.map { grp -> "${grp.label}  (${grp.count})" to {
            selected.forEach { uri -> db.addToGroup(grp.id, uri) }
            val n = selected.size; addSheet = false; exitSelect()
            bump("$n book${if (n == 1) "" else "s"} added to ${grp.label}")
        } } + listOf("New group" to { addSheet = false; newGroupForSelection = true })
        MenuDialog("Add to group", items) { addSheet = false }
    }
    if (newGroupForSelection) NameDialog("New group", "", "Create",
        onDismiss = { newGroupForSelection = false }) { name ->
        val uris = selected.toList()
        val gid = db.createGroup(name, uris.firstOrNull())
        uris.drop(1).forEach { db.addToGroup(gid, it) }
        newGroupForSelection = false; exitSelect(); bump("Group created")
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
        items.add("Remove from Library" to {
            db.removeFromLibrary(b.uri); menuDoc = null; bump("Removed from Library") })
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
    try { walk(root, 0); if (complete) db.pruneTree("allfiles", seen) else ErrLog.add("scan-all", "truncated walk, prune skipped") }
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

// ---------- Editing tab: type lists only, search within tab, no preload ----------
@Composable
fun EditingTab(db: Db, refresh: Int, onEdit: (Doc) -> Unit) {
    var type by remember { mutableStateOf("DOCX") }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    val docs = remember(refresh, type, query) {
        db.byType(type).filter { query.isBlank() ||
            it.displayTitle.contains(query, true) || it.name.contains(query, true) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column {
                SerifTxt("Editing", Tok.screenTitle, T.text)
                Txt("${docs.size} $type", Tok.editorSub, T.text3, bold = true)
            }
            Spacer(Modifier.weight(1f))
            IconBtn(GIcon.Search, "Search $type") { searchOpen = !searchOpen; if (!searchOpen) query = "" }
        }
        Spacer(Modifier.height(10.dp))
        SegRow(Modifier.fillMaxWidth()) {
            listOf("DOCX", "XLSX", "PDF").forEach { t ->
                Box(Modifier.weight(1f)) { Chip(t, type == t) { type = t; query = "" } }
            }
        }
        if (searchOpen) {
            Spacer(Modifier.height(10.dp))
            Field(query, "Search $type", Modifier.fillMaxWidth()) { query = it }
        }
        Spacer(Modifier.height(14.dp))
        if (docs.isEmpty()) EmptyState("No $type files", "")
        LazyColumn(Modifier.fillMaxSize()) {
            items(docs) { d ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Tok.radius)).background(T.s1)
                    .border(1.dp, T.outline, RoundedCornerShape(Tok.radius))
                    .clickable { onEdit(d) }
                    .semantics { role = Role.Button; contentDescription = "Edit ${d.displayTitle}" }
                    .padding(Tok.editRowPad), verticalAlignment = Alignment.CenterVertically) {
                    val ctx3 = LocalContext.current
                    val tp by produceState(d.coverPath, d.uri, d.mtime) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx3, d) } }
                    val tb = remember(tp) { decodeSampled(tp, 160) }
                    if (tb != null) Image(tb.asImageBitmap(), d.displayTitle,
                        Modifier.size(Tok.editCoverW, Tok.editCoverH).clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop)
                    else TypeBadge(d.type, compact = true, w = Tok.editCoverW, h = Tok.editCoverH)
                    Spacer(Modifier.width(Tok.histGap))
                    Column(Modifier.weight(1f)) {
                        SerifTxt(d.displayTitle, Tok.editTitle, T.text, maxLines = 1)
                        Spacer(Modifier.height(3.dp))
                        Txt(listOf(fmtSize(d.size),
                            if (d.mtime > 0) timeAgo(d.mtime) else "")
                            .filter { it.isNotBlank() }.joinToString("  ·  "),
                            Tok.editMeta, T.text3, maxLines = 1)
                    }
                    Box(Modifier.size(Tok.editOpen).clip(RoundedCornerShape(Tok.editOpenRadius))
                        .background(Color(0xFF2E2E33)), contentAlignment = Alignment.Center) {
                        Icon(GIcon.Pencil, T.text2, 16)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

// Pressing a document in Editing opens contents + tools; Save and Return
// live inside the editor (office toolbar / PDF annotate screen).
@Composable
fun EditorScreen(db: Db, doc: Doc, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var file by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf("") }
    var launched by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(doc.uri) {
        val parsed = Uri.parse(doc.uri)
        file = if (parsed.scheme == "file" && parsed.path != null) File(parsed.path!!)
            else withContext(Dispatchers.IO) { copyToCache(ctx, doc.uri, doc.ext.ifBlank { "bin" }) }
        if (file == null || !file!!.exists()) error = "Could not open this file."
    }
    var pdfLaunchedAt by remember { mutableStateOf(0L) }
    val pdfLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()) {
        // SAF copy-back only if the editor actually saved (mtime moved);
        // AppScope so navigation cannot cancel it.
        val parsed = Uri.parse(doc.uri); val f = file
        if (parsed.scheme != "file" && f != null && pdfLaunchedAt > 0 &&
            f.lastModified() > pdfLaunchedAt) AppScope.launch {
            val ok = try {
                    ctx.contentResolver.openOutputStream(parsed, "wt")?.use { out ->
                        f.inputStream().use { it.copyTo(out) }
                    } ?: throw IllegalStateException("no output stream")
                    true
                } catch (t: Throwable) { ErrLog.add("pdf-copyback", t); false }
            BgLog.log(ctx, "pdf-edit", "copyback ok=$ok")
            if (!ok) withContext(Dispatchers.Main) { Toast.makeText(ctx,
                "Saved copy could not be written back to the original file.",
                Toast.LENGTH_LONG).show() }
        }
        onDone()
    }
    Box(Modifier.fillMaxSize().background(T.bg).padding(horizontal = 16.dp, vertical = 12.dp)) {
        when {
            error.isNotBlank() -> Column {
                Txt(error, 15, Paper, bold = true); Spacer(Modifier.height(14.dp))
                Btn("Return", fill = true) { onDone() }
            }
            file == null -> Txt("Opening...", 14, Dim)
            doc.type == "PDF" -> {
                LaunchedEffect(file) {
                    if (!launched) {
                        launched = true; pdfLaunchedAt = System.currentTimeMillis()
                        BgLog.log(ctx, "main", "launch pdf-edit")
                        pdfLauncher.launch(Intent(ctx, PdfEditActivity::class.java)
                            .putExtra("file", file!!.absolutePath)
                            .putExtra("title", doc.displayTitle))
                    }
                }
                Txt("Opening...", 14, Dim)
            }
            else -> OfficeLauncher(db, doc, file!!, edit = true, onDone = onDone) {}
        }
    }
}

// ---------- Settings: appearance, storage, quiet diagnostics ----------
@Composable
fun SettingsScreen(onBack: () -> Unit, onAddFolder: () -> Unit, onRescan: () -> Unit) {
    val ctx = LocalContext.current
    var logOn by remember { mutableStateOf(BgLog.enabled(ctx)) }
    var msg by remember { mutableStateOf("") }
    val allFiles = android.os.Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)
        .verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBtn(GIcon.Back, "Back") { onBack() }
            Spacer(Modifier.width(8.dp)); SerifTxt("Settings", Tok.screenTitle, T.text)
        }
        Spacer(Modifier.height(22.dp))
        SectionLabel("Appearance")
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(T.s2)
            .border(1.dp, T.outline, RoundedCornerShape(12.dp)).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Txt("AniTail Black", 15, T.text, bold = true)
            }
            Icon(GIcon.Check, T.text, 20)
        }
        Spacer(Modifier.height(22.dp))
        SectionLabel("Storage")
        Spacer(Modifier.height(10.dp))
        if (!allFiles) {
            Btn("Allow all-files access", fill = true) {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + ctx.packageName)))
                } catch (t: Throwable) {
                    try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    catch (t2: Throwable) { ErrLog.add("allfiles-settings", t2) }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Add folder") { onAddFolder() }
            Btn("Rescan storage") { onRescan(); msg = "Scanning..." }
        }
        Spacer(Modifier.height(22.dp))
        SectionLabel("Diagnostics")
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(T.s2)
            .border(1.dp, T.outline, RoundedCornerShape(12.dp)).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Txt("Background logs", 15, T.text, bold = true, modifier = Modifier.weight(1f))
            Btn(if (logOn) "On" else "Off", fill = logOn) {
                logOn = !logOn; BgLog.setEnabled(ctx, logOn)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Export logs") {
                val where = BgLog.exportToDownloads(ctx)
                msg = if (where != null) "Saved to $where" else "Export failed"
            }
            Btn("Clear logs") { BgLog.clear(ctx); msg = "Logs cleared" }
        }
        if (msg.isNotBlank()) { Spacer(Modifier.height(12.dp)); Txt(msg, 13, T.text2) }
    }
}
