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

# GryShelf v0.9.3 medium pack + shipped-defect fixes (2026-12-25, device UNVERIFIED)
- Fixes first: Word page layout re-read after reflow (new pages appear,
  narrower pages no longer stretched); sheet tabs + robust freeze cell
  address parse; PPTX line spacing via Impress LineSpacing dispatch;
  export PDF/PNG via SAF CreateDocument for content:// originals (was
  writing into invisible cache); PDF flatten works without a field
  edit, proportional render cap (rotated/tall pages undistorted),
  save snapshot prefix-drop, per-field form errors reported; Calc
  range selection by two taps so Merge/sort/copy act on a real range;
  clipboard copy/paste respect the live cell draft; Undo/Redo dirty
  ledger clamped (no-op undo/redo cannot stick or clear the star).
- Word: find/replace (ExecuteSearch), insert image (SAF, 12MB cap) and
  table, header/footer/page number/count fields, paper+margins dialog,
  spellcheck toggle (no hunspell dictionary in engine assets: squiggles
  depend on engine data, device check owed), create new DOCX.
- Excel: number formats (currency/percent/date/decimal/thousands/
  general/decimals), sort A-Z/Z-A, auto filter, function autocomplete
  chips over the formula bar, named ranges viewer + insert into formula
  (creation deferred: DefineName dispatch args unverified), insert
  image/chart, find/replace, create new XLSX. Conditional formatting
  editor deferred: dialog-only dispatch, args unverified, no fake button.
- PDF: thumbnails, outline, zoom 100-300%, shapes (rect/circle/line/
  arrow), text-snapped highlight (drag snap + highlight all matches),
  annotation list with identity-checked edit/delete on save, compress
  copy (image downscale >1600px, kept only if smaller), create new PDF.
- PPTX: text edit (shipped), insert image/table/chart, find/replace,
  speaker notes view (LOK part mode), present mode (tap advance),
  export PDF/PNG, create new PPTX. Layout change, transitions, shape
  insert deferred: dispatch/draw-mode unverified on this surface.
- Stress fixtures: fixtures/make_stress_fixtures.py generates 10k-row
  XLSX (formulas, freeze, merge, hidden sheet, named ranges), 200-page
  DOCX with 20 images, 100-page PDF (outline, annotations, form,
  rotated page), 60-slide PPTX. Outputs gitignored under fixtures/stress/.
- Tests: MediumPack JVM test pass; stress packages XML-valid, openpyxl
  reads XLSX, PdfBox JVM reads PDF outline/annotations/rotation
  (text-stripper/flatten need real Android, stub limits on JVM).
  Full APK compile-verified only; device retest owed for every dispatch.

# GryShelf v0.9.4 full pack (2026-12-25, device UNVERIFIED)
- Deferred features shipped as deterministic OOXML package ops
  (PackageOps.kt): editor saves, op applies to the saved package,
  editor reloads. No fake buttons; layout/presets use source-verified dispatch.
- Excel: create named range (validated, redefine replaces),
  conditional formatting cellIs rules (operators incl. between,
  dxf fill), plus engine presets color scale / data bars / icon set
  on the current selection (.uno:*FormatDialog short preset).
- PPTX: slide layout via live .uno:AssignLayout AutoLayout dispatch,
  transitions (fade/push/wipe/split/cover/cut/dissolve/wheel/none),
  shape insert (rect/roundRect/ellipse/triangle/diamond/arrow/line/
  text box, optional text + fill), slide background color.
- Tests: package_ops_test JVM pass on heavy stress fixtures
  (10k-row XLSX ops ~1.7s, 60-slide PPTX ops ~0.6s, XML validated,
  openpyxl reads named ranges + 2 CF rules). Invalid ops leave the
  file byte-identical. Device test still owed before claims.
