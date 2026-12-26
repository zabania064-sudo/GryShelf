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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
        // Intent-opened file: persist the grant when offered so Save
        // write-back still works after restart (v0.9.2). VIEW grants
        // are often read-only; write-back failure is reported honestly
        // in the editor instead of claiming the original saved.
        // Persist only when write is offered: read-only intent grants
        // accumulating can evict the Documents folder grant (cap ~128).
        if (viewUri != null && intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0 &&
            intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0) {
            try {
                contentResolver.takePersistableUriPermission(intent.data!!,
                    intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            } catch (t: Throwable) { ErrLog.add("intent-grant", t) }
        }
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
// Brief #2 primary, v0.8.1 capped: 52dp Glacier, 17sp label.
@Composable fun Btn(label: String, modifier: Modifier = Modifier, fill: Boolean = false, wide: Boolean = false, onClick: () -> Unit) {
    if (!fill) { WordAction(label, modifier, onClick = onClick); return }
    val (src, scale) = pressScale()
    Box(modifier.then(if (wide) Modifier.fillMaxWidth() else Modifier)
        .heightIn(min = 52.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(14.dp)).background(T.accent)
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Button; contentDescription = label }
        .padding(horizontal = 20.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        // Half-height rule, capped: 17sp in a 52dp button, never display size.
        Txt(label, 17, T.onAccent, bold = true, maxLines = 1)
    }
}
// Filled field container: visible affordance, Bone placeholder, optional icon.
@Composable fun TabHeader(title: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        SerifTxt(title, Tok.screenTitle, T.text)
        Spacer(Modifier.weight(1f))
        if (action != null) action()
    }
}
@Composable fun Field(value: String, hint: String, modifier: Modifier = Modifier, minLines: Int = 1, icon: GIcon? = null, onChange: (String) -> Unit) {
    Row(modifier.clip(RoundedCornerShape(14.dp)).background(T.s4)
        .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = Tok.searchPadV),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, T.text2, 22); Spacer(Modifier.width(10.dp)) }
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Txt(hint, Tok.searchText, T.text2, maxLines = 1)
            BasicTextField(value, onChange, Modifier.fillMaxWidth().heightIn(min = (minLines * 20).dp),
                textStyle = TextStyle(color = Paper, fontSize = Tok.searchText.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(T.text))
        }
    }
}

@Composable
fun App(db: Db, viewUri: String?) {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Tabs) }
    var tab by remember { mutableStateOf(0) }
    var librarySelecting by remember { mutableStateOf(false) }
    var createType by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun openDoc(doc: Doc) { db.touch(doc.uri); screen = Screen.Reader(doc.copy(lastOpened = System.currentTimeMillis())) }
    fun createNew(template: DocTemplate, rawName: String) {
        // Blank or template document, saved under Documents/GryShelf,
        // indexed, and opened straight in the editor. Public Documents
        // when all-files access is granted (visible in Files, survives
        // uninstall), otherwise the app Documents folder. Unique name,
        // never overwrites; double-taps cannot create duplicates.
        if (creating) return
        creating = true
        val base = sanitizeDocName(rawName, template.defaultTitle)
        scope.launch {
            val doc = withContext(Dispatchers.IO) {
                fun writeTo(dir: File): File {
                    check(dir.mkdirs() || dir.isDirectory) { "cannot create ${dir.path}" }
                    val ext = template.type.lowercase()
                    var n = 1
                    var file = File(dir, "$base.$ext")
                    while (file.exists()) { n++; file = File(dir, "$base-$n.$ext") }
                    try {
                        file.writeBytes(templateBytes(template, base))
                        check(file.length() > 0) { "empty document" }
                    } catch (t: Throwable) { file.delete(); throw t }
                    return file
                }
                try {
                    val appDir = File(ctx.getExternalFilesDir(
                        Environment.DIRECTORY_DOCUMENTS) ?: ctx.filesDir, "GryShelf")
                    val file = if (android.os.Build.VERSION.SDK_INT >= 30 &&
                        Environment.isExternalStorageManager()) {
                        try {
                            writeTo(File(Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_DOCUMENTS), "GryShelf"))
                        } catch (t: Throwable) {
                            ErrLog.add("create-new-public", t); writeTo(appDir)
                        }
                    } else writeTo(appDir)
                    val uri = Uri.fromFile(file).toString()
                    val d = Doc(uri, file.name, template.type.lowercase(), template.type,
                        file.length(), file.lastModified(), "created", "", "", "", 0, "")
                    db.upsert(d); db.touch(uri)
                    d
                } catch (t: Throwable) { ErrLog.add("create-new", t); null }
            }
            creating = false
            if (doc != null) { status = "Created ${doc.name}"; refresh++
                createType = null; screen = Screen.Editor(doc) }
            else {
                status = "Could not create a new ${template.type} document"
                Toast.makeText(ctx, status, Toast.LENGTH_LONG).show()
            }
        }
    }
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
        if (uri == null) {
            status = "Folder add cancelled. Nothing changed."
        } else {
            var readOnly = false
            try {
                ctx.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (t: Throwable) {
                // some providers offer read-only; persist read rather than losing the grant entirely
                try {
                    ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    readOnly = true
                } catch (t2: Throwable) {
                    ErrLog.add("saf-grant", t2)
                    status = "Folder grant failed. Nothing was added."
                    Toast.makeText(ctx, status, Toast.LENGTH_LONG).show()
                    return@rememberLauncherForActivityResult
                }
            }
            // Immediate feedback (v0.9.2): granting Documents used to
            // look like nothing happened, status lived on other tabs.
            val folderName = try {
                DocumentsContract.getTreeDocumentId(uri)
                    .substringAfterLast(':').substringAfterLast('/')
                    .ifBlank { "folder" }
            } catch (t: Throwable) { "folder" }
            status = "Folder added: $folderName" + (if (readOnly) " (read-only)" else "") + ". Scanning..."
            Toast.makeText(ctx, status, Toast.LENGTH_SHORT).show()
            scope.launch {
                val n = withContext(Dispatchers.IO) { scanTree(ctx, db, uri) }
                status = "Indexed ${n.count} documents from $folderName" +
                    if (n.complete) "" else " (partial scan; nothing removed)"
                Toast.makeText(ctx, status, Toast.LENGTH_SHORT).show()
                refresh++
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
            is Screen.Reader -> ReaderScreen(db, s.doc, onBack = { screen = Screen.Tabs; refresh++ }, onEdit = { screen = Screen.Editor(s.doc) })
            is Screen.Editor -> EditorScreen(db, s.doc, onDone = { screen = Screen.Tabs; refresh++ })
            is Screen.Settings -> SettingsScreen(
                status = status,
                onBack = { screen = Screen.Tabs },
                onAddFolder = { folderLauncher.launch(null) },
                onRescan = { rescanAll() })
            is Screen.TypeList -> Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(GIcon.Back, "Back") { screen = Screen.Tabs }
                    Spacer(Modifier.width(8.dp)); TypeBadge(s.type, compact = true, w = 34.dp, h = 42.dp); Spacer(Modifier.width(12.dp)); SerifTxt(s.type, Tok.screenTitle, T.text)
                }
                if (s.type in CREATABLE_TYPES) {
                    Spacer(Modifier.height(12.dp))
                    Btn("Create new ${s.type}", fill = true, wide = true) { createType = s.type }
                }
                Spacer(Modifier.height(12.dp))
                val docs = remember(refresh, s.type) { db.byType(s.type) }
                if (docs.isEmpty()) Txt("Nothing indexed yet.", 14, Dim)
                LazyColumn { items(docs) { d -> DocRow(d) { openDoc(d) } } }
            }
            is Screen.Tabs -> {
                // Brief #2 swipe tabs: Shelf/Recent/Groups/Search/Settings.
                // Indicator tracks the finger via pager offset; tap equivalent
                // always works (HCI-14). Selecting locks swipe (spec rule).
                val pager = rememberPagerState(initialPage = tab) { 5 }
                LaunchedEffect(pager.currentPage) { tab = pager.currentPage }
                Column(Modifier.fillMaxSize()) {
                    HorizontalPager(pager, Modifier.weight(1f),
                        userScrollEnabled = !librarySelecting) { page ->
                        Box(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
                            when (page) {
                                0 -> HomeTab(db, refresh, status, onRescan = { rescanAll() },
                                    onType = { screen = Screen.TypeList(it) }, onDoc = { openDoc(it) },
                                    onCreate = { createType = it },
                                    onEdit = { d -> db.touch(d.uri); screen = Screen.Editor(d) })
                                1 -> RecentTab(db, refresh, onDoc = { openDoc(it) },
                                    onEdit = { d -> db.touch(d.uri); screen = Screen.Editor(d) })
                                2 -> LibraryTab(db, refresh, status, initialTab = "Groups",
                                    onDoc = { openDoc(it) },
                                    onAdd = { bookLauncher.launch(arrayOf("*/*")) },
                                    onSelecting = { librarySelecting = it })
                                3 -> SearchTab(db, refresh, onDoc = { openDoc(it) },
                                    onEdit = { d -> db.touch(d.uri); screen = Screen.Editor(d) })
                                else -> SettingsScreen(embedded = true, status = status,
                                    onBack = { scope.launch { pager.animateScrollToPage(0) } },
                                    onAddFolder = { folderLauncher.launch(null) },
                                    onRescan = { rescanAll() })
                            }
                        }
                    }
                    if (!librarySelecting) Column(Modifier.fillMaxWidth().background(T.s1)) {
                        Hairline()
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val tabW = (maxWidth - 8.dp - 32.dp) / 5
                            val pos = pager.currentPage + pager.currentPageOffsetFraction
                            Box(Modifier.padding(top = 5.dp).offset(x = 4.dp + (tabW + 8.dp) * pos + tabW * 0.18f)
                                .width(tabW * 0.64f).height(4.dp)
                                .clip(RoundedCornerShape(999.dp)).background(T.accent))
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val tabs = listOf("Shelf" to GIcon.Home, "Recent" to GIcon.Clock,
                                "Groups" to GIcon.Grid, "Search" to GIcon.Search, "Settings" to GIcon.Gear)
                            tabs.forEachIndexed { i, (label, icon) ->
                                val sel = pager.currentPage == i
                                Column(Modifier.weight(1f).heightIn(min = 56.dp)
                                    .clickable { scope.launch { pager.animateScrollToPage(i) } }
                                    .semantics { role = Role.Tab; selected = sel; contentDescription = label }
                                    .padding(vertical = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(icon, if (sel) T.text else T.text2, 24)
                                    Spacer(Modifier.height(4.dp))
                                    Txt(label, Tok.navLabel, if (sel) T.text else T.text2, bold = sel, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
        createType?.let { type ->
            TemplatePickerDialog(type, creating,
                onDismiss = { if (!creating) createType = null }) { template, name ->
                // Picker stays open (button shows Creating...) until the
                // file is saved; createNew closes it on success and
                // leaves it up for retry on failure.
                createNew(template, name)
            }
        }
    }
}

// Blank-or-template picker for document creation. Selecting a template
// prefills the file name until the user types their own; Create saves
// to Documents/GryShelf and opens the editor (see createNew).
@Composable fun TemplatePickerDialog(type: String, creating: Boolean,
                                   onDismiss: () -> Unit,
                                   onCreate: (DocTemplate, String) -> Unit) {
    val templates = remember(type) { templatesFor(type) }
    var selected by remember(type) { mutableStateOf(templates.first()) }
    var name by remember(type) { mutableStateOf(templates.first().defaultTitle) }
    var nameTouched by remember(type) { mutableStateOf(false) }
    DialogueWindow("New $type",
        "Blank, or start from a template. It saves to Documents/GryShelf and opens in the editor.",
        onDismiss = onDismiss) {
        Spacer(Modifier.height(14.dp))
        Field(name, "File name", Modifier.fillMaxWidth()) { name = it; nameTouched = true }
        Spacer(Modifier.height(4.dp))
        Txt(".${type.lowercase()} is added automatically. Existing files are never overwritten.",
            12, T.text3)
        Spacer(Modifier.height(12.dp))
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            templates.forEach { t ->
                val sel = t.id == selected.id
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (sel) T.s4 else T.s1)
                    .then(if (sel) Modifier.border(1.dp, T.accent, RoundedCornerShape(14.dp))
                          else Modifier)
                    .clickable {
                        selected = t
                        if (!nameTouched) name = t.defaultTitle
                    }
                    .semantics { role = Role.RadioButton; this.selected = sel
                        contentDescription = "${t.name}. ${t.description}" }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Txt(t.name, 15, T.text, bold = sel, maxLines = 1)
                        Txt(t.description, 13, T.text2, maxLines = 1)
                    }
                    if (sel) Icon(GIcon.Check, T.accent, 20)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically) {
            WordAction("Cancel") { onDismiss() }
            Spacer(Modifier.width(8.dp))
            WordAction(if (creating) "Creating..." else "Create and open",
                primary = true, enabled = !creating) { onCreate(selected, name) }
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
        .combinedClickable(interactionSource = src, indication = null,
            onClick = onClick, onLongClick = onLongClick)
        .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
    Hairline()
}
fun fmtSize(n: Long): String = when {
    n <= 0 -> ""; n < 1024 -> "$n B"; n < 1024 * 1024 -> "${n / 1024} KB"
    else -> "%.1f MB".format(n / 1048576.0)
}

@Composable
fun HomeTab(db: Db, refresh: Int, status: String, onRescan: () -> Unit,
            onType: (String) -> Unit, onDoc: (Doc) -> Unit, onEdit: (Doc) -> Unit = {},
            onCreate: (String) -> Unit = {}) {
    val recent = remember(refresh) { db.recent() }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            TabHeader("Shelf") { IconBtn(GIcon.Refresh, "Rescan") { onRescan() } }
            if (status.isNotBlank()) Txt(status, 12, T.text2)
            // Resume first: top task, 1 tap (HCI-39). Accent spots on this
            // screen: Shelf word, Continue button, progress bar.
            recent.firstOrNull()?.let { last ->
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.s2)
                    .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    TypeBadge(last.type, compact = true, w = 46.dp, h = 60.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        SerifTxt(last.displayTitle, 16, T.text, maxLines = 1)
                        Spacer(Modifier.height(4.dp))
                        Txt(progressLabel(last), 12, T.text3, maxLines = 1)
                        Spacer(Modifier.height(8.dp))
                        Btn("Continue", fill = true, wide = true) { onDoc(last) }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            // doc-type grid on top (Director swap), colored file icons
            DOC_TYPES.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tok.tileGap)) {
                    row.forEach { t ->
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(T.s1)
                            .clickable { onType(t) }
                            .semantics { role = Role.Button; contentDescription = "$t files" }
                            .padding(vertical = Tok.tilePadV),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            // icon-only badge: type name appears once, as the tile label
                            TypeBadge(t, compact = true, w = 40.dp, h = 48.dp)
                            Spacer(Modifier.height(7.dp))
                            Txt(t, Tok.tileLabel, T.text2, bold = true)
                        }
                    }
                }
                Spacer(Modifier.height(Tok.tileGap))
            }
            Spacer(Modifier.height(16.dp))
            SectionLabel("Create new")
            Spacer(Modifier.height(4.dp))
            Txt("Blank, or start from a template.", 12, T.text2)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in CREATABLE_TYPES) {
                    Box(Modifier.weight(1f)) {
                        Chip(t, false) { onCreate(t) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            SectionLabel("Recent")
            Spacer(Modifier.height(12.dp))
            if (recent.isEmpty()) Txt("Nothing read yet.", 14, T.text2)
        }
        items(recent) { d ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { DocRow(d) { onDoc(d) } }
                Spacer(Modifier.width(8.dp))
                if (d.type in listOf("DOCX", "XLSX", "PPTX", "PDF"))
                    IconBtn(GIcon.Pencil, "Edit ${d.displayTitle}") { onEdit(d) }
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
        Box(Modifier.fillMaxWidth().aspectRatio(0.73f).clip(RoundedCornerShape(6.dp))
            .background(T.s2)
            .then(if (selected) Modifier.border(2.dp, T.accent, RoundedCornerShape(6.dp)) else Modifier)) {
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
            if (pct in 1..99) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth()) { ProgressBar(pct) }
            if (selecting) Box(Modifier.align(Alignment.TopStart).padding(8.dp).size(28.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (selected) T.accent else Color(0xB3121212))
                .border(1.dp, T.accent, RoundedCornerShape(999.dp)),
                contentAlignment = Alignment.Center) {
                if (selected) Icon(GIcon.Check, T.onAccent, 16)
            } else if (onMenu != null) Box(Modifier.align(Alignment.TopEnd)) {
                MenuBtn("Book options") { onMenu() }
            }
            if (pct >= 100 && !selecting) Box(Modifier.align(Alignment.TopEnd).padding(10.dp)) {
                Box(Modifier.offset(x = 1.dp, y = 1.dp)) { Icon(GIcon.Check, Color(0xCC000000), 18) }
                Icon(GIcon.Check, T.text, 18)
            }
        }
        // title lives on the cover overlay only (AniTail); nothing below
    }
}

// danger labels render as red semibold words (same language as
// WordAction danger), e.g. Delete group; everything else stays white.
@Composable fun MenuDialog(title: String, items: List<Pair<String, () -> Unit>>,
                          danger: Set<String> = emptySet(), onDismiss: () -> Unit) {
    DialogueWindow(title, onDismiss = onDismiss) {
        Spacer(Modifier.height(10.dp))
        Column(Modifier.verticalScroll(rememberScrollState())) {
            items.forEachIndexed { i, (label, act) ->
                if (i > 0) Hairline()
                val isDanger = label in danger
                Txt(label, 15, if (isDanger) T.danger else T.text, bold = isDanger,
                    modifier = Modifier.fillMaxWidth()
                    .clickable { act() }.heightIn(min = 48.dp).padding(vertical = 13.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            WordAction("Cancel") { onDismiss() }
        }
    }
}

@Composable fun NameDialog(title: String, initial: String, confirm: String,
                        onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    DialogueWindow(title, onDismiss = onDismiss) {
        Spacer(Modifier.height(14.dp))
        Field(value, "Group name", Modifier.fillMaxWidth()) { value = it }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            WordAction("Cancel") { onDismiss() }
            WordAction(confirm, primary = true, enabled = value.isNotBlank()) {
                if (value.isNotBlank()) onConfirm(value.trim())
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryTab(db: Db, refresh: Int, status: String = "", initialTab: String = "All", onDoc: (Doc) -> Unit, onAdd: () -> Unit, onSelecting: (Boolean) -> Unit = {}) {
    val ctx = LocalContext.current
    var localRefresh by remember { mutableStateOf(0) }
    val books = remember(refresh, localRefresh) { db.library() }
    val groups = remember(refresh, localRefresh) { db.groups() }
    var tab by remember { mutableStateOf(initialTab) } // All | Groups (no Ungrouped: All covers it)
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
                WordAction("Add books") { onAdd() }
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
        TabHeader(if (tab == "Groups") "Groups" else "Library")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (tab == "Groups") Btn("New group", Modifier.weight(1f), fill = true) { creatingGroup = true }
            WordAction("Add books", Modifier.weight(1f)) { onAdd() }
        }
        if (status.isNotBlank() && !status.startsWith("Indexed")) {
            Spacer(Modifier.height(8.dp)); Txt(status, 12, T.text2)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Groups").forEach { f -> Chip(f, tab == f, fillWidth = false) { tab = f } }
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
            if (groups.isEmpty()) EmptyState("No groups yet", "Create one with New group above, then add books to it.")
            LazyVerticalGrid(GridCells.Fixed(2), horizontalArrangement = Arrangement.spacedBy(Tok.libGapX),
                verticalArrangement = Arrangement.spacedBy(Tok.libGapY)) {
                items(groups) { grp ->
                    Column(Modifier.combinedClickable(onClick = { openGroup = grp },
                        onLongClick = { menuGroup = grp })) {
                        val cover = remember(grp.coverUri, localRefresh) { db.get(grp.coverUri) }
                        val thumbPath by produceState("", grp.coverUri, localRefresh) {
                            value = if (cover == null) "" else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ensureThumb(ctx, cover) } }
                        val bmp = remember(thumbPath) { decodeSampled(thumbPath, 300) }
                        Box(Modifier.fillMaxWidth().aspectRatio(0.73f).clip(RoundedCornerShape(6.dp))
                            .background(T.s2)) {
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
        Column(Modifier.fillMaxWidth()) {
            Hairline()
            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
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
        ), danger = setOf("Delete group")) { menuGroup = null }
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
        ), danger = setOf("Delete group")) { deleting = null }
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

@Composable
fun RecentTab(db: Db, refresh: Int, onDoc: (Doc) -> Unit, onEdit: (Doc) -> Unit) {
    val recent = remember(refresh) { db.recent(50) }
    Column(Modifier.fillMaxSize()) {
        TabHeader("Recent")
        Spacer(Modifier.height(8.dp))
        if (recent.isEmpty()) EmptyState("Nothing opened yet", "Open a file from the Shelf and it lands here.")
        LazyColumn(Modifier.fillMaxSize()) {
            items(recent) { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { DocRow(d) { onDoc(d) } }
                    Spacer(Modifier.width(8.dp))
                    if (d.type in listOf("DOCX", "XLSX", "PPTX", "PDF"))
                        IconBtn(GIcon.Pencil, "Edit ${d.displayTitle}") { onEdit(d) }
                }
            }
        }
    }
}

@Composable
fun SearchTab(db: Db, refresh: Int, onDoc: (Doc) -> Unit, onEdit: (Doc) -> Unit) {
    var query by remember { mutableStateOf("") }
    val results = remember(refresh, query) { db.search(query.trim()) }
    Column(Modifier.fillMaxSize()) {
        TabHeader("Search")
        Spacer(Modifier.height(8.dp))
        Txt("File name", 13, T.text2, bold = true)
        Spacer(Modifier.height(4.dp))
        Field(query, "Search your shelf", Modifier.fillMaxWidth(), icon = GIcon.Search) { query = it }
        Spacer(Modifier.height(16.dp))
        if (query.isBlank() && results.isNotEmpty()) {
            SectionLabel("Recent"); Spacer(Modifier.height(8.dp))
        }
        if (results.isEmpty()) {
            if (query.isBlank()) EmptyState("Search your shelf", "Type part of a file name to find a document.")
            else EmptyState("No matches", "Try a shorter name.", "Clear search") { query = "" }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(results) { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { DocRow(d) { onDoc(d) } }
                    Spacer(Modifier.width(8.dp))
                    if (d.type in listOf("DOCX", "XLSX", "PPTX", "PDF"))
                        IconBtn(GIcon.Pencil, "Edit ${d.displayTitle}") { onEdit(d) }
                }
            }
        }
    }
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
            listOf("DOCX", "XLSX", "PPTX", "PDF").forEach { t ->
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
                Row(Modifier.fillMaxWidth()
                    .clickable { onEdit(d) }
                    .semantics { role = Role.Button; contentDescription = "Edit ${d.displayTitle}" }
                    .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    Icon(GIcon.Pencil, T.text2, 20)
                }
                Hairline()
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
                            .putExtra("title", doc.displayTitle)
                            .putExtra("docUri", doc.uri))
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
fun SettingsScreen(onBack: () -> Unit, onAddFolder: () -> Unit, onRescan: () -> Unit, embedded: Boolean = false, status: String = "") {
    val ctx = LocalContext.current
    var logOn by remember { mutableStateOf(BgLog.enabled(ctx)) }
    var msg by remember { mutableStateOf("") }
    var allFiles by remember { mutableStateOf(
        android.os.Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) }
    var openingAllFiles by remember { mutableStateOf(false) }
    var lastAllFilesTap by remember { mutableStateOf(0L) }
    // Re-read grant state on return from system settings; blank-screen
    // devices come back here with feedback instead of silence.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val now = android.os.Build.VERSION.SDK_INT >= 30 &&
                    Environment.isExternalStorageManager()
                if (openingAllFiles) {
                    msg = if (now) "All-files access granted. Tap Rescan storage."
                    else "All-files access not granted. If that screen was blank, use Add folder instead."
                }
                allFiles = now
                openingAllFiles = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Column(Modifier.fillMaxSize()
        .then(if (embedded) Modifier else Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
        .verticalScroll(rememberScrollState())) {
        if (embedded) TabHeader("Settings") else Row(verticalAlignment = Alignment.CenterVertically) {
            IconBtn(GIcon.Back, "Back") { onBack() }; Spacer(Modifier.width(8.dp))
            SerifTxt("Settings", Tok.screenTitle, T.text)
        }
        Spacer(Modifier.height(14.dp))
        SectionLabel("Appearance")
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Txt("Basalt, Bone and Glacier", 15, T.text, bold = true)
            }
            Icon(GIcon.Check, T.text, 20)
        }
        Hairline()
        Spacer(Modifier.height(22.dp))
        SectionLabel("Storage")
        Spacer(Modifier.height(10.dp))
        if (!allFiles) {
            Btn(if (openingAllFiles) "Opening system settings..." else "Allow all-files access",
                fill = true, wide = true) {
                // Debounce: stacked taps stacked blank system screens
                // with no way back (TestingBot defect).
                val nowMs = System.currentTimeMillis()
                if (openingAllFiles || nowMs - lastAllFilesTap < 1500) return@Btn
                lastAllFilesTap = nowMs
                openingAllFiles = true
                msg = "Opening system settings. If the screen is blank, press Back and use Add folder instead."
                try {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + ctx.packageName)))
                } catch (t: Throwable) {
                    try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    catch (t2: Throwable) {
                        try {
                            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + ctx.packageName)))
                            msg = "Open Permissions / Special app access there, or use Add folder instead."
                        } catch (t3: Throwable) {
                            ErrLog.add("allfiles-settings", t3)
                            openingAllFiles = false
                            msg = "Could not open system settings. Use Add folder instead."
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Txt("Optional. Add folder below works without it and is the safer grant.", 13, T.text2)
            Spacer(Modifier.height(10.dp))
        } else {
            Txt("All-files access granted.", 14, T.text2)
            Spacer(Modifier.height(10.dp))
        }
        if (status.isNotBlank()) {
            Txt(status, 14, T.text)
            Spacer(Modifier.height(10.dp))
        }
        if (msg.isNotBlank()) {
            Txt(msg, 14, T.text)
            Spacer(Modifier.height(10.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Add folder", Modifier.weight(1f)) { onAddFolder() }
            Btn("Rescan storage", Modifier.weight(1f)) { onRescan(); msg = "Scanning..." }
        }
        Spacer(Modifier.height(22.dp))
        SectionLabel("About")
        Spacer(Modifier.height(10.dp))
        Txt("GryShelf " + (try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Throwable) { null } ?: "0.9.6") + "\nYour documents stay on this device. No account, no cloud, no ads.", 14, T.text2)
        Spacer(Modifier.height(24.dp))
        SectionLabel("Diagnostics")
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Txt("Background logs", 15, T.text, bold = true, modifier = Modifier.weight(1f))
            ToggleChip("Background logs", logOn) {
                logOn = !logOn; BgLog.setEnabled(ctx, logOn)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Export logs", Modifier.weight(1f)) {
                val where = BgLog.exportToDownloads(ctx)
                msg = if (where != null) "Saved to $where" else "Export failed"
            }
            Btn("Clear logs", Modifier.weight(1f)) { BgLog.clear(ctx); msg = "Logs cleared" }
        }
        if (msg.isNotBlank()) { Spacer(Modifier.height(12.dp)); Txt(msg, 13, T.text2) }
    }
}
