package com.grimm.gryshelf

// Office engine in :office process: DOCX/XLSX edit, PPTX read-only.
// v0.7: focus-race crash fix, no monitor UI, quiet background log.
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Process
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
                primary = T.text, onPrimary = T.bg)) {
                var msg by remember { mutableStateOf("") }
                var confirmClose by remember { mutableStateOf(false) }
                var chromeVisible by remember { mutableStateOf(true) }
                var chromeTick by remember { mutableStateOf(0) }
                val keyboard = LocalSoftwareKeyboardController.current
                val imeFocus = remember { FocusRequester() }
                LaunchedEffect(chromeVisible, chromeTick, EditBus.editing) {
                    if (chromeVisible && !EditBus.editing) {
                        kotlinx.coroutines.delay(1200); chromeVisible = false
                    }
                }
                fun requestClose() {
                    if (EditBus.dirty) confirmClose = true else closeOffice()
                }
                fun doSave(thenClose: Boolean) {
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
                            EditBus.dirty = false
                            msg = "Saved"
                            BgLog.log(this@OfficeActivity, "edit", "save ok")
                            if (thenClose) closeOffice()
                        } catch (t: Throwable) {
                            msg = "Save failed: ${t.message}"
                            BgLog.log(this@OfficeActivity, "edit", "save replace failed")
                        }
                    }
                }
                // Focus AFTER composition: the IME field only exists while
                // editing; requesting synchronously in the Edit click threw
                // FocusRequester-not-initialized and killed :office (5/5).
                var imeFocused by remember { mutableStateOf(false) }
                fun requestIme() { runCatching { imeFocus.requestFocus() }; keyboard?.show() }
                LaunchedEffect(EditBus.editing, EditBus.tapTick, EditBus.docReady) {
                    if (EditBus.editing && EditBus.docReady) {
                        // retry: focus request before layout attach throws and
                        // was swallowed in v0.7; keyboard only shows once the
                        // field truly holds focus
                        repeat(12) {
                            if (imeFocused) { keyboard?.show(); return@LaunchedEffect }
                            requestIme()
                            kotlinx.coroutines.delay(150)
                        }
                        if (!imeFocused) BgLog.log(this@OfficeActivity, "edit", "ime focus not granted")
                    }
                }
                LaunchedEffect(Unit) {
                    if (intent.getBooleanExtra("edit", false) && editable) {
                        EditBus.editing = true; chromeVisible = true
                    }
                }
                BackHandler { requestClose() }
                Box(Modifier.fillMaxSize().background(T.bg)) {
                Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    if (chromeVisible || EditBus.editing) Row(
                        Modifier.padding(vertical = 6.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconBtn(GIcon.Back, "Return") { requestClose() }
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
                            IconBtn(GIcon.Rotate, "Undo") { EditBus.uno(".uno:Undo") }
                            Box(Modifier.heightIn(min = 48.dp)
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(Tok.saveRadius))
                                .background(if (EditBus.dirty) T.text else Color(0xFF333338))
                                .clickable { doSave(false) }
                                .semantics { role = Role.Button; contentDescription = "Save document" }
                                .padding(horizontal = Tok.savePadH, vertical = Tok.savePadV),
                                contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Txt(if (EditBus.saving) "Saving..." else "Save", Tok.saveLabel,
                                    if (EditBus.dirty) T.bg else T.text, bold = true)
                            }
                        } else if (editable) Btn("Edit", fill = true) {
                            EditBus.editing = true
                            chromeVisible = true; chromeTick++
                        }
                    }
                    if (EditBus.editing) {
                        EditToolbar(
                            isSheet = ext == "xlsx",
                            onKeyboard = { requestIme() },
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
                            if (chromeVisible || EditBus.editing) Row(Modifier.fillMaxWidth().padding(6.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Btn("Prev") { chromeTick++; nav.goTo(nav.index - 1) }
                                Spacer(Modifier.width(8.dp))
                                Txt("${nav.index + 1} / ${nav.count}" + (nav.sheetName?.let { " · $it" } ?: ""), 12, Dim)
                                Spacer(Modifier.width(8.dp))
                                Btn("Next") { chromeTick++; nav.goTo(nav.index + 1) }
                                Spacer(Modifier.weight(1f))
                                Btn("Zoom ${nav.zoomPercent}%") { chromeTick++; nav.resetZoom() }
                            }
                        })
                    // IME bridge: sentinel-space field; diffs become key events.
                    // Composition commits arrive as text; backspace deletes sentinel.
                    if (EditBus.editing) {
                        // Sentinel-space bridge, composition-safe: while the IME
                        // is composing (autocorrect/Gboard) we keep its value
                        // untouched; only the committed diff becomes key events.
                        // v0.7 reset the String on every change, which killed
                        // composition and lost characters / cursor position.
                        var imeValue by remember {
                            mutableStateOf(TextFieldValue(" ", TextRange(1)))
                        }
                        BasicTextField(
                            value = imeValue,
                            onValueChange = { next ->
                                if (next.composition != null) {
                                    imeValue = next
                                } else {
                                    val text = next.text
                                    when {
                                        text.isEmpty() ->
                                            EditBus.key(EditBus.KEY_BACKSPACE, 8)
                                        text.startsWith(" ") && text.length > 1 ->
                                            EditBus.typeText(text.substring(1))
                                        text != " " -> EditBus.typeText(text)
                                    }
                                    imeValue = TextFieldValue(" ", TextRange(1))
                                }
                            },
                            modifier = Modifier.size(48.dp, 1.dp).focusRequester(imeFocus)
                                .onFocusChanged { imeFocused = it.isFocused }
                                .semantics { contentDescription = "Document text input" },
                            textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp),
                            cursorBrush = SolidColor(Color.Transparent),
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
                    Box(Modifier.fillMaxSize().background(Color(0xCC000000)).clickable { confirmClose = false },
                        contentAlignment = androidx.compose.ui.Alignment.Center) {
                        Column(Modifier.padding(24.dp).background(T.s1, RoundedCornerShape(16.dp))
                            .border(1.dp, T.outline, RoundedCornerShape(16.dp)).padding(20.dp)) {
                            Txt("Unsaved changes", 16, Paper, bold = true)
                            Spacer(Modifier.height(8.dp))
                            Txt("Save your edits before closing? The original is kept once as ${file.name}.bak", 13, T.text2)
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Btn("Save", fill = true) { confirmClose = false; doSave(true) }
                                Btn("Discard") { confirmClose = false; EditBus.dirty = false; closeOffice() }
                                Btn("Cancel") { confirmClose = false }
                            }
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
        Box(Modifier.heightIn(min = 44.dp).widthIn(min = Tok.toolBtn)
            .background(if (active) Color(0xFF333338) else Color.Transparent,
                RoundedCornerShape(Tok.toolBtnRadius))
            .clickable { onClick() }
            .semantics { role = Role.Button; contentDescription = desc; selected = active }
            .padding(horizontal = 9.dp, vertical = 8.dp),
            contentAlignment = androidx.compose.ui.Alignment.Center) {
            androidx.compose.foundation.text.BasicText(label,
                style = TextStyle(color = if (active) T.text else T.text2, fontSize = 13.sp).merge(style))
        }
    }

    @Composable
    private fun EditToolbar(isSheet: Boolean, onKeyboard: () -> Unit, onSave: () -> Unit,
                            onCopy: () -> Unit, onPaste: () -> Unit) {
        val st = EditBus.states
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Tok.toolbarRadius))
            .background(T.s1).border(1.dp, T.outline, RoundedCornerShape(Tok.toolbarRadius))
            .horizontalScroll(rememberScrollState()).padding(Tok.toolbarPad),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            ToolBtn("⌨", "Show keyboard") { onKeyboard() }
            ToolBtn("↩", "Undo") { EditBus.uno(".uno:Undo") }
            ToolBtn("↪", "Redo") { EditBus.uno(".uno:Redo") }
            ToolBtn("B", "Bold", st[".uno:Bold"] == true, TextStyle(fontWeight = FontWeight.Bold)) { EditBus.uno(".uno:Bold") }
            ToolBtn("I", "Italic", st[".uno:Italic"] == true, TextStyle(fontStyle = FontStyle.Italic)) { EditBus.uno(".uno:Italic") }
            ToolBtn("U", "Underline", st[".uno:Underline"] == true,
                TextStyle(textDecoration = TextDecoration.Underline)) { EditBus.uno(".uno:Underline") }
            if (!isSheet) {
                ToolBtn("≡", "Align left", st[".uno:LeftPara"] == true) { EditBus.uno(".uno:LeftPara") }
                ToolBtn("≣", "Align center", st[".uno:CenterPara"] == true) { EditBus.uno(".uno:CenterPara") }
                ToolBtn("☰", "Align right", st[".uno:RightPara"] == true) { EditBus.uno(".uno:RightPara") }
                ToolBtn("•≡", "Bullet list", st[".uno:DefaultBullet"] == true) { EditBus.uno(".uno:DefaultBullet") }
                ToolBtn("1≡", "Numbered list", st[".uno:DefaultNumbering"] == true) { EditBus.uno(".uno:DefaultNumbering") }
            }
            ToolBtn("⧉", "Copy selection") { onCopy() }
            ToolBtn("✂", "Cut selection") { EditBus.uno(".uno:Cut") }
            ToolBtn("▤", "Paste") { onPaste() }
            ToolBtn("⌫", "Backspace") { EditBus.key(EditBus.KEY_BACKSPACE, 8) }
            ToolBtn("⏎", "Enter") { EditBus.key(EditBus.KEY_RETURN, '\n'.code) }
            ToolBtn("Done", "Done editing") { EditBus.editing = false }
        }
    }

    @Composable
    private fun FormulaBar() {
        var draft by remember { mutableStateOf("") }
        var editingDraft by remember { mutableStateOf(false) }
        LaunchedEffect(EditBus.cellAddress) { editingDraft = false; draft = EditBus.cellFormula }
        LaunchedEffect(EditBus.cellFormula) { if (!editingDraft) draft = EditBus.cellFormula }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Tok.formulaRadius))
            .background(T.s1).border(1.dp, T.outline, RoundedCornerShape(Tok.formulaRadius))
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.clip(RoundedCornerShape(Tok.cellRefRadius))
                .background(Color(0xFF333338))
                .padding(horizontal = 11.dp, vertical = 7.dp)) {
                Txt(EditBus.cellAddress.ifBlank { "Cell" }, 12, T.text, bold = true)
            }
            Txt("fx", 15, Dim)
            BasicTextField(
                value = draft,
                onValueChange = { draft = it; editingDraft = true },
                modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                    .padding(vertical = 10.dp)
                    .semantics { contentDescription = "Cell value or formula" },
                textStyle = TextStyle(color = T.text, fontSize = Tok.formulaText.sp),
                cursorBrush = SolidColor(T.text),
                singleLine = true,
            )
            Box(Modifier.size(44.dp).clickable { EditBus.commitCell(draft); editingDraft = false }
                .semantics { role = Role.Button; contentDescription = "Set cell value" },
                contentAlignment = androidx.compose.ui.Alignment.Center) {
                Icon(GIcon.Check, T.text, 18)
            }
        }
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
