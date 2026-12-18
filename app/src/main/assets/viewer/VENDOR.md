# Vendored viewer engines (offline, pinned)

Vendored 2026-12-19 (Asia/Manila) from jsDelivr npm CDN. All files are
self-contained single-file builds; no network needed at runtime.
Total vendored JS: 5,303,647 bytes (~5.06 MiB). License texts in `licenses/`.

| File | Package | Version | License | Bytes | Source URL |
|---|---|---|---|---|---|
| `jszip.min.js` | jszip | 3.10.2 | MIT (dual MIT OR GPL-3.0-or-later; MIT chosen) | 97,781 | https://cdn.jsdelivr.net/npm/jszip@3.10.2/dist/jszip.min.js |
| `docx-preview.min.js` | docx-preview (docxjs) | 0.4.1 | Apache-2.0 | 75,527 | https://cdn.jsdelivr.net/npm/docx-preview@0.4.1/dist/docx-preview.min.js |
| `xlsx.full.min.js` | xlsx (SheetJS CE) | 0.18.5 | Apache-2.0 | 881,727 | https://cdn.jsdelivr.net/npm/xlsx@0.18.5/dist/xlsx.full.min.js |
| `pdf.min.mjs` | pdfjs-dist (pdf.js) | 6.5.438, **legacy build** | Apache-2.0 | 537,769 | https://cdn.jsdelivr.net/npm/pdfjs-dist@6.5.438/legacy/build/pdf.min.mjs |
| `pdf.worker.min.mjs` | pdfjs-dist (pdf.js) | 6.5.438, **legacy build** | Apache-2.0 | 1,327,591 | https://cdn.jsdelivr.net/npm/pdfjs-dist@6.5.438/legacy/build/pdf.worker.min.mjs |
| `pptx-renderer.browser.es.js` | @aiden0z/pptx-renderer | 1.4.0 | Apache-2.0 (bundles jszip, echarts 6, mtx-decompressor MPL-2.0 — see `licenses/`) | 2,371,205 | https://cdn.jsdelivr.net/npm/@aiden0z/pptx-renderer@1.4.0/dist/aiden0z-pptx-renderer.browser.es.js |

## sha256

```
7f839b2d4688b845c105ebf5d2f9803075f91ea0fe72bdaac176c3a04dd3d2c1  jszip.min.js
c4a133c65a112799e35b143c572dfff9e923a3bf39b5fd3b07a06aa0f8f530c2  docx-preview.min.js
c9506197caf809a075b6dee1da0d36fb19da7158ffe8a88e7b0c96c5d8623c99  xlsx.full.min.js
522ad2c83bc8a0010e7f0cc60d0892b77c8d2bf2c9702dc12288311d94270f42  pdf.min.mjs
b4c8353ded0d88d2e2009574a29eb4e0c3ff7e942ecdf51ef5f71566a9667f31  pdf.worker.min.mjs
eed96db79a8300ef66a57e8a5f4f2c06a5cb78ac30b7eecd5df921c05ac5069b  pptx-renderer.browser.es.js
```

Own code (not vendored; hashes at vendor time, will drift as glue changes):
`viewer.html` 4,483 bytes sha256 9686e7394d877fb1ac1d6d88e40723d332ca23814e950e267f2a1c3b9fd56009;
`viewer.js` 12,047 bytes sha256 bb30749e4b441eef7867d4b90f9e604912448eddba28e2bf78a4ab33621e692f.

## How each loads

- `jszip.min.js` — UMD, global `JSZip`. Must load before docx-preview.
- `docx-preview.min.js` — UMD, global `docx` (`docx.renderAsync`). Depends on global `JSZip`.
- `xlsx.full.min.js` — UMD, global `XLSX`. Note: 0.18.5 is the last SheetJS CE
  release published to npm; newer 0.20.x is only on SheetJS's own CDN.
- `pdf.min.mjs` + `pdf.worker.min.mjs` — ESM. Set
  `GlobalWorkerOptions.workerSrc = './pdf.worker.min.mjs'`.
- `pptx-renderer.browser.es.js` — ESM, fully bundled (no external imports;
  exports `PptxViewer`, `PptxRenderer`, …). Its optional PDF feature does a
  dynamic `import(pdfjsUrl)` only if configured; peer range pdfjs-dist >=5 <7
  is satisfied by the vendored 6.5.438.

## Why pdf.js legacy build (deviation, deliberate)

The modern `build/pdf.min.mjs` of pdfjs-dist 6.5.438 crashes on
`Uint8Array.prototype.toHex` (very new JS, Chrome ~140+) — reproduced in
Node 24: `getDocument` fails with `a.toHex is not a function`. Android
WebView version on device is not guaranteed that new, so the **legacy**
build (transpiled/polyfilled, +~119 KB total) is vendored under the same
filenames. Legacy build verified in Node: opens a PDF, extracts text.
To revert to modern: re-download from `.../pdfjs-dist@6.5.438/build/…`
(modern sizes 474,284 / 1,271,915; sha256 3a884028… / 1e64c824…).

## Known gaps (not vendored)

pdf.js ancillary data is NOT included: `cmaps/` (169 files, 1,167,747 B),
`standard_fonts/` (16 files, 798,046 B), `wasm/` image decoders (15 files,
1,388,487 B), `iccs/` (15,017 B) from the same pdfjs-dist@6.5.438 package.
Without them: PDFs with non-embedded standard fonts or CJK text may render
with substituted/missing glyphs (pdf.js warns `standardFontDataUrl` not
provided), and JPEG2000/JBIG2 images may fail. Vendor selectively if device
testing shows breakage; pass `cMapUrl` / `standardFontDataUrl` /
`wasmUrl` pointing at the asset dirs.

## PPTX renderer selection notes

- `pptx-renderer` (unscoped, npm 0.0.8, ISC) was rejected: it is a React
  renderer for *creating* PPTX files (PptxGenJS binding, demo needs
  LibreOffice), and its published tarball contains no build output at all
  (`build/app.bundle.js` 404s on jsDelivr and unpkg).
- `pptx-preview@1.0.7` (ISC) rejected: UMD build externalizes Node builtins
  (`stream`/`events`/`buffer`/`util`) as undefined browser globals, and its
  README restricts source redistribution (paywalled source).
- Fallback if @aiden0z/pptx-renderer fidelity or size becomes a problem:
  `pptx-viewer@0.2.2` (MIT, UMD global `PPTXViewer`, 110,065 bytes,
  https://cdn.jsdelivr.net/npm/pptx-viewer@0.2.2/dist/pptx-viewer.umd.js,
  sha256 105f391d770b1b1acbcc9b6e67baf62c85c3de65756bc49fe78470719be49878).
  Self-contained (bundles fflate); feature claims unverified on device.

## Verification done at vendor time

- Sizes match jsDelivr package listings for the pinned versions.
- Node 24 smoke tests: UMD globals load in browser-global simulation
  (`JSZip` 3.10.2, `docx.renderAsync`, `XLSX` 0.18.5); SheetJS write/read
  round-trip OK; JSZip opens `fixtures/sample.docx`; pdf.js legacy opens
  `fixtures/sample.pdf` and extracts text; pptx-renderer ESM imports and
  exposes `PptxViewer` (rendering itself needs DOM — device UNVERIFIED).
- `fixtures/sample.xlsx` has no `[Content_Types].xml`, so SheetJS rejects
  it with `Unsupported ZIP file` — fixture gap, not an asset fault.
