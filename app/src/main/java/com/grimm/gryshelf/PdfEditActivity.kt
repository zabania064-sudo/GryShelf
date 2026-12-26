package com.grimm.gryshelf

// PDF annotate / form-fill / sign (v0.6) via PdfBox-Android 2.0.27.0
// (Apache-2.0). Existing PDF text is NOT edited (honest limit): notes, ink,
// highlight, signature stamp, and AcroForm values are written into the PDF.
// BouncyCastle excluded for size: encrypted PDFs fail with a clear message.
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed class Pending {
    abstract val page: Int
    data class Note(override val page: Int, val x: Float, val y: Float, val text: String) : Pending()
    data class Ink(override val page: Int, val points: List<Offset>) : Pending() // page points, y-up
    data class Highlight(override val page: Int, val rect: PDRectangle) : Pending()
    data class Sign(override val page: Int, val x: Float, val y: Float, val bmp: Bitmap) : Pending()
    // Added text stamp (content stream), not editing existing text.
    data class Text(override val page: Int, val x: Float, val y: Float,
                    val text: String, val size: Float) : Pending()
    // Shape annotation: kind rect|circle|line|arrow; a/b are corners
    // (line/arrow) or opposite corners (rect/circle), page points y-up.
    data class Shape(override val page: Int, val kind: String,
                     val a: Offset, val b: Offset) : Pending()
    // Text-snapped highlight: one quad rect per matched line segment.
    data class SnappedHighlight(override val page: Int,
                                val quads: List<PDRectangle>) : Pending()
    // True redaction: page is rasterized with black box and replaced,
    // so underlying text/images on that page are removed, not covered.
    data class Redact(override val page: Int, val rect: PDRectangle) : Pending()
    // Cover-and-retype text replacement (honest edit-existing-text).
    data class ReplaceText(override val page: Int, val rect: PDRectangle,
                           val text: String) : Pending()
    data class NewField(override val page: Int, val rect: PDRectangle,
                        val name: String) : Pending()
}

// Existing annotation identity for edit/delete: index alone is not
// trusted at save time; subtype+rect+contents must still match or
// the change is skipped and reported, never applied to a neighbor.
private data class AnnotRef(val page: Int, val index: Int, val subtype: String,
                            val rectKey: String, val contents: String)
private fun rectKey(r: PDRectangle?): String =
    if (r == null) "" else "${r.lowerLeftX},${r.lowerLeftY},${r.width},${r.height}"

// Text positions grouped into lines (y tolerance), sorted reading order.
private class PositionStripper : PDFTextStripper() {
    val positions = mutableListOf<TextPosition>()
    override fun processTextPosition(text: TextPosition) { positions += text }
}
private fun pageTextLines(doc: PDDocument, pageIndex: Int): List<List<TextPosition>> {
    val stripper = PositionStripper().apply {
        sortByPosition = true
        startPage = pageIndex + 1
        endPage = pageIndex + 1
    }
    stripper.getText(doc)
    val lines = mutableListOf<MutableList<TextPosition>>()
    for (pos in stripper.positions.sortedWith(compareBy({ it.yDirAdj }, { it.xDirAdj }))) {
        val line = lines.lastOrNull()
        if (line != null && kotlin.math.abs(line.first().yDirAdj - pos.yDirAdj) <=
            maxOf(2f, pos.heightDir * 0.6f)) line += pos
        else lines += mutableListOf(pos)
    }
    return lines.map { it.sortedBy { p -> p.xDirAdj } }
}
// TextPosition coords are top-left origin; convert a run to a
// bottom-left PDRectangle for annotation quad points.
private fun runRect(run: List<TextPosition>, pageHeight: Float): PDRectangle {
    val left = run.minOf { it.xDirAdj }
    val right = run.maxOf { it.xDirAdj + it.widthDirAdj }
    val top = run.minOf { it.yDirAdj - it.heightDir }
    val bottom = run.maxOf { it.yDirAdj }
    return PDRectangle(left, pageHeight - bottom,
        (right - left).coerceAtLeast(1f), (bottom - top).coerceAtLeast(1f))
}

// Helvetica stamp text is WinAnsi-encoded. One sanitizer feeds the
// dialog preview, the on-page preview, and the saved content stream,
// so what the user sees is exactly what saves: unsupported glyphs
// (emoji, CJK, controls) become '?', tab becomes a space, CR drops.
// Allowed: printable ASCII, Latin-1 supplement, and the WinAnsi
// punctuation block (euro, curly quotes, dashes, bullet, etc.) that
// lives above U+00FF. The old 32..255 range also passed C1 controls
// (128..159) that WinAnsi cannot encode, failing the whole save.
private val WINANSI_EXTRA = setOf(
    '\u20AC', '\u201A', '\u0192', '\u201E', '\u2026', '\u2020', '\u2021',
    '\u02C6', '\u2030', '\u0160', '\u2039', '\u0152', '\u017D', '\u2018',
    '\u2019', '\u201C', '\u201D', '\u2022', '\u2013', '\u2014', '\u02DC',
    '\u2122', '\u0161', '\u203A', '\u0153', '\u017E', '\u0178')
private fun winAnsiStampText(text: String): String = text.mapNotNull { ch ->
    when {
        ch == '\r' -> null
        ch == '\t' -> ' '
        ch == '\n' || ch.code in 32..126 || ch.code in 160..255 || ch in WINANSI_EXTRA -> ch
        else -> '?'
    }
}.joinToString("")

class PdfEditActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("file") ?: run { finish(); return }
        val title = intent.getStringExtra("title") ?: File(path).name
        val docUri = intent.getStringExtra("docUri") ?: ""
        val file = File(path)
        PDFBoxResourceLoader.init(applicationContext)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = T.bg, surface = T.s1, onSurface = T.text,
                primary = T.accent, onPrimary = T.onAccent)) {
                PdfEditScreen(file, title, docUri) { finish() }
            }
        }
    }
}

@Composable
private fun PdfEditScreen(file: File, title: String, docUri: String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var page by remember { mutableIntStateOf(0) }
    var count by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var pagePts by remember { mutableStateOf(Size(612f, 792f)) }
    var mode by remember { mutableStateOf("Note") }
    var msg by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<List<Pending>>(emptyList()) }
    var noteAt by remember { mutableStateOf<Offset?>(null) }
    var noteText by remember { mutableStateOf("") }
    var inkDraft by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var hlDraft by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    var signStrokes by remember { mutableStateOf<List<List<Offset>>>(emptyList()) }
    var signDraft by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var fields by remember { mutableStateOf<List<Triple<String, String, Boolean>>>(emptyList()) } // name, value, isCheckbox
    var fieldValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var flatten by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var confirmClose by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var textAt by remember { mutableStateOf<Offset?>(null) }
    var textDraft by remember { mutableStateOf("") }
    var textSize by remember { mutableStateOf(14f) }
    var confirmDeletePage by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<Int>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var shapeKind by remember { mutableStateOf("rect") }
    var replaceRect by remember { mutableStateOf<PDRectangle?>(null) }
    var replaceText by remember { mutableStateOf("") }
    var shapeDraft by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    var zoom by remember { mutableStateOf(1f) }
    var outline by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var annots by remember { mutableStateOf<List<AnnotRef>>(emptyList()) }
    var annotDeletes by remember { mutableStateOf<Set<AnnotRef>>(emptySet()) }
    var annotEdits by remember { mutableStateOf<Map<AnnotRef, String>>(emptyMap()) }
    var annotEditTarget by remember { mutableStateOf<AnnotRef?>(null) }
    var annotEditText by remember { mutableStateOf("") }
    // Flatten alone is a change: it used to require a field edit too,
    // so toggling flatten and saving silently did nothing.
    val dirty = pending.isNotEmpty() || fieldValues.isNotEmpty() ||
        annotDeletes.isNotEmpty() || annotEdits.isNotEmpty() ||
        (flatten && fields.isNotEmpty())
    // Checker fix (0.9.3): compress/extract wrote beside the working
    // file, which for content:// originals is an invisible cache copy.
    // Deliver via SAF picker for those, beside the file otherwise.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var pendingPdfExport by remember { mutableStateOf<Pair<File, String>?>(null) }
    val pdfExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val pendingExport = pendingPdfExport; pendingPdfExport = null
        if (uri == null || pendingExport == null) {
            if (pendingExport != null) msg = "Export cancelled"
        } else {
            msg = "Exporting..."
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        ctx.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                            pendingExport.first.inputStream().use { it.copyTo(out) }
                        } ?: throw IllegalStateException("no output stream")
                        true
                    } catch (t: Throwable) { false }
                }
                msg = if (ok) "Exported ${pendingExport.second}"
                      else "Export failed: destination not writable"
            }
        }
    }
    fun deliverPdf(temp: File, suggested: String, doneMsg: String) {
        val scheme = docUri.takeIf { it.isNotBlank() }
            ?.let { android.net.Uri.parse(it).scheme }
        if (scheme != null && scheme != "file") {
            pendingPdfExport = temp to suggested
            try { pdfExportLauncher.launch(suggested) }
            catch (t: Throwable) {
                pendingPdfExport = null
                msg = "Export failed: no destination picker available"
            }
        } else {
            scope.launch {
                val out = withContext(Dispatchers.IO) {
                    try {
                        val base = suggested.removeSuffix(".pdf")
                        var dest = File(file.parentFile, suggested)
                        var n = 1
                        while (dest.exists()) {
                            dest = File(file.parentFile, "$base-$n.pdf"); n++
                        }
                        temp.copyTo(dest)
                        check(dest.length() > 0) { "empty export" }
                        dest.name
                    } catch (t: Throwable) { null }
                }
                msg = if (out != null) doneMsg.replace("{name}", out)
                      else "Export failed: destination not writable"
            }
        }
    }

    fun toPdf(o: Offset): Offset {
        val sx = pagePts.width / boxSize.width.coerceAtLeast(1)
        val sy = pagePts.height / boxSize.height.coerceAtLeast(1)
        return Offset(o.x * sx, pagePts.height - o.y * sy)
    }
    fun toScreen(o: Offset): Offset {
        val sx = boxSize.width / pagePts.width
        val sy = boxSize.height / pagePts.height
        return Offset(o.x * sx, boxSize.height - o.y * sy)
    }

    LaunchedEffect(file, page, reloadTick, zoom) {
        val r = withContext(Dispatchers.IO) {
            try {
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(fd)
                count = renderer.pageCount
                val p = renderer.openPage(page.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0)))
                // Proportional cap: clamping height alone distorted
                // tall/rotated pages. Zoom raises render resolution,
                // capped for low-end memory.
                var w = (1080 * zoom).toInt().coerceAtMost(2160)
                var h = (w.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                if (h > 3600) { w = (w.toFloat() * 3600 / h).toInt().coerceAtLeast(1); h = 3600 }
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val pts = Size(p.width.toFloat(), p.height.toFloat())
                p.close(); renderer.close(); fd.close()
                bmp to pts
            } catch (t: Throwable) { null }
        }
        if (r != null) { bitmap = r.first; pagePts = r.second } else msg = "Could not render this PDF page"
    }
    LaunchedEffect(file, reloadTick) {
        fields = withContext(Dispatchers.IO) {
            try {
                PDDocument.load(file).use { doc ->
                    val form = doc.documentCatalog.acroForm ?: return@use emptyList()
                    form.fieldIterator.asSequence()
                        .filter { !it.isReadOnly }
                        .map { Triple(it.fullyQualifiedName ?: "", it.valueAsString ?: "", it is PDCheckBox) }
                        .filter { it.first.isNotBlank() }.take(100).toList()
                }
            } catch (t: Throwable) { emptyList() }
        }
    }

    LaunchedEffect(file, reloadTick) {
        outline = withContext(Dispatchers.IO) {
            try {
                PDDocument.load(file).use { doc ->
                    val out = mutableListOf<Pair<String, Int>>()
                    fun walk(item: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem?,
                             depth: Int) {
                        var cur = item
                        while (cur != null && out.size < 300) {
                            val destPage = try { cur.findDestinationPage(doc) }
                                catch (t: Throwable) { null }
                            val idx = if (destPage != null) doc.pages.indexOf(destPage) else -1
                            out += ("  ".repeat(depth) + (cur.title ?: "Untitled")) to idx
                            walk(cur.firstChild, depth + 1)
                            cur = cur.nextSibling
                        }
                    }
                    walk(doc.documentCatalog.documentOutline?.firstChild, 0)
                    out
                }
            } catch (t: Throwable) { emptyList() }
        }
    }
    LaunchedEffect(file, page, reloadTick) {
        annots = withContext(Dispatchers.IO) {
            try {
                PDDocument.load(file).use { doc ->
                    if (page !in 0 until doc.numberOfPages) emptyList()
                    else doc.getPage(page).annotations.mapIndexed { i, a ->
                        AnnotRef(page, i, a.subtype ?: "Annot",
                            rectKey(a.rectangle), a.contents ?: "")
                    }.filter { it.subtype != "Widget" }.take(200)
                }
            } catch (t: Throwable) { emptyList() }
        }
    }

    fun save(thenClose: Boolean) {
        if (saving) return
        if (searching) { msg = "Wait for the search to finish, then save."; return }
        // Snapshot: marks added while the save runs (input is blocked,
        // but an in-progress gesture/keyboard can still land) must not
        // be wiped by the success clear below.
        val pendingSnapshot = pending
        val fieldSnapshot = fieldValues
        val flattenSnapshot = flatten
        val deleteSnapshot = annotDeletes
        val editSnapshot = annotEdits
        System.clearProperty("gryshelf.annotSkipped")
        System.clearProperty("gryshelf.fieldSkipped")
        saving = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val temp = File(file.parentFile, ".gryshelf-pdf-" + file.name)
                    PDDocument.load(file).use { doc ->
                        if (doc.isEncrypted) error("Encrypted PDF: not supported in this build")
                        for (item in pendingSnapshot) {
                            val pg = doc.getPage(item.page.coerceIn(0, doc.numberOfPages - 1))
                            when (item) {
                                is Pending.Note -> {
                                    val a = PDAnnotationText()
                                    a.rectangle = PDRectangle(item.x, item.y, 20f, 20f)
                                    a.contents = item.text; a.titlePopup = "GryShelf"
                                    a.color = PDColor(floatArrayOf(0.91f, 0.64f, 0.24f), PDDeviceRGB.INSTANCE)
                                    pg.annotations = pg.annotations + a
                                }
                                is Pending.Ink -> {
                                    val dict = com.tom_roush.pdfbox.cos.COSDictionary()
                                    dict.setName(com.tom_roush.pdfbox.cos.COSName.TYPE, "Annot")
                                    dict.setName(com.tom_roush.pdfbox.cos.COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
                                    val a = PDAnnotationMarkup(dict)
                                    val xs = item.points.map { it.x }; val ys = item.points.map { it.y }
                                    a.rectangle = PDRectangle(xs.min(), ys.min(),
                                        (xs.max() - xs.min()).coerceAtLeast(1f), (ys.max() - ys.min()).coerceAtLeast(1f))
                                    a.setInkList(arrayOf(item.points.flatMap { listOf(it.x, it.y) }.toFloatArray()))
                                    a.color = PDColor(floatArrayOf(0.85f, 0.2f, 0.2f), PDDeviceRGB.INSTANCE)
                                    a.constructAppearances(doc)
                                    pg.annotations = pg.annotations + a
                                }
                                is Pending.Highlight -> {
                                    val a = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
                                    val r = item.rect
                                    a.rectangle = r
                                    a.setQuadPoints(floatArrayOf(
                                        r.lowerLeftX, r.upperRightY, r.upperRightX, r.upperRightY,
                                        r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.lowerLeftY))
                                    a.color = PDColor(floatArrayOf(1f, 0.85f, 0.3f), PDDeviceRGB.INSTANCE)
                                    a.constructAppearances(doc)
                                    pg.annotations = pg.annotations + a
                                }
                                is Pending.Sign -> {
                                    val img = LosslessFactory.createFromImage(doc, item.bmp)
                                    val w = 160f; val h = w * item.bmp.height / item.bmp.width
                                    PDPageContentStream(doc, pg, PDPageContentStream.AppendMode.APPEND, true).use { cs ->
                                        cs.drawImage(img, item.x, item.y - h, w, h)
                                    }
                                }
                                is Pending.Shape -> {
                                    val color = PDColor(floatArrayOf(0.85f, 0.2f, 0.2f), PDDeviceRGB.INSTANCE)
                                    when (item.kind) {
                                        "line", "arrow" -> {
                                            val a = PDAnnotationLine()
                                            a.rectangle = PDRectangle(
                                                minOf(item.a.x, item.b.x), minOf(item.a.y, item.b.y),
                                                kotlin.math.abs(item.b.x - item.a.x).coerceAtLeast(1f),
                                                kotlin.math.abs(item.b.y - item.a.y).coerceAtLeast(1f))
                                            a.setLine(floatArrayOf(item.a.x, item.a.y, item.b.x, item.b.y))
                                            if (item.kind == "arrow") {
                                                a.setEndPointEndingStyle(PDAnnotationLine.LE_OPEN_ARROW)
                                            }
                                            a.color = color
                                            a.constructAppearances(doc)
                                            pg.annotations = pg.annotations + a
                                        }
                                        else -> {
                                            val a = PDAnnotationSquareCircle(
                                                if (item.kind == "circle")
                                                    PDAnnotationSquareCircle.SUB_TYPE_CIRCLE
                                                else PDAnnotationSquareCircle.SUB_TYPE_SQUARE)
                                            a.rectangle = PDRectangle(
                                                minOf(item.a.x, item.b.x), minOf(item.a.y, item.b.y),
                                                kotlin.math.abs(item.b.x - item.a.x).coerceAtLeast(2f),
                                                kotlin.math.abs(item.b.y - item.a.y).coerceAtLeast(2f))
                                            a.color = color
                                            a.constructAppearances(doc)
                                            pg.annotations = pg.annotations + a
                                        }
                                    }
                                }
                                is Pending.SnappedHighlight -> {
                                    val a = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
                                    val quads = item.quads
                                    if (quads.isNotEmpty()) {
                                        a.rectangle = PDRectangle(
                                            quads.minOf { it.lowerLeftX }, quads.minOf { it.lowerLeftY },
                                            quads.maxOf { it.upperRightX } - quads.minOf { it.lowerLeftX },
                                            quads.maxOf { it.upperRightY } - quads.minOf { it.lowerLeftY })
                                        a.setQuadPoints(quads.flatMap { r ->
                                            listOf(r.lowerLeftX, r.upperRightY, r.upperRightX, r.upperRightY,
                                                r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.lowerLeftY)
                                        }.toFloatArray())
                                        a.color = PDColor(floatArrayOf(1f, 0.85f, 0.3f), PDDeviceRGB.INSTANCE)
                                        a.constructAppearances(doc)
                                        pg.annotations = pg.annotations + a
                                    }
                                }
                                is Pending.Redact -> {
                                    val renderer = PDFRenderer(doc)
                                    if (pg.rotation != 0 || pg.cropBox.lowerLeftX != pg.mediaBox.lowerLeftX ||
                                        pg.cropBox.lowerLeftY != pg.mediaBox.lowerLeftY ||
                                        pg.cropBox.width != pg.mediaBox.width ||
                                        pg.cropBox.height != pg.mediaBox.height)
                                        error("Redact refuses rotated/cropped pages in this build")
                                    val dpi = minOf(200f, 3000f * 72f / maxOf(pg.mediaBox.width, pg.mediaBox.height))
                                    val bmp = renderer.renderImageWithDPI(item.page, dpi)
                                    val scaleX = bmp.width / pg.mediaBox.width
                                    val scaleY = bmp.height / pg.mediaBox.height
                                    val canvas = android.graphics.Canvas(bmp)
                                    val paint = android.graphics.Paint().apply {
                                        color = android.graphics.Color.BLACK }
                                    canvas.drawRect(
                                        item.rect.lowerLeftX * scaleX,
                                        bmp.height - item.rect.upperRightY * scaleY,
                                        item.rect.upperRightX * scaleX,
                                        bmp.height - item.rect.lowerLeftY * scaleY, paint)
                                    val img = JPEGFactory.createFromImage(doc, bmp, 0.9f)
                                    val newPage = PDPage(pg.mediaBox)
                                    PDPageContentStream(doc, newPage).use { cs ->
                                        cs.drawImage(img, 0f, 0f,
                                            pg.mediaBox.width, pg.mediaBox.height) }
                                    val pages = doc.pages
                                    pages.insertAfter(newPage, pg)
                                    pages.remove(pg)
                                }
                                is Pending.ReplaceText -> {
                                    PDPageContentStream(doc, pg,
                                        PDPageContentStream.AppendMode.APPEND, true).use { cs ->
                                        cs.setNonStrokingColor(1f, 1f, 1f)
                                        cs.addRect(item.rect.lowerLeftX, item.rect.lowerLeftY,
                                            item.rect.width, item.rect.height)
                                        cs.fill()
                                        cs.beginText()
                                        cs.setFont(PDType1Font.HELVETICA,
                                            (item.rect.height * 0.8f).coerceIn(8f, 24f))
                                        cs.setNonStrokingColor(0f, 0f, 0f)
                                        cs.newLineAtOffset(item.rect.lowerLeftX + 2f,
                                            item.rect.lowerLeftY + item.rect.height * 0.25f)
                                        cs.showText(winAnsiStampText(item.text).replace("\n"," ").take(200))
                                        cs.endText()
                                    }
                                }
                                is Pending.NewField -> {
                                    val catalog = doc.documentCatalog
                                    val form = catalog.acroForm ?: PDAcroForm(doc).also {
                                        catalog.acroForm = it }
                                    if (form.defaultResources == null) {
                                        val dr = com.tom_roush.pdfbox.pdmodel.PDResources()
                                        dr.put(com.tom_roush.pdfbox.cos.COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
                                        form.defaultResources = dr
                                    }
                                    if (form.defaultAppearance.isNullOrBlank())
                                        form.defaultAppearance = "/Helv 12 Tf 0 g"
                                    form.needAppearances = true
                                    val field = PDTextField(form)
                                    field.partialName = item.name
                                    field.defaultAppearance = "/Helv 12 Tf 0 g"
                                    val widget = field.widgets.firstOrNull()
                                        ?: PDAnnotationWidget().also { field.widgets = listOf(it) }
                                    widget.rectangle = item.rect
                                    widget.page = pg
                                    pg.annotations = pg.annotations + widget
                                    form.fields = form.fields + field
                                }
                                is Pending.Text -> {
                                    val clean = winAnsiStampText(item.text)
                                    PDPageContentStream(doc, pg, PDPageContentStream.AppendMode.APPEND, true).use { cs ->
                                        cs.beginText()
                                        cs.setFont(PDType1Font.HELVETICA, item.size)
                                        cs.setNonStrokingColor(0f, 0f, 0f)
                                        cs.setLeading(item.size * 1.25f)
                                        cs.newLineAtOffset(item.x, item.y)
                                        clean.split('\n').forEachIndexed { i, line ->
                                            if (i > 0) cs.newLine()
                                            if (line.isNotEmpty()) cs.showText(line)
                                        }
                                        cs.endText()
                                    }
                                }
                            }
                        }
                        // Existing annotation edits/deletes, identity
                        // checked; a mismatch skips that one change.
                        var annotSkipped = 0
                        val byPage = (deleteSnapshot.map { it.page } +
                            editSnapshot.keys.map { it.page }).toSet()
                        for (pgIndex in byPage) {
                            if (pgIndex !in 0 until doc.numberOfPages) continue
                            val pg = doc.getPage(pgIndex)
                            val current = pg.annotations.toMutableList()
                            for ((ref, newText) in editSnapshot.filterKeys { it.page == pgIndex }) {
                                val target = current.getOrNull(ref.index)
                                if (target != null && (target.subtype ?: "Annot") == ref.subtype &&
                                    rectKey(target.rectangle) == ref.rectKey &&
                                    (target.contents ?: "") == ref.contents) {
                                    target.contents = newText
                                } else annotSkipped++
                            }
                            val toDelete = deleteSnapshot.filter { it.page == pgIndex }
                                .sortedByDescending { it.index }
                            for (ref in toDelete) {
                                val target = current.getOrNull(ref.index)
                                if (target != null && (target.subtype ?: "Annot") == ref.subtype &&
                                    rectKey(target.rectangle) == ref.rectKey &&
                                    (target.contents ?: "") == ref.contents) {
                                    current.removeAt(ref.index)
                                } else annotSkipped++
                            }
                            pg.annotations = current
                        }
                        if (annotSkipped > 0) {
                            // Surfaced after save via msg suffix below.
                            System.setProperty("gryshelf.annotSkipped", annotSkipped.toString())
                        }
                        val form = doc.documentCatalog.acroForm
                        if (form != null && (fieldSnapshot.isNotEmpty() || flattenSnapshot)) {
                            var fieldSkipped = 0
                            for ((name, value) in fieldSnapshot) {
                                try {
                                    val f = form.getField(name) ?: continue
                                    if (f is PDCheckBox) { if (value == "true") f.check() else f.unCheck() }
                                    else f.setValue(value)
                                } catch (t: Throwable) { fieldSkipped++ }
                            }
                            if (fieldSkipped > 0) {
                                System.setProperty("gryshelf.fieldSkipped", fieldSkipped.toString())
                            }
                            if (flattenSnapshot) form.flatten()
                        }
                        doc.save(temp)
                    }
                    check(temp.length() > 0) { "empty output" }
                    val bak = File(file.parentFile, file.name + ".bak")
                    if (!bak.exists()) file.copyTo(bak)
                    check(temp.renameTo(file)) { "atomic rename failed" }
                    "Saved into PDF (original kept once as ${file.name}.bak)"
                } catch (t: Throwable) { "Save failed: ${t.message}" }
            }
            saving = false
            val skippedNotes = listOfNotNull(
                System.getProperty("gryshelf.annotSkipped")?.let {
                    System.clearProperty("gryshelf.annotSkipped")
                    "$it annotation change(s) skipped (changed on disk)" },
                System.getProperty("gryshelf.fieldSkipped")?.let {
                    System.clearProperty("gryshelf.fieldSkipped")
                    "$it form field(s) could not be set" },
            )
            msg = result + if (skippedNotes.isEmpty()) ""
                  else " (" + skippedNotes.joinToString("; ") + ")"
            if (result.startsWith("Saved")) {
                // Snapshot is a prefix (append-only); drop by count so
                // duplicate identical marks are not both cleared.
                pending = pending.drop(pendingSnapshot.size)
                fieldValues = fieldValues.filter { (k, v) -> fieldSnapshot[k] != v }
                annotDeletes = annotDeletes - deleteSnapshot
                annotEdits = annotEdits.filterKeys { it !in editSnapshot }
                if (flattenSnapshot) flatten = false
                reloadTick++
                if (thenClose) onClose()
            }
        }
    }

    // Page operations apply immediately to the file (atomic replace,
    // one-time .bak) so pending-mark page indices can never shift
    // under unsaved marks: unsaved marks must be saved first.
    // Race guard: the target page/dirty state are captured at entry,
    // input is blocked while saving (overlay below + handler guards),
    // and dirty/page are rechecked on the IO thread just before the
    // atomic rename. If anything slipped through (keyboard into a
    // focused field, in-progress gesture), the op aborts before the
    // file is replaced instead of shifting marks or clobbering nav.
    // Page/reload state is applied back on the main thread only.
    var extractTemp: Pair<File, String>? = null
    fun pageOp(op: String) {
        if (saving) return
        if (searching) { msg = "Wait for the search to finish, then change pages."; return }
        val opPage = page
        val wasDirty = dirty
        if (wasDirty && op != "extract") {
            msg = "Save your marks first, then change pages."
            return
        }
        saving = true
        scope.launch {
            // message, page to land on (-1 = stay), reload the render
            val outcome = withContext(Dispatchers.IO) {
                try {
                    if (op == "extract") {
                        val base = file.nameWithoutExtension
                        val dest = File(ctx.cacheDir, "extract-$base-p${opPage + 1}.pdf")
                        PDDocument.load(file).use { doc ->
                            if (doc.isEncrypted) error("Encrypted PDF: not supported in this build")
                            PDDocument().use { out ->
                                out.importPage(doc.getPage(opPage.coerceIn(0, doc.numberOfPages - 1)))
                                out.save(dest)
                            }
                        }
                        check(dest.length() > 0) { "empty output" }
                        extractTemp = dest to "$base-p${opPage + 1}.pdf"
                        return@withContext Triple(
                            "Extracted page ${opPage + 1}" +
                                if (wasDirty) " (unsaved marks not included)" else "", -1, false)
                    }
                    val temp = File(file.parentFile, ".gryshelf-pdf-" + file.name)
                    var newPage = opPage
                    PDDocument.load(file).use { doc ->
                        if (doc.isEncrypted) error("Encrypted PDF: not supported in this build")
                        val total = doc.numberOfPages
                        val idx = opPage.coerceIn(0, total - 1)
                        val pg = doc.getPage(idx)
                        when (op) {
                            "rotate" -> pg.rotation = (pg.rotation + 90) % 360
                            "delete" -> {
                                check(total > 1) { "Cannot delete the only page" }
                                doc.removePage(idx)
                                newPage = idx.coerceAtMost(total - 2)
                            }
                            "moveLeft" -> if (idx > 0) {
                                val prev = doc.getPage(idx - 1)
                                doc.pages.remove(pg); doc.pages.insertBefore(pg, prev)
                                newPage = idx - 1
                            }
                            "moveRight" -> if (idx < total - 1) {
                                val next = doc.getPage(idx + 1)
                                doc.pages.remove(pg); doc.pages.insertAfter(pg, next)
                                newPage = idx + 1
                            }
                            "insertBlank" -> {
                                doc.pages.insertAfter(PDPage(pg.mediaBox), pg)
                                newPage = idx + 1
                            }
                            "duplicate" -> {
                                val copy = doc.importPage(pg)
                                doc.pages.remove(copy); doc.pages.insertAfter(copy, pg)
                                newPage = idx + 1
                            }
                            else -> error("Unknown page operation")
                        }
                        doc.save(temp)
                    }
                    check(temp.length() > 0) { "empty output" }
                    // Recheck before replacing the file: new unsaved
                    // marks or a page change during the op abort it.
                    if (pending.isNotEmpty() || fieldValues.isNotEmpty() ||
                        annotDeletes.isNotEmpty() || annotEdits.isNotEmpty() ||
                        (flatten && fields.isNotEmpty()) || page != opPage) {
                        temp.delete()
                        return@withContext Triple(
                            "Page change cancelled: the document changed while it ran. " +
                                "Save your marks, then try again.", -1, false)
                    }
                    val bak = File(file.parentFile, file.name + ".bak")
                    if (!bak.exists()) file.copyTo(bak)
                    check(temp.renameTo(file)) { "atomic rename failed" }
                    Triple("Page operation saved (original kept once as ${file.name}.bak)",
                        newPage, true)
                } catch (t: Throwable) {
                    Triple("Page operation failed: ${t.message}", -1, false)
                }
            }
            saving = false; msg = outcome.first
            extractTemp?.let { (temp, suggested) ->
                extractTemp = null
                deliverPdf(temp, suggested, outcome.first + " to {name}")
            }
            if (outcome.third) {
                // Pagination changed: old search hits are stale.
                searchResults = emptyList()
                if (page == opPage && outcome.second >= 0) page = outcome.second
                reloadTick++
            }
        }
    }

    fun compressCopy() {
        if (saving || searching) return
        if (dirty) { msg = "Save your marks first, then compress."; return }
        saving = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val base = file.nameWithoutExtension
                    val dest = File(ctx.cacheDir, "compress-$base.pdf")
                    var downscaled = 0
                    PDDocument.load(file).use { doc ->
                        if (doc.isEncrypted) error("Encrypted PDF: not supported in this build")
                        for (pg in doc.pages) {
                            val res = pg.resources ?: continue
                            for (name in res.xObjectNames.toList()) {
                                try {
                                    val xo = res.getXObject(name)
                                    if (xo is PDImageXObject && maxOf(xo.width, xo.height) > 1600) {
                                        val bmp = xo.image
                                        val scale = 1600f / maxOf(bmp.width, bmp.height)
                                        val small = Bitmap.createScaledBitmap(bmp,
                                            (bmp.width * scale).toInt().coerceAtLeast(1),
                                            (bmp.height * scale).toInt().coerceAtLeast(1), true)
                                        res.put(name, JPEGFactory.createFromImage(doc, small, 0.72f))
                                        downscaled++
                                    }
                                } catch (t: Throwable) { /* keep original image */ }
                            }
                        }
                        doc.save(dest)
                    }
                    val before = file.length(); val after = dest.length()
                    if (after <= 0 || after >= before) {
                        dest.delete()
                        ("Already optimized: compressed copy was not smaller " +
                            "(${before / 1024} KB), nothing kept.") to null
                    } else {
                        ("Compressed copy {name}: ${before / 1024} KB to " +
                            "${after / 1024} KB" +
                            if (downscaled > 0) " ($downscaled image(s) downscaled)" else "") to
                            (dest to "$base-compressed.pdf")
                    }
                } catch (t: Throwable) { "Compress failed: ${t.message}" to null }
            }
            saving = false
            val deliver = result.second
            if (deliver != null) deliverPdf(deliver.first, deliver.second, result.first)
            else msg = result.first
        }
    }

    fun highlightAllMatches() {
        val query = searchQuery.trim()
        if (query.isEmpty() || searching || saving) return
        searching = true
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                try {
                    PDDocument.load(file).use { doc ->
                        if (doc.isEncrypted) return@use emptyList<Pending>()
                        val out = mutableListOf<Pending>()
                        for (i in 0 until minOf(doc.numberOfPages, 200)) {
                            if (doc.getPage(i).rotation % 360 != 0) continue
                            val pageHeight = doc.getPage(i).mediaBox.height
                            val quads = mutableListOf<PDRectangle>()
                            for (line in pageTextLines(doc, i)) {
                                val text = line.joinToString("") { it.unicode }
                                var from = 0
                                while (true) {
                                    val at = text.indexOf(query, from, ignoreCase = true)
                                    if (at < 0) break
                                    // Map char offset to positions
                                    // (a position may hold >1 char).
                                    var acc = 0; var startPos = -1; var endPos = -1
                                    line.forEachIndexed { pi, pos ->
                                        val len = pos.unicode.length.coerceAtLeast(1)
                                        if (startPos < 0 && at < acc + len) startPos = pi
                                        if (at + query.length <= acc + len && endPos < 0) endPos = pi
                                        acc += len
                                    }
                                    if (startPos >= 0 && endPos >= startPos) {
                                        quads += runRect(line.subList(startPos, endPos + 1), pageHeight)
                                    }
                                    from = at + query.length
                                    if (quads.size >= 200) break
                                }
                                if (quads.size >= 200) break
                            }
                            if (quads.isNotEmpty()) out += Pending.SnappedHighlight(i, quads)
                        }
                        out
                    }
                } catch (t: Throwable) { emptyList() }
            }
            searching = false
            if (found.isEmpty()) msg = "No text matches to highlight (scanned pages have no text)"
            else {
                pending = pending + found
                msg = "Highlighted matches on ${found.size} page(s). Save to write them in."
            }
        }
    }

    // Snap a dragged highlight rect to the words it covers.
    fun snapHighlight(pageIndex: Int, rect: PDRectangle) {
        if (searching || saving) return
        searching = true
        scope.launch {
            val quads = withContext(Dispatchers.IO) {
                try {
                    PDDocument.load(file).use { doc ->
                        if (pageIndex !in 0 until doc.numberOfPages) return@use emptyList()
                        // TextPosition coords are direction-adjusted;
                        // quad conversion assumes unrotated pages.
                        if (doc.getPage(pageIndex).rotation % 360 != 0) return@use emptyList()
                        val pageHeight = doc.getPage(pageIndex).mediaBox.height
                        // Rect is bottom-left origin; text lines are
                        // top-left. Convert the band.
                        val topBand = pageHeight - rect.upperRightY
                        val bottomBand = pageHeight - rect.lowerLeftY
                        pageTextLines(doc, pageIndex).mapNotNull { line ->
                            val covered = line.filter { pos ->
                                val cx = pos.xDirAdj + pos.widthDirAdj / 2f
                                val cy = pos.yDirAdj - pos.heightDir / 2f
                                cx in rect.lowerLeftX..rect.upperRightX &&
                                    cy in topBand..bottomBand
                            }
                            if (covered.isEmpty()) null else runRect(covered, pageHeight)
                        }
                    }
                } catch (t: Throwable) { emptyList() }
            }
            searching = false
            if (quads.isEmpty()) {
                pending = pending + Pending.Highlight(pageIndex, rect)
                msg = "No text under that area; plain highlight placed."
            } else {
                pending = pending + Pending.SnappedHighlight(pageIndex, quads)
                msg = "Highlight snapped to text. Save to write it in."
            }
        }
    }

    fun runSearch() {
        val query = searchQuery.trim()
        if (query.isEmpty() || searching || saving) return
        searching = true
        scope.launch {
            val hits = withContext(Dispatchers.IO) {
                try {
                    PDDocument.load(file).use { doc ->
                        if (doc.isEncrypted) return@use emptyList<Int>()
                        (0 until doc.numberOfPages).filter { i ->
                            val stripper = PDFTextStripper().apply {
                                sortByPosition = true
                                startPage = i + 1
                                endPage = i + 1
                            }
                            stripper.getText(doc).contains(query, ignoreCase = true)
                        }
                    }
                } catch (t: Throwable) { emptyList() }
            }
            searching = false
            searchResults = hits
            msg = if (hits.isEmpty()) "No pages contain \"$query\" (scanned pages have no text)"
                  else "Found on ${hits.size} page(s)"
        }
    }

    BackHandler { if (!saving) { if (dirty || searching) confirmClose = true else onClose() } }
    Box(Modifier.fillMaxSize().background(T.bg)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().padding(8.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                IconBtn(GIcon.Back, "Return") { if (dirty || searching) confirmClose = true else onClose() }
                Column(Modifier.weight(1f)) {
                    Txt(title + if (dirty) " •" else "", Tok.editorTitle, Paper, bold = true, maxLines = 1)
                }
                IconAction(GIcon.Save, if (saving) "Saving" else "Save", tint = if (dirty) T.accent else T.text2) { if (!saving) save(false) }
            }
            Hairline()
            // v0.8.2: mode icons pinned row (fits 360dp), page nav pinned right,
            // Undo appears left of nav; nothing essential scrolls off-screen.
            // Two fixed rows, no hidden horizontal scroll: Redact,
            // Field and Form were last in a 13-icon scroll row and
            // effectively unreachable on a phone-width screen.
            for (rowModes in listOf(
                    listOf("Note" to GIcon.Note, "Ink" to GIcon.Ink,
                        "Highlight" to GIcon.Highlight, "Text" to GIcon.Text,
                        "Redact" to GIcon.Square, "Field" to GIcon.Form,
                        "Form" to GIcon.Form),
                    listOf("Replace" to GIcon.Text, "Shape" to GIcon.Square,
                        "Sign" to GIcon.Sign, "Annots" to GIcon.List,
                        "Pages" to GIcon.Grid, "Search" to GIcon.Search))) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    for ((m, icon) in rowModes) {
                        Box(Modifier.weight(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            IconAction(icon, m, selected = mode == m, selectable = true, caption = false) {
                                if (!saving) {
                                    mode = m
                                    msg = when (m) {
                                        "Redact" -> "Drag a box over content to redact. Save removes it."
                                        "Field" -> "Drag a box to place a form field. Save writes it in."
                                        "Form" -> "Fill the form fields below."
                                        "Replace" -> "Drag a box over text to cover and retype it."
                                        else -> msg
                                    }
                                }
                            }
                        }
                    }
                    if (rowModes.size < 7) Spacer(Modifier.weight(1f))
                }
            }
            Row(Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (pending.isNotEmpty()) IconAction(GIcon.Undo, "Undo") { if (!saving) pending = pending.dropLast(1) }
                Spacer(Modifier.weight(1f))
                IconAction(GIcon.ZoomOut, "Zoom out", caption = false, enabled = zoom > 1f) {
                    zoom = when { zoom > 2f -> 2f; zoom > 1.5f -> 1.5f; else -> 1f }
                }
                Txt("${(zoom * 100).toInt()}%", 12, Dim, maxLines = 1)
                IconAction(GIcon.ZoomIn, "Zoom in", caption = false, enabled = zoom < 3f) {
                    zoom = when { zoom < 1.5f -> 1.5f; zoom < 2f -> 2f; else -> 3f }
                }
                IconAction(GIcon.Back, "Prev", caption = false, enabled = page > 0 && !saving) { if (!saving && page > 0) page-- }
                Txt("${page + 1}/$count", 12, Dim, maxLines = 1)
                IconAction(GIcon.Chevron, "Next", caption = false, enabled = page + 1 < count && !saving) { if (!saving && page + 1 < count) page++ }
            }
            Hairline()
            Txt(if (msg.isBlank()) mode else "$mode - $msg", 12, T.text2)
            Spacer(Modifier.height(6.dp))
            if (mode == "Form") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (fields.isEmpty()) Txt("No fillable form fields in this PDF.", 14, Dim)
                    for ((name, value, isCheck) in fields) {
                        Txt(name, 12, Dim)
                        if (isCheck) {
                            val checked = (fieldValues[name] ?: value) == "true" ||
                                (fieldValues[name] == null && value.isNotBlank() && value != "Off")
                            IconAction(if (checked) GIcon.Check else GIcon.Square,
                                if (checked) "Checked" else "Unchecked",
                                tint = if (checked) T.accent else T.text2) {
                                if (!saving) fieldValues = fieldValues + (name to (!checked).toString())
                            }
                        } else {
                            var draft by remember(name) { mutableStateOf(fieldValues[name] ?: value) }
                            Column {
                                BasicTextField(draft, { if (!saving) { draft = it; fieldValues = fieldValues + (name to it) } },
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 12.dp)
                                        .semantics { contentDescription = "Form field $name" },
                                    textStyle = TextStyle(color = T.text, fontSize = 14.sp),
                                    cursorBrush = SolidColor(T.text))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(T.outlineStrong))
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    if (fields.isNotEmpty()) DialogIconAction(GIcon.Doc,
                        if (flatten) "Flatten on save: yes" else "Flatten on save: no",
                        tint = if (flatten) T.accent else T.text) { if (!saving) flatten = !flatten }
                }
            } else if (mode == "Pages") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Txt("Page ${page + 1} of $count. Page changes save immediately" +
                        " (original kept once as .bak). Save marks first.", 13, T.text2)
                    Spacer(Modifier.height(10.dp))
                    DialogIconAction(GIcon.Rotate, "Rotate page") { pageOp("rotate") }
                    DialogIconAction(GIcon.Back, "Move page left",
                        tint = if (page > 0) T.text else T.text3) { pageOp("moveLeft") }
                    DialogIconAction(GIcon.Chevron, "Move page right",
                        tint = if (page + 1 < count) T.text else T.text3) { pageOp("moveRight") }
                    DialogIconAction(GIcon.Plus, "Insert blank page after") { pageOp("insertBlank") }
                    DialogIconAction(GIcon.Copy, "Duplicate page") { pageOp("duplicate") }
                    DialogIconAction(GIcon.Share, "Extract page as new PDF") { pageOp("extract") }
                    DialogIconAction(GIcon.Trash, "Delete page", tint = T.danger) {
                        if (count > 1) confirmDeletePage = true
                        else msg = "Cannot delete the only page"
                    }
                    DialogIconAction(GIcon.Doc, "Compress copy (smaller PDF)") { compressCopy() }
                    Spacer(Modifier.height(12.dp))
                    Txt("Pages", 13, T.text2, bold = true)
                    Spacer(Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items((0 until count).toList()) { i ->
                            var thumb by remember(i, reloadTick) { mutableStateOf<Bitmap?>(null) }
                            LaunchedEffect(i, reloadTick) {
                                thumb = withContext(Dispatchers.IO) {
                                    var fd: ParcelFileDescriptor? = null
                                    var renderer: PdfRenderer? = null
                                    var pg: PdfRenderer.Page? = null
                                    try {
                                        fd = ParcelFileDescriptor.open(
                                            file, ParcelFileDescriptor.MODE_READ_ONLY)
                                        renderer = PdfRenderer(fd)
                                        pg = renderer.openPage(i)
                                        val w = 144
                                        val h = (w.toFloat() * pg.height / pg.width)
                                            .toInt().coerceIn(1, 400)
                                        val bmp = Bitmap.createBitmap(
                                            w, h, Bitmap.Config.ARGB_8888)
                                        bmp.eraseColor(android.graphics.Color.WHITE)
                                        pg.render(bmp, null, null,
                                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        bmp
                                    } catch (t: Throwable) { null } finally {
                                        try { pg?.close() } catch (_: Throwable) {}
                                        try { renderer?.close() } catch (_: Throwable) {}
                                        try { fd?.close() } catch (_: Throwable) {}
                                    }
                                }
                            }
                            Column(
                                Modifier.clickable { if (!saving) page = i }
                                    .semantics { contentDescription = "Go to page ${i + 1}" },
                                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                val t = thumb
                                if (t != null) Image(t.asImageBitmap(), "Page ${i + 1}",
                                    Modifier.width(72.dp)
                                        .border(if (i == page) 2.dp else 1.dp,
                                            if (i == page) T.accent else T.outlineStrong),
                                    contentScale = ContentScale.FillWidth)
                                else Box(Modifier.width(72.dp).height(96.dp).background(T.s2))
                                Txt("${i + 1}", 11, if (i == page) T.accent else Dim)
                            }
                        }
                    }
                    if (outline.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Txt("Outline", 13, T.text2, bold = true)
                        Spacer(Modifier.height(6.dp))
                        for ((label, idx) in outline) {
                            DialogIconAction(GIcon.Doc,
                                label + if (idx >= 0) "  (p.${idx + 1})" else "") {
                                if (!saving && idx >= 0) { page = idx; mode = "Note" }
                            }
                        }
                    }
                }
            } else if (mode == "Search") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Txt("Search text in this PDF. Scanned pages have no text layer.",
                        13, T.text2)
                    Spacer(Modifier.height(10.dp))
                    Column {
                        BasicTextField(searchQuery, { if (!saving) searchQuery = it },
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .padding(vertical = 12.dp)
                                .semantics { contentDescription = "Search text" },
                            textStyle = TextStyle(color = T.text, fontSize = 15.sp),
                            cursorBrush = SolidColor(T.accent), singleLine = true)
                        Box(Modifier.fillMaxWidth().height(1.dp).background(T.outlineStrong))
                    }
                    Spacer(Modifier.height(8.dp))
                    DialogIconAction(GIcon.Search,
                        if (searching) "Searching..." else "Find",
                        tint = T.accent, bold = true) { runSearch() }
                    DialogIconAction(GIcon.Highlight,
                        "Highlight all matches (snapped to text)") { highlightAllMatches() }
                    Spacer(Modifier.height(8.dp))
                    for (hit in searchResults) {
                        DialogIconAction(GIcon.Doc, "Page ${hit + 1}") {
                            if (!saving) { page = hit; mode = "Note" }
                        }
                    }
                }
            } else if (mode == "Annots") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Txt("Annotations on page ${page + 1}. Edits and deletes " +
                        "apply on Save and are identity-checked.", 13, T.text2)
                    Spacer(Modifier.height(10.dp))
                    if (annots.isEmpty()) Txt("No annotations on this page.", 14, Dim)
                    for (ref in annots) {
                        val queuedDelete = ref in annotDeletes
                        val edited = annotEdits[ref]
                        Txt("${ref.subtype}" +
                            (if (queuedDelete) "  (delete queued)" else "") +
                            (if (edited != null) "  (edited)" else ""), 13, T.text, bold = true)
                        val shown = edited ?: ref.contents
                        if (shown.isNotBlank()) Txt(shown, 13, T.text2)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            DialogIconAction(GIcon.Pencil, "Edit text") {
                                if (!saving && !queuedDelete) {
                                    annotEditTarget = ref
                                    annotEditText = edited ?: ref.contents
                                }
                            }
                            DialogIconAction(GIcon.Trash,
                                if (queuedDelete) "Undo delete" else "Delete",
                                tint = T.danger) {
                                if (!saving) {
                                    if (!queuedDelete) annotEdits = annotEdits - ref
                                    annotDeletes =
                                        if (queuedDelete) annotDeletes - ref
                                        else annotDeletes + ref
                                }
                            }
                        }
                        Hairline()
                        Spacer(Modifier.height(6.dp))
                    }
                }
            } else {
                if (mode == "Shape") Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((kind, label) in listOf("rect" to "Rectangle", "circle" to "Circle",
                            "line" to "Line", "arrow" to "Arrow")) {
                        DialogIconAction(GIcon.Square, label,
                            tint = if (shapeKind == kind) T.accent else T.text,
                            bold = shapeKind == kind) { shapeKind = kind }
                    }
                    Txt("Drag on the page", 12, Dim)
                }
                Box(Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())) {
                    val bmp = bitmap
                    val screenW = androidx.compose.ui.platform.LocalConfiguration.current
                        .screenWidthDp.dp
                    if (bmp != null) Box(Modifier.width(screenW * zoom - 16.dp)
                        .onSizeChanged { boxSize = it }) {
                        Image(bmp.asImageBitmap(), "PDF page ${page + 1}",
                            Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                        Canvas(Modifier.matchParentSize()
                            .pointerInput(mode, page) {
                                detectTapGestures(onTap = { o ->
                                    if (saving) return@detectTapGestures
                                    when (mode) {
                                        "Note" -> { noteAt = toPdf(o); noteText = "" }
                                        "Text" -> { textAt = toPdf(o); textDraft = "" }
                                        "Sign" -> {
                                            if (signStrokes.isEmpty()) msg = "Draw your signature in the pad below first"
                                            else {
                                                val sig = renderSignature(signStrokes)
                                                val p = toPdf(o)
                                                pending = pending + Pending.Sign(page, p.x, p.y, sig)
                                                msg = "Signature placed. Save to write it in."
                                            }
                                        }
                                    }
                                })
                            }
                            .pointerInput(mode, page) {
                                detectDragGestures(
                                    onDragStart = { o ->
                                        if (saving) return@detectDragGestures
                                        if (mode == "Ink") inkDraft = listOf(toPdf(o))
                                        if (mode == "Highlight") hlDraft = toPdf(o) to toPdf(o)
                                        if (mode in listOf("Shape","Redact","Replace","Field")) shapeDraft = toPdf(o) to toPdf(o)
                                    },
                                    onDrag = { change, _ ->
                                        if (mode == "Ink") inkDraft = inkDraft + toPdf(change.position)
                                        if (mode == "Highlight") hlDraft = hlDraft?.copy(second = toPdf(change.position))
                                        if (mode in listOf("Shape","Redact","Replace","Field")) shapeDraft = shapeDraft?.copy(second = toPdf(change.position))
                                    },
                                    onDragEnd = {
                                        if (mode == "Ink" && inkDraft.size > 1) {
                                            pending = pending + Pending.Ink(page, inkDraft)
                                        }
                                        if (mode == "Highlight") hlDraft?.let { (a, b) ->
                                            val r = PDRectangle(minOf(a.x, b.x), minOf(a.y, b.y),
                                                kotlin.math.abs(b.x - a.x).coerceAtLeast(2f),
                                                kotlin.math.abs(b.y - a.y).coerceAtLeast(2f))
                                            // Snap to covered words; falls
                                            // back to plain rect if no text.
                                            snapHighlight(page, r)
                                        }
                                        if (mode in listOf("Redact","Replace","Field")) shapeDraft?.let { (a, b) ->
                                            if (kotlin.math.abs(b.x - a.x) < 12f ||
                                                kotlin.math.abs(b.y - a.y) < 12f) {
                                                msg = "Drag a bigger box"
                                                return@let
                                            }
                                            val r = PDRectangle(minOf(a.x, b.x), minOf(a.y, b.y),
                                                kotlin.math.abs(b.x - a.x),
                                                kotlin.math.abs(b.y - a.y))
                                            when (mode) {
                                                "Redact" -> { pending = pending + Pending.Redact(page, r)
                                                    msg = "Redaction marked. Save rasterizes this page, drops its annotations/links, removes underlying content. Original .bak remains beside file." }
                                                "Field" -> { pending = pending + Pending.NewField(page, r,
                                                    "Field" + System.currentTimeMillis())
                                                    msg = "Form field placed. Save to write it in." }
                                                else -> { replaceRect = r; replaceText = "" }
                                            }
                                        }
                                        if (mode == "Shape") shapeDraft?.let { (a, b) ->
                                            if (kotlin.math.abs(b.x - a.x) > 2f ||
                                                kotlin.math.abs(b.y - a.y) > 2f) {
                                                pending = pending + Pending.Shape(
                                                    page, shapeKind, a, b)
                                                msg = "Shape placed. Save to write it in."
                                            }
                                        }
                                        inkDraft = emptyList(); hlDraft = null; shapeDraft = null
                                    },
                                )
                            }) {
                            for (item in pending.filter { it.page == page }) when (item) {
                                is Pending.Note -> drawCircle(T.accent, 10f, toScreen(Offset(item.x, item.y)))
                                is Pending.Ink -> drawPath(pathOf(item.points.map { toScreen(it) }),
                                    Color(0xFFD93333), style = Stroke(3f))
                                is Pending.Highlight -> {
                                    val tl = toScreen(Offset(item.rect.lowerLeftX, item.rect.upperRightY))
                                    val br = toScreen(Offset(item.rect.upperRightX, item.rect.lowerLeftY))
                                    drawRect(Color(0x66FFD84D), tl, Size(br.x - tl.x, br.y - tl.y))
                                }
                                is Pending.Sign -> drawRect(T.accent, toScreen(Offset(item.x, item.y)),
                                    Size(160f * boxSize.width / pagePts.width, 60f), style = Stroke(2f))
                                is Pending.Shape -> {
                                    val a = toScreen(item.a); val b = toScreen(item.b)
                                    val tl = Offset(minOf(a.x, b.x), minOf(a.y, b.y))
                                    val sz = Size(kotlin.math.abs(b.x - a.x),
                                        kotlin.math.abs(b.y - a.y))
                                    when (item.kind) {
                                        "circle" -> drawOval(Color(0xFFD93333), tl, sz, style = Stroke(3f))
                                        "line", "arrow" -> {
                                            drawLine(Color(0xFFD93333), a, b, strokeWidth = 3f)
                                            if (item.kind == "arrow") {
                                                drawCircle(Color(0xFFD93333), 6f, b)
                                            }
                                        }
                                        else -> drawRect(Color(0xFFD93333), tl, sz, style = Stroke(3f))
                                    }
                                }
                                is Pending.SnappedHighlight -> {
                                    for (r in item.quads) {
                                        val tl = toScreen(Offset(r.lowerLeftX, r.upperRightY))
                                        val br = toScreen(Offset(r.upperRightX, r.lowerLeftY))
                                        drawRect(Color(0x66FFD84D), tl,
                                            Size(br.x - tl.x, br.y - tl.y))
                                    }
                                }
                                is Pending.Redact -> {
                                    val tl = toScreen(Offset(item.rect.lowerLeftX, item.rect.upperRightY))
                                    val br = toScreen(Offset(item.rect.upperRightX, item.rect.lowerLeftY))
                                    drawRect(Color.Black, tl, Size(br.x - tl.x, br.y - tl.y))
                                }
                                is Pending.ReplaceText -> {
                                    val tl = toScreen(Offset(item.rect.lowerLeftX, item.rect.upperRightY))
                                    val br = toScreen(Offset(item.rect.upperRightX, item.rect.lowerLeftY))
                                    drawRect(Color.White, tl, Size(br.x - tl.x, br.y - tl.y))
                                    drawRect(T.accent, tl, Size(br.x - tl.x, br.y - tl.y), style = Stroke(2f))
                                }
                                is Pending.NewField -> {
                                    val tl = toScreen(Offset(item.rect.lowerLeftX, item.rect.upperRightY))
                                    val br = toScreen(Offset(item.rect.upperRightX, item.rect.lowerLeftY))
                                    drawRect(T.accent, tl, Size(br.x - tl.x, br.y - tl.y), style = Stroke(2f))
                                }
                                is Pending.Text -> {
                                    val at = toScreen(Offset(item.x, item.y))
                                    val px = item.size * boxSize.width / pagePts.width
                                    drawIntoCanvas { canvas ->
                                        val paint = android.graphics.Paint(
                                            android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                            color = android.graphics.Color.BLACK
                                            textSize = px
                                        }
                                        winAnsiStampText(item.text).split('\n').forEachIndexed { i, line ->
                                            canvas.nativeCanvas.drawText(
                                                line, at.x, at.y + i * px * 1.25f, paint)
                                        }
                                    }
                                }
                            }
                            if (inkDraft.size > 1) drawPath(pathOf(inkDraft.map { toScreen(it) }),
                                Color(0xFFD93333), style = Stroke(3f))
                            hlDraft?.let { (a, b) ->
                                val tl = toScreen(Offset(minOf(a.x, b.x), maxOf(a.y, b.y)))
                                val br = toScreen(Offset(maxOf(a.x, b.x), minOf(a.y, b.y)))
                                drawRect(Color(0x66FFD84D), tl, Size(br.x - tl.x, br.y - tl.y))
                            }
                            shapeDraft?.let { (a, b) ->
                                val sa = toScreen(a); val sb = toScreen(b)
                                val tl = Offset(minOf(sa.x, sb.x), minOf(sa.y, sb.y))
                                val sz = Size(kotlin.math.abs(sb.x - sa.x),
                                    kotlin.math.abs(sb.y - sa.y))
                                when (shapeKind) {
                                    "circle" -> drawOval(Color(0xFFD93333), tl, sz, style = Stroke(3f))
                                    "line", "arrow" -> drawLine(Color(0xFFD93333), sa, sb, strokeWidth = 3f)
                                    else -> drawRect(Color(0xFFD93333), tl, sz, style = Stroke(3f))
                                }
                            }
                        }
                    } else Txt("Rendering page...", 14, Dim)
                }
                if (mode == "Sign") {
                    Box(Modifier.fillMaxWidth().height(140.dp).background(Color.White)) {
                        Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { signDraft = listOf(it) },
                                onDrag = { change, _ -> signDraft = signDraft + change.position },
                                onDragEnd = { if (signDraft.size > 1) signStrokes = signStrokes + listOf(signDraft); signDraft = emptyList() },
                            )
                        }) {
                            for (stroke in signStrokes) drawPath(pathOf(stroke), Color.Black, style = Stroke(4f))
                            if (signDraft.size > 1) drawPath(pathOf(signDraft), Color.Black, style = Stroke(4f))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DialogIconAction(GIcon.Trash, "Clear signature", tint = T.danger) { if (!saving) signStrokes = emptyList() }
                    }
                }
            }
        }
        noteAt?.let { at ->
            DialogueWindow("Note", onDismiss = { noteAt = null }) {
                Spacer(Modifier.height(10.dp))
                Column {
                    BasicTextField(noteText, { if (!saving) noteText = it },
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp)
                            .semantics { contentDescription = "Note text" },
                        textStyle = TextStyle(color = T.text, fontSize = 14.sp),
                        cursorBrush = SolidColor(T.text))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(T.outlineStrong))
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { noteAt = null }
                    DialogIconAction(GIcon.Check, "OK", tint = T.accent, bold = true) {
                        if (noteText.isNotBlank() && !saving) pending = pending + Pending.Note(page, at.x, at.y, noteText)
                        noteAt = null
                    }
                }
            }
        }
        textAt?.let { at ->
            DialogueWindow("Add text", onDismiss = { textAt = null }) {
                Spacer(Modifier.height(10.dp))
                Column {
                    BasicTextField(textDraft, { if (!saving) textDraft = it },
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp)
                            .semantics { contentDescription = "Text to add" },
                        textStyle = TextStyle(color = T.text, fontSize = 14.sp),
                        cursorBrush = SolidColor(T.text))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(T.outlineStrong))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (size in listOf(12f, 14f, 18f, 24f)) {
                        DialogIconAction(GIcon.Text, "${size.toInt()}pt",
                            tint = if (textSize == size) T.accent else T.text) {
                            textSize = size
                        }
                    }
                }
                Txt("Added on top of the page. Existing PDF text is not edited.",
                    12, T.text2)
                val stampPreview = winAnsiStampText(textDraft)
                if (stampPreview != textDraft) {
                    Txt("Some characters cannot save in this font and become ?. " +
                        "It will save as: $stampPreview", 12, T.accent)
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { textAt = null }
                    DialogIconAction(GIcon.Check, "Add", tint = T.accent, bold = true) {
                        if (textDraft.isNotBlank() && !saving) {
                            val clean = winAnsiStampText(textDraft)
                            pending = pending + Pending.Text(page, at.x, at.y, clean, textSize)
                            msg = if (clean != textDraft)
                                "Text placed (unsupported characters became ?). Save to write it in."
                            else "Text placed. Save to write it in."
                        }
                        textAt = null
                    }
                }
            }
        }
        replaceRect?.let { rect ->
            DialogueWindow("Replace text", onDismiss = { replaceRect = null }) {
                Spacer(Modifier.height(10.dp))
                Txt("Cover-and-retype: old text is covered, new text stamped. Use Redact to remove content.", 12, T.text2)
                Column {
                    BasicTextField(replaceText, { if (!saving) replaceText = it },
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 10.dp)
                            .semantics { contentDescription = "Replacement text" },
                        textStyle = TextStyle(color = T.text, fontSize = 14.sp),
                        cursorBrush = SolidColor(T.text))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(T.outlineStrong))
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { replaceRect = null }
                    DialogIconAction(GIcon.Check, "Replace", tint = T.accent, bold = true) {
                        if (replaceText.isNotBlank() && !saving) {
                            pending = pending + Pending.ReplaceText(page, rect, replaceText)
                            msg = "Replacement placed. Save to write it in."
                        }
                        replaceRect = null
                    }
                }
            }
        }
        annotEditTarget?.let { ref ->
            DialogueWindow("Edit annotation text", onDismiss = { annotEditTarget = null }) {
                Spacer(Modifier.height(10.dp))
                Column {
                    BasicTextField(annotEditText, { if (!saving) annotEditText = it },
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 10.dp)
                            .semantics { contentDescription = "Annotation text" },
                        textStyle = TextStyle(color = T.text, fontSize = 14.sp),
                        cursorBrush = SolidColor(T.text))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(T.outlineStrong))
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { annotEditTarget = null }
                    DialogIconAction(GIcon.Check, "Queue edit", tint = T.accent, bold = true) {
                        if (!saving) annotEdits = annotEdits + (ref to annotEditText)
                        annotEditTarget = null
                        msg = "Annotation edit queued. Save to apply."
                    }
                }
            }
        }
        if (confirmDeletePage) {
            DialogueWindow("Delete page",
                "Delete page ${page + 1} of $count? This saves immediately." +
                    " The original is kept once as ${file.name}.bak",
                onDismiss = { confirmDeletePage = false }) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { confirmDeletePage = false }
                    Spacer(Modifier.width(10.dp))
                    DialogIconAction(GIcon.Trash, "Delete", tint = T.danger) {
                        confirmDeletePage = false; pageOp("delete")
                    }
                }
            }
        }
        if (confirmClose) {
            DialogueWindow("Unsaved marks",
                "Save annotations and form values into the PDF before closing?",
                onDismiss = { confirmClose = false }) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    DialogIconAction(GIcon.Close, "Cancel") { confirmClose = false }
                    Spacer(Modifier.width(10.dp))
                    DialogIconAction(GIcon.Trash, "Discard", tint = T.danger) { confirmClose = false; onClose() }
                    Spacer(Modifier.width(10.dp))
                    DialogIconAction(GIcon.Save, "Save", tint = T.accent, bold = true) { confirmClose = false; save(true) }
                }
            }
        }
        // Input block while a save/page op rewrites the file: without
        // it, marks/nav/mode changes land mid-op and page indices
        // shift under them. Consumes every pointer event on top of
        // all content and dialogs; handler guards cover keyboard.
        if (saving) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    }
                }
                .semantics { contentDescription = "Working, input blocked" },
                contentAlignment = androidx.compose.ui.Alignment.Center) {
                Txt("Working...", 14, Paper, bold = true)
            }
        }
    }
}

private fun pathOf(points: List<Offset>): Path = Path().apply {
    if (points.isEmpty()) return@apply
    moveTo(points[0].x, points[0].y)
    for (p in points.drop(1)) lineTo(p.x, p.y)
}

private fun renderSignature(strokes: List<List<Offset>>): Bitmap {
    val all = strokes.flatten()
    val minX = all.minOf { it.x }; val minY = all.minOf { it.y }
    val w = (all.maxOf { it.x } - minX).toInt().coerceIn(10, 1200)
    val h = (all.maxOf { it.y } - minY).toInt().coerceIn(10, 600)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK; strokeWidth = 4f
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    }
    for (stroke in strokes) {
        val path = android.graphics.Path()
        stroke.forEachIndexed { i, p ->
            if (i == 0) path.moveTo(p.x - minX, p.y - minY) else path.lineTo(p.x - minX, p.y - minY)
        }
        canvas.drawPath(path, paint)
    }
    return bmp
}
