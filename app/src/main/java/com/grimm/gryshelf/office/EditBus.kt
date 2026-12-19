package com.grimm.gryshelf.office

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import android.os.Handler
import android.os.Looper
import com.grimm.gryshelf.BgLog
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
        mainHandler.removeCallbacks(pendingRunnable); pendingReason = null
        editing = false; dirty = false; saving = false; status = ""
        states = emptyMap(); cellFormula = ""; cellAddress = ""
        cursorRect = null; cellRect = null; selectionRects = emptyList()
        cursorVisible = false; docReady = false; document = null; format = null
        invalidateTick = 0; tapTick = 0; lastInvalidate = null
    }

    // ---- local repaint forcing (v0.7.2 repaint fix) ----
    // CALLBACK_INVALIDATE_TILES alone is not trusted: device symptom was
    // selection highlight + keyboard suggestions with no visible text edit.
    // Every edit batch forces invalidateTick++ locally after the LOK-thread
    // command completes, debounced 65ms while typing (max-wait 300ms so a
    // continuous burst still repaints), immediate on commit/Enter/save.
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingReason: String? = null
    private var pendingSince = 0L
    private val pendingRunnable = Runnable {
        val reason = pendingReason ?: "debounced"
        pendingReason = null
        invalidateTick++
        BgLog.log("repaint", "force tick=$invalidateTick reason=$reason")
    }

    fun forceInvalidate(reason: String, immediate: Boolean = false) {
        mainHandler.post {
            if (immediate) {
                mainHandler.removeCallbacks(pendingRunnable)
                pendingReason = null
                invalidateTick++
                BgLog.log("repaint", "force tick=$invalidateTick reason=$reason immediate")
            } else {
                val now = System.currentTimeMillis()
                if (pendingReason == null) pendingSince = now
                pendingReason = reason
                mainHandler.removeCallbacks(pendingRunnable)
                // debounce 65ms, but never starve past 300ms of continuous typing
                val wait = if (now - pendingSince >= 300) 0L else 65L
                mainHandler.postDelayed(pendingRunnable, wait)
            }
        }
    }

    internal fun onCallback(signal: Int, payload: String?) {
        val p = payload.orEmpty()
        // Instrument every callback (spec 2026-12-19): one device run must
        // distinguish callback-not-delivered vs paint-blocked vs model-not-
        // edited. No document content: CELL_FORMULA payload is content, so
        // log its length only; other payloads are rects/state names.
        // Payload head only for rect/state/address signals; formula, error,
        // hyperlink and unknown payloads may carry content or paths.
        if (signal !in HEAD_SAFE_SIGNALS) {
            BgLog.log("callback", "signal=$signal len=${p.length} tick=$invalidateTick")
        } else {
            BgLog.log("callback", "signal=$signal tick=$invalidateTick payload=${p.take(80).replace('\n', ' ')}")
        }
        when (signal) {
            Document.CALLBACK_INVALIDATE_TILES -> {
                lastInvalidate = parseRect(p)
                invalidateTick++
            }
            Document.CALLBACK_INVALIDATE_VISIBLE_CURSOR,
            Document.CALLBACK_INVALIDATE_VIEW_CURSOR -> {
                // A fresh caret rect is proof of a caret: visible, blink
                // phase reset by the rect change in OfficePreview.
                parseRect(p)?.let { cursorRect = it; cursorVisible = true }
            }
            Document.CALLBACK_CURSOR_VISIBLE,
            Document.CALLBACK_VIEW_CURSOR_VISIBLE -> {
                // Advisory only, never a latch: v0.7.2 let a "false" here
                // hide the caret permanently even though rect callbacks
                // kept arriving (signal-latch bug). A known rect while
                // editing wins; the local blink owns visibility.
                if (p.trim() == "true") cursorVisible = true
                else if (cursorRect == null) cursorVisible = false
            }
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
        val mutating = command !in READ_ONLY_UNO
        OfficeRenderer.post {
            try { doc.uno(command, args) } finally {
                BgLog.log("edit", "uno $command done")
                if (mutating) forceInvalidate("uno:$command")
            }
        }
        if (mutating) dirty = true
    }
    // WordCraft-style insert (v0.7.3): committed IME text goes straight
    // into the document at the engine caret via pasteText (document-
    // targeted, replaces selection). Workbook keeps per-char key events:
    // pasting into a Calc cell replaces the cell, so successive committed
    // words would overwrite each other instead of appending in cell edit.
    // Control chars inside committed text become control keys, charCode 0.
    fun insertText(text: String) {
        val doc = document ?: run { status = "Still opening document..."; return }
        if (text.isEmpty()) return
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val workbook = format == OfficeFormat.WORKBOOK
        OfficeRenderer.post {
            try {
                val segment = StringBuilder()
                fun flushSegment() {
                    if (segment.isEmpty()) return
                    val seg = segment.toString(); segment.setLength(0)
                    if (workbook) for (ch in seg) doc.keyChar(ch) else doc.pasteText(seg)
                }
                for (ch in normalized) {
                    when (ch) {
                        '\n' -> { flushSegment(); doc.key(KEY_RETURN, 0) }
                        '\t' -> { flushSegment(); doc.key(KEY_TAB, 0) }
                        else -> segment.append(ch)
                    }
                }
                flushSegment()
            } finally {
                BgLog.log("edit", "insertText len=${normalized.length} done")
                forceInvalidate("insertText", immediate = normalized.contains('\n'))
            }
        }
        dirty = true
    }
    fun deleteBackward(count: Int) = deleteRun(KEY_BACKSPACE, count)
    fun deleteForward(count: Int) = deleteRun(KEY_DELETE, count)
    private fun deleteRun(keyCode: Int, count: Int) {
        val doc = document ?: run { status = "Still opening document..."; return }
        val n = count.coerceIn(1, 4096)
        OfficeRenderer.post {
            try { repeat(n) { doc.key(keyCode, 0) } } finally {
                BgLog.log("edit", "delete key=$keyCode count=$n done")
                forceInvalidate("delete:$keyCode")
            }
        }
        dirty = true
    }
    fun key(keyCode: Int, charCode: Int = 0) {
        val doc = document ?: run { status = "Still opening document..."; return }
        val isEnter = keyCode == KEY_RETURN
        OfficeRenderer.post {
            try {
                doc.key(keyCode, charCode)
                if (isEnter && format == OfficeFormat.WORKBOOK) refreshCellFormulaFallback(doc)
            } finally {
                BgLog.log("edit", "key code=$keyCode char=$charCode done")
                forceInvalidate("key:$keyCode", immediate = isEnter)
            }
        }
        dirty = true
    }
    fun pasteClipboard(text: String) {
        val doc = document ?: run { status = "Still opening document..."; return }
        OfficeRenderer.post {
            try { doc.pasteText(text) } finally {
                BgLog.log("edit", "paste len=${text.length} done")
                forceInvalidate("paste")
            }
        }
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
            try {
                doc.pasteText(text)
                doc.key(KEY_RETURN, 0)
                refreshCellFormulaFallback(doc)
            } finally {
                BgLog.log("edit", "commitCell len=${text.length} done")
                forceInvalidate("commitCell", immediate = true)
            }
        }
        dirty = true
    }

    // XLSX formula-bar local fallback (LOK thread): if CALLBACK_CELL_FORMULA
    // never arrives, read the now-selected cell text directly so the bar does
    // not keep showing the previous cell. A later real callback overwrites
    // this with the true formula. Content itself is never logged.
    private fun refreshCellFormulaFallback(doc: OfficeDocument) {
        val text = runCatching { doc.selectedText() }.getOrDefault("")
            .trimEnd('\n', '\r', '\t')
        mainHandler.post {
            cellFormula = text
            BgLog.log("edit", "cellFormula fallback len=${text.length} addr=$cellAddress")
        }
    }
    fun saveTo(temp: java.io.File, formatExt: String, onDone: (Boolean, String) -> Unit) {
        val doc = document ?: run { onDone(false, "Document not ready"); return }
        saving = true
        OfficeRenderer.post {
            var saveErr = ""
            val ok = try { doc.saveAs(temp, formatExt); temp.isFile && temp.length() > 0 }
                catch (t: Throwable) { saveErr = "${t.javaClass.simpleName}: ${t.message}"; false }
            BgLog.log("edit", "saveTo ok=$ok")
            forceInvalidate("save", immediate = true)
            mainHandler.post {
                saving = false
                onDone(ok, if (ok) "" else "Save failed in engine" + if (saveErr.isBlank()) "" else " ($saveErr)")
            }
        }
    }

    private val READ_ONLY_UNO = setOf(".uno:Copy")
    private val HEAD_SAFE_SIGNALS = setOf(0, 1, 2, 3, 4, 5, 8, 13, 14, 17, 24, 25, 26, 28, 33, 34)
    const val KEY_RETURN = 1280
    const val KEY_ESCAPE = 1281
    const val KEY_TAB = 1282
    const val KEY_BACKSPACE = 1283
    const val KEY_DELETE = 1293
}
