package com.grimm.gryshelf

// Office engine in :office process: DOCX/XLSX edit, PPTX read-only.
// v0.7.3: WordCraft-style command input (DocInputView/BaseInputConnection)
// replacing the sentinel BasicTextField that withheld Gboard composition.
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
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
        val editable = ext == "docx" || ext == "xlsx"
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
                LaunchedEffect(chromeVisible, chromeTick, EditBus.editing) {
                    if (chromeVisible && !EditBus.editing) {
                        kotlinx.coroutines.delay(1200); chromeVisible = false
                    }
                }
                fun requestClose() {
                    if (EditBus.dirty) confirmClose = true else closeOffice()
                }
                fun doSave(thenClose: Boolean) {
                    // Save must not bypass a pending cell draft: commit it
                    // first; LOK-queue order puts paste+Enter before saveAs.
                    EditBus.commitCellEdit()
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
                            EditBus.markSaved()
                            msg = "Saved"
                            BgLog.log(this@OfficeActivity, "edit", "save ok")
                            if (thenClose) closeOffice()
                        } catch (t: Throwable) {
                            msg = "Save failed: ${t.message}"
                            BgLog.log(this@OfficeActivity, "edit", "save replace failed")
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
                if (confirmClose) {
                    DialogueWindow("Unsaved changes",
                        "Save your edits before closing? The original is kept once as ${file.name}.bak",
                        onDismiss = { confirmClose = false }) {
                        Spacer(Modifier.height(14.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            DialogIconAction(GIcon.Close, "Cancel") { confirmClose = false }
                            Spacer(Modifier.width(10.dp))
                            DialogIconAction(GIcon.Trash, "Discard", tint = T.danger) {
                                confirmClose = false; EditBus.markClean(); closeOffice()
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
    private fun EditToolbar(isSheet: Boolean, onKeyboard: () -> Unit, onSave: () -> Unit,
                            onCopy: () -> Unit, onPaste: () -> Unit) {
        val st = EditBus.states
        Hairline()
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Row(Modifier.weight(1f)
            .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            ToolIcon(GIcon.Keyboard, "Show keyboard") { onKeyboard() }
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

    // Formula bar: the existing reliable cell-entry path, unchanged in
    // mechanics (String draft synced from cell callbacks, commit =
    // EditBus.commitCell paste+Enter). Direct-edit fix adds only the
    // missing edit-mode surface around it: double-tap focuses this field
    // with a visible caret, X/Back/Esc cancels, check/Enter commits.
    // Engine in-cell edit (mouse count 2) stays unused for sheets: it is
    // the laggy path on device.
    @Composable
    private fun FormulaBar() {
        var draft by remember { mutableStateOf("") }
        var editingDraft by remember { mutableStateOf(false) }
        val focusRequester = remember { FocusRequester() }
        val focusManager = LocalFocusManager.current
        // Seed = draft, mirror, and dirty-baseline move together, always.
        fun seed(value: String) {
            draft = value
            EditBus.cellDraftMirror = value
            EditBus.cellSeedMirror = value
            EditBus.cellDraftDirty = false
            editingDraft = false
        }
        fun commit() {
            // No commit until the target cell's address+formula sync is
            // confirmed; an unchanged draft commits as a no-op inside
            // EditBus (no paste+Enter, no dirty flag).
            if (EditBus.cellEditPendingSync) return
            EditBus.commitCellEdit()
            seed(EditBus.cellFormula)
            focusManager.clearFocus()
        }
        fun cancel() {
            EditBus.cancelCellEdit()
            seed(EditBus.cellFormula)
            focusManager.clearFocus()
        }
        // Address sync must never wipe a draft the user is typing, and
        // must not seed at all while a double-tap target is still syncing
        // (its formula may not have arrived yet: stale-seed race).
        LaunchedEffect(EditBus.cellAddress) {
            if (!EditBus.cellEditPendingSync &&
                !(EditBus.cellEditActive && EditBus.cellDraftDirty)) {
                seed(EditBus.cellFormula)
            }
        }
        LaunchedEffect(EditBus.cellFormula) {
            if (!editingDraft && !EditBus.cellEditPendingSync) seed(EditBus.cellFormula)
        }
        // Edit entry: while sync is pending, clear any stale draft and
        // keep the keyboard down; on sync confirmation this re-fires,
        // seeds from the target cell, and takes focus.
        LaunchedEffect(EditBus.cellEditTick) {
            if (EditBus.cellEditTick > 0 && EditBus.cellEditActive) {
                if (EditBus.cellEditPendingSync) {
                    seed("")
                    return@LaunchedEffect
                }
                if (!editingDraft) seed(EditBus.cellFormula)
                repeat(8) {
                    try { focusRequester.requestFocus(); return@LaunchedEffect }
                    catch (_: Throwable) { kotlinx.coroutines.delay(80) }
                }
            }
        }
        LaunchedEffect(EditBus.cellEditCancelTick) {
            if (EditBus.cellEditCancelTick > 0) {
                seed(if (EditBus.cellEditPendingSync) "" else EditBus.cellFormula)
                if (!EditBus.cellEditActive) focusManager.clearFocus()
            }
        }
        LaunchedEffect(EditBus.cellEditCommitTick) {
            if (EditBus.cellEditCommitTick > 0) {
                // Canvas/Save/sheet-switch commit: drop the old draft so
                // the next cell seeds clean, never stale. During a pending
                // double-tap sync the draft stays cleared, not reseeded
                // from the previous cell.
                seed(if (EditBus.cellEditPendingSync) "" else EditBus.cellFormula)
                if (!EditBus.cellEditActive) focusManager.clearFocus()
            }
        }
        Row(Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Txt(EditBus.cellAddress.ifBlank { "Cell" }, 13, T.text, bold = true)
            Txt("fx", 15, Dim)
            BasicTextField(
                value = draft,
                onValueChange = {
                    draft = it; editingDraft = true
                    EditBus.cellDraftMirror = it
                    EditBus.cellDraftDirty = it != EditBus.cellSeedMirror
                    if (!EditBus.cellEditActive) EditBus.beginCellEdit()
                },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .focusRequester(focusRequester)
                    .onFocusChanged { if (it.isFocused && !EditBus.cellEditActive) EditBus.beginCellEdit() }
                    .onPreviewKeyEvent { ev ->
                        if (ev.key == Key.Escape) { cancel(); true } else false
                    }
                    .padding(vertical = 10.dp)
                    .semantics { contentDescription = "Cell value or formula" },
                textStyle = TextStyle(color = T.text, fontSize = Tok.formulaText.sp),
                cursorBrush = SolidColor(T.accent),
                singleLine = true,
                // No typing into a half-synced target cell.
                readOnly = EditBus.cellEditPendingSync,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commit() }),
            )
            if (EditBus.cellEditActive) {
                IconAction(GIcon.Close, "Cancel cell edit", caption = false) { cancel() }
                IconAction(GIcon.Check, "Commit cell", caption = false,
                    tint = T.accent) { commit() }
            } else {
                IconAction(GIcon.Check, "Set", caption = false,
                    tint = if (editingDraft) T.accent else T.text2) { commit() }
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

