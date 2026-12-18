package com.grimm.gryshelf

// LibreOffice primary (v0.5) + editing (v0.6): DOCX/XLSX edit in :office
// process via restored LibreOfficeKit JNI surface; PPTX read-only.
// Monitor overlay + log kept. Fallback WebView reader stays in main process.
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
import androidx.compose.ui.focus.FocusRequester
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
        EditBus.reset()
        SpikeMonitor.log(this, "office", "open $title size=${file.length()} ext=$ext editable=$editable")
        SpikeMonitor.sample(this, "office-open")
        SpikeMonitor.startWatch(this)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            SpikeMonitor.log(applicationContext, "CRASH", "${e.javaClass.name}: ${e.message}")
            SpikeMonitor.stopWatch()
            prevHandler?.uncaughtException(t, e) ?: Process.killProcess(Process.myPid())
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = T.bg, surface = T.s1, onSurface = T.text,
                primary = T.text, onPrimary = T.bg)) {
                var showLog by remember { mutableStateOf(false) }
                var logText by remember { mutableStateOf("") }
                var msg by remember { mutableStateOf("") }
                var confirmClose by remember { mutableStateOf(false) }
                var chromeVisible by remember { mutableStateOf(true) }
                var chromeTick by remember { mutableStateOf(0) }
                val keyboard = LocalSoftwareKeyboardController.current
                val imeFocus = remember { FocusRequester() }
                LaunchedEffect(chromeVisible, chromeTick, showLog, EditBus.editing) {
                    if (chromeVisible && !showLog && !EditBus.editing) {
                        kotlinx.coroutines.delay(1200); chromeVisible = false
                    }
                }
                fun requestClose() {
                    if (EditBus.dirty) confirmClose = true else closeOffice()
                }
                fun doSave(thenClose: Boolean) {
                    val temp = File(cacheDir, "edit-save.$ext")
                    EditBus.saveTo(temp, ext) { ok, err ->
                        if (!ok) { msg = err; SpikeMonitor.log(this@OfficeActivity, "edit", "save failed $err"); return@saveTo }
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
                            SpikeMonitor.log(this@OfficeActivity, "edit", "saved ${file.length()} bytes bak=${bak.exists()}")
                            SpikeMonitor.sample(this@OfficeActivity, "edit-save")
                            if (thenClose) closeOffice()
                        } catch (t: Throwable) {
                            msg = "Save failed: ${t.message}"
                            SpikeMonitor.log(this@OfficeActivity, "edit", "replace failed ${t.message}")
                        }
                    }
                }
                LaunchedEffect(EditBus.tapTick) {
                    if (EditBus.editing && EditBus.tapTick > 0) { imeFocus.requestFocus(); keyboard?.show() }
                }
                BackHandler { requestClose() }
                Box(Modifier.fillMaxSize().background(T.bg)) {
                Column(Modifier.fillMaxSize().padding(8.dp)) {
                    if (chromeVisible || EditBus.editing) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconBtn(GIcon.Back, "Back") { requestClose() }
                        Column(Modifier.weight(1f)) {
                            Txt(title + if (EditBus.dirty) " •" else "", 14, Paper, bold = true, maxLines = 1)
                            Txt(when {
                                EditBus.editing -> "Editing · tap text or cell, type to change"
                                editable -> "LibreOffice · tap Edit to change this file"
                                else -> "LibreOffice · read-only"
                            }, 10, Dim)
                        }
                        if (editable) Btn(if (EditBus.editing) "Done" else "Edit", fill = EditBus.editing) {
                            EditBus.editing = !EditBus.editing
                            chromeVisible = true; chromeTick++
                            if (EditBus.editing) { imeFocus.requestFocus(); keyboard?.show() }
                            else keyboard?.hide()
                        }
                        Spacer(Modifier.width(8.dp))
                        Btn(if (showLog) "Hide log" else "Monitor") {
                            showLog = !showLog; chromeTick++
                            if (showLog) logText = SpikeMonitor.read(this@OfficeActivity)
                        }
                    }
                    if (EditBus.editing) {
                        EditToolbar(
                            isSheet = ext == "xlsx",
                            onKeyboard = { imeFocus.requestFocus(); keyboard?.show() },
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
                    if (showLog) {
                        Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState())
                            .background(T.s1).padding(8.dp)) {
                            Txt(logText.ifBlank { "(empty)" }, 10, T.text2)
                        }
                        Row {
                            Btn("Refresh") { logText = SpikeMonitor.read(this@OfficeActivity) }
                            Spacer(Modifier.width(8.dp))
                            Btn("Export to Downloads") {
                                val where = SpikeMonitor.exportToDownloads(this@OfficeActivity)
                                msg = if (where != null) "Saved to $where" else "Export failed, see log"
                                logText = SpikeMonitor.read(this@OfficeActivity)
                            }
                            Spacer(Modifier.width(8.dp))
                            Btn("Share log") {
                                val intent = SpikeMonitor.shareIntent(this@OfficeActivity)
                                if (intent != null) startActivity(
                                    android.content.Intent.createChooser(intent, "Share monitor log"))
                                else msg = "Share failed, see log"
                            }
                            Spacer(Modifier.width(8.dp))
                            Btn("Clear") { SpikeMonitor.clear(this@OfficeActivity); logText = "" }
                        }
                    }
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
                                SpikeMonitor.log(this@OfficeActivity, "office",
                                    "pos=$pos sheet=${nav.sheetName} zoom=${nav.zoomPercent}% openMs=${System.currentTimeMillis() - startedAt}")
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
                        var imeValue by remember { mutableStateOf(" ") }
                        BasicTextField(
                            value = imeValue,
                            onValueChange = { next ->
                                when {
                                    next.length > 1 -> EditBus.typeText(next.substring(1))
                                    next.isEmpty() -> EditBus.key(EditBus.KEY_BACKSPACE, 8)
                                }
                                imeValue = " "
                            },
                            modifier = Modifier.size(1.dp).focusRequester(imeFocus)
                                .semantics { contentDescription = "Document text input" },
                            textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp),
                            cursorBrush = SolidColor(Color.Transparent),
                        )
                    }
                    }
                }
                if (!chromeVisible && !EditBus.editing) Box(Modifier.align(androidx.compose.ui.Alignment.TopCenter)
                    .width(72.dp).height(24.dp)
                    .clickable { chromeVisible = true; chromeTick++ },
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
        Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
            .background(if (active) T.accentDim else T.s2, RoundedCornerShape(10.dp))
            .border(1.dp, if (active) T.accent else T.outline, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .semantics { role = Role.Button; contentDescription = desc; selected = active }
            .padding(horizontal = 10.dp, vertical = 12.dp),
            contentAlignment = androidx.compose.ui.Alignment.Center) {
            androidx.compose.foundation.text.BasicText(label,
                style = TextStyle(color = T.text, fontSize = 14.sp).merge(style))
        }
    }

    @Composable
    private fun EditToolbar(isSheet: Boolean, onKeyboard: () -> Unit, onSave: () -> Unit,
                            onCopy: () -> Unit, onPaste: () -> Unit) {
        val st = EditBus.states
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            ToolBtn("Save", "Save document") { onSave() }
            ToolBtn("⌨", "Show keyboard") { onKeyboard() }
            ToolBtn("Undo", "Undo") { EditBus.uno(".uno:Undo") }
            ToolBtn("Redo", "Redo") { EditBus.uno(".uno:Redo") }
            ToolBtn("B", "Bold", st[".uno:Bold"] == true, TextStyle(fontWeight = FontWeight.Bold)) { EditBus.uno(".uno:Bold") }
            ToolBtn("I", "Italic", st[".uno:Italic"] == true, TextStyle(fontStyle = FontStyle.Italic)) { EditBus.uno(".uno:Italic") }
            ToolBtn("U", "Underline", st[".uno:Underline"] == true,
                TextStyle(textDecoration = TextDecoration.Underline)) { EditBus.uno(".uno:Underline") }
            if (!isSheet) {
                ToolBtn("Left", "Align left", st[".uno:LeftPara"] == true) { EditBus.uno(".uno:LeftPara") }
                ToolBtn("Center", "Align center", st[".uno:CenterPara"] == true) { EditBus.uno(".uno:CenterPara") }
                ToolBtn("Right", "Align right", st[".uno:RightPara"] == true) { EditBus.uno(".uno:RightPara") }
                ToolBtn("• List", "Bullet list", st[".uno:DefaultBullet"] == true) { EditBus.uno(".uno:DefaultBullet") }
                ToolBtn("1. List", "Numbered list", st[".uno:DefaultNumbering"] == true) { EditBus.uno(".uno:DefaultNumbering") }
            }
            ToolBtn("Copy", "Copy selection") { onCopy() }
            ToolBtn("Cut", "Cut selection") { EditBus.uno(".uno:Cut") }
            ToolBtn("Paste", "Paste") { onPaste() }
            ToolBtn("⌫", "Backspace") { EditBus.key(EditBus.KEY_BACKSPACE, 8) }
            ToolBtn("Enter", "Enter") { EditBus.key(EditBus.KEY_RETURN, '\n'.code) }
        }
    }

    @Composable
    private fun FormulaBar() {
        var draft by remember { mutableStateOf("") }
        var editingDraft by remember { mutableStateOf(false) }
        LaunchedEffect(EditBus.cellAddress) { editingDraft = false; draft = EditBus.cellFormula }
        LaunchedEffect(EditBus.cellFormula) { if (!editingDraft) draft = EditBus.cellFormula }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(EditBus.cellAddress.ifBlank { "Cell" }, 13, T.accent, bold = true)
            BasicTextField(
                value = draft,
                onValueChange = { draft = it; editingDraft = true },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .background(T.s2, RoundedCornerShape(10.dp))
                    .border(1.dp, T.outline, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 14.dp)
                    .semantics { contentDescription = "Cell value or formula" },
                textStyle = TextStyle(color = T.text, fontSize = 14.sp),
                cursorBrush = SolidColor(T.accent),
                singleLine = true,
            )
            Btn("Set", fill = true) { EditBus.commitCell(draft); editingDraft = false }
        }
    }

    private fun closeOffice() {
        SpikeMonitor.stopWatch()
        SpikeMonitor.sample(this, "office-close")
        SpikeMonitor.log(this, "office", "close, killing :office process pid=${Process.myPid()}")
        setResult(Activity.RESULT_OK)
        finish()
        Thread { Thread.sleep(150); Process.killProcess(Process.myPid()) }.start()
    }
    override fun onDestroy() {
        SpikeMonitor.stopWatch()
        super.onDestroy()
    }
}
