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

# GryShelf v0.10.4 hard pack (2026-12-26, device UNVERIFIED)
- All deferred package ops (PackageOps.kt) + pure logic
  (MediumPack.kt), queued per session, re-applied idempotently
  after every save, NO editor reload (v0.10.3 rule). Dialogs in
  OfficeActivity FormatPanel; reopen to see results.
- Excel pivot create: real pivotCacheDefinition/Records +
  pivotTableDefinition (cacheField name+caption, dataField fld=)
  plus cached summary cells. LibreOffice round-trip verified on
  VM: row/data fields import, values 15/27/42 recompute.
- Excel goal seek: formula evaluator (arithmetic, refs/ranges,
  SUM/AVERAGE/MIN/MAX/COUNT/COUNTA/PRODUCT, SUMIF/COUNTIF,
  IF/IFERROR lazy, AND/OR/NOT, ABS/SQRT/POWER/ROUND/INT/MOD,
  EXP/LN/LOG, trig) + secant/bisection solver, computed from the
  just-saved package; unsupported functions fail by name.
  fullCalcOnLoad set so dependents refresh on open.
- Excel slicer workaround: no floating slicer box (engine drops
  slicer caches); tap-a-value chips drive autoFilter criteria +
  hidden non-matching rows, clear restores.
- Word TOC insert: TOC field + cached entries from Heading 1-3,
  hyperlink bookmarks at headings, TOC styles, updateFields for
  page numbers on open. Re-apply replaces the marked block.
- Word equation edit: linear text (x^2, x_1, a/b, sqrt, frac,
  Greek) -> OMML; existing equations read back to linear form and
  replaced in place. VM LibreOffice has no Math component, so
  OMML import is UNVERIFIED there; structure matches MS example.
- Chart edit (XLSX/PPTX/DOCX): title, first series name, first
  series values written to referenced source cells (embedded
  workbook for PPTX/DOCX) + chart cache updated.
- PPTX shape handles: shape list from saved slide, drag move +
  corner-drag resize on a slide-proportioned canvas, nudge/size/
  rotate steppers, absolute EMU transform op.
- Comments: Word (comments.xml + range anchor paragraph), Excel
  (legacy comments + VML note shapes + legacyDrawing), PowerPoint
  (commentAuthors + per-slide comments). Deduped on re-apply.
- Tests: medium_pack_test + package_ops_test JVM pass (crafted
  fixtures + stress pivot 1000 rows ~1.1s, stress TOC), XML
  validated, LibreOffice VM converts/round-trips pivot, TOC,
  comments. Full APK compile vc90; device retest owed.

# GryShelf PDF OCR + PKI/encryption (2026-12-26, device UNVERIFIED)
- Deps added to libs/ (gitignored, vendored locally; build.sh picks up
  libs/*.aar|jar and assets automatically, no build.sh change):
  - bcprov/bcpkix/bcutil-jdk18on 1.78.1 from Maven Central
    (org.bouncycastle), sha256 bcprov add5915e..., bcpkix 4b48ea08...,
    bcutil d9fa56f9...
  - tesseract4android 4.7.0 AAR (non-OpenMP) from JitPack
    com.github.adaptech-cz.Tesseract4Android:tesseract4android:4.7.0,
    sha256 e1f6d4b5...; arm64 .so set ~7MB lands via existing jni copy.
  - assets/tessdata/{eng,fil}.traineddata from tessdata_fast
    (eng 4.1MB sha256 7d4322bd..., fil 1.8MB sha256 2b17f680...).
  - License notices in assets/licenses/{bouncycastle,tesseract}-NOTICE.txt.
- PdfSecurity.kt (pure JVM, no Android imports): BouncyCastle provider
  replaces Android's stripped BC; open password PDFs (AES-256 V5/R6 +
  legacy) and certificate-encrypted PDFs (PKCS#12 identity); set/change/
  remove password protection with print/copy/modify permissions;
  encrypt for an RSA recipient certificate; create self-signed RSA-2048
  identity (.p12) + export .cer PEM; digital signature (detached
  CMS/PKCS#7, incremental) and verification (digest validity, signer,
  self-signed flag, whole-file coverage). PdfBox load() 4th arg is the
  key ALIAS and the password doubles as PKCS#12 password (bytecode-verified).
- Save semantics: keeping original protection on an encrypted PDF saves
  incrementally (passwords preserved exactly; a full save would silently
  change them). Redaction refuses incremental (old bytes would retain
  redacted content) and asks for an explicit protection choice first.
  Extract/compress copies of encrypted PDFs are plain and say so.
  Permission-restricted PDFs (no modify/annotate, no owner access)
  block save; protection changes need owner access.
- PdfOcr.kt: Tesseract 5, PSM_AUTO, eng or eng+fil; page rendered
  ~300dpi capped 2600px wide GRAY; words written as invisible text
  layer (rendering mode 3, per-word horizontal scaling to the scan
  box). Search panel: preview, OCR page + layer, OCR all scanned
  pages (skips pages with >=40 chars of existing text, cap 200/run).
  Rotated pages refused for the layer, same rule as text-snap.
- PdfEditActivity: Secure mode (toolbar row 2) with unlock (password
  or identity), protection-on-save choices, identity pick/verify,
  sign, verify, create identity, export certificate; credential
  prompt dialog on encrypted open; encrypted rendering falls back to
  PdfBox (PdfRenderer cannot open encrypted files); credentials held
  in memory only. Readers.kt (read-only viewer) still cannot open
  encrypted PDFs; Edit PDF entry is the path.
- Tests: fixtures/pdf_security_test.kt JVM ALL PASS (25 checks:
  AES-256 user/owner, wrong password, incremental preservation,
  decrypt, identity, PEM/DER, PubSec round-trip, sign/verify, tamper
  detected, sign-while-encrypted). Full kotlinc compile pass.
  OCR native run + on-device BC provider behavior UNVERIFIED until
  device test (Sauce/phone): first OCR run copies traineddata to
  filesDir/tesseract/tessdata.

# GryShelf creation templates + v0.11.0 full pack (2026-12-26, device UNVERIFIED)
- DocTemplates.kt: 22 creation templates (blank + named per type).
  DOCX resume/letter/report/invoice/meeting, XLSX budget/invoice/
  expenses/inventory/grades (formulas with cached values), PPTX
  presentation/pitch/lesson/update, PDF letter/report/invoice/
  certificate. Pure zip/XML + hand-built PDF generation, no engine.
- MainActivity create flow: template picker with editable name
  (sanitized, never overwrites, double-tap guarded), saves to
  Documents/GryShelf when all-files access is granted, else app
  Documents; indexed and opened straight in the editor.
- v0.11.0 (vc91) ships the hard pack + PDF OCR/PKI + templates as
  one full pack. Checker audit: JVM suites medium/package-ops
  (stress pivot 1000 rows)/doc-templates (22, LibreOffice converts
  resume/invoice/pitch/grades)/pdf-security (25 checks) all pass;
  sev2 fixed: readSlideSize coerces zero cx/cy (shape-canvas
  divide-by-zero on malformed PPTX). No INTERNET permission.
  Device test still owed (Sauce/phone) before claims.
