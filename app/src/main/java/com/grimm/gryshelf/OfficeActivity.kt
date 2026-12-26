package com.grimm.gryshelf

// Office engine in :office process: DOCX/XLSX/PPTX edit (PPTX gate removed v0.9.1).
// v0.7.3: WordCraft-style command input (DocInputView/BaseInputConnection)
// replacing the sentinel BasicTextField that withheld Gboard composition.
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.net.Uri
import android.os.Process
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grimm.gryshelf.office.DocInputView
import com.grimm.gryshelf.office.EditBus
import com.grimm.gryshelf.office.OfficeFormat
import com.grimm.gryshelf.office.OfficePreview
import com.grimm.gryshelf.office.OfficePreviewColors
import java.io.File

class OfficeActivity : ComponentActivity() {
    private var startedAt = 0L
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startedAt = System.currentTimeMillis()
        val path = intent.getStringExtra("file") ?: run { finish(); return }
        val title = intent.getStringExtra("title") ?: File(path).name
        val docUri = intent.getStringExtra("uri") ?: ""
        val startPos = intent.getIntExtra("startPos", 0)
        val file = File(path)
        val ext = file.extension.lowercase()
        val editable = ext == "docx" || ext == "xlsx" || ext == "pptx"
        BgLog.init(this)
        EditBus.reset()
        BgLog.log(this, "office", "open ext=$ext editable=$editable")
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            BgLog.logSync(applicationContext, "CRASH", "${e.javaClass.name}: ${e.message}\n" + e.stackTraceToString().take(3000))
            try { File(filesDir, "office-crash.marker").writeText(e.javaClass.name) } catch (_: Throwable) {}
            prevHandler?.uncaughtException(t, e) ?: Process.killProcess(Process.myPid())
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = T.bg, surface = T.s1, onSurface = T.text,
                primary = T.accent, onPrimary = T.onAccent)) {
                var msg by remember { mutableStateOf("") }
                var confirmClose by remember { mutableStateOf(false) }
                var chromeVisible by remember { mutableStateOf(true) }
                var chromeTick by remember { mutableStateOf(0) }
                var docInput by remember { mutableStateOf<DocInputView?>(null) }
                var imeFocused by remember { mutableStateOf(false) }
                var formatOpen by remember { mutableStateOf(false) }
                var present by remember { mutableStateOf(false) }
                var animationKind by remember { mutableStateOf("none") }
                var animationTick by remember { mutableIntStateOf(0) }
                val animationProgress = remember(animationTick, EditBus.partIndex, present, animationKind) {
                    Animatable(if (present && animationKind != "none") 0f else 1f)
                }
                LaunchedEffect(animationProgress) {
                    if (present && animationKind != "none") animationProgress.animateTo(1f, tween(700))
                }
                var pendingExport by remember { mutableStateOf<Pair<File, String>?>(null) }
                var reloadTick by remember { mutableIntStateOf(0) }
                // v0.10.3 deferred package ops: queued for the session,
                // re-applied to the file after every save. No editor
                // reload: destroy/open native-crashed on device
                // (Sauce 0.10.1/0.10.2 Track/Fly/Save). Engine view
                // may not show the op until reopen; disk always has it.
                val queuedOps = remember { mutableStateListOf<PackageOp>() }
                var restorePart by remember { mutableIntStateOf(-1) }
                // Export destination via SAF: for content:// originals
                // the working file lives in cache, so writing beside it
                // hid the export where the user could never find it.
                val exportLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("*/*")) { uri ->
                    val pending = pendingExport; pendingExport = null
                    if (uri == null || pending == null) {
                        if (pending != null) msg = "Export cancelled"
                    } else {
                        msg = "Exporting..."
                        Thread {
                            val ok = try {
                                contentResolver.openOutputStream(uri, "wt")?.use { out ->
                                    pending.first.inputStream().use { it.copyTo(out) }
                                } ?: throw IllegalStateException("no output stream")
                                true
                            } catch (t: Throwable) { ErrLog.add("office-export", t); false }
                            runOnUiThread {
                                msg = if (ok) "Exported ${pending.second}"
                                      else "Export failed: destination not writable"
                            }
                        }.start()
                    }
                }
                val imageLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) {
                        msg = "Inserting image..."
                        Thread {
                            val placed = try {
                                val mime = contentResolver.getType(uri) ?: "image/png"
                                val ext = when {
                                    mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                                    mime.contains("gif") -> "gif"
                                    mime.contains("webp") -> "webp"
                                    mime.contains("bmp") -> "bmp"
                                    else -> "png"
                                }
                                val dest = File.createTempFile("insert-image-", ".$ext", cacheDir)
                                var total = 0L
                                contentResolver.openInputStream(uri)?.use { input ->
                                    dest.outputStream().use { out ->
                                        val buf = ByteArray(64 * 1024)
                                        while (true) {
                                            val n = input.read(buf); if (n < 0) break
                                            total += n
                                            check(total <= 12L * 1024 * 1024) { "image over 12MB cap" }
                                            out.write(buf, 0, n)
                                        }
                                    }
                                } ?: throw IllegalStateException("no input stream")
                                dest
                            } catch (t: Throwable) { ErrLog.add("insert-image", t); null }
                            runOnUiThread {
                                if (placed == null) msg = "Insert image failed (unreadable or over 12MB)"
                                else {
                                    EditBus.uno(".uno:InsertGraphic",
                                        insertGraphicArgs(placed.toURI().toString()))
                                    msg = "Image inserted. Save to keep it."
                                }
                            }
                        }.start()
                    }
                }
                var wordCountText by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(chromeVisible, chromeTick, EditBus.editing) {
                    if (chromeVisible && !EditBus.editing) {
                        kotlinx.coroutines.delay(1200); chromeVisible = false
                    }
                }
                fun requestClose() {
                    docInput?.flushComposing("close")
                    // Never close/discard mid write-back: the original
                    // is being truncated+rewritten on a thread.
                    if (EditBus.saving || EditBus.packageBusy) { msg = "Saving to original file, wait..."; return }
                    if (EditBus.dirty) confirmClose = true else closeOffice()
                }
                fun doSave(thenClose: Boolean, packageOp: PackageOp? = null) {
                    docInput?.flushComposing("save")
                    if (EditBus.saving || EditBus.packageBusy) {
                        if (packageOp != null) {
                            val key = packageOpKey(packageOp)
                            queuedOps.removeAll { packageOpKey(it) == key }
                            queuedOps.add(packageOp)
                            EditBus.unsavedOps = true; EditBus.refreshDirty()
                            msg = packageOp.label + " queued. Tap Save when this save finishes."
                        } else msg = "Save already in progress..."
                        return
                    }
                    if (!EditBus.docReady) { msg = "Document still opening..."; return }
                    // Commit pending cell draft BEFORE setting packageBusy:
                    // commitCell refuses while busy, so the old order
                    // silently dropped the draft on every package op.
                    EditBus.commitCellEdit()
                    if (packageOp != null) {
                        // Queue (newer same-key op replaces older), then
                        // save. The op lands on disk after saveAs; the
                        // editor is NOT reloaded (v0.10.3).
                        val key = packageOpKey(packageOp)
                        queuedOps.removeAll { packageOpKey(it) == key }
                        queuedOps.add(packageOp)
                        EditBus.unsavedOps = true; EditBus.refreshDirty()
                        EditBus.packageBusy = true
                        msg = "Applying " + packageOp.label + "..."
                    }
                    EditBus.saving = true
                    val opsSnapshot = queuedOps.toList()
                    // Capture depth BEFORE saveAs: edits during save
                    // queue after it in LOK order and must stay dirty.
                    val depthAtSave = EditBus.currentDepth()
                    val temp = File(cacheDir, "edit-save-" + System.nanoTime() + ".$ext")
                    BgLog.logSync(this@OfficeActivity, "save",
                        "doSave ext=$ext ops=" + opsSnapshot.size +
                        " op=" + (packageOp?.label ?: "plain"))
                    EditBus.saveTo(temp, ext) { ok, err ->
                        if (!ok) {
                            EditBus.packageBusy = false; EditBus.saving = false
                            msg = err + if (packageOp != null)
                                " (" + packageOp.label + " stays queued, Save retries it)" else ""
                            BgLog.logSync(this@OfficeActivity, "save", "saveTo failed")
                            return@saveTo
                        }
                        // Replace + queued ops + write-back on a thread:
                        // package rewrite of a stress file must not
                        // block the UI, and breadcrumbs pin any stage
                        // if the process dies natively.
                        Thread {
                            var stage = "replace"
                            var opError: String? = null
                            var writebackOk = true
                            val srcUri = docUri.takeIf { it.isNotBlank() }
                                ?.let { Uri.parse(it) }
                            val failure = try {
                                val bak = File(file.parentFile, file.name + ".bak")
                                if (!bak.exists()) file.copyTo(bak)
                                val staging = File(file.parentFile,
                                    ".gryshelf-save-" + file.name)
                                temp.copyTo(staging, overwrite = true)
                                check(staging.length() == temp.length() &&
                                    staging.length() > 0) { "staging size mismatch" }
                                check(staging.renameTo(file)) { "atomic rename failed" }
                                BgLog.logSync(this@OfficeActivity, "save",
                                    "replace done bytes=" + file.length())
                                if (opsSnapshot.isNotEmpty()) {
                                    stage = "package-ops"
                                    try {
                                        file.copyTo(File(file.parentFile,
                                            file.name + ".pre-op.bak"),
                                            overwrite = true)
                                        applyPackageOps(file, opsSnapshot)
                                        BgLog.logSync(this@OfficeActivity, "save",
                                            "package ops applied n=" + opsSnapshot.size)
                                    } catch (t: Throwable) {
                                        ErrLog.add("package-op", t)
                                        opError = t.message
                                        BgLog.logSync(this@OfficeActivity, "save",
                                            "package ops failed: " + t.message)
                                    }
                                }
                                if (srcUri != null && srcUri.scheme != "file") {
                                    stage = "writeback"
                                    writebackOk = try {
                                        contentResolver.openOutputStream(srcUri, "wt")
                                            ?.use { out ->
                                                file.inputStream().use { it.copyTo(out) }
                                            } ?: throw IllegalStateException("no output stream")
                                        true
                                    } catch (t: Throwable) {
                                        ErrLog.add("office-writeback", t); false
                                    }
                                    BgLog.logSync(this@OfficeActivity, "save",
                                        "writeback ok=$writebackOk")
                                    if (writebackOk) try {
                                        File(filesDir, "office-writeback.ok")
                                            .writeText(docUri + "\n" +
                                                file.lastModified() + "\n" + file.length())
                                    } catch (_: Throwable) {}
                                }
                                null
                            } catch (t: Throwable) {
                                ErrLog.add("office-save", t); t
                            }
                            runOnUiThread {
                                EditBus.saving = false
                                EditBus.packageBusy = false
                                when {
                                    failure != null -> {
                                        msg = "Save failed at $stage: ${failure.message}"
                                        BgLog.logSync(this@OfficeActivity, "save",
                                            "failed stage=$stage")
                                    }
                                    opError != null || !writebackOk -> {
                                        // Partial ops may already be in the
                                        // copy; original may be stale. Keep
                                        // dirty so close prompts, queue kept.
                                        EditBus.unsavedOps = true
                                        EditBus.markSavedDepth(depthAtSave)
                                        msg = when {
                                            opError != null && !writebackOk ->
                                                "Queued change failed ($opError) and original is read-only. Save retries both."
                                            opError != null ->
                                                "Saved, but queued change failed: " + opError +
                                                ". It stays queued; Save retries."
                                            else -> "Saved in GryShelf copy only. " +
                                                "Original file is read-only or unavailable."
                                        }
                                    }
                                    else -> {
                                        EditBus.unsavedOps = false
                                        EditBus.markSavedDepth(depthAtSave)
                                        msg = when {
                                            packageOp is PackageOp.WordReview &&
                                                packageOp.trackChanges ->
                                                "Track changes saved ON for reopen. " +
                                                "Edits this session are NOT tracked."
                                            packageOp != null -> packageOp.label +
                                                " saved. Reopen the file to see it applied."
                                            srcUri != null && srcUri.scheme != "file" ->
                                                "Saved to original file"
                                            else -> "Saved"
                                        }
                                        BgLog.logSync(this@OfficeActivity, "save", "save ok")
                                        if (thenClose && !EditBus.dirty &&
                                            !EditBus.cellEditActive) closeOffice()
                                        else if (thenClose)
                                            msg = "Saved. New edits since save are unsaved."
                                    }
                                }
                            }
                        }.start()
                    }
                }
                fun doExport(formatExt: String) {
                    if (EditBus.saving || EditBus.packageBusy) { msg = "Save in progress, wait..."; return }
                    // Export a copy; the working document and its dirty
                    // state are untouched. Destination: beside a real
                    // file, or a SAF picker for content:// originals
                    // (cache copies are invisible to the user).
                    EditBus.commitCellEdit()
                    val temp = File(cacheDir, "export-" + System.nanoTime() + ".$formatExt")
                    EditBus.saveTo(temp, formatExt) { ok, err ->
                        EditBus.saving = false
                        if (!ok) { msg = err.ifBlank { "Export failed" }; return@saveTo }
                        // Same-format export carries queued package ops
                        // too, or the export silently lacks them.
                        if (formatExt != ext && queuedOps.isNotEmpty())
                            msg = "Export note: queued package changes are not in this export until reopen."
                        if (formatExt == ext && queuedOps.isNotEmpty()) try {
                            applyPackageOps(temp, queuedOps.toList())
                        } catch (t: Throwable) {
                            ErrLog.add("export-ops", t)
                            msg = "Exported without queued changes: ${t.message}"
                        }
                        val base = file.nameWithoutExtension
                        val srcUri = docUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                        if (srcUri != null && srcUri.scheme != "file") {
                            pendingExport = temp to "$base.$formatExt"
                            try { exportLauncher.launch("$base.$formatExt") }
                            catch (t: Throwable) {
                                pendingExport = null
                                msg = "Export failed: no destination picker available"
                            }
                        } else try {
                            var dest = File(file.parentFile, "$base.$formatExt")
                            var n = 1
                            while (dest.exists()) { dest = File(file.parentFile, "$base-$n.$formatExt"); n++ }
                            temp.copyTo(dest)
                            check(dest.length() > 0) { "empty export" }
                            msg = "Exported ${dest.name}"
                            BgLog.log(this@OfficeActivity, "edit", "export $formatExt ok")
                        } catch (t: Throwable) {
                            msg = "Export failed: ${t.message}"
                        }
                    }
                }
                fun doExportPdf() = doExport("pdf")
                // Command-input focus: the DocInputView exists only while
                // editing; request focus after composition/layout, retry
                // until granted, then show the IME against that view.
                fun requestIme() {
                    val view = docInput ?: return
                    view.requestFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                }
                LaunchedEffect(EditBus.editing, EditBus.tapTick, EditBus.docReady, docInput, EditBus.cellEditActive, formatOpen) {
                    // Sheets: keyboard belongs to the cell edit surface
                    // only. Never steal focus back to the document input
                    // (that reroutes typing into engine in-cell edit),
                    // least of all right after a cell edit ends.
                    if (ext != "xlsx" && EditBus.editing && EditBus.docReady && !EditBus.cellEditActive && !formatOpen) {
                        repeat(12) {
                            // Cell-edit mode owns the keyboard; never steal
                            // focus back to the document input mid-edit.
                            if (EditBus.cellEditActive) return@LaunchedEffect
                            if (imeFocused) { requestIme(); return@LaunchedEffect }
                            requestIme()
                            kotlinx.coroutines.delay(150)
                        }
                        if (!imeFocused) BgLog.log(this@OfficeActivity, "edit", "ime focus not granted")
                    }
                }
                LaunchedEffect(EditBus.editing) {
                    if (!EditBus.editing) {
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
                    }
                }
                LaunchedEffect(EditBus.cellEditEndTick) {
                    if (EditBus.cellEditEndTick > 0 && !EditBus.cellEditActive) {
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
                    }
                }
                // Pending double-tap sync: keyboard stays down until the
                // target cell confirms and the overlay takes focus, so
                // nothing can be typed into a stale seed.
                LaunchedEffect(EditBus.cellEditPendingSync) {
                    if (EditBus.cellEditPendingSync) {
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
                    }
                }
                LaunchedEffect(formatOpen) {
                    if (formatOpen) {
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
                    }
                }
                LaunchedEffect(EditBus.docReady) {
                    if (EditBus.docReady) EditBus.packageBusy = false
                }
                LaunchedEffect(EditBus.structuralTick) {
                    if (EditBus.structuralTick > 0 && queuedOps.isNotEmpty()) {
                        queuedOps.clear()
                        EditBus.unsavedOps = false; EditBus.refreshDirty()
                        msg = "Queued package changes cleared: structure changed, re-apply them."
                        BgLog.logSync(this@OfficeActivity, "save", "queued ops cleared structural")
                    }
                }
                LaunchedEffect(Unit) {
                    if (intent.getBooleanExtra("edit", false) && editable) {
                        EditBus.editing = true; chromeVisible = true
                    }
                }
                BackHandler {
                    when {
                        present -> { present = false; requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED; chromeVisible = true; chromeTick++ }
                        EditBus.cellEditActive -> EditBus.cancelCellEdit()
                        else -> requestClose()
                    }
                }
                Box(Modifier.fillMaxSize().background(T.bg)) {
                Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    if (chromeVisible || EditBus.editing) Row(
                        Modifier.padding(vertical = 6.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconBtn(GIcon.Back, "Return") {
                            EditBus.cancelCellEdit(); requestClose()
                        }
                        Spacer(Modifier.width(2.dp))
                        Column(Modifier.weight(1f)) {
                            Txt(title + if (EditBus.dirty) " •" else "", Tok.editorTitle, Paper, bold = true, maxLines = 1)
                            Txt(when {
                                !EditBus.docReady -> "OPENING..."
                                EditBus.editing -> ext.uppercase() + " · EDITING"
                                editable -> ext.uppercase()
                                else -> ext.uppercase() + " · READ-ONLY"
                            }, Tok.editorSub, Dim, bold = true)
                        }
                        if (editable && EditBus.editing) {
                            IconAction(GIcon.Undo, "Undo", caption = false) { EditBus.uno(".uno:Undo") }
                            // v0.8.2 icon save: Glacier when dirty, muted clean, no box
                            IconAction(GIcon.Save, if (EditBus.saving) "Saving" else "Save",
                                tint = if (EditBus.dirty) T.accent else T.text2) { doSave(false) }
                        } else if (editable) IconAction(GIcon.Pencil, "Edit", tint = T.accent) {
                            EditBus.editing = true
                            chromeVisible = true; chromeTick++
                        }
                    }
                    if (EditBus.editing) {
                        EditToolbar(
                            isSheet = ext == "xlsx",
                            formatOpen = formatOpen,
                            onToggleFormat = { formatOpen = !formatOpen },
                            onKeyboard = {
                                when {
                                    EditBus.cellEditActive -> EditBus.refocusCellEdit()
                                    ext == "xlsx" -> EditBus.beginCellEdit()
                                    else -> requestIme()
                                }
                            },
                            onSave = { doSave(false) },
                            onDone = { docInput?.flushComposing("done"); formatOpen = false; chromeVisible = true; chromeTick++ },
                            onCopy = {
                                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                if (EditBus.cellEditActive) {
                                    // Copy the live draft, not the stale
                                    // engine cell behind it.
                                    val draft = EditBus.cellDraftMirror
                                    if (draft.isNotEmpty()) {
                                        cm.setPrimaryClip(ClipData.newPlainText("GryShelf", draft))
                                        msg = "Copied"
                                    } else msg = "Nothing to copy"
                                } else EditBus.copySelection { s ->
                                    if (s.isNotEmpty()) {
                                        cm.setPrimaryClip(ClipData.newPlainText("GryShelf", s))
                                        msg = "Copied"
                                    } else msg = "Nothing selected to copy"
                                }
                            },
                            onPaste = {
                                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val s = cm.primaryClip?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)?.coerceToText(this@OfficeActivity)?.toString().orEmpty()
                                when {
                                    s.isEmpty() -> msg = "Clipboard empty"
                                    EditBus.cellEditActive -> {
                                        // Paste into the draft at the caret;
                                        // engine paste would bypass it.
                                        val cur = EditBus.cellDraftValue
                                        val at = cur.selection.start.coerceIn(0, cur.text.length)
                                        val next = cur.text.substring(0, at) + s +
                                            cur.text.substring(cur.selection.end.coerceIn(at, cur.text.length))
                                        EditBus.updateCellDraft(
                                            androidx.compose.ui.text.input.TextFieldValue(
                                                next, androidx.compose.ui.text.TextRange(at + s.length)))
                                        msg = "Pasted into cell"
                                    }
                                    else -> EditBus.pasteClipboard(s)
                                }
                            },
                        )
                        if (formatOpen) FormatPanel(ext, file,
                            onExportPdf = { doExportPdf() },
                            onExportPng = { doExport("png") },
                            onInsertImage = {
                                try { imageLauncher.launch(arrayOf("image/*")) }
                                catch (t: Throwable) { msg = "No image picker available" }
                            },
                            onPresent = {
                                requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                EditBus.cancelCellEdit()
                                animationKind = "none"
                                EditBus.editing = false; formatOpen = false
                                chromeVisible = false; present = true
                            },
                            onWordCount = { EditBus.wordCount { wordCountText = it } },
                            onPackageOp = { op -> doSave(false, op) },
                            onClosePanel = { formatOpen = false; EditBus.refocusCellEdit() },
                            onPlayAnimation = { kind ->
                                if (!EditBus.docReady || EditBus.saving || EditBus.packageBusy) {
                                    msg = "Wait for the slide to finish saving, then play."
                                } else {
                                    animationKind = kind; animationTick++
                                    requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    EditBus.cancelCellEdit(); EditBus.editing = false
                                    formatOpen = false; chromeVisible = false; present = true
                                }
                            })
                        if (ext == "xlsx") FormulaBar()
                    }
                    if ((msg.isNotBlank() || EditBus.status.isNotBlank()) && (chromeVisible || EditBus.editing))
                        Txt(msg.ifBlank { EditBus.status }, 12, T.text2)
                    Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer {
                        val pr = if (present) animationProgress.value else 1f
                        alpha = if (animationKind == "fade") pr else 1f
                        translationX = if (animationKind == "fly" || animationKind == "wipe") (1f - pr) * size.width * 0.6f else 0f
                        val sc = if (animationKind == "zoom") 0.6f + 0.4f * pr else 1f
                        scaleX = sc; scaleY = sc
                    }) {
                    if (EditBus.composingText.isNotBlank()) Box(Modifier.align(androidx.compose.ui.Alignment.TopStart).zIndex(2f).padding(8.dp).background(T.s1).padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Txt(EditBus.composingText + "▏", 16, Paper, bold = true)
                    }
                    OfficePreview(
                        file = file,
                        modifier = Modifier.fillMaxSize(),
                        colors = OfficePreviewColors(
                            canvas = T.bg, surface = T.s1, content = T.text,
                            secondaryContent = T.text2, accent = T.accent, divider = T.s2),
                        reloadTick = reloadTick,
                        bottomBar = { nav ->
                            var restored by remember { mutableStateOf(false) }
                            LaunchedEffect(nav.count) {
                                if (restorePart >= 0 && nav.count > restorePart) {
                                    nav.goTo(restorePart); restorePart = -1; restored = true
                                } else if (!restored && startPos > 0 && nav.count > startPos) { nav.goTo(startPos); restored = true }
                            }
                            LaunchedEffect(nav.index, nav.count) {
                                val pos = if (nav.count > 0) "${nav.index}/${nav.count}" else "${nav.index}"
                                try { File(filesDir, "office-progress.txt").writeText(docUri + "\n" + pos) } catch (_: Throwable) {}
                            }
                            if ((chromeVisible || EditBus.editing) && !present) Column {
                                Hairline()
                                // Sheet tabs (xlsx): visible index tabs
                                // aligned with EditBus part mirrors; tap
                                // goes through nav.goTo like prev/next.
                                if (ext == "xlsx" && EditBus.partNames.size > 1) Row(
                                    Modifier.fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    EditBus.partNames.forEachIndexed { i, name ->
                                        ToolBtn(name.ifBlank { "Sheet ${i + 1}" },
                                            "Sheet ${name.ifBlank { (i + 1).toString() }}",
                                            active = i == nav.index) { chromeTick++; nav.goTo(i) }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    IconAction(GIcon.Back, "Prev", caption = false,
                                        enabled = nav.index > 0) { chromeTick++; nav.goTo(nav.index - 1) }
                                    Txt("${nav.index + 1} / ${nav.count}" + (nav.sheetName?.let { " · $it" } ?: ""), 12, Dim)
                                    IconAction(GIcon.Chevron, "Next", caption = false,
                                        enabled = nav.index + 1 < nav.count) { chromeTick++; nav.goTo(nav.index + 1) }
                                    Spacer(Modifier.weight(1f))
                                    IconAction(GIcon.Search, "Reset zoom ${nav.zoomPercent}%",
                                        tint = if (nav.zoomPercent != 100) T.accent else T.text2,
                                        enabled = nav.zoomPercent != 100) { chromeTick++; nav.resetZoom() }
                                }
                            }
                        })
                    // IME command input (v0.7.3): focusable AndroidView whose
                    // BaseInputConnection turns commit/composing/delete/key
                    // callbacks into document commands. No sentinel text,
                    // no composition gate. XLSX formula bar above is kept
                    // as its own field for cell value/formula entry.
                    if (EditBus.editing && ext != "xlsx") {
                        AndroidView(
                            factory = { ctx ->
                                DocInputView(ctx).also { view ->
                                    view.setOnFocusChangeListener { _, hasFocus ->
                                        imeFocused = hasFocus
                                        BgLog.log(this@OfficeActivity, "ime", "focus=$hasFocus")
                                    }
                                    docInput = view
                                }
                            },
                            update = { view -> if (docInput !== view) docInput = view },
                            onRelease = { view -> if (docInput === view) docInput = null },
                            modifier = Modifier.size(48.dp, 1.dp),
                        )
                    }
                    }
                }
                if (!chromeVisible && !EditBus.editing) Box(Modifier.align(androidx.compose.ui.Alignment.TopCenter)
                    .width(120.dp).height(48.dp)
                    .clickable { chromeVisible = true; chromeTick++ }
                    .semantics { role = Role.Button; contentDescription = "Show reader controls" },
                    contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Box(Modifier.width(36.dp).height(4.dp)
                        .background(T.s4, androidx.compose.foundation.shape.RoundedCornerShape(999.dp)))
                }
                if (editable && !EditBus.editing && !present && EditBus.docReady && !EditBus.saving && !EditBus.packageBusy) Box(
                    Modifier.align(androidx.compose.ui.Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 116.dp)
                        .background(T.accent, RoundedCornerShape(999.dp))
                        .clickable {
                            EditBus.editing = true; formatOpen = false; chromeVisible = true; chromeTick++
                            msg = if (ext == "xlsx") "Tap a cell, double-tap to edit it. Aa opens tools."
                                  else "Editing. Aa opens tools."
                        }
                        .semantics { role = Role.Button; contentDescription = "Edit document" }
                        .padding(horizontal = 18.dp, vertical = 12.dp)) {
                    Txt(if (ext == "xlsx") "Edit sheet" else "Edit", 15, T.onAccent, bold = true)
                }
                if (present) Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    // Present swipe: tap halves alone made horizontal
                    // swipe dead in present mode (clickables ate drags).
                    var totalX = 0f; var fired = false
                    detectHorizontalDragGestures(
                        onDragStart = { totalX = 0f; fired = false },
                        onHorizontalDrag = { change, dragAmount ->
                            totalX += dragAmount
                            if (!fired && kotlin.math.abs(totalX) >= 32.dp.toPx()) {
                                fired = true
                                EditBus.presentAdvance(if (totalX < 0) 1 else -1)
                            }
                            change.consume()
                        },
                    )
                }) {
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxHeight()
                            .clickable { EditBus.presentAdvance(-1) }
                            .semantics { role = Role.Button; contentDescription = "Previous slide" })
                        Box(Modifier.weight(2f).fillMaxHeight()
                            .clickable { EditBus.presentAdvance(1) }
                            .semantics { role = Role.Button; contentDescription = "Next slide" })
                    }
                    Row(Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                        .padding(12.dp)
                        .background(T.bg.copy(alpha = 0.85f),
                            androidx.compose.foundation.shape.RoundedCornerShape(999.dp))
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Txt("${EditBus.partIndex + 1} / ${EditBus.partCount}", 13, Paper, bold = true)
                        Spacer(Modifier.width(16.dp))
                        DialogIconAction(GIcon.Close, "Exit present", tint = Paper) {
                            present = false; requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED; chromeVisible = true; chromeTick++
                        }
                    }
                }
                wordCountText?.let { text ->
                    DialogueWindow("Word count", text,
                        onDismiss = { wordCountText = null }) {
                        Spacer(Modifier.height(14.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            DialogIconAction(GIcon.Check, "OK", tint = T.accent, bold = true) {
                                wordCountText = null
                            }
                        }
                    }
                }
                if (confirmClose) {
                    DialogueWindow("Unsaved changes",
                        "Save your edits before closing? The original is kept once as ${file.name}.bak",
                        onDismiss = { confirmClose = false }) {
                        Spacer(Modifier.height(14.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            DialogIconAction(GIcon.Close, "Cancel") { confirmClose = false }
                            Spacer(Modifier.width(10.dp))
                            DialogIconAction(GIcon.Trash, "Discard", tint = T.danger) {
                                if (EditBus.saving) { msg = "Saving to original file, wait..." }
                                else { confirmClose = false; EditBus.markClean(); closeOffice() }
                            }
                            Spacer(Modifier.width(10.dp))
                            DialogIconAction(GIcon.Save, "Save", tint = T.accent, bold = true) {
                                confirmClose = false; doSave(true) }
                        }
                    }
                }
                }
            }
        }
    }

    @Composable
    private fun ToolBtn(label: String, desc: String, active: Boolean = false,
                        style: TextStyle = TextStyle(), onClick: () -> Unit) {
        Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
            .clickable { onClick() }
            .semantics(mergeDescendants = true) { role = Role.Button; contentDescription = desc; selected = active }
            .padding(horizontal = 9.dp, vertical = 8.dp),
            contentAlignment = androidx.compose.ui.Alignment.Center) {
            Column(Modifier.width(IntrinsicSize.Max),
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                androidx.compose.foundation.text.BasicText(label,
                    style = TextStyle(color = if (active) T.accent else T.text2, fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold).merge(style))
                Spacer(Modifier.height(3.dp))
                Box(Modifier.fillMaxWidth().height(2.dp)
                    .background(if (active) T.accent else Color.Transparent))
            }
        }
    }


    @Composable
    private fun ToolIcon(kind: GIcon, desc: String, active: Boolean = false, onClick: () -> Unit) {
        Box(Modifier.size(48.dp).clickable { onClick() }
            .semantics(mergeDescendants = true) { role = Role.Button; contentDescription = desc; selected = active },
            contentAlignment = androidx.compose.ui.Alignment.Center) {
            Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                Icon(kind, if (active) T.accent else T.text2, 22)
                Spacer(Modifier.height(3.dp))
                Box(Modifier.width(16.dp).height(2.dp)
                    .background(if (active) T.accent else Color.Transparent))
            }
        }
    }

    @Composable
    private fun EditToolbar(isSheet: Boolean, formatOpen: Boolean = false,
                            onToggleFormat: () -> Unit = {},
                            onKeyboard: () -> Unit, onSave: () -> Unit, onDone: () -> Unit = {},
                            onCopy: () -> Unit, onPaste: () -> Unit) {
        val st = EditBus.states
        Hairline()
        Row(Modifier.fillMaxWidth().background(T.bg), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Row(Modifier.weight(1f)
            .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            ToolIcon(GIcon.Keyboard, "Show keyboard") { onKeyboard() }
            ToolBtn("Aa", "Format panel", formatOpen) { onToggleFormat() }
            ToolIcon(GIcon.Undo, "Undo") { EditBus.uno(".uno:Undo") }
            ToolIcon(GIcon.Redo, "Redo") { EditBus.uno(".uno:Redo") }
            ToolBtn("B", "Bold", st[".uno:Bold"] == true, TextStyle(fontWeight = FontWeight.Bold)) { EditBus.uno(".uno:Bold") }
            ToolBtn("I", "Italic", st[".uno:Italic"] == true, TextStyle(fontStyle = FontStyle.Italic)) { EditBus.uno(".uno:Italic") }
            ToolBtn("U", "Underline", st[".uno:Underline"] == true,
                TextStyle(textDecoration = TextDecoration.Underline)) { EditBus.uno(".uno:Underline") }
            if (!isSheet) {
                ToolIcon(GIcon.AlignLeft, "Align left", st[".uno:LeftPara"] == true) { EditBus.uno(".uno:LeftPara") }
                ToolIcon(GIcon.AlignCenter, "Align center", st[".uno:CenterPara"] == true) { EditBus.uno(".uno:CenterPara") }
                ToolIcon(GIcon.AlignRight, "Align right", st[".uno:RightPara"] == true) { EditBus.uno(".uno:RightPara") }
                ToolIcon(GIcon.Bullet, "Bullet list", st[".uno:DefaultBullet"] == true) { EditBus.uno(".uno:DefaultBullet") }
                ToolIcon(GIcon.Numbered, "Numbered list", st[".uno:DefaultNumbering"] == true) { EditBus.uno(".uno:DefaultNumbering") }
            }
            ToolIcon(GIcon.Copy, "Copy selection") { onCopy() }
            ToolIcon(GIcon.Cut, "Cut selection") { EditBus.uno(".uno:Cut") }
            ToolIcon(GIcon.Paste, "Paste") { onPaste() }
            ToolIcon(GIcon.Backspace, "Backspace") { EditBus.key(EditBus.KEY_BACKSPACE, 0) }
            ToolIcon(GIcon.Enter, "Enter") { EditBus.key(EditBus.KEY_RETURN, 0) }
        }
        Spacer(Modifier.width(8.dp))
        IconAction(GIcon.Check, "Done", tint = T.accent) {
            onDone(); EditBus.cancelCellEdit(); EditBus.editing = false
        }
        }
    }

    // ---- Format panel (v0.9.1 easy packs) ----
    // UNO argument JSON shapes are the documented LOK/Collabora forms:
    // FontHeight.Height float, CharFontName.FamilyName string, plain
    // long color properties (Color/BackColor/BackgroundColor/
    // CharBackColor), StyleApply Style+FamilyName strings. Commands
    // whose arg shape could not be verified (cell borders) are not
    // shipped as fake buttons; see commit notes.
    private fun unoLong(prop: String, value: Long) =
        """{"$prop":{"type":"long","value":$value}}"""
    private fun unoFloat(prop: String, value: Float) =
        """{"$prop":{"type":"float","value":$value}}"""
    private fun unoString(prop: String, value: String): String {
        val esc = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"$prop":{"type":"string","value":"$esc"}}"""
    }
    private fun unoStyle(style: String): String {
        val esc = style.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"Style":{"type":"string","value":"$esc"},""" +
            """"FamilyName":{"type":"string","value":"ParagraphStyles"}}"""
    }

    private fun unoNameIndex(name: String, index: Int): String {
        val esc = name.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"Name":{"type":"string","value":"$esc"},""" +
            """"Index":{"type":"long","value":$index}}"""
    }

    @Composable
    private fun PanelRow(label: String, content: @Composable RowScope.() -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(label, 11, Dim, bold = true, modifier = Modifier.width(64.dp))
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically, content = content)
        }
    }

    @Composable
    private fun Swatch(name: String, color: Color, rgb: Long, onPick: (Long) -> Unit) {
        Box(Modifier.size(48.dp).clickable { onPick(rgb) }
            .semantics { role = Role.Button; contentDescription = name },
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(30.dp).background(color)
                .border(1.dp, T.outlineStrong))
        }
    }

    private val panelColors = listOf(
        Triple("Black", Color(0xFF000000), 0x000000L),
        Triple("Red", Color(0xFFD32F2F), 0xD32F2FL),
        Triple("Blue", Color(0xFF1565C0), 0x1565C0L),
        Triple("Green", Color(0xFF2E7D32), 0x2E7D32L),
        Triple("Orange", Color(0xFFEF6C00), 0xEF6C00L),
        Triple("Purple", Color(0xFF6A1B9A), 0x6A1B9AL),
        Triple("Gray", Color(0xFF616161), 0x616161L),
        Triple("White", Color(0xFFFFFFFF), 0xFFFFFFL),
    )
    private val highlightColors = listOf(
        Triple("Yellow highlight", Color(0xFFFFEB3B), 0xFFEB3BL),
        Triple("Green highlight", Color(0xFFA5D6A7), 0xA5D6A7L),
        Triple("Cyan highlight", Color(0xFF80DEEA), 0x80DEEAL),
        Triple("Pink highlight", Color(0xFFF48FB1), 0xF48FB1L),
        Triple("Orange highlight", Color(0xFFFFCC80), 0xFFCC80L),
    )

    @Composable
    private fun PanelTextField(value: String, label: String, onChange: (String) -> Unit) {
        Column {
            Txt(label, 11, Dim, bold = true)
            BasicTextField(value, onChange,
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 10.dp)
                    .semantics { contentDescription = label },
                textStyle = TextStyle(color = T.text, fontSize = 15.sp),
                cursorBrush = SolidColor(T.accent), singleLine = true)
            Box(Modifier.fillMaxWidth().height(1.dp).background(T.outlineStrong))
        }
    }

    @Composable
    private fun FormatPanel(ext: String, file: File, onExportPdf: () -> Unit,
                            onExportPng: () -> Unit = {},
                            onInsertImage: () -> Unit = {},
                            onPresent: () -> Unit = {},
                            onWordCount: () -> Unit,
                            onPackageOp: (PackageOp) -> Unit = {},
                            onClosePanel: () -> Unit = {},
                            onPlayAnimation: (String) -> Unit = {}) {
        val st = EditBus.states
        // Sheet dialog targets captured at open: name, engine index,
        // visible index. Hidden sheets shift engine vs visible, and
        // the current part must not be re-read at confirm time.
        var renameSheet by remember { mutableStateOf<Triple<String, Int, Int>?>(null) }
        var confirmDeleteSheet by remember { mutableStateOf<Triple<String, Int, Int>?>(null) }
        var confirmDeleteSlide by remember { mutableStateOf(false) }
        var findOpen by remember { mutableStateOf(false) }
        var tableOpen by remember { mutableStateOf(false) }
        var pageSetupOpen by remember { mutableStateOf(false) }
        var namesOpen by remember { mutableStateOf(false) }
        var createNameOpen by remember { mutableStateOf(false) }
        var conditionalOpen by remember { mutableStateOf(false) }
        var layoutOpen by remember { mutableStateOf(false) }
        var transitionOpen by remember { mutableStateOf(false) }
        var shapeOpen by remember { mutableStateOf(false) }
        var backgroundOpen by remember { mutableStateOf(false) }
        var confirmDeletePivot by remember { mutableStateOf(false) }
        // Hard pack (v0.10.4) dialogs
        var pivotOpen by remember { mutableStateOf(false) }
        var goalSeekOpen by remember { mutableStateOf(false) }
        var tocOpen by remember { mutableStateOf(false) }
        var slicerOpen by remember { mutableStateOf(false) }
        var equationOpen by remember { mutableStateOf(false) }
        var chartOpen by remember { mutableStateOf(false) }
        var shapeHandlesOpen by remember { mutableStateOf(false) }
        var commentOpen by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.42f).dp)
            .verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Txt("Tools - scroll for more", 12, Dim, bold = true, modifier = Modifier.weight(1f))
                ToolBtn("Close tools", "Close tools panel") { onClosePanel() }
            }
            if (ext == "docx") {
                PanelRow("Review") {
                    ToolBtn("Track on", "Turn track changes on") {
                        onPackageOp(PackageOp.WordReview(true)) }
                    ToolBtn("Track off", "Turn track changes off") {
                        onPackageOp(PackageOp.WordReview(false)) }
                    ToolBtn("Comment", "Add comment") { commentOpen = true }
                    ToolBtn("Accept", "Accept tracked change at cursor") {
                        EditBus.uno(".uno:AcceptTrackedChange") }
                    ToolBtn("Reject", "Reject tracked change at cursor") {
                        EditBus.uno(".uno:RejectTrackedChange") }
                    ToolBtn("Insert TOC", "Insert table of contents") {
                        tocOpen = true }
                    ToolBtn("Update TOC", "Update table of contents") {
                        EditBus.uno(".uno:UpdateAllIndexes") }
                }
                PanelRow("Section") {
                    for (n in 1..3) ToolBtn("$n col", "Section $n columns") {
                        onPackageOp(PackageOp.WordColumns(n)) }
                    ToolBtn("Footnote", "Insert footnote") {
                        EditBus.uno(".uno:InsertFootnote"); onClosePanel() }
                    ToolBtn("Endnote", "Insert endnote") {
                        EditBus.uno(".uno:InsertEndnote") }
                    ToolBtn("Equation", "Insert or edit equation") {
                        equationOpen = true }
                }
            }
            if (ext == "xlsx") {
                PanelRow("Validate") {
                    val sheetName = EditBus.partNames.getOrElse(EditBus.partIndex) { "Sheet1" }
                    val addr = EditBus.cellAddress.substringAfterLast(".").replace("$","")
                        .ifEmpty { "A1" }
                    ToolBtn("Yes/No list", "Data validation list Yes No at cell") {
                        onPackageOp(PackageOp.DataValidation(sheetName, addr, "list", "Yes,No")) }
                    ToolBtn("Whole >=0", "Data validation whole number at cell") {
                        onPackageOp(PackageOp.DataValidation(sheetName, addr, "whole", "0")) }
                    ToolBtn("Protect", "Protect sheet") {
                        onPackageOp(PackageOp.SheetProtection(sheetName, true)) }
                    ToolBtn("Unprotect", "Unprotect sheet") {
                        onPackageOp(PackageOp.SheetProtection(sheetName, false)) }
                    ToolBtn("Recalc pivot", "Recalculate selected pivot table") {
                        EditBus.uno(".uno:RecalcPivotTable") }
                    ToolBtn("Delete pivot", "Delete selected pivot table") {
                        confirmDeletePivot = true }
                }
                PanelRow("Pivot") {
                    ToolBtn("Create pivot", "Create pivot table") {
                        pivotOpen = true }
                    ToolBtn("Goal seek", "Goal seek") { goalSeekOpen = true }
                    ToolBtn("Slicer filter", "Slicer filter workaround") {
                        slicerOpen = true }
                    ToolBtn("Comment", "Add cell comment") {
                        commentOpen = true }
                }
            }
            if (ext == "pptx") {
                var selectedAnimation by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("fade") }
                PanelRow("Animate") {
                    for ((kind, label) in SLIDE_ANIMATIONS) {
                        ToolBtn(label, "Entrance animation $label", selectedAnimation == kind) {
                            selectedAnimation = kind
                            onPackageOp(PackageOp.SlideAnimation(EditBus.partIndex, kind)) }
                    }
                }
                PanelRow("Play") {
                    ToolBtn("Play animation", "Play selected slide animation") {
                        onPlayAnimation(selectedAnimation) }
                    ToolBtn("Comment", "Add slide comment") {
                        commentOpen = true }
                }
            }
            if (ext == "docx") {
                PanelRow("Style") {
                    for ((label, style) in listOf(
                        "Normal" to "Standard", "H1" to "Heading 1",
                        "H2" to "Heading 2", "H3" to "Heading 3",
                        "Title" to "Title", "Quote" to "Quotations")) {
                        ToolBtn(label, "Style $label") {
                            EditBus.uno(".uno:StyleApply", unoStyle(style))
                        }
                    }
                }
            }
            PanelRow("Size") {
                for (size in listOf(10, 11, 12, 14, 16, 18, 24, 32)) {
                    ToolBtn("$size", "Font size $size") {
                        EditBus.uno(".uno:FontHeight",
                            unoFloat("FontHeight.Height", size.toFloat()))
                    }
                }
            }
            PanelRow("Font") {
                for ((label, family) in listOf(
                    "Serif" to "Liberation Serif", "Sans" to "Liberation Sans",
                    "Carlito" to "Carlito", "Caladea" to "Caladea",
                    "DejaVu" to "DejaVu Sans")) {
                    ToolBtn(label, "Font $family") {
                        EditBus.uno(".uno:CharFontName",
                            unoString("CharFontName.FamilyName", family))
                    }
                }
            }
            PanelRow("Color") {
                for ((name, color, rgb) in panelColors) {
                    Swatch("Text color $name", color, rgb) {
                        EditBus.uno(".uno:Color", unoLong("Color", it))
                    }
                }
            }
            if (ext == "docx") {
                PanelRow("Mark") {
                    for ((name, color, rgb) in highlightColors) {
                        Swatch(name, color, rgb) {
                            EditBus.uno(".uno:BackColor", unoLong("BackColor", it))
                        }
                    }
                    ToolBtn("None", "Remove highlight") {
                        EditBus.uno(".uno:BackColor", unoLong("BackColor", -1L))
                    }
                }
            }
            PanelRow("Effect") {
                ToolBtn("Strike", "Strikethrough",
                    st[".uno:Strikeout"] == true,
                    TextStyle(textDecoration = TextDecoration.LineThrough)) {
                    EditBus.uno(".uno:Strikeout")
                }
                ToolBtn("Sup", "Superscript", st[".uno:SuperScript"] == true) {
                    EditBus.uno(".uno:SuperScript")
                }
                ToolBtn("Sub", "Subscript", st[".uno:SubScript"] == true) {
                    EditBus.uno(".uno:SubScript")
                }
                ToolBtn("Clear", "Clear formatting") {
                    EditBus.uno(".uno:ResetAttributes")
                }
            }
            if (ext == "docx") {
                PanelRow("Para") {
                    ToolBtn("Justify", "Justify paragraph",
                        st[".uno:JustifyPara"] == true) {
                        EditBus.uno(".uno:JustifyPara")
                    }
                    ToolBtn("1.0", "Line spacing 1") { EditBus.uno(".uno:SpacePara1") }
                    ToolBtn("1.5", "Line spacing 1.5") { EditBus.uno(".uno:SpacePara15") }
                    ToolBtn("2.0", "Line spacing 2") { EditBus.uno(".uno:SpacePara2") }
                }
                PanelRow("Insert") {
                    ToolBtn("Page break", "Insert page break") {
                        EditBus.uno(".uno:InsertPageBreak")
                    }
                    ToolBtn("Image", "Insert image") { onInsertImage() }
                    ToolBtn("Table", "Insert table") { tableOpen = true }
                    ToolBtn("Chart edit", "Edit chart title and data") {
                        chartOpen = true }
                    ToolBtn("Words", "Word count") { onWordCount() }
                }
                PanelRow("Find") {
                    ToolBtn("Find / Replace", "Find and replace") { findOpen = true }
                    ToolBtn("Spellcheck", "Toggle spellcheck squiggles",
                        st[".uno:SpellOnline"] == true) {
                        EditBus.uno(".uno:SpellOnline", mutatingOverride = false)
                    }
                }
                PanelRow("Page") {
                    ToolBtn("Header", "Insert or edit header") {
                        EditBus.uno(".uno:InsertPageHeader")
                    }
                    ToolBtn("Footer", "Insert or edit footer") {
                        EditBus.uno(".uno:InsertPageFooter")
                    }
                    ToolBtn("Page number", "Insert page number field") {
                        EditBus.uno(".uno:InsertPageNumberField")
                    }
                    ToolBtn("Page count", "Insert page count field") {
                        EditBus.uno(".uno:InsertPageCountField")
                    }
                    ToolBtn("Paper / margins", "Paper size and margins") {
                        pageSetupOpen = true
                    }
                }
            }
            if (ext == "xlsx") {
                PanelRow("Fill") {
                    for ((name, color, rgb) in highlightColors) {
                        Swatch("Cell fill $name", color, rgb) {
                            EditBus.uno(".uno:BackgroundColor",
                                unoLong("BackgroundColor", it))
                        }
                    }
                    ToolBtn("None", "Remove cell fill") {
                        EditBus.uno(".uno:BackgroundColor",
                            unoLong("BackgroundColor", -1L))
                    }
                }
                PanelRow("Align") {
                    ToolBtn("Left", "Align left", st[".uno:LeftPara"] == true) {
                        EditBus.uno(".uno:LeftPara")
                    }
                    ToolBtn("Center", "Align center", st[".uno:CenterPara"] == true) {
                        EditBus.uno(".uno:CenterPara")
                    }
                    ToolBtn("Right", "Align right", st[".uno:RightPara"] == true) {
                        EditBus.uno(".uno:RightPara")
                    }
                    ToolBtn("Justify", "Justify", st[".uno:JustifyPara"] == true) {
                        EditBus.uno(".uno:JustifyPara")
                    }
                }
                PanelRow("Cells") {
                    ToolBtn("Merge", "Merge or unmerge cells",
                        st[".uno:ToggleMergeCells"] == true) {
                        EditBus.structuralUno(".uno:ToggleMergeCells")
                    }
                    // Freeze is honored client-side (v0.9.2): set
                    // EditBus freeze for the surface strips AND send
                    // the UNO so the saved file carries the pane.
                    val nativePart = EditBus.partNativeIndices
                        .getOrElse(EditBus.partIndex) { EditBus.partIndex }
                    val curFreeze = EditBus.freezeFor(nativePart)
                    ToolBtn("Freeze", "Freeze panes at cell",
                        curFreeze.first > 0 || curFreeze.second > 0) {
                        if (curFreeze.first > 0 || curFreeze.second > 0) {
                            EditBus.setFreeze(nativePart, 0, 0)
                            EditBus.structuralUno(".uno:FreezePanes")
                        } else {
                            // Address may arrive as A1, $A$1, or
                            // Sheet1.A1 depending on engine callback;
                            // parse the trailing cell reference only.
                            val ref = Regex("""\$?([A-Za-z]{1,3})\$?([0-9]+)$""")
                                .find(EditBus.cellAddress.trim())
                            val colLetters = ref?.groupValues?.get(1) ?: "A"
                            val rowNum = ref?.groupValues?.get(2)?.toIntOrNull() ?: 1
                            val colNum = colLetters.fold(0) { acc, c ->
                                acc * 26 + (c.uppercaseChar() - 'A' + 1) }
                            var rows = (rowNum - 1).coerceAtLeast(0)
                            val cols = (colNum - 1).coerceAtLeast(0)
                            if (rows == 0 && cols == 0) {
                                EditBus.setFreeze(nativePart, 1, 0)
                                EditBus.structuralUno(".uno:FreezePanesRow")
                            } else {
                                EditBus.setFreeze(nativePart, rows, cols)
                                EditBus.structuralUno(".uno:FreezePanes")
                            }
                        }
                    }
                    ToolBtn("Freeze row", "Freeze top row", curFreeze.first > 0) {
                        if (curFreeze.first > 0) {
                            EditBus.setFreeze(nativePart, 0, curFreeze.second)
                            EditBus.structuralUno(
                                if (curFreeze.second > 0) ".uno:FreezePanesColumn"
                                else ".uno:FreezePanes")
                        } else {
                            EditBus.setFreeze(nativePart, 1, curFreeze.second)
                            EditBus.structuralUno(".uno:FreezePanesRow")
                        }
                    }
                    ToolBtn("Freeze col", "Freeze first column", curFreeze.second > 0) {
                        if (curFreeze.second > 0) {
                            EditBus.setFreeze(nativePart, curFreeze.first, 0)
                            EditBus.structuralUno(
                                if (curFreeze.first > 0) ".uno:FreezePanesRow"
                                else ".uno:FreezePanes")
                        } else {
                            EditBus.setFreeze(nativePart, curFreeze.first, 1)
                            EditBus.structuralUno(".uno:FreezePanesColumn")
                        }
                    }
                }
                PanelRow("Row") {
                    ToolBtn("Insert above", "Insert row above") {
                        EditBus.structuralUno(".uno:InsertRowsBefore")
                    }
                    ToolBtn("Insert below", "Insert row below") {
                        EditBus.structuralUno(".uno:InsertRowsAfter")
                    }
                    ToolBtn("Delete row", "Delete row") {
                        EditBus.structuralUno(".uno:DeleteRows")
                    }
                }
                PanelRow("Column") {
                    ToolBtn("Insert left", "Insert column left") {
                        EditBus.structuralUno(".uno:InsertColumnsBefore")
                    }
                    ToolBtn("Insert right", "Insert column right") {
                        EditBus.structuralUno(".uno:InsertColumnsAfter")
                    }
                    ToolBtn("Delete col", "Delete column") {
                        EditBus.structuralUno(".uno:DeleteColumns")
                    }
                }
                PanelRow("Sheet") {
                    ToolBtn("Add sheet", "Add sheet") {
                        if (EditBus.enginePartCount == 0) return@ToolBtn
                        // Append after ALL sheets (hidden included) at the
                        // engine count; it lands last among visible parts.
                        var n = EditBus.enginePartCount + 1
                        while ("Sheet$n" in EditBus.allPartNames) n++
                        EditBus.structuralUno(".uno:Insert",
                            unoNameIndex("Sheet$n", EditBus.enginePartCount),
                            goToPart = EditBus.partCount)
                    }
                    ToolBtn("Rename", "Rename sheet") {
                        if (EditBus.partNativeIndices.size != EditBus.partCount) return@ToolBtn
                        renameSheet = Triple(
                            EditBus.partNames.getOrElse(EditBus.partIndex) { "" },
                            EditBus.partNativeIndices.getOrElse(EditBus.partIndex) { EditBus.partIndex },
                            EditBus.partIndex)
                    }
                    ToolBtn("Delete sheet", "Delete sheet") {
                        if (EditBus.partCount > 1 &&
                            EditBus.partNativeIndices.size == EditBus.partCount) confirmDeleteSheet = Triple(
                            EditBus.partNames.getOrElse(EditBus.partIndex) { "this sheet" },
                            EditBus.partNativeIndices.getOrElse(EditBus.partIndex) { EditBus.partIndex },
                            EditBus.partIndex)
                    }
                }
                PanelRow("Number") {
                    ToolBtn("Currency", "Currency format") {
                        EditBus.uno(".uno:NumberFormatCurrency")
                    }
                    ToolBtn("%", "Percent format") {
                        EditBus.uno(".uno:NumberFormatPercent")
                    }
                    ToolBtn("Date", "Date format") {
                        EditBus.uno(".uno:NumberFormatDate")
                    }
                    ToolBtn("Decimal", "Decimal format") {
                        EditBus.uno(".uno:NumberFormatDecimal")
                    }
                    ToolBtn("1,000", "Thousands format") {
                        EditBus.uno(".uno:NumberFormatThousands")
                    }
                    ToolBtn("General", "General number format") {
                        EditBus.uno(".uno:NumberFormatStandard")
                    }
                    ToolBtn("+0.0", "More decimals") {
                        EditBus.uno(".uno:NumberFormatIncDecimals")
                    }
                    ToolBtn("-0.0", "Fewer decimals") {
                        EditBus.uno(".uno:NumberFormatDecDecimals")
                    }
                }
                PanelRow("Data") {
                    ToolBtn("Select range", "Select a cell range by two taps",
                        EditBus.rangeSelectArmed) {
                        EditBus.rangeSelectArmed = !EditBus.rangeSelectArmed
                        EditBus.rangeAnchorSet = false
                        EditBus.status = if (EditBus.rangeSelectArmed)
                            "Tap the first corner cell of the range"
                        else "Range selection cancelled"
                    }
                    ToolBtn("Sort A-Z", "Sort ascending") {
                        EditBus.structuralUno(".uno:SortAscending")
                    }
                    ToolBtn("Sort Z-A", "Sort descending") {
                        EditBus.structuralUno(".uno:SortDescending")
                    }
                    ToolBtn("Filter", "Toggle auto filter") {
                        EditBus.structuralUno(".uno:DataFilterAutoFilter")
                    }
                    ToolBtn("Clear filter", "Remove filter") {
                        EditBus.structuralUno(".uno:DataFilterRemoveFilter")
                    }
                    ToolBtn("Find / Replace", "Find and replace") { findOpen = true }
                }
                PanelRow("Insert") {
                    ToolBtn("Image", "Insert image") { onInsertImage() }
                    ToolBtn("Chart", "Insert chart") {
                        EditBus.uno(".uno:DrawChart")
                    }
                    ToolBtn("Chart edit", "Edit chart title and data") {
                        chartOpen = true }
                    ToolBtn("Named ranges", "Named ranges in this workbook") {
                        namesOpen = true
                    }
                    ToolBtn("Create name", "Create a named range") {
                        createNameOpen = true
                    }
                    ToolBtn("Conditional", "Conditional formatting rule") {
                        conditionalOpen = true
                    }
                }
            }
            if (ext == "pptx") {
                PanelRow("Mark") {
                    for ((name, color, rgb) in highlightColors) {
                        Swatch(name, color, rgb) {
                            EditBus.uno(".uno:CharBackColor",
                                unoLong("CharBackColor", it))
                        }
                    }
                    ToolBtn("None", "Remove highlight") {
                        EditBus.uno(".uno:CharBackColor",
                            unoLong("CharBackColor", -1L))
                    }
                }
                PanelRow("Para") {
                    ToolBtn("Justify", "Justify paragraph",
                        st[".uno:JustifyPara"] == true) {
                        EditBus.uno(".uno:JustifyPara")
                    }
                    // Impress ignores Writer SpacePara* commands;
                    // proportional LineSpacing is its dispatch form.
                    for ((label, pct) in listOf("1.0" to 100, "1.15" to 115,
                            "1.5" to 150, "2.0" to 200)) {
                        ToolBtn(label, "Line spacing $label") {
                            EditBus.uno(".uno:LineSpacing",
                                "{\"LineSpacing.Mode\":{\"type\":\"short\",\"value\":0}," +
                                "\"LineSpacing.Height\":{\"type\":\"short\",\"value\":$pct}}")
                        }
                    }
                }
                PanelRow("Insert") {
                    ToolBtn("Image", "Insert image") { onInsertImage() }
                    ToolBtn("Table", "Insert table") { tableOpen = true }
                    ToolBtn("Chart", "Insert chart") {
                        EditBus.uno(".uno:DrawChart")
                    }
                    ToolBtn("Chart edit", "Edit chart title and data") {
                        chartOpen = true }
                    ToolBtn("Find / Replace", "Find and replace") { findOpen = true }
                }
                PanelRow("Show") {
                    ToolBtn("Present", "Present slides fullscreen") { onPresent() }
                    ToolBtn(if (EditBus.notesMode) "Slides" else "Notes",
                        "Toggle speaker notes view", EditBus.notesMode) {
                        EditBus.applyNotesMode(!EditBus.notesMode)
                    }
                }
                PanelRow("Slide") {
                    ToolBtn("Add slide", "Add slide") {
                        EditBus.structuralUno(".uno:InsertPage",
                            goToPart = EditBus.partIndex + 1)
                    }
                    ToolBtn("Duplicate", "Duplicate slide") {
                        EditBus.structuralUno(".uno:DuplicatePage",
                            goToPart = EditBus.partIndex + 1)
                    }
                    ToolBtn("Delete slide", "Delete slide") {
                        if (EditBus.partCount > 1) confirmDeleteSlide = true
                    }
                    ToolBtn("Layout", "Change slide layout") { layoutOpen = true }
                    ToolBtn("Transition", "Slide transition") { transitionOpen = true }
                    ToolBtn("Shape", "Insert shape") { shapeOpen = true }
                    ToolBtn("Shape handles", "Move and resize a shape") {
                        shapeHandlesOpen = true }
                    ToolBtn("Background", "Slide background color") {
                        backgroundOpen = true
                    }
                }
            }
            PanelRow("Theme") {
                for ((name, color, rgb) in panelColors) {
                    Swatch("Theme accent $name", color, rgb) {
                        onPackageOp(PackageOp.ThemeAccent(
                            String.format("%06X", it))) }
                }
            }
            PanelRow("File") {
                ToolBtn("Export PDF", "Export as PDF") { onExportPdf() }
                ToolBtn("Export PNG", "Export as PNG image") { onExportPng() }
            }
        }

        if (confirmDeletePivot) {
            DialogueWindow("Delete pivot table",
                "Delete the selected pivot table? Undo may not restore it.",
                onDismiss = { confirmDeletePivot = false }) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { confirmDeletePivot = false }
                    Spacer(Modifier.width(10.dp))
                    DialogIconAction(GIcon.Trash, "Delete", tint = T.danger, bold = true) {
                        confirmDeletePivot = false; EditBus.uno(".uno:DeletePivotTable")
                    }
                }
            }
        }
        if (findOpen) {
            var findText by remember { mutableStateOf("") }
            var replaceText by remember { mutableStateOf("") }
            var matchCase by remember { mutableStateOf(false) }
            var wholeWords by remember { mutableStateOf(false) }
            DialogueWindow("Find and replace", onDismiss = { findOpen = false }) {
                Spacer(Modifier.height(10.dp))
                PanelTextField(findText, "Find") { findText = it }
                Spacer(Modifier.height(8.dp))
                PanelTextField(replaceText, "Replace with") { replaceText = it }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ToolBtn("Match case", "Match case", matchCase) { matchCase = !matchCase }
                    ToolBtn("Whole words", "Whole words", wholeWords) { wholeWords = !wholeWords }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Close") { findOpen = false }
                    DialogIconAction(GIcon.Search, "Find next", tint = T.accent, bold = true) {
                        if (findText.isNotEmpty()) EditBus.uno(".uno:ExecuteSearch",
                            searchArgs(findText, replaceText, 0, matchCase, wholeWords),
                            mutatingOverride = false)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Check, "Replace") {
                        if (findText.isNotEmpty()) EditBus.uno(".uno:ExecuteSearch",
                            searchArgs(findText, replaceText, 2, matchCase, wholeWords),
                            mutatingOverride = true)
                    }
                    DialogIconAction(GIcon.Check, "Replace all", tint = T.accent, bold = true) {
                        if (findText.isNotEmpty()) EditBus.uno(".uno:ExecuteSearch",
                            searchArgs(findText, replaceText, 3, matchCase, wholeWords),
                            mutatingOverride = true)
                    }
                }
            }
        }
        if (tableOpen) {
            var cols by remember { mutableIntStateOf(3) }
            var rows by remember { mutableIntStateOf(3) }
            DialogueWindow("Insert table", onDismiss = { tableOpen = false }) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("Columns", 14, T.text, modifier = Modifier.weight(1f))
                    ToolBtn("-", "Fewer columns") { cols = (cols - 1).coerceAtLeast(1) }
                    Txt("$cols", 15, T.text, bold = true)
                    ToolBtn("+", "More columns") { cols = (cols + 1).coerceAtMost(12) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("Rows", 14, T.text, modifier = Modifier.weight(1f))
                    ToolBtn("-", "Fewer rows") { rows = (rows - 1).coerceAtLeast(1) }
                    Txt("$rows", 15, T.text, bold = true)
                    ToolBtn("+", "More rows") { rows = (rows + 1).coerceAtMost(30) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { tableOpen = false }
                    DialogIconAction(GIcon.Check, "Insert", tint = T.accent, bold = true) {
                        tableOpen = false
                        EditBus.uno(".uno:InsertTable", insertTableArgs(cols, rows))
                    }
                }
            }
        }
        if (pageSetupOpen) {
            var paper by remember { mutableIntStateOf(0) }
            var margin by remember { mutableIntStateOf(25) }
            DialogueWindow("Paper and margins",
                "Applies to the current page style. Save to keep it.",
                onDismiss = { pageSetupOpen = false }) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PAPER_PRESETS.forEachIndexed { i, preset ->
                        ToolBtn(preset.first, "Paper ${preset.first}", paper == i) { paper = i }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("Margin (mm)", 14, T.text, modifier = Modifier.weight(1f))
                    ToolBtn("-", "Smaller margin") { margin = (margin - 5).coerceAtLeast(5) }
                    Txt("$margin", 15, T.text, bold = true)
                    ToolBtn("+", "Larger margin") { margin = (margin + 5).coerceAtMost(50) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { pageSetupOpen = false }
                    DialogIconAction(GIcon.Check, "Apply", tint = T.accent, bold = true) {
                        pageSetupOpen = false
                        val preset = PAPER_PRESETS[paper]
                        EditBus.uno(".uno:PageDialog",
                            pageSetupArgs(preset.second, preset.third, margin))
                    }
                }
            }
        }
        if (namesOpen) {
            val names = remember(file, EditBus.dirty) { readNamedRanges(file) }
            DialogueWindow("Named ranges",
                if (names.isEmpty()) "No named ranges in this workbook file. " +
                    "Ranges created this session appear after saving."
                else "Tap a name to use it in the current cell formula.",
                onDismiss = { namesOpen = false }) {
                Spacer(Modifier.height(10.dp))
                Column(Modifier.heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState())) {
                    for (nr in names) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable {
                                namesOpen = false
                                if (!EditBus.cellEditActive) EditBus.beginCellEdit()
                                val cur = EditBus.cellDraftValue
                                val base = if (cur.text.isBlank()) "=" else cur.text
                                val next = base + nr.name
                                EditBus.updateCellDraft(
                                    androidx.compose.ui.text.input.TextFieldValue(
                                        next, androidx.compose.ui.text.TextRange(next.length)))
                            }
                            .padding(vertical = 10.dp)
                            .semantics { role = Role.Button
                                contentDescription = "Use named range ${nr.name}" }) {
                            Column {
                                Txt(nr.name, 14, T.text, bold = true)
                                Txt(nr.refersTo, 12, T.text2, maxLines = 1)
                            }
                        }
                        Hairline()
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Close") { namesOpen = false }
                }
            }
        }
        if (createNameOpen) {
            var name by remember { mutableStateOf("") }
            var range by remember { mutableStateOf(
                EditBus.cellAddress.substringAfterLast('.').ifBlank { "A1" }) }
            val sheetName = remember { EditBus.partNames.getOrElse(EditBus.partIndex) { "Sheet1" } }
            DialogueWindow("Create named range",
                "Workbook name for a range on $sheetName. Saves to apply; reopen to see it.",
                onDismiss = { createNameOpen = false }) {
                Spacer(Modifier.height(10.dp))
                PanelTextField(name, "Name (letters, digits, _)") { name = it }
                Spacer(Modifier.height(8.dp))
                PanelTextField(range, "Range (for example A1:B10)") { range = it }
                if (name.isNotBlank() && !validDefinedName(name))
                    Txt("Invalid name: start with a letter or _, no spaces, not a cell reference.",
                        12, T.danger)
                if (range.isNotBlank() && normalizeRange(range) == null)
                    Txt("Invalid range.", 12, T.danger)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { createNameOpen = false }
                    DialogIconAction(GIcon.Check, "Create", tint = T.accent, bold = true) {
                        if (validDefinedName(name) && normalizeRange(range) != null) {
                            createNameOpen = false
                            onPackageOp(PackageOp.NamedRangeCreate(
                                name.trim(), sheetName, range.trim()))
                        }
                    }
                }
            }
        }
        if (conditionalOpen) {
            var range by remember { mutableStateOf(
                EditBus.cellAddress.substringAfterLast('.').ifBlank { "A1:A10" }) }
            var operator by remember { mutableStateOf("greaterThan") }
            var value by remember { mutableStateOf("0") }
            var value2 by remember { mutableStateOf("100") }
            var fill by remember { mutableStateOf("FFC7CE") }
            val sheetName = remember { EditBus.partNames.getOrElse(EditBus.partIndex) { "Sheet1" } }
            DialogueWindow("Conditional formatting",
                "Highlight cells on $sheetName by value. Saves to apply; reopen to see it.",
                onDismiss = { conditionalOpen = false }) {
                Spacer(Modifier.height(10.dp))
                PanelTextField(range, "Range (for example B2:B100)") { range = it }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((op, label) in CONDITIONAL_OPERATORS) {
                        ToolBtn(label, "Operator $label", operator == op) { operator = op }
                    }
                }
                PanelTextField(value, "Value") { value = it }
                if (operator in listOf("between", "notBetween")) {
                    Spacer(Modifier.height(8.dp))
                    PanelTextField(value2, "Second value") { value2 = it }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for ((label, hex) in listOf("Red" to "FFC7CE", "Green" to "C6EFCE",
                            "Yellow" to "FFEB9C", "Blue" to "BDD7EE",
                            "Orange" to "FCE4D6")) {
                        ToolBtn(label, "Fill $label", fill == hex) { fill = hex }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { conditionalOpen = false }
                    DialogIconAction(GIcon.Check, "Apply", tint = T.accent, bold = true) {
                        if (normalizeRange(range) != null &&
                            value.trim().toDoubleOrNull()?.isFinite() == true &&
                            (operator !in listOf("between", "notBetween") ||
                                value2.trim().toDoubleOrNull()?.isFinite() == true)) {
                            conditionalOpen = false
                            onPackageOp(PackageOp.ConditionalFormat(
                                sheetName, range.trim(), operator,
                                value.trim(), value2.trim(), fill))
                        }
                    }
                }
                Hairline()
                Txt("Presets on the current selection (engine, no reload):",
                    12, T.text2)
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ToolBtn("Color scale", "Color scale preset") {
                        conditionalOpen = false
                        EditBus.uno(".uno:ColorScaleFormatDialog",
                            "{\"IconSet\":{\"type\":\"short\",\"value\":0}}")
                    }
                    ToolBtn("Data bars", "Data bar preset") {
                        conditionalOpen = false
                        EditBus.uno(".uno:DataBarFormatDialog",
                            "{\"IconSet\":{\"type\":\"short\",\"value\":0}}")
                    }
                    ToolBtn("Icon set", "Icon set preset") {
                        conditionalOpen = false
                        EditBus.uno(".uno:IconSetFormatDialog",
                            "{\"IconSet\":{\"type\":\"short\",\"value\":1}}")
                    }
                }
            }
        }
        if (layoutOpen) {
            // Live Impress AutoLayout dispatch (.uno:AssignLayout,
            // WhatLayout enum verified in LibreOffice core). Package
            // layout-rel swaps orphan placeholders, so not used here.
            DialogueWindow("Slide layout",
                "Layout for slide ${EditBus.partIndex + 1}. Empty placeholders may be removed; Undo restores.",
                onDismiss = { layoutOpen = false }) {
                Spacer(Modifier.height(10.dp))
                Column(Modifier.heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState())) {
                    for ((value, label) in listOf(
                            20 to "Blank", 0 to "Title slide",
                            1 to "Title, content", 3 to "Title and 2 content",
                            19 to "Title only", 32 to "Centered text",
                            14 to "Title, content over content",
                            15 to "Title, 2 content and content",
                            18 to "Title, 4 content",
                            34 to "Title, 6 content")) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable {
                                layoutOpen = false
                                EditBus.structuralUno(".uno:AssignLayout",
                                    "{\"WhatLayout\":{\"type\":\"long\",\"value\":$value}}",
                                    goToPart = EditBus.partIndex)
                            }
                            .padding(vertical = 10.dp)
                            .semantics { role = Role.Button
                                contentDescription = "Layout $label" }) {
                            Txt(label, 14, T.text, bold = true)
                        }
                        Hairline()
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Close") { layoutOpen = false }
                }
            }
        }
        if (transitionOpen) {
            val targetSlide = remember { EditBus.partIndex }
            DialogueWindow("Slide transition",
                "Transition into slide ${targetSlide + 1}. Saves to apply; reopen to see it.",
                onDismiss = { transitionOpen = false }) {
                Spacer(Modifier.height(10.dp))
                Column(Modifier.heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState())) {
                    for ((kind, label) in SLIDE_TRANSITIONS) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable {
                                transitionOpen = false
                                onPackageOp(PackageOp.SlideTransition(
                                    targetSlide, kind))
                            }
                            .padding(vertical = 10.dp)
                            .semantics { role = Role.Button
                                contentDescription = "Transition $label" }) {
                            Txt(label, 14, T.text, bold = true)
                        }
                        Hairline()
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Close") { transitionOpen = false }
                }
            }
        }
        if (shapeOpen) {
            var kind by remember { mutableStateOf("rect") }
            var text by remember { mutableStateOf("") }
            var fill by remember { mutableStateOf("4F81BD") }
            val targetSlide = remember { EditBus.partIndex }
            DialogueWindow("Insert shape",
                "Shape on slide ${targetSlide + 1}. Saves to apply; reopen to see it.",
                onDismiss = { shapeOpen = false }) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((k, label) in SLIDE_SHAPES) {
                        ToolBtn(label, "Shape $label", kind == k) { kind = k }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (kind != "line") PanelTextField(text, "Text inside (optional)") { text = it }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for ((label, hex) in listOf("Blue" to "4F81BD", "Red" to "C0504D",
                            "Green" to "9BBB59", "Purple" to "8064A2",
                            "Gray" to "616161", "Black" to "000000")) {
                        ToolBtn(label, "Fill $label", fill == hex) { fill = hex }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { shapeOpen = false }
                    DialogIconAction(GIcon.Check, "Insert", tint = T.accent, bold = true) {
                        shapeOpen = false
                        onPackageOp(PackageOp.SlideShape(
                            targetSlide, kind, text, fill))
                    }
                }
            }
        }
        if (backgroundOpen) {
            val targetSlide = remember { EditBus.partIndex }
            DialogueWindow("Slide background",
                "Background color for slide ${targetSlide + 1}. Saves to apply; reopen to see it.",
                onDismiss = { backgroundOpen = false }) {
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for ((label, hex) in listOf("White" to "FFFFFF", "Black" to "000000",
                            "Basalt" to "1A1A1A", "Bone" to "F7F3E8",
                            "Glacier" to "B8E2F2", "Blue" to "1F497D",
                            "Red" to "C0504D", "Green" to "9BBB59")) {
                        ToolBtn(label, "Background $label") {
                            backgroundOpen = false
                            onPackageOp(PackageOp.SlideBackground(
                                targetSlide, hex))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Close") { backgroundOpen = false }
                }
            }
        }
        // ---- Hard pack dialogs (v0.10.4) ----
        // All apply as deferred package ops: save applies them to the
        // file, no editor reload, reopen to see the result.
        if (pivotOpen) {
            val sheetName = remember {
                EditBus.partNames.getOrElse(EditBus.partIndex) { "Sheet1" } }
            var range by remember { mutableStateOf("A1:C10") }
            var rowField by remember { mutableStateOf("") }
            var valueField by remember { mutableStateOf("") }
            var agg by remember { mutableStateOf("sum") }
            var dest by remember { mutableStateOf("F1") }
            var headers by remember {
                mutableStateOf(readTableHeaders(file, sheetName, "A1:C10")) }
            DialogueWindow("Create pivot table",
                "Real pivot table on $sheetName, computed when you save " +
                    "(your edits this session are included). Reopen to see it.",
                onDismiss = { pivotOpen = false }) {
                Spacer(Modifier.height(10.dp))
                PanelTextField(range, "Source range (header row first)") {
                    range = it }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ToolBtn("Load headers", "Load headers from range") {
                        headers = readTableHeaders(file, sheetName, range)
                        if (headers.isNotEmpty()) {
                            if (rowField.isBlank()) rowField = headers.first()
                            if (valueField.isBlank())
                                valueField = headers.last()
                        }
                    }
                }
                if (headers.isNotEmpty()) {
                    Txt("Row field", 11, Dim, bold = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (h in headers) ToolBtn(h, "Row field $h",
                            rowField == h) { rowField = h }
                    }
                    Txt("Value field", 11, Dim, bold = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (h in headers) ToolBtn(h, "Value field $h",
                            valueField == h) { valueField = h }
                    }
                }
                PanelTextField(rowField, "Row field (header name)") {
                    rowField = it }
                PanelTextField(valueField, "Value field (header name)") {
                    valueField = it }
                Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((kind, label) in PIVOT_AGGREGATES)
                        ToolBtn(label, "Aggregate $label", agg == kind) {
                            agg = kind }
                }
                PanelTextField(dest, "Destination cell (same sheet)") {
                    dest = it }
                if (range.isNotBlank() && parseRangeRef(range) == null)
                    Txt("Invalid source range.", 12, T.danger)
                if (dest.isNotBlank() && parseCellRef(dest) == null)
                    Txt("Invalid destination cell.", 12, T.danger)
                if (rowField.isNotBlank() && rowField == valueField)
                    Txt("Row and value fields must differ.", 12, T.danger)
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") {
                        pivotOpen = false }
                    DialogIconAction(GIcon.Check, "Create pivot",
                        tint = T.accent, bold = true) {
                        if (parseRangeRef(range) != null &&
                            parseCellRef(dest) != null &&
                            rowField.isNotBlank() && valueField.isNotBlank() &&
                            rowField != valueField) {
                            pivotOpen = false
                            onPackageOp(PackageOp.PivotCreate(sheetName,
                                range.trim(), rowField.trim(),
                                valueField.trim(), agg,
                                dest.trim().uppercase()))
                        }
                    }
                }
            }
        }
        if (goalSeekOpen) {
            val sheetName = remember {
                EditBus.partNames.getOrElse(EditBus.partIndex) { "Sheet1" } }
            var formulaCell by remember { mutableStateOf(
                EditBus.cellAddress.substringAfterLast('.')
                    .replace("$", "").ifBlank { "A1" }) }
            var target by remember { mutableStateOf("0") }
            var inputCell by remember { mutableStateOf("") }
            DialogueWindow("Goal seek",
                "Find the input cell value that makes the formula cell " +
                    "reach the target. Solved when you save, from the " +
                    "saved values including your edits.",
                onDismiss = { goalSeekOpen = false }) {
                Spacer(Modifier.height(10.dp))
                PanelTextField(formulaCell, "Formula cell (for example E3)") {
                    formulaCell = it }
                PanelTextField(target, "Target value") { target = it }
                PanelTextField(inputCell, "Input cell to change (for example E2)") {
                    inputCell = it }
                if (target.isNotBlank() &&
                    target.trim().toDoubleOrNull()?.isFinite() != true)
                    Txt("Target must be a number.", 12, T.danger)
                if (formulaCell.isNotBlank() &&
                    formulaCell.trim().equals(inputCell.trim(), true))
                    Txt("Formula and input cells must differ.", 12, T.danger)
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") {
                        goalSeekOpen = false }
                    DialogIconAction(GIcon.Check, "Solve",
                        tint = T.accent, bold = true) {
                        val t = target.trim().toDoubleOrNull()
                        if (t != null && t.isFinite() &&
                            parseCellRef(formulaCell) != null &&
                            parseCellRef(inputCell) != null &&
                            !formulaCell.trim().equals(inputCell.trim(), true)) {
                            goalSeekOpen = false
                            onPackageOp(PackageOp.GoalSeek(sheetName,
                                formulaCell.trim().uppercase(), t,
                                inputCell.trim().uppercase()))
                        }
                    }
                }
            }
        }
        if (tocOpen) {
            var levels by remember { mutableIntStateOf(3) }
            DialogueWindow("Insert table of contents",
                "Built from Heading 1-3 paragraphs, inserted at the " +
                    "start. Page numbers fill in when the file is " +
                    "opened in Word or LibreOffice. Saves to apply; " +
                    "reopen to see it.",
                onDismiss = { tocOpen = false }) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (n in 1..3) ToolBtn("Levels 1-$n",
                        "TOC levels 1 to $n", levels == n) { levels = n }
                }
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { tocOpen = false }
                    DialogIconAction(GIcon.Check, "Insert TOC",
                        tint = T.accent, bold = true) {
                        tocOpen = false
                        onPackageOp(PackageOp.WordToc(levels))
                    }
                }
            }
        }
        if (slicerOpen) {
            val sheetName = remember {
                EditBus.partNames.getOrElse(EditBus.partIndex) { "Sheet1" } }
            var range by remember { mutableStateOf("A1:C10") }
            var header by remember { mutableStateOf("") }
            var value by remember { mutableStateOf("") }
            var headers by remember {
                mutableStateOf(readTableHeaders(file, sheetName, "A1:C10")) }
            var values by remember { mutableStateOf<List<String>>(emptyList()) }
            DialogueWindow("Slicer filter",
                "Workaround: the engine drops real slicer boxes on " +
                    "save, so this filters the rows like a slicer " +
                    "(autoFilter + hidden rows). No floating box. " +
                    "Saves to apply; reopen to see it.",
                onDismiss = { slicerOpen = false }) {
                Spacer(Modifier.height(10.dp))
                PanelTextField(range, "Table range (header row first)") {
                    range = it }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ToolBtn("Load headers", "Load headers from range") {
                        headers = readTableHeaders(file, sheetName, range)
                        if (header.isBlank() && headers.isNotEmpty())
                            header = headers.first()
                    }
                    ToolBtn("Load values", "Load values for header") {
                        values = distinctColumnValues(
                            file, sheetName, range, header)
                    }
                }
                if (headers.isNotEmpty()) Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (h in headers) ToolBtn(h, "Slicer column $h",
                        header == h) { header = h; values = emptyList() }
                }
                PanelTextField(header, "Column header") { header = it }
                if (values.isNotEmpty()) Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (v in values) ToolBtn(v, "Filter value $v",
                        value == v) { value = v }
                }
                PanelTextField(value, "Show only rows where column equals") {
                    value = it }
                if (range.isNotBlank() && parseRangeRef(range) == null)
                    Txt("Invalid range.", 12, T.danger)
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") {
                        slicerOpen = false }
                    DialogIconAction(GIcon.Close, "Clear filter") {
                        if (parseRangeRef(range) != null &&
                            header.isNotBlank()) {
                            slicerOpen = false
                            onPackageOp(PackageOp.SlicerFilter(sheetName,
                                range.trim(), header.trim(), ""))
                        }
                    }
                    DialogIconAction(GIcon.Check, "Apply filter",
                        tint = T.accent, bold = true) {
                        if (parseRangeRef(range) != null &&
                            header.isNotBlank() && value.isNotBlank()) {
                            slicerOpen = false
                            onPackageOp(PackageOp.SlicerFilter(sheetName,
                                range.trim(), header.trim(), value.trim()))
                        }
                    }
                }
            }
        }
        if (equationOpen) {
            val existing = remember(file) { readEquations(file) }
            var text by remember { mutableStateOf(
                existing.firstOrNull() ?: "x^2 + (a+b)/2 = sqrt(y)") }
            var replaceIndex by remember {
                mutableIntStateOf(if (existing.isEmpty()) -1 else 0) }
            val parseError = remember(text) {
                try { equationToOmml(text); null }
                catch (e: IllegalArgumentException) { e.message } }
            DialogueWindow("Equation",
                "Linear form: x^2, x_1, (a+b)/2, sqrt(x), frac(a,b), " +
                    "alpha, pi. Saves as a Word equation; reopen to " +
                    "see it. Editing replaces the chosen equation.",
                onDismiss = { equationOpen = false }) {
                Spacer(Modifier.height(10.dp))
                if (existing.isNotEmpty()) {
                    Txt("Existing equations in saved file", 11, Dim, bold = true)
                    Column(Modifier.heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState())) {
                        existing.forEachIndexed { i, eq ->
                            Row(Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    text = eq; replaceIndex = i }
                                .padding(vertical = 10.dp)
                                .semantics { role = Role.Button
                                    contentDescription = "Edit equation ${i + 1}" }) {
                                Txt(eq, 14,
                                    if (replaceIndex == i) T.accent else T.text,
                                    maxLines = 1)
                            }
                            Hairline()
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ToolBtn("New equation", "Insert a new equation instead",
                            replaceIndex < 0) { replaceIndex = -1 }
                    }
                }
                PanelTextField(text, "Equation") { text = it }
                if (parseError != null)
                    Txt(parseError, 12, T.danger)
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") {
                        equationOpen = false }
                    DialogIconAction(GIcon.Check,
                        if (replaceIndex >= 0) "Replace" else "Insert",
                        tint = T.accent, bold = true) {
                        if (parseError == null && text.isNotBlank()) {
                            equationOpen = false
                            onPackageOp(PackageOp.WordEquation(
                                text.trim(), replaceIndex))
                        }
                    }
                }
                Hairline()
                Txt("Engine equation object (StarMath, at cursor):",
                    12, T.text2)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ToolBtn("Engine equation", "Insert engine equation object") {
                        equationOpen = false
                        EditBus.uno(".uno:InsertObjectStarMath")
                        onClosePanel()
                    }
                }
            }
        }
        if (chartOpen) {
            val charts = remember(file) { readCharts(file) }
            var selectedPart by remember {
                mutableStateOf(charts.firstOrNull()?.part ?: "") }
            val selected = charts.firstOrNull { it.part == selectedPart }
            var title by remember(selectedPart) {
                mutableStateOf(selected?.title ?: "") }
            var seriesName by remember(selectedPart) {
                mutableStateOf(selected?.seriesName ?: "") }
            var values by remember(selectedPart) { mutableStateOf(
                selected?.values?.joinToString(", ") { trimNumber(it) }
                    ?: "") }
            val valueCount = values.split(",")
                .count { it.trim().isNotEmpty() }
            DialogueWindow("Edit chart",
                if (charts.isEmpty())
                    "No charts in the saved file. Insert a chart, save, " +
                        "then edit it here."
                else "Title, first series name and values. Values are " +
                    "written to the cells the chart reads. Saves to " +
                    "apply; reopen to see it.",
                onDismiss = { chartOpen = false }) {
                Spacer(Modifier.height(10.dp))
                if (charts.size > 1) Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    charts.forEachIndexed { i, chart ->
                        ToolBtn("Chart ${i + 1}",
                            "Select chart ${i + 1}",
                            selectedPart == chart.part) {
                            selectedPart = chart.part }
                    }
                }
                if (selected != null) {
                    PanelTextField(title, "Chart title") { title = it }
                    PanelTextField(seriesName, "Series name") {
                        seriesName = it }
                    PanelTextField(values,
                        "Series values (${selected.values.size} numbers, comma separated)") {
                        values = it }
                    if (selected.values.isNotEmpty() && valueCount > 0 &&
                        valueCount != selected.values.size)
                        Txt("Chart reads ${selected.values.size} cells; " +
                            "give exactly that many values, or clear the " +
                            "field to keep data.", 12, T.danger)
                    if (selected.seriesCount > 1)
                        Txt("Only the first of ${selected.seriesCount} " +
                            "series is edited here.", 12, T.text2)
                }
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") {
                        chartOpen = false }
                    if (selected != null) DialogIconAction(GIcon.Check,
                        "Apply", tint = T.accent, bold = true) {
                        if (valueCount == 0 ||
                            valueCount == selected.values.size) {
                            chartOpen = false
                            onPackageOp(PackageOp.ChartEdit(selected.part,
                                title.trim(), seriesName.trim(),
                                values.trim()))
                        }
                    }
                }
            }
        }
        if (shapeHandlesOpen) {
            val targetSlide = remember { EditBus.partIndex }
            val shapes = remember(file, targetSlide) {
                readSlideShapes(file, targetSlide) }
            val slideSize = remember(file) { readSlideSize(file) }
            var selectedId by remember {
                mutableIntStateOf(shapes.firstOrNull()?.id ?: -1) }
            val selected = shapes.firstOrNull { it.id == selectedId }
            var x by remember(selectedId) {
                mutableLongStateOf(selected?.x ?: 914400L) }
            var y by remember(selectedId) {
                mutableLongStateOf(selected?.y ?: 914400L) }
            var cx by remember(selectedId) {
                mutableLongStateOf(selected?.cx ?: 2743200L) }
            var cy by remember(selectedId) {
                mutableLongStateOf(selected?.cy ?: 1371600L) }
            var rot by remember(selectedId) {
                mutableIntStateOf(selected?.rotDeg ?: 0) }
            DialogueWindow("Shape handles",
                if (shapes.isEmpty())
                    "No shapes in the saved slide. Insert a shape, save, " +
                        "then move it here."
                else "Drag the shape to move it, drag its corner to " +
                    "resize. Saves to apply; reopen to see it.",
                onDismiss = { shapeHandlesOpen = false }) {
                Spacer(Modifier.height(10.dp))
                if (shapes.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (shape in shapes) ToolBtn(
                            shape.name.take(18),
                            "Select shape ${shape.name}",
                            selectedId == shape.id) {
                            selectedId = shape.id }
                    }
                    val density = androidx.compose.ui.platform
                        .LocalDensity.current
                    BoxWithConstraints(Modifier.fillMaxWidth()
                        .aspectRatio(slideSize.first.toFloat() /
                            slideSize.second.toFloat())
                        .background(T.s1).border(1.dp, T.outlineStrong)) {
                        val canvasW = with(density) { maxWidth.toPx() }
                        val canvasH = with(density) { maxHeight.toPx() }
                        val shapeW = (cx.toFloat() / slideSize.first *
                            maxWidth.value).dp
                        val shapeH = (cy.toFloat() / slideSize.second *
                            maxHeight.value).dp
                        Box(Modifier.offset {
                                IntOffset(
                                    (x.toFloat() / slideSize.first *
                                        canvasW).toInt(),
                                    (y.toFloat() / slideSize.second *
                                        canvasH).toInt())
                            }
                            .size(shapeW, shapeH)
                            .background(T.accent.copy(alpha = 0.35f))
                            .border(2.dp, T.accent)
                            .pointerInput(selectedId) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    x = (x + (drag.x / canvasW *
                                        slideSize.first).toLong())
                                        .coerceIn(-slideSize.first / 2,
                                            slideSize.first)
                                    y = (y + (drag.y / canvasH *
                                        slideSize.second).toLong())
                                        .coerceIn(-slideSize.second / 2,
                                            slideSize.second)
                                }
                            }
                            .semantics {
                                contentDescription = "Drag to move shape" })
                        Box(Modifier.offset {
                                IntOffset(
                                    ((x + cx).toFloat() / slideSize.first *
                                        canvasW).toInt() - 24,
                                    ((y + cy).toFloat() / slideSize.second *
                                        canvasH).toInt() - 24)
                            }
                            .size(48.dp)
                            .pointerInput(selectedId) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    cx = (cx + (drag.x / canvasW *
                                        slideSize.first).toLong())
                                        .coerceIn(91440L, slideSize.first)
                                    cy = (cy + (drag.y / canvasH *
                                        slideSize.second).toLong())
                                        .coerceIn(91440L, slideSize.second)
                                }
                            }
                            .semantics {
                                contentDescription = "Drag to resize shape" },
                            contentAlignment = Alignment.Center) {
                            Box(Modifier.size(16.dp)
                                .background(T.accent)
                                .border(1.dp, T.onAccent))
                        }
                    }
                    fun cm(emu: Long) =
                        String.format("%.1f", emu / 360000.0)
                    Txt("X ${cm(x)} cm, Y ${cm(y)} cm, " +
                        "W ${cm(cx)} cm, H ${cm(cy)} cm, rot $rot deg",
                        12, T.text2)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ToolBtn("Left", "Nudge left") { x -= 180000 }
                        ToolBtn("Right", "Nudge right") { x += 180000 }
                        ToolBtn("Up", "Nudge up") { y -= 180000 }
                        ToolBtn("Down", "Nudge down") { y += 180000 }
                        ToolBtn("Wider", "Wider") { cx += 180000 }
                        ToolBtn("Narrower", "Narrower") {
                            cx = (cx - 180000).coerceAtLeast(91440L) }
                        ToolBtn("Taller", "Taller") { cy += 180000 }
                        ToolBtn("Shorter", "Shorter") {
                            cy = (cy - 180000).coerceAtLeast(91440L) }
                        ToolBtn("Rotate", "Rotate 15 degrees") {
                            rot = (rot + 15) % 360 }
                    }
                }
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") {
                        shapeHandlesOpen = false }
                    if (selected != null) DialogIconAction(GIcon.Check,
                        "Apply", tint = T.accent, bold = true) {
                        shapeHandlesOpen = false
                        onPackageOp(PackageOp.SlideShapeTransform(
                            targetSlide, selected.id, x, y, cx, cy, rot))
                    }
                }
            }
        }
        if (commentOpen) {
            val sheetName = remember {
                EditBus.partNames.getOrElse(EditBus.partIndex) { "Sheet1" } }
            val targetSlide = remember { EditBus.partIndex }
            var author by remember { mutableStateOf("GryShelf") }
            var anchor by remember { mutableStateOf("") }
            var cell by remember { mutableStateOf(
                EditBus.cellAddress.substringAfterLast('.')
                    .replace("$", "").ifBlank { "A1" }) }
            var text by remember { mutableStateOf("") }
            DialogueWindow("Add comment",
                when (ext) {
                    "docx" -> "Anchored to the paragraph containing " +
                        "the anchor text, or the last paragraph. " +
                        "Saves to apply; reopen to see it."
                    "xlsx" -> "Cell note on $sheetName. Saves to " +
                        "apply; reopen to see it."
                    else -> "Slide comment. Saves to apply; reopen " +
                        "to see it."
                },
                onDismiss = { commentOpen = false }) {
                Spacer(Modifier.height(10.dp))
                PanelTextField(author, "Author") { author = it }
                if (ext == "docx") PanelTextField(anchor,
                    "Anchor text (optional)") { anchor = it }
                if (ext == "xlsx") PanelTextField(cell, "Cell") {
                    cell = it }
                PanelTextField(text, "Comment") { text = it }
                if (ext == "xlsx" && cell.isNotBlank() &&
                    parseCellRef(cell) == null)
                    Txt("Invalid cell.", 12, T.danger)
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") {
                        commentOpen = false }
                    DialogIconAction(GIcon.Check, "Add comment",
                        tint = T.accent, bold = true) {
                        if (text.isNotBlank() &&
                            (ext != "xlsx" || parseCellRef(cell) != null)) {
                            commentOpen = false
                            onPackageOp(when (ext) {
                                "docx" -> PackageOp.WordComment(
                                    anchor.trim(), text.trim(),
                                    author.trim())
                                "xlsx" -> PackageOp.SheetComment(
                                    sheetName, cell.trim().uppercase(),
                                    text.trim(), author.trim())
                                else -> PackageOp.SlideComment(
                                    targetSlide, text.trim(),
                                    author.trim())
                            })
                        }
                    }
                }
            }
        }
        renameSheet?.let { (current, engineIndex, visibleIndex) ->
            var draft by remember(current) { mutableStateOf(current) }
            DialogueWindow("Rename sheet", onDismiss = { renameSheet = null }) {
                Spacer(Modifier.height(10.dp))
                Column {
                    BasicTextField(draft, { draft = it },
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .padding(vertical = 10.dp)
                            .semantics { contentDescription = "Sheet name" },
                        textStyle = TextStyle(color = T.text, fontSize = 15.sp),
                        cursorBrush = SolidColor(T.accent), singleLine = true)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(T.outlineStrong))
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { renameSheet = null }
                    DialogIconAction(GIcon.Check, "Rename", tint = T.accent, bold = true) {
                        val name = draft.trim()
                        if (name.isNotEmpty() && name !in EditBus.allPartNames) {
                            EditBus.structuralUno(".uno:Name",
                                unoNameIndex(name, engineIndex),
                                goToPart = visibleIndex)
                        }
                        renameSheet = null
                    }
                }
            }
        }
        confirmDeleteSheet?.let { (name, engineIndex, visibleIndex) ->
            DialogueWindow("Delete sheet",
                "Delete $name? Undo can bring it back before saving.",
                onDismiss = { confirmDeleteSheet = null }) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { confirmDeleteSheet = null }
                    Spacer(Modifier.width(10.dp))
                    DialogIconAction(GIcon.Trash, "Delete", tint = T.danger) {
                        confirmDeleteSheet = null
                        // Native indices shift; freeze map would land
                        // on the wrong sheet. Clear, user re-freezes.
                        EditBus.clearFreeze()
                        EditBus.structuralUno(".uno:Remove",
                            """{"Index":{"type":"long","value":$engineIndex}}""",
                            goToPart = visibleIndex)
                    }
                }
            }
        }
        if (confirmDeleteSlide) {
            DialogueWindow("Delete slide",
                "Delete slide ${EditBus.partIndex + 1}? Undo can bring it back before saving.",
                onDismiss = { confirmDeleteSlide = false }) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { confirmDeleteSlide = false }
                    Spacer(Modifier.width(10.dp))
                    DialogIconAction(GIcon.Trash, "Delete", tint = T.danger) {
                        confirmDeleteSlide = false
                        EditBus.structuralUno(".uno:DeletePage",
                            goToPart = EditBus.partIndex)
                    }
                }
            }
        }
        Hairline()
    }

    // Formula bar (v0.9.1): mirror of the shared EditBus draft
    // (TextFieldValue, caret at end on entry). The in-cell overlay in
    // OfficePreview is the primary editor on double-tap and takes
    // keyboard focus; this bar shows the same live draft and is an
    // alternate entry only when tapped directly (overlay still shows).
    // Commit mechanics unchanged: EditBus.commitCellEdit -> paste+Enter
    // on the LOK thread, unchanged draft is a no-op, X/Back/Esc cancel.
    // Engine in-cell edit (mouse count 2) stays unused for sheets: it is
    // the laggy path on device.
    @Composable
    private fun FormulaBar() {
        val focusRequester = remember { FocusRequester() }
        val focusManager = LocalFocusManager.current
        fun commit() {
            // No commit until the target cell's address+formula sync is
            // confirmed; an unchanged draft commits as a no-op inside
            // EditBus (no paste+Enter, no dirty flag).
            if (EditBus.cellEditPendingSync) return
            EditBus.commitCellEdit()
            focusManager.clearFocus()
        }
        fun cancel() {
            EditBus.cancelCellEdit()
            focusManager.clearFocus()
        }
        // Focus fallback only: if the overlay cannot be placed (no cell
        // rect yet), this bar takes focus after a grace delay so the
        // keyboard still opens; when the rect arrives the overlay
        // effect steals focus back with the shared caret intact.
        LaunchedEffect(EditBus.cellEditTick, EditBus.cellEditActive,
            EditBus.cellEditPendingSync, EditBus.cellRect) {
            if (EditBus.cellEditActive && !EditBus.cellEditPendingSync &&
                EditBus.cellEditFocusOverlay && EditBus.cellRect == null) {
                kotlinx.coroutines.delay(350)
                if (EditBus.cellEditActive && !EditBus.cellEditPendingSync &&
                    EditBus.cellRect == null) {
                    repeat(8) {
                        try { focusRequester.requestFocus(); return@LaunchedEffect }
                        catch (_: Throwable) { kotlinx.coroutines.delay(80) }
                    }
                }
            }
        }
        // Commit/cancel from any surface (overlay Done, canvas tap-away,
        // Save, sheet switch, Back) drops focus here too, so the IME
        // cannot linger on a dead draft. A fresh edit begun in the same
        // pass (double-tap) keeps its focus: active check guards that.
        LaunchedEffect(EditBus.cellEditCancelTick, EditBus.cellEditCommitTick) {
            if ((EditBus.cellEditCancelTick > 0 || EditBus.cellEditCommitTick > 0) &&
                !EditBus.cellEditActive) {
                focusManager.clearFocus()
            }
        }
        // Function autocomplete: chips over the formula bar while a
        // function name is being typed; tap inserts NAME( at caret.
        val suggestions = if (EditBus.cellEditActive && !EditBus.cellEditPendingSync)
            functionSuggestions(EditBus.cellDraftValue.text,
                EditBus.cellDraftValue.selection.start) else emptyList()
        if (suggestions.isNotEmpty()) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            for (fn in suggestions) {
                ToolBtn(fn.name, "${fn.syntax} - ${fn.hint}") {
                    val cur = EditBus.cellDraftValue
                    val (next, caret) = insertFunction(
                        cur.text, cur.selection.start, fn.name)
                    EditBus.updateCellDraft(
                        androidx.compose.ui.text.input.TextFieldValue(
                            next, androidx.compose.ui.text.TextRange(caret)))
                }
            }
        }
        Row(Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Txt(EditBus.cellAddress.ifBlank { "Cell" }, 13, T.text, bold = true)
            Txt("fx", 15, Dim)
            BasicTextField(
                value = EditBus.cellDraftValue,
                onValueChange = { EditBus.updateCellDraft(it, viaFormula = true) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .focusRequester(focusRequester)
                    .onFocusChanged {
                        if (it.isFocused && !EditBus.cellEditActive &&
                            !EditBus.cellEditPendingSync) {
                            EditBus.beginCellEdit(viaFormula = true)
                        }
                    }
                    .onPreviewKeyEvent { ev ->
                        if (ev.key == Key.Escape) { cancel(); true } else false
                    }
                    .padding(vertical = 10.dp)
                    .semantics { contentDescription = "Cell value or formula" },
                textStyle = TextStyle(color = T.text, fontSize = Tok.formulaText.sp),
                cursorBrush = SolidColor(T.accent),
                singleLine = true,
                // No focus, no typing into a half-synced target cell.
                enabled = !EditBus.cellEditPendingSync,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commit() }),
            )
            if (EditBus.cellEditActive) {
                IconAction(GIcon.Close, "Cancel cell edit", caption = false) { cancel() }
                IconAction(GIcon.Check, "Commit cell", caption = false,
                    tint = T.accent) { commit() }
            } else {
                IconAction(GIcon.Check, "Set", caption = false,
                    tint = if (EditBus.cellDraftDirty) T.accent else T.text2) { commit() }
            }
        }
        Hairline()
    }

    private fun closeOffice() {
        BgLog.log(this, "office", "close clean")
        try { File(filesDir, "office-crash.marker").delete() } catch (_: Throwable) {}
        setResult(Activity.RESULT_OK)
        finish()
        Thread { Thread.sleep(150); Process.killProcess(Process.myPid()) }.start()
    }
    override fun onDestroy() { super.onDestroy() }
}

