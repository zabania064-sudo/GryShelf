package com.grimm.gryshelf.office

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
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
    // Undo-to-saved must clear the dirty star: ModifiedStatus callback does
    // not fire reliably on Undo, so track edit depth vs saved depth.
    private var editDepth = 0
    private var savedDepth = 0
    private var redoDepth = 0
    fun markDirty() { editDepth++; redoDepth = 0; refreshDirty() }
    fun markSaved() { savedDepth = editDepth; refreshDirty() }
    fun currentDepth(): Int = editDepth
    // Only the depth captured at save start is saved; edits made during
    // an async write-back stay dirty instead of being silently cleared.
    fun markSavedDepth(depth: Int) { savedDepth = depth; refreshDirty() }
    fun markClean() { editDepth = 0; savedDepth = 0; redoDepth = 0; dirty = false }
    // Queued package ops / owed write-back: dirty without touching
    // edit depth (markDirty phantom edit corrupted undo ledger).
    var unsavedOps by mutableStateOf(false)
    fun refreshDirty() { dirty = editDepth != savedDepth || unsavedOps }
    var structuralTick by mutableIntStateOf(0)
    var saving by mutableStateOf(false)
    // Package-op transaction (save -> OOXML edit -> reload): all engine
    // input is blocked so edits cannot land in the document being
    // destroyed by the reload.
    var packageBusy by mutableStateOf(false)
    var status by mutableStateOf("")
    var composingText by mutableStateOf("")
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
    // Current part (sheet/slide) mirrored from OfficePreview so the
    // format panel can run sheet/slide ops against the right index.
    // partsRefreshTick asks OfficePreview to re-read engine parts after
    // a structural op (add/rename/remove sheet, add/duplicate/delete
    // slide); requestedPart is where to land after the refresh.
    var partIndex by mutableIntStateOf(0)
    var partCount by mutableIntStateOf(0)
    var partNames by mutableStateOf<List<String>>(emptyList())
    // Engine (native) indices parallel to the visible parts above.
    // Hidden workbook sheets are filtered out of parts/partNames, so a
    // visible index is NOT an engine index when a hidden sheet sits
    // before it: sheet rename/remove/insert must use these, never
    // partIndex/partCount, or they act on the wrong sheet.
    var partNativeIndices by mutableStateOf<List<Int>>(emptyList())
    var enginePartCount by mutableIntStateOf(0)
    // Every sheet name including hidden ones, for name-collision checks.
    var allPartNames by mutableStateOf<List<String>>(emptyList())
    var partsRefreshTick by mutableIntStateOf(0)
    var requestedPart: Int = -1
    // Medium pack: PPTX notes view (LOK PART_MODE_NOTES) and present
    // mode slide advance. OfficePreview applies both; presentDelta is
    // consumed there so navigation stays in one place.
    var notesMode by mutableStateOf(false)
    // Word page-layout refresh tick: page frames are re-read after
    // reflow so page count/positions never go stale while editing.
    var layoutTick by mutableIntStateOf(0)
    // Calc range selection: panel arms it, next two taps anchor and
    // extend the engine selection (merge/sort/copy need a real range;
    // a single tapped cell made Merge a silent no-op).
    var rangeSelectArmed by mutableStateOf(false)
    var rangeAnchorSet by mutableStateOf(false)
    var presentTick by mutableIntStateOf(0)
    var presentDelta: Int = 0
    fun presentAdvance(delta: Int) { presentDelta = (presentDelta + delta).coerceIn(-2, 2); presentTick++ }
    // Freeze panes (v0.9.2): LOK tile paint ignores engine freeze, so
    // the client renders frozen strips itself. Keyed by ENGINE part
    // index -> (rows, cols). initialFreeze comes from the file's own
    // <pane> element; freezeByPart is the user's in-session override
    // (0,0 = explicitly unfrozen, beats the file).
    var freezeByPart by mutableStateOf<Map<Int, Pair<Int, Int>>>(emptyMap())
    var initialFreeze: Map<Int, Pair<Int, Int>> = emptyMap()
    fun freezeFor(nativePart: Int): Pair<Int, Int> =
        freezeByPart[nativePart] ?: initialFreeze[nativePart] ?: (0 to 0)
    fun clearFreeze() { freezeByPart = emptyMap(); initialFreeze = emptyMap() }
    fun setFreeze(nativePart: Int, rows: Int, cols: Int) {
        freezeByPart = freezeByPart + (nativePart to (rows.coerceIn(0, 100) to cols.coerceIn(0, 100)))
        forceInvalidate("freeze", immediate = true)
    }
    // Phase A sheet cell-edit mode (v0.9.0): double-tap opens the surface
    // editor instead of engine in-cell edit, which was the laggy path on
    // device. v0.9.1: the editor is an in-cell overlay (OfficePreview)
    // over the active cell showing the live draft; the formula bar is a
    // mirror of the same draft. Single source of truth is one shared
    // TextFieldValue (text + selection) here in EditBus: editing either
    // surface updates both, no second draft String to diverge. Ticks let
    // the canvas/activity signal entry, commit, and cancel. The plain
    // mirrors below stay in lockstep with cellDraftValue (updated only
    // in seedCellDraft/updateCellDraft) so a canvas tap can commit
    // synchronously, in LOK-queue order, before it selects the next cell.
    var cellEditActive by mutableStateOf(false)
    var cellEditTick by mutableIntStateOf(0)
    fun refocusCellEdit() { if (cellEditActive) cellEditTick++ }
    var cellEditCancelTick by mutableIntStateOf(0)
    var cellEditCommitTick by mutableIntStateOf(0)
    var cellEditEndTick by mutableIntStateOf(0)
    var cellDraftValue by mutableStateOf(TextFieldValue(""))
    // Entry source for focus: double-tap / keyboard button focus the
    // in-cell overlay; a direct formula-bar tap keeps focus there (the
    // overlay still shows and mirrors). Set only when an edit begins,
    // so tapping the other surface mid-edit never fights for focus.
    var cellEditFocusOverlay by mutableStateOf(false)
    var cellDraftMirror: String = ""
    // Seed the draft started from + whether the user actually changed it.
    // An unchanged draft must never commit (paste+Enter would move the
    // selection and mark the document dirty for a no-op tap-away).
    var cellSeedMirror: String = ""
    var cellDraftDirty: Boolean = false

    // Seed = draft, mirrors, and dirty-baseline move together, always.
    // Caret lands at END (Excel double-tap behavior): typing appends,
    // Backspace deletes the last character. A plain-String field seeded
    // the caret at 0, which read as "won't delete or overwrite" (the
    // v0.9.0 phone verdict this fixes).
    fun seedCellDraft(value: String) {
        cellDraftValue = TextFieldValue(value, TextRange(value.length))
        cellDraftMirror = value
        cellSeedMirror = value
        cellDraftDirty = false
    }

    // Every keystroke/selection change from either surface lands here.
    // Typing while no edit is open (formula-bar entry) begins one,
    // preserving the already-typed value; the seed baseline stays the
    // cell formula the draft started from. No typing into a half-synced
    // double-tap target: pending-sync drops updates entirely.
    fun updateCellDraft(value: TextFieldValue, viaFormula: Boolean = false) {
        if (cellEditPendingSync) return
        if (!cellEditActive) {
            cellEditActive = true
            cellEditFocusOverlay = !viaFormula
            cellEditTick++
        }
        cellDraftValue = value
        cellDraftMirror = value.text
        cellDraftDirty = value.text != cellSeedMirror
    }
    // Double-tap on a new cell posts the selecting mouse event, then the
    // target address/formula arrive via callbacks. Until both have synced
    // (seq advanced past the snapshot taken at begin), the draft must not
    // seed from the previous cell and must not commit. A timeout covers
    // double-tap on the already-selected cell, where the engine may send
    // no fresh callbacks at all.
    var cellEditPendingSync by mutableStateOf(false)
    private var addressCallbackSeq = 0
    private var formulaCallbackSeq = 0
    private var pendingAddressSeq = 0
    private var pendingFormulaSeq = 0
    private var pendingSyncRunnable: Runnable? = null

    internal var document: OfficeDocument? = null
    internal var layoutToDoc: ((Offset) -> IntOffset?)? = null
    internal var docToLayout: ((IntRect) -> IntRect?)? = null

    // Package-op reload: drop the handle to the document about to be
    // destroyed BEFORE the preview recomposes, so no queued command,
    // callback, or save can touch a freed native document.
    fun detachDocument() {
        docReady = false; document = null; format = null
        cellEditActive = false; cellEditPendingSync = false
        cursorRect = null; cellRect = null; selectionRects = emptyList()
    }
    fun reset() {
        mainHandler.removeCallbacks(pendingRunnable); pendingReason = null
        pendingSince = 0L
        mainHandler.removeCallbacks(coalesceRunnable); coalescePending = false
        lastTickAt = 0L
        pendingSyncRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSyncRunnable = null
        editing = false; unsavedOps = false; structuralTick = 0; markClean(); saving = false; packageBusy = false; status = ""; composingText = ""
        states = emptyMap(); cellFormula = ""; cellAddress = ""
        cursorRect = null; cellRect = null; selectionRects = emptyList()
        cursorVisible = false; docReady = false; document = null; format = null
        partIndex = 0; partCount = 0; partNames = emptyList()
        partNativeIndices = emptyList(); enginePartCount = 0; allPartNames = emptyList()
        partsRefreshTick = 0; requestedPart = -1
        notesMode = false; presentTick = 0; presentDelta = 0
        layoutTick = 0; rangeSelectArmed = false; rangeAnchorSet = false
        freezeByPart = emptyMap(); initialFreeze = emptyMap()
        invalidateTick = 0; tapTick = 0; lastInvalidate = null
        cellEditActive = false; cellEditTick = 0
        cellEditCancelTick = 0; cellEditCommitTick = 0; cellEditEndTick = 0
        cellEditFocusOverlay = false
        seedCellDraft("")
        cellEditPendingSync = false
        addressCallbackSeq = 0; formulaCallbackSeq = 0
        pendingAddressSeq = 0; pendingFormulaSeq = 0
    }

    fun beginCellEdit(awaitingSync: Boolean = false, viaFormula: Boolean = false) {
        // Never reseed over a live draft: every real entry path begins
        // from inactive (double-tap commits any prior draft first).
        if (cellEditActive) return
        cellEditActive = true
        cellEditFocusOverlay = !viaFormula
        cellEditPendingSync = awaitingSync
        pendingSyncRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSyncRunnable = null
        if (awaitingSync) {
            // Clear any stale draft; the overlay shows a loading rect
            // and the keyboard stays down until sync confirms, so no
            // typing can land in the previous cell's seed.
            seedCellDraft("")
            pendingAddressSeq = addressCallbackSeq
            pendingFormulaSeq = formulaCallbackSeq
            val timeout = Runnable { confirmCellEditSync("timeout") }
            pendingSyncRunnable = timeout
            mainHandler.postDelayed(timeout, 600)
        } else {
            seedCellDraft(cellFormula)
        }
        cellEditTick++
        BgLog.log("edit", "beginCellEdit addr=$cellAddress awaitingSync=$awaitingSync viaFormula=$viaFormula")
    }
    private fun maybeConfirmCellEditSync() {
        if (cellEditPendingSync &&
            addressCallbackSeq > pendingAddressSeq &&
            formulaCallbackSeq > pendingFormulaSeq) {
            confirmCellEditSync("callbacks")
        }
    }
    private fun confirmCellEditSync(how: String) {
        if (!cellEditActive || !cellEditPendingSync) return
        pendingSyncRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSyncRunnable = null
        cellEditPendingSync = false
        // Seed from the now-synced target cell, caret at end, then
        // re-fire the tick so the overlay takes keyboard focus.
        seedCellDraft(cellFormula)
        cellEditTick++
        BgLog.log("edit", "cellEdit sync confirmed ($how) addr=$cellAddress")
    }
    // Single exit for every cell-edit end (check/X/Back/Done/Return,
    // tap-away, Save, sheet switch) so no path can bypass a pending
    // draft or leave it half-alive. Commit only a genuinely changed,
    // fully synced draft; anything else ends as a clean no-op/cancel.
    // Synchronous commitCell posts paste+Enter to the single LOK thread
    // before the caller posts its mouse/save/sheet action, so order is
    // preserved. cellEditEndTick lets the activity dismiss the keyboard
    // instead of focus stealing back to the document input.
    private fun endCellEdit(commitDraft: Boolean) {
        if (!cellEditActive) return
        val shouldCommit = commitDraft && !cellEditPendingSync && cellDraftDirty
        val draft = cellDraftMirror
        pendingSyncRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSyncRunnable = null
        cellEditActive = false
        cellEditPendingSync = false
        cellEditFocusOverlay = false
        // Draft mirror back to the cell's synced formula: cancel shows
        // the original value; commit shows it until the Enter move-down
        // callbacks seed the next cell. Never a stale typed draft.
        seedCellDraft(cellFormula)
        cellEditEndTick++
        if (commitDraft) cellEditCommitTick++ else cellEditCancelTick++
        BgLog.log("edit", "endCellEdit commit=$commitDraft applied=$shouldCommit")
        if (shouldCommit) commitCell(draft)
    }
    fun cancelCellEdit() = endCellEdit(commitDraft = false)
    fun commitCellEdit() = endCellEdit(commitDraft = true)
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
        bumpTick()
        BgLog.log("repaint", "force tick=$invalidateTick reason=$reason")
    }

    // Phase A repaint coalescing: engine INVALIDATE_TILES can arrive in
    // storms (one per keystroke batch / recalc step); each tick relaunches
    // the visible-tile paint. Cap tick rate at one per 50ms, trailing edge
    // guaranteed, so feedback stays under ~65ms without repaint storms on
    // low-end hardware. Immediate paths (commit/save/size) bypass the cap.
    private var lastTickAt = 0L
    private var coalescePending = false
    private val coalesceRunnable = Runnable {
        coalescePending = false
        bumpTick()
    }
    private fun bumpTick() {
        // Any tick that actually fires satisfies every scheduled one:
        // cancel the debounce/coalesce runnables so they cannot fire a
        // duplicate tick a few ms later for the same repaint.
        mainHandler.removeCallbacks(pendingRunnable); pendingReason = null
        mainHandler.removeCallbacks(coalesceRunnable); coalescePending = false
        lastTickAt = System.currentTimeMillis()
        invalidateTick++
    }
    fun requestTick(immediate: Boolean = false) {
        mainHandler.post {
            val now = System.currentTimeMillis()
            if (immediate || now - lastTickAt >= 50) {
                mainHandler.removeCallbacks(coalesceRunnable)
                coalescePending = false
                bumpTick()
            } else if (!coalescePending) {
                coalescePending = true
                mainHandler.postDelayed(coalesceRunnable, 50 - (now - lastTickAt))
            }
        }
    }

    fun forceInvalidate(reason: String, immediate: Boolean = false) {
        mainHandler.post {
            if (immediate) {
                mainHandler.removeCallbacks(pendingRunnable)
                pendingReason = null
                mainHandler.removeCallbacks(coalesceRunnable); coalescePending = false
                bumpTick()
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
                requestTick()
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
            Document.CALLBACK_TEXT_SELECTION -> {
                val rects = parseRects(p)
                if (rects != selectionRects) selectionRects = rects
            }
            Document.CALLBACK_CELL_CURSOR -> {
                val rect = parseRect(p)
                if (rect != cellRect) cellRect = rect
            }
            // Formula/address sync is the tap-select feedback path: assign
            // only on change so repeat callbacks cost no recomposition.
            // The seq counters advance on every callback (even unchanged
            // values) so a pending double-tap edit can tell the target
            // cell's sync has actually arrived.
            Document.CALLBACK_CELL_FORMULA -> {
                formulaCallbackSeq++
                if (p != cellFormula) {
                    cellFormula = p
                    // Keep the shared draft synced to the selected cell
                    // when idle, but never wipe a draft being typed and
                    // never seed mid pending-sync (confirm seeds once
                    // address+formula have both arrived).
                    if (!cellEditPendingSync && !(cellEditActive && cellDraftDirty)) {
                        seedCellDraft(cellFormula)
                    }
                }
                maybeConfirmCellEditSync()
            }
            Document.CALLBACK_CELL_ADDRESS -> {
                addressCallbackSeq++
                val addr = p.trim()
                if (addr != cellAddress) {
                    cellAddress = addr
                    // Selection moved: reseed even if the new cell's
                    // formula string equals the old one's. Same guards
                    // as formula sync above.
                    if (!cellEditPendingSync && !(cellEditActive && cellDraftDirty)) {
                        seedCellDraft(cellFormula)
                    }
                }
                maybeConfirmCellEditSync()
            }
            Document.CALLBACK_STATE_CHANGED -> {
                // payload: ".uno:Bold=true" (may carry JSON-ish extras; take head)
                val eq = p.indexOf('=')
                if (eq > 0) {
                    val name = p.substring(0, eq).trim()
                    val value = p.substring(eq + 1).trim().trim('"') == "true"
                    if (name == ".uno:ModifiedStatus") { /* depth counter owns dirty; callback unreliable on Undo */ }
                    else if (states[name] != value) states = states + (name to value)
                }
            }
            Document.CALLBACK_ERROR -> status = "Engine error: ${p.take(120)}"
            Document.CALLBACK_DOCUMENT_SIZE_CHANGED -> { lastInvalidate = null; requestTick(immediate = true) }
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
    fun uno(command: String, args: String? = null, mutatingOverride: Boolean? = null) {
        if (packageBusy || !docReady) { status = "Applying change, wait..."; return }
        // While a cell draft is open, Cut/Undo/Redo would act on the
        // engine selection behind the draft's back; the edit surface
        // (check/X) is the only way in or out. Formatting stays live.
        if (cellEditActive && command in CELL_EDIT_BLOCKED_UNO) return
        val doc = document ?: run { status = "Still opening document..."; return }
        val mutating = mutatingOverride ?: (command !in READ_ONLY_UNO)
        OfficeRenderer.post {
            try { doc.uno(command, args) } finally {
                BgLog.log("edit", "uno $command done")
                if (mutating) forceInvalidate("uno:$command")
            }
        }
        when (command) {
            // Clamp: Undo at depth 0 / Redo with nothing undone are
            // engine no-ops and must not move the dirty ledger, or
            // the star sticks on (or clears) with no real change.
            ".uno:Undo" -> if (editDepth > 0) {
                editDepth--; redoDepth++; refreshDirty()
            }
            ".uno:Redo" -> if (redoDepth > 0) {
                editDepth++; redoDepth--; refreshDirty()
            }
            else -> if (mutating) markDirty()
        }
    }
    // WordCraft-style insert (v0.7.3): committed IME text goes straight
    // into the document at the engine caret via pasteText (document-
    // targeted, replaces selection). Workbook keeps per-char key events:
    // pasting into a Calc cell replaces the cell, so successive committed
    // words would overwrite each other instead of appending in cell edit.
    // Control chars inside committed text become control keys, charCode 0.
    fun insertText(text: String) {
        if (packageBusy || !docReady) { status = "Applying change, wait..."; return }
        // Typing only via the edit surface while a cell draft is open:
        // never reroute document-input text into engine in-cell edit.
        if (cellEditActive) return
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
                    if (workbook) for (ch in seg) doc.keyChar(ch)
                    else if (!doc.pasteText(seg)) for (ch in seg.take(4000)) doc.keyChar(ch)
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
        markDirty()
    }
    fun deleteBackward(count: Int) = deleteRun(KEY_BACKSPACE, count)
    fun deleteForward(count: Int) = deleteRun(KEY_DELETE, count)
    private fun deleteRun(keyCode: Int, count: Int) {
        if (packageBusy || !docReady) { status = "Applying change, wait..."; return }
        if (cellEditActive) return
        val doc = document ?: run { status = "Still opening document..."; return }
        val n = count.coerceIn(1, 4096)
        OfficeRenderer.post {
            try { repeat(n) { doc.key(keyCode, 0) } } finally {
                BgLog.log("edit", "delete key=$keyCode count=$n done")
                forceInvalidate("delete:$keyCode")
            }
        }
        markDirty()
    }
    fun key(keyCode: Int, charCode: Int = 0) {
        if (packageBusy || !docReady) { status = "Applying change, wait..."; return }
        // Toolbar Backspace/Enter (and any document-input key) must not
        // reach the engine while a cell draft is open.
        if (cellEditActive) return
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
        markDirty()
    }
    fun pasteClipboard(text: String) {
        if (packageBusy || !docReady) { status = "Applying change, wait..."; return }
        if (cellEditActive) return
        val doc = document ?: run { status = "Still opening document..."; return }
        OfficeRenderer.post {
            try { if (!doc.pasteText(text)) for (ch in text.take(4000)) doc.keyChar(ch) } finally {
                BgLog.log("edit", "paste len=${text.length} done")
                forceInvalidate("paste")
            }
        }
        markDirty()
    }
    fun copySelection(onResult: (String) -> Unit) {
        if (packageBusy || !docReady) { onResult(""); return }
        val doc = document ?: return
        OfficeRenderer.post { val s = doc.selectedText(); android.os.Handler(android.os.Looper.getMainLooper()).post { onResult(s) } }
    }
    // XLSX formula bar commit: paste into selected cell, then Enter.
    fun commitCell(text: String) {
        if (packageBusy || !docReady) { status = "Applying change, wait..."; return }
        val doc = document ?: run { status = "Still opening document..."; return }
        // A draft carrying newline/tab (clipboard paste into draft) can
        // leave Calc in text-import/in-cell state with no UI to resolve
        // it; store then faults natively. Single-cell sanitize + cap.
        val clean = text.replace(Regex("[\r\n\t]+"), " ").take(32767)
        OfficeRenderer.post {
            try {
                if (!doc.pasteText(clean)) for (ch in clean.take(4000)) doc.keyChar(ch)
                doc.key(KEY_RETURN, 0)
                refreshCellFormulaFallback(doc)
            } finally {
                BgLog.log("edit", "commitCell len=${text.length} done")
                forceInvalidate("commitCell", immediate = true)
            }
        }
        markDirty()
    }

    // XLSX formula-bar local fallback (LOK thread): if CALLBACK_CELL_FORMULA
    // never arrives, read the now-selected cell text directly so the bar does
    // not keep showing the previous cell. A later real callback overwrites
    // this with the true formula. Content itself is never logged.
    private fun refreshCellFormulaFallback(doc: OfficeDocument) {
        val text = runCatching { doc.selectedText() }.getOrDefault("")
            .trimEnd('\n', '\r', '\t')
        mainHandler.post {
            // A late fallback must not overwrite the target cell's sync
            // while a double-tap edit is pending, nor clobber the formula
            // under a dirty draft.
            if (cellEditPendingSync || (cellEditActive && cellDraftDirty)) return@post
            cellFormula = text
            seedCellDraft(text)
            BgLog.log("edit", "cellFormula fallback len=${text.length} addr=$cellAddress")
        }
    }
    // Word count (Writer): no full-text API in LOK, so SelectAll ->
    // read selection -> reset selection, all on the LOK thread. The
    // caret/selection is cleared by this; the dialog says so honestly.
    // Counts only are logged, never document content.
    fun wordCount(onResult: (String) -> Unit) {
        if (packageBusy || !docReady) { onResult("Document busy, try again in a moment"); return }
        val doc = document ?: run { onResult("Document not ready"); return }
        OfficeRenderer.post {
            val text = try {
                doc.uno(".uno:SelectAll", null)
                doc.selectedText()
            } catch (t: Throwable) { "" }
            try { doc.resetSelection() } catch (_: Throwable) {}
            val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
            val chars = text.length
            val charsNoSpaces = text.count { !it.isWhitespace() }
            val paras = text.split('\n').count { it.isNotBlank() }
            BgLog.log("edit", "wordCount words=$words chars=$chars")
            forceInvalidate("wordCount", immediate = true)
            mainHandler.post {
                onResult("$words words\n$chars characters ($charsNoSpaces without spaces)\n" +
                    "$paras paragraphs\n\nSelection was cleared to count.")
            }
        }
    }
    // Structural op (sheet/slide add/remove/rename, row/col, merge):
    // commit any cell draft first so LOK-queue order is draft, then op,
    // then parts refresh on the same single thread.
    fun structuralUno(command: String, args: String? = null, goToPart: Int = -1) {
        // Structural change invalidates queued package-op addresses
        // (slide index / sheet name / range): activity clears queue.
        structuralTick++
        commitCellEdit()
        uno(command, args)
        OfficeRenderer.post {
            mainHandler.post {
                requestedPart = goToPart
                partsRefreshTick++
            }
        }
    }
    fun applyNotesMode(on: Boolean) {
        notesMode = on
        forceInvalidate("notesMode", immediate = true)
    }
    fun saveTo(temp: java.io.File, formatExt: String, onDone: (Boolean, String) -> Unit) {
        if (!docReady) { onDone(false, "Document not ready"); return }
        val doc = document ?: run { onDone(false, "Document not ready"); return }
        saving = true
        BgLog.logSync("save", "saveTo queued ext=$formatExt")
        OfficeRenderer.post {
            var saveErr = ""
            // Native saveAs on stress files died on device (Sauce
            // 0.10.1/0.10.2, plain Save included): sync breadcrumbs
            // pin the exact stage, gc + no post-save repaint keep
            // native memory/paint pressure off the store path.
            val rt = Runtime.getRuntime()
            BgLog.logSync("save", "saveAs start heapFreeMB=" +
                (rt.freeMemory() / 1048576) + " heapMaxMB=" + (rt.maxMemory() / 1048576))
            System.gc()
            val ok = try { doc.saveAs(temp, formatExt); temp.isFile && temp.length() > 0 }
                catch (t: Throwable) { saveErr = "${t.javaClass.simpleName}: ${t.message}"; false }
            BgLog.logSync("save", "saveAs done ok=$ok bytes=" +
                (if (temp.isFile) temp.length() else -1) +
                if (saveErr.isBlank()) "" else " err=$saveErr")
            mainHandler.post {
                // saving stays TRUE until the caller's onDone finishes
                // the file replace/write-back/reload. Clearing it here
                // (old behavior) let a second Save tap or close race
                // the replace on the same temp file and crash the
                // editor (Sauce 0.10.1 Excel Save crash). Callers MUST
                // clear saving in every onDone path.
                onDone(ok, if (ok) "" else "Save failed in engine" + if (saveErr.isBlank()) "" else " ($saveErr)")
            }
        }
    }

    private val READ_ONLY_UNO = setOf(".uno:Copy")
    private val CELL_EDIT_BLOCKED_UNO = setOf(".uno:Cut", ".uno:Undo", ".uno:Redo")
    private val HEAD_SAFE_SIGNALS = setOf(0, 1, 2, 3, 4, 5, 8, 13, 14, 17, 24, 25, 26, 28, 33, 34)
    const val KEY_RETURN = 1280
    const val KEY_ESCAPE = 1281
    const val KEY_TAB = 1282
    const val KEY_BACKSPACE = 1283
    const val KEY_DELETE = 1293
}
