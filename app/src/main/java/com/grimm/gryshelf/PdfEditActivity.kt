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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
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
}

class PdfEditActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("file") ?: run { finish(); return }
        val title = intent.getStringExtra("title") ?: File(path).name
        val file = File(path)
        PDFBoxResourceLoader.init(applicationContext)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = T.bg, surface = T.s1, onSurface = T.text,
                primary = T.text, onPrimary = T.bg)) {
                PdfEditScreen(file, title) { finish() }
            }
        }
    }
}

@Composable
private fun PdfEditScreen(file: File, title: String, onClose: () -> Unit) {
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
    val dirty = pending.isNotEmpty() || fieldValues.isNotEmpty()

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

    LaunchedEffect(file, page) {
        val r = withContext(Dispatchers.IO) {
            try {
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = PdfRenderer(fd)
                count = renderer.pageCount
                val p = renderer.openPage(page.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0)))
                val w = 1080; val h = (w.toFloat() * p.height / p.width).toInt().coerceAtMost(3200)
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
    LaunchedEffect(file) {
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

    fun save(thenClose: Boolean) {
        saving = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val temp = File(file.parentFile, ".gryshelf-pdf-" + file.name)
                    PDDocument.load(file).use { doc ->
                        if (doc.isEncrypted) error("Encrypted PDF: not supported in this build")
                        for (item in pending) {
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
                            }
                        }
                        val form = doc.documentCatalog.acroForm
                        if (form != null && fieldValues.isNotEmpty()) {
                            for ((name, value) in fieldValues) {
                                val f = form.getField(name) ?: continue
                                if (f is PDCheckBox) { if (value == "true") f.check() else f.unCheck() }
                                else f.setValue(value)
                            }
                            if (flatten) form.flatten()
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
            saving = false; msg = result
            if (result.startsWith("Saved")) {
                pending = emptyList(); fieldValues = emptyMap()
                if (thenClose) onClose()
            }
        }
    }

    BackHandler { if (dirty) confirmClose = true else onClose() }
    Box(Modifier.fillMaxSize().background(T.bg)) {
        Column(Modifier.fillMaxSize().padding(8.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                IconBtn(GIcon.Back, "Return") { if (dirty) confirmClose = true else onClose() }
                Column(Modifier.weight(1f)) {
                    Txt(title + if (dirty) " •" else "", Tok.editorTitle, Paper, bold = true, maxLines = 1)
                }
                Btn(if (saving) "Saving..." else "Save", fill = dirty) { if (!saving) save(false) }
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Tok.toolbarRadius))
                .background(T.s1).border(1.dp, T.outline, RoundedCornerShape(Tok.toolbarRadius))
                .horizontalScroll(rememberScrollState()).padding(Tok.toolbarPad),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                for (m in listOf("Note", "Ink", "Highlight", "Sign", "Form")) {
                    Btn(m, fill = mode == m) { mode = m }
                }
                Spacer(Modifier.width(8.dp))
                Btn("Prev") { if (page > 0) page-- }
                Txt(" ${page + 1} / $count ", 13, Dim)
                Btn("Next") { if (page + 1 < count) page++ }
                if (pending.isNotEmpty()) Btn("Undo mark") { pending = pending.dropLast(1) }
            }
            Txt(msg, 12, T.text2)
            Spacer(Modifier.height(6.dp))
            if (mode == "Form") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (fields.isEmpty()) Txt("No fillable form fields in this PDF.", 14, Dim)
                    for ((name, value, isCheck) in fields) {
                        Txt(name, 12, Dim)
                        if (isCheck) {
                            val checked = (fieldValues[name] ?: value) == "true" ||
                                (fieldValues[name] == null && value.isNotBlank() && value != "Off")
                            Btn(if (checked) "Checked" else "Unchecked", fill = checked) {
                                fieldValues = fieldValues + (name to (!checked).toString())
                            }
                        } else {
                            var draft by remember(name) { mutableStateOf(fieldValues[name] ?: value) }
                            BasicTextField(draft, { draft = it; fieldValues = fieldValues + (name to it) },
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).background(T.s2, RoundedCornerShape(10.dp))
                                    .border(1.dp, T.outline, RoundedCornerShape(10.dp)).padding(12.dp)
                                    .semantics { contentDescription = "Form field $name" },
                                textStyle = TextStyle(color = T.text, fontSize = 14.sp),
                                cursorBrush = SolidColor(T.accent))
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    if (fields.isNotEmpty()) Btn(if (flatten) "Flatten on save: yes" else "Flatten on save: no",
                        fill = flatten) { flatten = !flatten }
                }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    val bmp = bitmap
                    if (bmp != null) Box(Modifier.fillMaxWidth().onSizeChanged { boxSize = it }) {
                        Image(bmp.asImageBitmap(), "PDF page ${page + 1}",
                            Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                        Canvas(Modifier.matchParentSize()
                            .pointerInput(mode, page) {
                                detectTapGestures(onTap = { o ->
                                    when (mode) {
                                        "Note" -> { noteAt = toPdf(o); noteText = "" }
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
                                        if (mode == "Ink") inkDraft = listOf(toPdf(o))
                                        if (mode == "Highlight") hlDraft = toPdf(o) to toPdf(o)
                                    },
                                    onDrag = { change, _ ->
                                        if (mode == "Ink") inkDraft = inkDraft + toPdf(change.position)
                                        if (mode == "Highlight") hlDraft = hlDraft?.copy(second = toPdf(change.position))
                                    },
                                    onDragEnd = {
                                        if (mode == "Ink" && inkDraft.size > 1) {
                                            pending = pending + Pending.Ink(page, inkDraft)
                                        }
                                        if (mode == "Highlight") hlDraft?.let { (a, b) ->
                                            val r = PDRectangle(minOf(a.x, b.x), minOf(a.y, b.y),
                                                kotlin.math.abs(b.x - a.x).coerceAtLeast(2f),
                                                kotlin.math.abs(b.y - a.y).coerceAtLeast(2f))
                                            pending = pending + Pending.Highlight(page, r)
                                        }
                                        inkDraft = emptyList(); hlDraft = null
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
                            }
                            if (inkDraft.size > 1) drawPath(pathOf(inkDraft.map { toScreen(it) }),
                                Color(0xFFD93333), style = Stroke(3f))
                            hlDraft?.let { (a, b) ->
                                val tl = toScreen(Offset(minOf(a.x, b.x), maxOf(a.y, b.y)))
                                val br = toScreen(Offset(maxOf(a.x, b.x), minOf(a.y, b.y)))
                                drawRect(Color(0x66FFD84D), tl, Size(br.x - tl.x, br.y - tl.y))
                            }
                        }
                    } else Txt("Rendering page...", 14, Dim)
                }
                if (mode == "Sign") {
                    Box(Modifier.fillMaxWidth().height(140.dp).background(Color.White, RoundedCornerShape(12.dp))) {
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
                        Btn("Clear signature") { signStrokes = emptyList() }
                    }
                }
            }
        }
        noteAt?.let { at ->
            Box(Modifier.fillMaxSize().background(Color(0xCC000000)).clickable { noteAt = null },
                contentAlignment = androidx.compose.ui.Alignment.Center) {
                Column(Modifier.padding(24.dp).background(T.s1, RoundedCornerShape(16.dp))
                    .border(1.dp, T.outline, RoundedCornerShape(16.dp)).padding(20.dp)) {
                    Txt("Note", 16, Paper, bold = true)
                    Spacer(Modifier.height(10.dp))
                    BasicTextField(noteText, { noteText = it },
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).background(T.s2, RoundedCornerShape(10.dp))
                            .border(1.dp, T.outline, RoundedCornerShape(10.dp)).padding(12.dp)
                            .semantics { contentDescription = "Note text" },
                        textStyle = TextStyle(color = T.text, fontSize = 14.sp),
                        cursorBrush = SolidColor(T.accent))
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn("Add note", fill = true) {
                            if (noteText.isNotBlank()) pending = pending + Pending.Note(page, at.x, at.y, noteText)
                            noteAt = null
                        }
                        Btn("Cancel") { noteAt = null }
                    }
                }
            }
        }
        if (confirmClose) {
            Box(Modifier.fillMaxSize().background(Color(0xCC000000)).clickable { confirmClose = false },
                contentAlignment = androidx.compose.ui.Alignment.Center) {
                Column(Modifier.padding(24.dp).background(T.s1, RoundedCornerShape(16.dp))
                    .border(1.dp, T.outline, RoundedCornerShape(16.dp)).padding(20.dp)) {
                    Txt("Unsaved marks", 16, Paper, bold = true)
                    Spacer(Modifier.height(8.dp))
                    Txt("Save annotations and form values into the PDF before closing?", 13, T.text2)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn("Save", fill = true) { confirmClose = false; save(true) }
                        Btn("Discard") { confirmClose = false; onClose() }
                        Btn("Cancel") { confirmClose = false }
                    }
                }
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
