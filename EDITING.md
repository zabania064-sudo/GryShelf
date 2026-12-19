# GryShelf v0.6.0-editing (2026-12-19, device UNVERIFIED)
- DOCX/XLSX editing via restored upstream org.libreoffice.kit.Document/Office
  declarations (libreoffice-26.2.7.3, MPL-2.0) against pinned OpenPane v0.1.8
  liblo-native-code.so, which exports the full editing JNI surface
  (llvm-nm verified: postKeyEvent/postMouseEvent/postUnoCommand/paste/saveAs/
  setTextSelection/getTextSelection/resetSelection/bindMessageCallback/...).
- Collision resolved by forking OpenPane preview sources (Apache-2.0) into
  com.grimm.gryshelf.office and excluding openpane-preview AAR from the build;
  runtime+ffi AARs unchanged. No duplicate dex classes.
- Edit toggle (DOCX/XLSX only, PPTX read-only), tap cursor/cell, double-tap
  word select, IME sentinel bridge -> postKeyEvent/paste, toolbar
  undo/redo/bold/italic/underline/align/lists/copy/cut/paste, XLSX formula bar
  (CELL_FORMULA/CELL_ADDRESS/CELL_CURSOR callbacks), cursor/selection/cell
  overlays, INVALIDATE_TILES repaint, STATE_CHANGED toolbar sync + dirty.
- Save: saveAs temp -> staging in target dir -> atomic rename; original kept
  once as <name>.bak; dirty prompt on back. Macros/VBA dropped by engine
  round-trip; fidelity high, not bit-identical.
- PDF: PdfBox-Android 2.0.27.0 annotate (note/ink/highlight), AcroForm fill
  (+flatten option), signature stamp. Existing PDF text not editable.
  BouncyCastle excluded: encrypted PDFs error honestly.
- No INTERNET permission. Monitor kept (Debug.getMemoryInfo PSS sampler).
- Kill criteria to verify on device: typing latency, PSS>800MB, save
  corruption, cursor placement reliability. All UNVERIFIED until Director test.

# GryShelf v0.7.3 (2026-12-19, device UNVERIFIED)
- Director order: fix DOCX editing with WordCraft engine. Audit: WordCraft
  (bearcraft-studios/wordcraft-android, pinned b2b7cf9, MIT/Apache) has no
  AAR and needs SDK37/NDK29/Gradle-Windows build, alpha fidelity; embedding
  blocked this run, fallback input rebuild authorized.
- Root cause: sentinel BasicTextField composition gate withheld all Gboard
  composing text (nothing sent while composition active, deletion
  unreachable); caret sub-pixel white accent + CURSOR_VISIBLE signal latch.
- Fix: WordCraft-style command input. AndroidView focusable DocInputView
  with custom BaseInputConnection: commitText inserts immediately via
  pasteText at the document caret, setComposingText buffers and
  finishComposingText flushes, deleteSurroundingText/sendKeyEvent
  DEL/ENTER/TAB become document commands, control keys charCode 0
  (1283/1280/1282). Workbook insert keeps per-char key events (Calc paste
  replaces the cell); XLSX formula bar unchanged.
- Caret: blue #1A73E8, min 2.5px screen width, local 530ms blink resetting
  visible on caret move; CURSOR_VISIBLE advisory only, rect wins.
  Selection/cell overlays blue for the same white-on-white reason.
- BgLog: IME events log lengths/counts only, never content.
- Composing word appears in the document on commit (space/punctuation/
  finish), not per keystroke: device test must confirm Gboard commit
  cadence feels right. All UNVERIFIED until Director test.
