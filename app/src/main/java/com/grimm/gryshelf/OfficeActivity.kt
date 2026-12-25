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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
                var wordCountText by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(chromeVisible, chromeTick, EditBus.editing) {
                    if (chromeVisible && !EditBus.editing) {
                        kotlinx.coroutines.delay(1200); chromeVisible = false
                    }
                }
                fun requestClose() {
                    // Never close/discard mid write-back: the original
                    // is being truncated+rewritten on a thread.
                    if (EditBus.saving) { msg = "Saving to original file, wait..."; return }
                    if (EditBus.dirty) confirmClose = true else closeOffice()
                }
                fun doSave(thenClose: Boolean) {
                    if (EditBus.saving) { msg = "Save already in progress..."; return }
                    // Save must not bypass a pending cell draft: commit it
                    // first; LOK-queue order puts paste+Enter before saveAs.
                    EditBus.commitCellEdit()
                    // Capture depth BEFORE saveAs: edits during save
                    // queue after it in LOK order and must stay dirty.
                    val depthAtSave = EditBus.currentDepth()
                    val temp = File(cacheDir, "edit-save.$ext")
                    EditBus.saveTo(temp, ext) { ok, err ->
                        if (!ok) { msg = err; BgLog.log(this@OfficeActivity, "edit", "save failed"); return@saveTo }
                        try {
                            // keep one .bak of the pre-edit original, atomic replace
                            val bak = File(file.parentFile, file.name + ".bak")
                            if (!bak.exists()) file.copyTo(bak)
                            val staging = File(file.parentFile, ".gryshelf-save-" + file.name)
                            temp.copyTo(staging, overwrite = true)
                            check(staging.length() == temp.length() && staging.length() > 0) { "staging size mismatch" }
                            check(staging.renameTo(file)) { "atomic rename failed" }
                            // Write back to the original NOW (v0.9.2):
                            // intent/SAF files live in cache here, and
                            // copy-back-on-close meant Save showed
                            // "Saved" while the original file the user
                            // opened stayed unchanged until exit.
                            val srcUri = docUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
                            if (srcUri == null || srcUri.scheme == "file") {
                                EditBus.markSavedDepth(depthAtSave)
                                msg = "Saved"
                                BgLog.log(this@OfficeActivity, "edit", "save ok local")
                                if (thenClose && !EditBus.dirty && !EditBus.cellEditActive) closeOffice()
                                else if (thenClose) msg = "Saved. New edits since save are unsaved." 
                            } else {
                                msg = "Saving to original file..."
                                EditBus.saving = true
                                Thread {
                                    val ok = try {
                                        contentResolver.openOutputStream(srcUri, "wt")?.use { out ->
                                            file.inputStream().use { it.copyTo(out) }
                                        } ?: throw IllegalStateException("no output stream")
                                        true
                                    } catch (t: Throwable) {
                                        ErrLog.add("office-writeback", t); false
                                    }
                                    BgLog.log(this@OfficeActivity, "edit", "writeback ok=$ok")
                                    runOnUiThread {
                                        EditBus.saving = false
                                        if (ok) {
                                            EditBus.markSavedDepth(depthAtSave)
                                            try { File(filesDir, "office-writeback.ok")
                                                .writeText(docUri + "\n" + file.lastModified() + "\n" + file.length()) }
                                            catch (_: Throwable) {}
                                            msg = "Saved to original file"
                                            if (thenClose && !EditBus.dirty && !EditBus.cellEditActive) closeOffice()
                                            else if (thenClose) msg = "Saved to original. New edits since save are unsaved." 
                                        } else {
                                            // Original may be read-only
                                            // (VIEW grant without write).
                                            // Keep dirty so close prompts;
                                            // never claim the original saved.
                                            msg = "Saved in GryShelf copy only. Original file is read-only or unavailable."
                                        }
                                    }
                                }.start()
                            }
                        } catch (t: Throwable) {
                            msg = "Save failed: ${t.message}"
                            BgLog.log(this@OfficeActivity, "edit", "save replace failed")
                        }
                    }
                }
                fun doExportPdf() {
                    if (EditBus.saving) { msg = "Save in progress, wait..."; return }
                    // Export a PDF copy beside the original; the working
                    // document and its dirty state are untouched.
                    EditBus.commitCellEdit()
                    val temp = File(cacheDir, "export.pdf")
                    EditBus.saveTo(temp, "pdf") { ok, err ->
                        if (!ok) { msg = err.ifBlank { "Export failed" }; return@saveTo }
                        try {
                            val base = file.nameWithoutExtension
                            var dest = File(file.parentFile, "$base.pdf")
                            var n = 1
                            while (dest.exists()) { dest = File(file.parentFile, "$base-$n.pdf"); n++ }
                            temp.copyTo(dest)
                            check(dest.length() > 0) { "empty PDF" }
                            msg = "Exported ${dest.name}"
                            BgLog.log(this@OfficeActivity, "edit", "export pdf ok")
                        } catch (t: Throwable) {
                            msg = "Export failed: ${t.message}"
                        }
                    }
                }
                // Command-input focus: the DocInputView exists only while
                // editing; request focus after composition/layout, retry
                // until granted, then show the IME against that view.
                fun requestIme() {
                    val view = docInput ?: return
                    view.requestFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                }
                LaunchedEffect(EditBus.editing, EditBus.tapTick, EditBus.docReady, docInput, EditBus.cellEditActive) {
                    // Sheets: keyboard belongs to the cell edit surface
                    // only. Never steal focus back to the document input
                    // (that reroutes typing into engine in-cell edit),
                    // least of all right after a cell edit ends.
                    if (ext != "xlsx" && EditBus.editing && EditBus.docReady && !EditBus.cellEditActive) {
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
                LaunchedEffect(Unit) {
                    if (intent.getBooleanExtra("edit", false) && editable) {
                        EditBus.editing = true; chromeVisible = true
                    }
                }
                BackHandler {
                    if (EditBus.cellEditActive) EditBus.cancelCellEdit() else requestClose()
                }
                Box(Modifier.fillMaxSize().background(T.bg)) {
                Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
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
                                    EditBus.cellEditActive -> Unit
                                    ext == "xlsx" -> EditBus.beginCellEdit()
                                    else -> requestIme()
                                }
                            },
                            onSave = { doSave(false) },
                            onCopy = {
                                EditBus.copySelection { s ->
                                    if (s.isNotEmpty()) {
                                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("GryShelf", s))
                                        msg = "Copied"
                                    }
                                }
                            },
                            onPaste = {
                                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val s = cm.primaryClip?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)?.coerceToText(this@OfficeActivity)?.toString().orEmpty()
                                if (s.isNotEmpty()) EditBus.pasteClipboard(s) else msg = "Clipboard empty"
                            },
                        )
                        if (formatOpen) FormatPanel(ext,
                            onExportPdf = { doExportPdf() },
                            onWordCount = { EditBus.wordCount { wordCountText = it } })
                        if (ext == "xlsx") FormulaBar()
                    }
                    if ((msg.isNotBlank() || EditBus.status.isNotBlank()) && (chromeVisible || EditBus.editing))
                        Txt(msg.ifBlank { EditBus.status }, 12, T.text2)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                    OfficePreview(
                        file = file,
                        modifier = Modifier.fillMaxSize(),
                        colors = OfficePreviewColors(
                            canvas = T.bg, surface = T.s1, content = T.text,
                            secondaryContent = T.text2, accent = T.accent, divider = T.s2),
                        bottomBar = { nav ->
                            var restored by remember { mutableStateOf(false) }
                            LaunchedEffect(nav.count) {
                                if (!restored && startPos > 0 && nav.count > startPos) { nav.goTo(startPos); restored = true }
                            }
                            LaunchedEffect(nav.index, nav.count) {
                                val pos = if (nav.count > 0) "${nav.index}/${nav.count}" else "${nav.index}"
                                try { File(filesDir, "office-progress.txt").writeText(docUri + "\n" + pos) } catch (_: Throwable) {}
                            }
                            if (chromeVisible || EditBus.editing) Column {
                                Hairline()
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
                            onKeyboard: () -> Unit, onSave: () -> Unit,
                            onCopy: () -> Unit, onPaste: () -> Unit) {
        val st = EditBus.states
        Hairline()
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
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
        IconAction(GIcon.Check, "Done", tint = T.accent) {
            EditBus.cancelCellEdit(); EditBus.editing = false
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
    private fun FormatPanel(ext: String, onExportPdf: () -> Unit,
                            onWordCount: () -> Unit) {
        val st = EditBus.states
        // Sheet dialog targets captured at open: name, engine index,
        // visible index. Hidden sheets shift engine vs visible, and
        // the current part must not be re-read at confirm time.
        var renameSheet by remember { mutableStateOf<Triple<String, Int, Int>?>(null) }
        var confirmDeleteSheet by remember { mutableStateOf<Triple<String, Int, Int>?>(null) }
        var confirmDeleteSlide by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().heightIn(max = 264.dp)
            .verticalScroll(rememberScrollState())) {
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
                    ToolBtn("Words", "Word count") { onWordCount() }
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
                            val addr = EditBus.cellAddress
                            val colLetters = addr.takeWhile { it.isLetter() }
                            val rowNum = addr.dropWhile { it.isLetter() }
                                .takeWhile { it.isDigit() }.toIntOrNull() ?: 1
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
                    ToolBtn("1.0", "Line spacing 1") { EditBus.uno(".uno:SpacePara1") }
                    ToolBtn("1.5", "Line spacing 1.5") { EditBus.uno(".uno:SpacePara15") }
                    ToolBtn("2.0", "Line spacing 2") { EditBus.uno(".uno:SpacePara2") }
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
                }
            }
            PanelRow("File") {
                ToolBtn("Export PDF", "Export as PDF") { onExportPdf() }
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

