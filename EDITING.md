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
