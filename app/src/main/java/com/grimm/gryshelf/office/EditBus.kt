package com.grimm.gryshelf.office

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.libreoffice.kit.Document

// Shared editing state between OfficeActivity chrome (toolbar/IME/save) and
// the forked OfficePreview surface (document handle, callbacks, overlays).
// All Document calls are serialized on OfficeRenderer's single LOK thread.
object EditBus {
    var editing by mutableStateOf(false)
    var dirty by mutableStateOf(false)
    var saving by mutableStateOf(false)
    var status by mutableStateOf("")
    // toolbar state from CALLBACK_STATE_CHANGED (.uno:Bold=true etc)
    var states by mutableStateOf<Map<String, Boolean>>(emptyMap())
    var cellFormula by mutableStateOf("")
    var cellAddress by mutableStateOf("")
    var invalidateTick by mutableIntStateOf(0)
    var tapTick by mutableIntStateOf(0)
    var lastInvalidate: IntRect? = null // twips, document coords; null = all
    var cursorRect by mutableStateOf<IntRect?>(null) // twips, document coords
    var cursorVisible by mutableStateOf(false)
    var cellRect by mutableStateOf<IntRect?>(null)
    var selectionRects by mutableStateOf<List<IntRect>>(emptyList())
    var docReady by mutableStateOf(false)
    var format: OfficeFormat? = null

    internal var document: OfficeDocument? = null
    internal var layoutToDoc: ((Offset) -> IntOffset?)? = null
    internal var docToLayout: ((IntRect) -> IntRect?)? = null

    fun reset() {
        editing = false; dirty = false; saving = false; status = ""
        states = emptyMap(); cellFormula = ""; cellAddress = ""
        cursorRect = null; cellRect = null; selectionRects = emptyList()
        cursorVisible = false; docReady = false; document = null; format = null
    }

    internal fun onCallback(signal: Int, payload: String?) {
        val p = payload.orEmpty()
        when (signal) {
            Document.CALLBACK_INVALIDATE_TILES -> {
                lastInvalidate = parseRect(p)
                invalidateTick++
            }
            Document.CALLBACK_INVALIDATE_VISIBLE_CURSOR -> {
                cursorRect = parseRect(p); cursorVisible = cursorRect != null
            }
            Document.CALLBACK_CURSOR_VISIBLE -> cursorVisible = p.trim() == "true"
            Document.CALLBACK_TEXT_SELECTION -> selectionRects = parseRects(p)
            Document.CALLBACK_CELL_CURSOR -> cellRect = parseRect(p)
            Document.CALLBACK_CELL_FORMULA -> cellFormula = p
            Document.CALLBACK_CELL_ADDRESS -> cellAddress = p.trim()
            Document.CALLBACK_STATE_CHANGED -> {
                // payload: ".uno:Bold=true" (may carry JSON-ish extras; take head)
                val eq = p.indexOf('=')
                if (eq > 0) {
                    val name = p.substring(0, eq).trim()
                    val value = p.substring(eq + 1).trim().trim('"')
                    if (name == ".uno:ModifiedStatus") dirty = value == "true"
                    else states = states + (name to (value == "true"))
                }
            }
            Document.CALLBACK_ERROR -> status = "Engine error: ${p.take(120)}"
            Document.CALLBACK_DOCUMENT_SIZE_CHANGED -> { lastInvalidate = null; invalidateTick++ }
        }
    }

    // LOK rect payloads: "x, y, width, height" (twips); some carry a part
    // prefix or extra fields, so accept >=4 leading ints.
    private fun parseRect(p: String): IntRect? {
        val nums = p.split(',', ';', ' ').mapNotNull { it.trim().toIntOrNull() }
        if (nums.size < 4) return null
        val (x, y, w, h) = nums
        if (w < 0 || h < 0) return null
        return IntRect(IntOffset(x, y), IntSize(w, h))
    }
    private fun parseRects(p: String): List<IntRect> =
        p.split(';').mapNotNull { parseRect(it) }.take(200)

    // ---- commands (all hop to LOK thread) ----
    fun uno(command: String, args: String? = null) {
        val doc = document ?: run { status = "Still opening document..."; return }
        OfficeRenderer.post { doc.uno(command, args) }
        if (command !in READ_ONLY_UNO) dirty = true
    }
    fun typeText(text: String) {
        val doc = document ?: run { status = "Still opening document..."; return }
        if (text.isEmpty()) return
        OfficeRenderer.post {
            if (text.length > 24) doc.pasteText(text)
            else for (ch in text) doc.keyChar(ch)
        }
        dirty = true
    }
    fun key(keyCode: Int, charCode: Int = 0) {
        val doc = document ?: run { status = "Still opening document..."; return }
        OfficeRenderer.post { doc.key(keyCode, charCode) }
        dirty = true
    }
    fun pasteClipboard(text: String) {
        val doc = document ?: run { status = "Still opening document..."; return }
        OfficeRenderer.post { doc.pasteText(text) }
        dirty = true
    }
    fun copySelection(onResult: (String) -> Unit) {
        val doc = document ?: return
        OfficeRenderer.post { val s = doc.selectedText(); android.os.Handler(android.os.Looper.getMainLooper()).post { onResult(s) } }
    }
    // XLSX formula bar commit: paste into selected cell, then Enter.
    fun commitCell(text: String) {
        val doc = document ?: run { status = "Still opening document..."; return }
        OfficeRenderer.post {
            doc.pasteText(text)
            doc.key(KEY_RETURN, '\n'.code)
        }
        dirty = true
    }
    fun saveTo(temp: java.io.File, formatExt: String, onDone: (Boolean, String) -> Unit) {
        val doc = document ?: run { onDone(false, "Document not ready"); return }
        saving = true
        OfficeRenderer.post {
            var saveErr = ""
            val ok = try { doc.saveAs(temp, formatExt); temp.isFile && temp.length() > 0 }
                catch (t: Throwable) { saveErr = "${t.javaClass.simpleName}: ${t.message}"; false }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                saving = false
                onDone(ok, if (ok) "" else "Save failed in engine" + if (saveErr.isBlank()) "" else " ($saveErr)")
            }
        }
    }

    private val READ_ONLY_UNO = setOf(".uno:Copy")
    const val KEY_RETURN = 1280
    const val KEY_ESCAPE = 1281
    const val KEY_TAB = 1282
    const val KEY_BACKSPACE = 1283
    const val KEY_DELETE = 1293
}
