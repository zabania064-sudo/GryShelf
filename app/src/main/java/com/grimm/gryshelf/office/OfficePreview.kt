package com.grimm.gryshelf.office
// Forked 2026-12-19 from OpenPane v0.1.8 preview (Apache-2.0, see libs/openpane-0.1.8/LICENSE)
// for GryShelf editing: callbacks, tap-to-cursor, repaint invalidation, cursor/cell overlays.
// Upstream: https://github.com/zabania064-sudo/OpenPane (parent JackCaow/OpenPane)

import android.content.Context
import com.grimm.gryshelf.BgLog
import com.grimm.gryshelf.GIcon
import com.grimm.gryshelf.IconAction
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.util.Xml
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.ceil
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.libreoffice.kit.Document
import org.libreoffice.kit.LibreOfficeKit
import org.libreoffice.kit.Office
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

enum class OfficeFormat(val extension: String) {
    WORD("docx"),
    WORKBOOK("xlsx"),
    SLIDES("pptx"),
    PDF("pdf");

    internal val isContinuous: Boolean get() = this == WORD || this == PDF

    companion object {
        fun fromFilename(name: String): OfficeFormat? {
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return entries.firstOrNull { it.extension == extension }
        }
    }
}

internal object OfficeRenderer {
    // LOK's Android bootstrap expects all calls for this engine on the same thread.
    val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "LibreOfficePreview") }.asCoroutineDispatcher()
    private val scope = kotlinx.coroutines.CoroutineScope(dispatcher)
    fun post(block: () -> Unit) { scope.launch { try { block() } catch (_: Throwable) {} } }
    private var engine: Office? = null

    fun open(context: Context, file: File, format: OfficeFormat): OfficeDocument {
        BgLog.init(context)
        BgLog.log("office", "renderer open format=$format")
        check(file.isFile && file.length() in 1..MAX_DOCUMENT_BYTES) { "Office file is empty or too large" }
        val office = engine ?: run {
            val data = context.getDir("office-preview", Context.MODE_PRIVATE)
            copyAssets(context.assets, "unpack", data)
            LibreOfficeKit.start(context, data).also { engine = it }
        }
        // Load a private copy with a known suffix for the native import filter.
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "office-preview-").toFile()
        var opened: Document? = null
        try {
            val source = file.copyTo(File(directory, "preview.${format.extension}"))
            val isPdf = format == OfficeFormat.PDF
            var freezeByName: Map<String, Pair<Int, Int>> = emptyMap()
            val hidden = if (isPdf) {
                val header = ByteArray(minOf(source.length(), 1024L).toInt())
                DataInputStream(source.inputStream()).use { it.readFully(header) }
                check(header.toString(Charsets.ISO_8859_1).contains("%PDF-")) { "Invalid PDF header" }
                emptySet()
            } else {
                val inspected = inspectPackage(source, format)
                freezeByName = inspected.second
                inspected.first
            }
            opened = checkNotNull(office.open(source.toURI().toASCIIString())) { "Office file could not be loaded" }
            if (isPdf) check(opened.getDocumentType() == Document.TYPE_DRAWING)
            opened.setMessageCallback { signal, payload ->
                BgLog.log("callback", "raw signal=$signal len=${payload?.length ?: -1} thread=${Thread.currentThread().name}")
                android.os.Handler(android.os.Looper.getMainLooper()).post { EditBus.onCallback(signal, payload) }
            }
            BgLog.log("office", "message callback registered")
            opened.initializeForRendering()
            if (format == OfficeFormat.WORD) runCatching { opened.setPart(0) }
            var engineTotal = 1
            var allNames = listOf("")
            val parts = when (format) {
                OfficeFormat.WORD -> listOf(OfficePart(0, ""))
                OfficeFormat.SLIDES, OfficeFormat.PDF ->
                    List(opened.getParts().also { check(it in 1..10_000) }) { OfficePart(it, "") }
                        .also { engineTotal = it.size; allNames = List(it.size) { "" } }
                OfficeFormat.WORKBOOK -> {
                    val all = List(opened.getParts().also { check(it in 1..10_000) }) { index ->
                        OfficePart(index, checkNotNull(opened.getPartName(index)))
                    }
                    engineTotal = all.size
                    allNames = all.map { it.name }
                    all.filterNot { it.name in hidden }.also { check(it.isNotEmpty()) }
                }
            }
            var wordPages = if (format == OfficeFormat.WORD) readWordPages(opened.getPartPageRectangles())
                else emptyList()
            val synthesizedWordPage = format == OfficeFormat.WORD && wordPages.isEmpty()
            if (format == OfficeFormat.WORD && wordPages.isEmpty()) {
                // Blank/new docs can yield no page rects AND degenerate
                // document dims (0/1 twips): synthesizing from those gave
                // a 1x1 page, so typed text painted nowhere visible.
                // Fall back to A4 (blankDocx pgSz) unless dims are a
                // plausible page, and place the caret at document start:
                // a fresh LOK doc has no view cursor, so paste/key input
                // had no insertion point until the user tapped the page.
                val dw = opened.getDocumentWidth(); val dh = opened.getDocumentHeight()
                val w = if (dw in 2000..100000) dw.toInt() else 11906
                val h = if (dh in 2000..200000) dh.toInt() else 16838
                BgLog.log("office", "word pages empty, synthesized ${w}x$h from ${dw}x$dh")
                wordPages = listOf(IntRect(IntOffset.Zero, IntSize(w, h)))
            }
            if (format == OfficeFormat.WORD) {
                // Fresh LOK doc has no view cursor: paste/key input is a
                // silent no-op until an insertion point exists. Seed at
                // document start on every Word open (no persisted caret).
                runCatching {
                    opened.postUnoCommand(".uno:GoToStartOfDoc", null, false)
                    if (synthesizedWordPage) {
                        opened.postMouseEvent(Document.MOUSE_EVENT_BUTTON_DOWN, 1500, 1500, 1, Document.MOUSE_BUTTON_LEFT, 0)
                        opened.postMouseEvent(Document.MOUSE_EVENT_BUTTON_UP, 1500, 1500, 1, Document.MOUSE_BUTTON_LEFT, 0)
                    }
                }
            }
            return OfficeDocument(opened, directory, parts, wordPages, isPdf, hidden, engineTotal, allNames).also {
                EditBus.document = it; EditBus.format = format
                // Honor the file's own freeze panes client-side (tile
                // paint ignores engine freeze): map sheet name -> engine
                // index. User toggles override via freezeByPart.
                if (format == OfficeFormat.WORKBOOK && freezeByName.isNotEmpty()) {
                    EditBus.initialFreeze = allNames.mapIndexedNotNull { index, name ->
                        freezeByName[name]?.let { index to it }
                    }.toMap()
                }
                EditBus.docReady = true
            }
        } catch (error: Throwable) {
            try {
                opened?.destroy()
            } finally {
                directory.deleteRecursively()
            }
            throw error
        }
    }

    internal fun readWordPages(result: String?): List<IntRect> {
        if (result.isNullOrBlank()) return emptyList()
        val pages = result.split(';')
        if (pages.size > 10_000) return emptyList()
        return pages.mapNotNull { rectangle ->
            if (rectangle.isBlank()) return@mapNotNull null
            val fields = rectangle.split(',').mapNotNull { it.trim().toIntOrNull() }
            if (fields.size != 4) return@mapNotNull null
            val (left, top, width, height) = fields
            if (left < 0 || top < 0 || width <= 10 || height <= 10 ||
                left > Int.MAX_VALUE - width || top > Int.MAX_VALUE - height) return@mapNotNull null
            IntRect(IntOffset(left, top), IntSize(width, height))
        }
    }

    private fun copyAssets(assets: AssetManager, path: String, destination: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            destination.parentFile?.mkdirs()
            assets.open(path).use { input -> destination.outputStream().use { input.copyTo(it) } }
        } else {
            destination.mkdirs()
            for (child in children) copyAssets(assets, "$path/$child", File(destination, child))
        }
    }

    private fun inspectPackage(source: File, format: OfficeFormat): Pair<Set<String>, Map<String, Pair<Int, Int>>> {
        try {
            return ZipFile(source).use { archive ->
                val entries = archive.entries()
                var expandedBytes = 0L
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    check(entry.size >= 0 && entry.size <= 256L * 1024 * 1024 - expandedBytes)
                    expandedBytes += entry.size
                    val path = entry.name.lowercase(Locale.ROOT)
                    check(!path.contains("/activex/"))
                    if (path.endsWith(".rels")) {
                        readElements(archive, entry) { parser ->
                            if (parser.name == "Relationship") {
                                val kind = parser.getAttributeValue(null, "Type").orEmpty().substringAfterLast('/')
                                check(kind !in setOf("oleObject", "control", "activeXControl", "activeXControlBinary"))
                                // A chart's relationships may include its in-package worksheet data.
                                check(kind != "package" || path.contains("/charts/_rels/"))
                            }
                        }
                    }
                    if (path.startsWith("xl/externallinks/") && path.endsWith(".xml")) {
                        readElements(archive, entry) { check(it.name != "ddeLink" && it.name != "oleLink") }
                    }
                }
                if (format != OfficeFormat.WORKBOOK) return@use emptySet<String>() to emptyMap()
                val hidden = buildSet {
                    readElements(archive, checkNotNull(archive.getEntry("xl/workbook.xml"))) { parser ->
                        val state = parser.getAttributeValue(null, "state")
                        if (parser.name == "sheet" && (state == "hidden" || state == "veryHidden")) {
                            add(checkNotNull(parser.getAttributeValue(null, "name")))
                        }
                    }
                }
                hidden to readFreezePanes(archive)
            }
        } catch (error: XmlPullParserException) {
            throw IOException("Invalid Office package metadata", error)
        }
    }

    // Freeze panes from xl/worksheets/*.xml <pane ySplit xSplit
    // state="frozen">, keyed by sheet name via workbook.xml + rels.
    // Worksheet XML can be megabytes (stress files); <pane> sits in
    // sheetViews near the top, so scan only the first 64KB as text.
    private fun readFreezePanes(archive: ZipFile): Map<String, Pair<Int, Int>> {
        return try {
            val relTargets = mutableMapOf<String, String>()
            archive.getEntry("xl/_rels/workbook.xml.rels")?.let { rels ->
                readElements(archive, rels) { parser ->
                    if (parser.name == "Relationship") {
                        val id = parser.getAttributeValue(null, "Id")
                        val target = parser.getAttributeValue(null, "Target")
                        if (id != null && target != null) relTargets[id] = target
                    }
                }
            }
            val sheetTargets = mutableListOf<Pair<String, String>>()
            readElements(archive, checkNotNull(archive.getEntry("xl/workbook.xml"))) { parser ->
                if (parser.name == "sheet") {
                    val name = parser.getAttributeValue(null, "name") ?: return@readElements
                    val rid = parser.getAttributeValue(
                        "http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                        ?: parser.getAttributeValue(null, "r:id") ?: return@readElements
                    val target = relTargets[rid] ?: return@readElements
                    sheetTargets += name to target.trimStart('/').let { if (it.startsWith("xl/")) it else "xl/$it" }
                }
            }
            val paneRe = Regex("<(?:\\w+:)?pane\\b[^>]*>")
            fun attr(tag: String, key: String): String? =
                Regex(key + "=\"([^\"]*)\"").find(tag)?.groupValues?.get(1)
            buildMap {
                for ((name, path) in sheetTargets) {
                    val entry = archive.getEntry(path) ?: continue
                    val head = archive.getInputStream(entry).use { input ->
                        val buf = ByteArray(64 * 1024)
                        var n = 0
                        while (n < buf.size) {
                            val r = input.read(buf, n, buf.size - n)
                            if (r < 0) break
                            n += r
                        }
                        String(buf, 0, n, Charsets.UTF_8)
                    }
                    val tag = paneRe.find(head)?.value ?: continue
                    if (attr(tag, "state") != "frozen") continue
                    val rows = (attr(tag, "ySplit")?.toFloatOrNull()?.toInt() ?: 0).coerceIn(0, 100)
                    val cols = (attr(tag, "xSplit")?.toFloatOrNull()?.toInt() ?: 0).coerceIn(0, 100)
                    if (rows > 0 || cols > 0) put(name, rows to cols)
                }
            }
        } catch (t: Throwable) {
            BgLog.log("office", "freeze parse failed: ${t.javaClass.simpleName}")
            emptyMap()
        }
    }

    private fun readElements(archive: ZipFile, entry: ZipEntry, onElement: (XmlPullParser) -> Unit) {
        check(entry.size in 1L..2_097_152L)
        archive.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(input, null)
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG) onElement(parser)
            }
        }
    }
}

internal data class OfficePart(val nativeIndex: Int, val name: String)

private data class OfficePage(val part: Int, val source: IntRect, val frame: IntRect)

internal class OfficeDocument(
    private val document: Document,
    private val directory: File,
    parts: List<OfficePart>,
    wordPages: List<IntRect>,
    private val isPdf: Boolean,
    private val hiddenNames: Set<String> = emptySet(),
    enginePartCount: Int = parts.size,
    allPartNames: List<String> = parts.map { it.name },
) {
    // Engine totals including hidden sheets (see EditBus mirrors).
    var enginePartCount: Int = enginePartCount
        private set
    var allPartNames: List<String> = allPartNames
        private set
    // Mutable: sheet/slide structural ops change engine parts; the
    // open-time list goes stale until refreshParts re-reads it.
    var parts: List<OfficePart> = parts
        private set

    // LOK thread only. Re-read parts after a structural op; hidden
    // workbook sheets stay filtered. currentPart resets so the next
    // render re-selects instead of trusting a shifted index.
    fun refreshParts(format: OfficeFormat) {
        val total = document.getParts()
        if (total !in 1..10_000) return
        val all = List(total) { OfficePart(it, document.getPartName(it).orEmpty()) }
        enginePartCount = total
        allPartNames = all.map { it.name }
        parts = if (format == OfficeFormat.WORKBOOK) {
            all.filterNot { it.name in hiddenNames }.ifEmpty { all }
        } else all
        currentPart = -1
        cachedGrids.clear()
    }
    private var currentPart = -1
    private val cachedGrids = mutableMapOf<Int, Pair<IntRect, OfficeGridHeaders>>()
    // Mutable: Word edits reflow pages (count, sizes, positions).
    // The open-time layout went stale, clipping new pages and
    // misplacing caret/tap mapping. refreshWordLayout re-reads it.
    private var pageLayout: List<OfficePage> = buildPageLayout(
        if (isPdf) parts.indices.map { index ->
            selectPart(index)
            val width = document.getDocumentWidth()
            val height = document.getDocumentHeight()
            check(width in 1..Int.MAX_VALUE.toLong() && height in 1..Int.MAX_VALUE.toLong())
            IntRect(IntOffset.Zero, IntSize(width.toInt(), height.toInt()))
        } else wordPages)
    private fun buildPageLayout(sources: List<IntRect>): List<OfficePage> {
        val width = sources.maxOfOrNull { it.width } ?: return emptyList()
        val gap = 240
        var top = 0
        return sources.mapIndexed { index, source ->
            // Frame keeps the page's own width, centered in the stack:
            // stretching a narrower page (A5/landscape mix) to the
            // widest page distorted layout and tap mapping.
            val size = IntSize(source.width, source.height)
            check(size.height <= Int.MAX_VALUE - top - gap)
            val frame = IntRect(IntOffset((width - source.width) / 2, top), size)
            top = frame.bottom + gap
            OfficePage(if (isPdf) index else 0, source, frame)
        }
    }
    // LOK thread only. Returns true when the layout actually changed.
    fun refreshWordLayout(): Boolean {
        if (isPdf) return false
        val pages = OfficeRenderer.readWordPages(document.getPartPageRectangles())
        if (pages.isEmpty()) return false
        val next = buildPageLayout(pages)
        if (next == pageLayout) return false
        pageLayout = next
        return true
    }
    private val layoutSize: IntSize? get() = pageLayout.lastOrNull()?.let { last ->
        IntSize(pageLayout.maxOf { it.frame.right }, last.frame.bottom)
    }
    val pageFrames: List<IntRect> get() = pageLayout.map { it.frame }
    val pageTops: List<Int> get() = pageFrames.map { it.top }

    fun measure(part: Int): IntSize {
        layoutSize?.let { return it }
        selectPart(part)
        return IntSize(
            document.getDocumentWidth().coerceIn(1, Int.MAX_VALUE.toLong()).toInt(),
            document.getDocumentHeight().coerceIn(1, Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    fun render(part: Int, tile: OfficeTile): Bitmap {
        if (layoutSize != null) return renderPages(tile)
        return paintPart(part, tile)
    }

    private fun paintPart(part: Int, tile: OfficeTile): Bitmap {
        selectPart(part)
        val width = tile.pixels.width
        val height = tile.pixels.height
        val buffer = ByteBuffer.allocateDirect(width * height * 4)
        document.paintTileNative(
            buffer, width, height, tile.origin.x, tile.origin.y, tile.twips.width, tile.twips.height,
        )
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            it.copyPixelsFromBuffer(buffer)
        }
    }

    private fun renderPages(tile: OfficeTile): Bitmap {
        val result = Bitmap.createBitmap(tile.pixels.width, tile.pixels.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(result)
        val area = IntRect(tile.origin, tile.twips)
        val xScale = tile.pixels.width.toFloat() / tile.twips.width
        val yScale = tile.pixels.height.toFloat() / tile.twips.height
        pageLayout.forEach { page ->
            val region = area.intersect(page.frame)
            if (region.width <= 0 || region.height <= 0) return@forEach
            val left = ((region.left - area.left) * xScale).roundToInt()
            val top = ((region.top - area.top) * yScale).roundToInt()
            val right = ((region.right - area.left) * xScale).roundToInt().coerceAtLeast(left + 1)
            val bottom = ((region.bottom - area.top) * yScale).roundToInt().coerceAtLeast(top + 1)
            val sourceScaleX = page.source.width.toDouble() / page.frame.width
            val sourceScaleY = page.source.height.toDouble() / page.frame.height
            val sourceLeft = (page.source.left + (region.left - page.frame.left) * sourceScaleX).roundToInt()
                .coerceAtMost(page.source.right - 1)
            val sourceTop = (page.source.top + (region.top - page.frame.top) * sourceScaleY).roundToInt()
                .coerceAtMost(page.source.bottom - 1)
            val sourceRight = (page.source.left + (region.right - page.frame.left) * sourceScaleX).roundToInt()
            val sourceBottom = (page.source.top + (region.bottom - page.frame.top) * sourceScaleY).roundToInt()
            val pageTile = OfficeTile(IntOffset(sourceLeft, sourceTop),
                IntSize((sourceRight - sourceLeft).coerceAtLeast(1), (sourceBottom - sourceTop).coerceAtLeast(1)),
                IntSize(right - left, bottom - top))
            val pixels = paintPart(page.part, pageTile)
            canvas.save()
            canvas.clipRect(left, top, right, bottom)
            canvas.drawColor(android.graphics.Color.WHITE)
            canvas.drawBitmap(pixels, left.toFloat(), top.toFloat(), null)
            canvas.restore()
            pixels.recycle()
        }
        return result
    }

    fun gridHeaders(tile: OfficeTile): OfficeGridHeaders? {
        val cached = cachedGrids[currentPart]
        if (cached != null && tile.origin.x >= cached.first.left && tile.origin.y >= cached.first.top &&
            tile.origin.x + tile.twips.width <= cached.first.right &&
            tile.origin.y + tile.twips.height <= cached.first.bottom
        ) return cached.second

        // Fetch beyond the visible rectangle so successive drag frames can reuse these boundaries.
        val origin = IntOffset(
            (tile.origin.x - tile.twips.width / 2).coerceAtLeast(0),
            (tile.origin.y - tile.twips.height / 2).coerceAtLeast(0),
        )
        val area = IntRect(origin, tile.twips * 2)
        val result = document.getCommandValues(
            ".uno:ViewRowColumnHeaders?x=${origin.x}&y=${origin.y}" +
                "&width=${area.width}&height=${area.height}",
        ) ?: return null
        return try {
            val json = JSONObject(result)
            OfficeGridHeaders(
                readOfficeGridAxis(json.getJSONArray("columns")),
                readOfficeGridAxis(json.getJSONArray("rows")),
            ).also { cachedGrids[currentPart] = area to it }
        } catch (_: JSONException) {
            null
        }
    }

    // ---- editing (LOK thread only) ----
    fun uno(command: String, args: String?) = document.postUnoCommand(command, args, false)
    // LOK thread only. Notes mode re-renders parts as notes pages.
    fun setPartMode(notes: Boolean) {
        document.setPartMode(if (notes) Document.PART_MODE_NOTES else Document.PART_MODE_SLIDE)
        currentPart = -1
        cachedGrids.clear()
    }
    fun keyChar(ch: Char) {
        when (ch) {
            '\n', '\r' -> key(EditBus.KEY_RETURN, 0)
            '\t' -> key(EditBus.KEY_TAB, 0)
            else -> {
                document.postKeyEvent(Document.KEY_EVENT_PRESS, ch.code, 0)
                document.postKeyEvent(Document.KEY_EVENT_RELEASE, ch.code, 0)
            }
        }
    }
    fun key(keyCode: Int, charCode: Int) {
        document.postKeyEvent(Document.KEY_EVENT_PRESS, charCode, keyCode)
        document.postKeyEvent(Document.KEY_EVENT_RELEASE, charCode, keyCode)
    }
    fun pasteText(text: String): Boolean = document.paste("text/plain;charset=utf-8", text)
    fun resetSelection() { document.resetSelection() }
    fun selectedText(): String = document.getTextSelection("text/plain;charset=utf-8").orEmpty()
    fun mouse(x: Int, y: Int, count: Int) {
        document.postMouseEvent(Document.MOUSE_EVENT_BUTTON_DOWN, x, y, count, Document.MOUSE_BUTTON_LEFT, 0)
        document.postMouseEvent(Document.MOUSE_EVENT_BUTTON_UP, x, y, count, Document.MOUSE_BUTTON_LEFT, 0)
    }
    // Range selection drag: down at anchor, move, up at extent. The
    // engine ends with a real cell range selected (merge/sort/copy).
    fun mouseDrag(x1: Int, y1: Int, x2: Int, y2: Int) {
        document.postMouseEvent(Document.MOUSE_EVENT_BUTTON_DOWN, x1, y1, 1, Document.MOUSE_BUTTON_LEFT, 0)
        document.postMouseEvent(Document.MOUSE_EVENT_MOVE, x2, y2, 1, Document.MOUSE_BUTTON_LEFT, 0)
        document.postMouseEvent(Document.MOUSE_EVENT_BUTTON_UP, x2, y2, 1, Document.MOUSE_BUTTON_LEFT, 0)
    }
    fun saveAs(temp: java.io.File, formatExt: String) {
        if (temp.exists()) temp.delete()
        document.saveAs(temp.toURI().toASCIIString(), formatExt, null)
    }
    // layout (page-frame stack) coords -> document twips
    fun layoutToDoc(point: Offset): IntOffset? {
        if (pageLayout.isEmpty()) return IntOffset(point.x.roundToInt(), point.y.roundToInt())
        val page = pageLayout.firstOrNull { point.y >= it.frame.top && point.y <= it.frame.bottom }
            ?: pageLayout.minByOrNull { kotlin.math.abs(point.y - it.frame.center.y) } ?: return null
        val sx = page.source.width.toDouble() / page.frame.width
        val sy = page.source.height.toDouble() / page.frame.height
        return IntOffset(
            (page.source.left + (point.x - page.frame.left) * sx).roundToInt(),
            (page.source.top + (point.y - page.frame.top) * sy).roundToInt(),
        )
    }
    // document twips rect -> layout rect (for overlays); null if off-page
    fun docToLayout(rect: IntRect): IntRect? {
        if (pageLayout.isEmpty()) return rect
        val page = pageLayout.firstOrNull {
            rect.center.y in it.source.top..it.source.bottom || rect.top in it.source.top..it.source.bottom
        } ?: return null
        val sx = page.frame.width.toDouble() / page.source.width
        val sy = page.frame.height.toDouble() / page.source.height
        return IntRect(
            IntOffset(
                (page.frame.left + (rect.left - page.source.left) * sx).roundToInt(),
                (page.frame.top + (rect.top - page.source.top) * sy).roundToInt(),
            ),
            IntSize((rect.width * sx).roundToInt().coerceAtLeast(2), (rect.height * sy).roundToInt().coerceAtLeast(2)),
        )
    }

    fun close() {
        try {
            document.destroy()
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun selectPart(part: Int) {
        if (part == currentPart) return
        document.setPart(parts[part].nativeIndex)
        currentPart = part
    }
}

private val CaretBlue = Color(0xFF1A73E8)

// Manual double-tap tracking (Phase A): detectTapGestures delays onTap by
// the double-tap timeout when onDoubleTap is present, which made cell
// select + formula-bar sync feel laggy. Tracking taps ourselves lets a
// single tap select on release, instantly.
private class TapTracker { var at = 0L; var pos = Offset.Zero }
private const val CALC_TWIPS_PER_PIXEL = 15f
private const val MAX_DOCUMENT_BYTES = 25L * 1024 * 1024

internal data class OfficeGridHeaders(val columns: List<OfficeGridLabel>, val rows: List<OfficeGridLabel>)

internal data class OfficeGridLabel(val text: String, val start: Float, val end: Float)

private fun readOfficeGridAxis(axis: JSONArray): List<OfficeGridLabel> = buildList {
    for (index in 1 until axis.length()) {
        val item = axis.getJSONObject(index)
        val start = axis.getJSONObject(index - 1).getInt("size") * CALC_TWIPS_PER_PIXEL
        val end = item.getInt("size") * CALC_TWIPS_PER_PIXEL
        if (end > start) add(OfficeGridLabel(item.getString("text"), start, end))
    }
}

/**
 * Renders a local DOCX, XLSX, PPTX, or PDF file with the native LibreOfficeKit engine.
 * [bottomBar] replaces the default bottom controls after the document opens.
 */
@Composable
fun OfficePreview(
    file: File,
    modifier: Modifier = Modifier,
    colors: OfficePreviewColors = OfficePreviewDefaults.colors(),
    bottomBar: (@Composable (OfficePreviewNavigation) -> Unit)? = null,
    reloadTick: Int = 0,
) {
    val format = OfficeFormat.fromFilename(file.name)
    if (format == null) {
        Box(modifier.background(colors.canvas), contentAlignment = Alignment.Center) {
            Text("Unsupported document", color = colors.content)
        }
        return
    }

    val context = LocalContext.current.applicationContext
    var document by remember(file, format) { mutableStateOf<OfficeDocument?>(null) }
    var failed by remember(file, format) { mutableStateOf(false) }
    // Reload barrier (v0.10.2 crash fix): package-op reload used to be
    // a Compose key flip, racing old-doc destroy() against new-doc
    // open() on the LOK thread with no ordering. Now the close of the
    // previous document is a Deferred the next open must await, so
    // destroy always completes before documentLoad starts.
    val closeGate = remember(file, format) {
        object { var pending: kotlinx.coroutines.Deferred<Unit>? = null }
    }
    val previewScope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(file, format, reloadTick) {
        var opened: OfficeDocument? = null
        try {
            closeGate.pending?.await()
            closeGate.pending = null
            document = null; failed = false
            withContext(OfficeRenderer.dispatcher) { opened = OfficeRenderer.open(context, file, format) }
            document = opened
            awaitCancellation()
        } catch (_: IOException) {
            failed = true
        } catch (_: IllegalStateException) {
            failed = true
        } catch (_: LinkageError) {
            failed = true
        } finally {
            val toClose = opened
            if (toClose != null) {
                closeGate.pending = previewScope.async(
                    kotlinx.coroutines.NonCancellable + OfficeRenderer.dispatcher) {
                    toClose.close()
                }
            }
        }
    }
    val loaded = document
    if (loaded == null) {
        Box(modifier.background(colors.canvas), contentAlignment = Alignment.Center) {
            if (failed) Text("Could not open this document", color = colors.content)
            else OfficeLoadingIndicator(colors.accent)
        }
        return
    }

    var part by remember(loaded) { mutableIntStateOf(0) }
    var partsVersion by remember(loaded) { mutableIntStateOf(0) }
    // Structural sheet/slide ops: re-read engine parts on the LOK
    // thread (queued after the op), then land on the requested part.
    LaunchedEffect(EditBus.partsRefreshTick) {
        if (EditBus.partsRefreshTick > 0) {
            withContext(OfficeRenderer.dispatcher) { loaded.refreshParts(format) }
            val req = EditBus.requestedPart
            EditBus.requestedPart = -1
            part = when {
                req in loaded.parts.indices -> req
                part >= loaded.parts.size -> (loaded.parts.size - 1).coerceAtLeast(0)
                else -> part
            }
            partsVersion++
            EditBus.forceInvalidate("partsRefresh", immediate = true)
        }
    }
    // Present mode advance (medium pack): OfficeActivity overlay taps
    // land here so part navigation stays single-sourced.
    LaunchedEffect(EditBus.presentTick) {
        if (EditBus.presentTick > 0 && EditBus.presentDelta != 0) {
            val target = (part + EditBus.presentDelta)
                .coerceIn(0, (loaded.parts.size - 1).coerceAtLeast(0))
            EditBus.presentDelta = 0
            if (target != part) part = target
        }
    }
    // PPTX notes view toggle: switch engine part mode on the LOK
    // thread, then force a repaint of the current part.
    LaunchedEffect(EditBus.notesMode, loaded) {
        if (format == OfficeFormat.SLIDES) {
            withContext(OfficeRenderer.dispatcher) { loaded.setPartMode(EditBus.notesMode) }
            partsVersion++
            EditBus.forceInvalidate("notesMode", immediate = true)
        }
    }
    // Word reflow: re-read page frames shortly after edits settle.
    // Without this, added pages never appear and caret/tap mapping
    // drifts from the rendered stack.
    LaunchedEffect(EditBus.invalidateTick, loaded) {
        if (format == OfficeFormat.WORD && EditBus.invalidateTick > 0) {
            delay(450)
            val changed = withContext(OfficeRenderer.dispatcher) {
                runCatching { loaded.refreshWordLayout() }.getOrDefault(false)
            }
            if (changed) {
                EditBus.layoutTick++
                EditBus.forceInvalidate("pageLayout", immediate = true)
            }
        }
    }
    val partSafe = part.coerceIn(0, (loaded.parts.size - 1).coerceAtLeast(0))
    LaunchedEffect(partSafe, partsVersion, loaded) {
        // Range anchor belongs to one sheet; switching cancels it.
        if (EditBus.rangeAnchorSet) {
            EditBus.rangeSelectArmed = false; EditBus.rangeAnchorSet = false
        }
        EditBus.partIndex = partSafe
        EditBus.partCount = loaded.parts.size
        EditBus.partNames = loaded.parts.map { it.name }
        EditBus.partNativeIndices = loaded.parts.map { it.nativeIndex }
        EditBus.enginePartCount = loaded.enginePartCount
        EditBus.allPartNames = loaded.allPartNames
    }
    val sheetViewports = remember(loaded) { mutableMapOf<Int, MutableState<OfficeViewport>>() }
    val viewportState = if (format == OfficeFormat.WORKBOOK) {
        sheetViewports.getOrPut(partSafe) { mutableStateOf(OfficeViewport()) }
    } else {
        remember(loaded, partSafe) { mutableStateOf(OfficeViewport()) }
    }
    var page by remember(loaded) { mutableIntStateOf(0) }
    val count = if (format.isContinuous) loaded.pageTops.size.also { EditBus.layoutTick }
        else loaded.parts.size.also { partsVersion }
    fun goTo(index: Int) {
        if (index !in 0 until count) return
        if (format.isContinuous) {
            val position = loaded.pageTops[index].toFloat()
            val current = viewportState.value
            viewportState.value = current.copy(
                origin = Offset(0f, position),
                direction = IntOffset(0, if (position >= current.origin.y) 1 else -1),
            )
        } else {
            // Sheet switch must not bypass a pending cell draft: commit
            // it (LOK-queue order) before the part changes under it.
            if (format == OfficeFormat.WORKBOOK && index != part) EditBus.commitCellEdit()
            part = index
        }
    }

    val zoom = viewportState.value.zoom
    val navigation = OfficePreviewNavigation(
        index = if (format.isContinuous) page else partSafe,
        count = count,
        format = format,
        zoomPercent = (zoom * 100).roundToInt(),
        sheetName = loaded.parts.getOrNull(partSafe)?.name?.takeIf { format == OfficeFormat.WORKBOOK },
        navigate = ::goTo,
        reset = {
            viewportState.value = if (format == OfficeFormat.SLIDES) OfficeViewport()
                else viewportState.value.copy(zoom = 1f)
        },
    )
    Column(modifier.background(colors.surface)) {
        key(loaded, if (format == OfficeFormat.SLIDES) 0 else partSafe, partsVersion) {
            OfficePartSurface(
                loaded, format, partSafe, viewportState, { page = it }, { goTo(partSafe + it) }, colors,
                Modifier.weight(1f).fillMaxWidth(),
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
        if (bottomBar != null) {
            CompositionLocalProvider(LocalContentColor provides colors.content) {
                bottomBar(navigation)
            }
        } else {
            when (format) {
                OfficeFormat.WORD, OfficeFormat.PDF -> OfficePageBar(navigation, zoom, colors)
                OfficeFormat.WORKBOOK -> Row(
                    Modifier.fillMaxWidth().padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OfficePartTabs(loaded, partSafe, false, navigation::goTo, colors, Modifier.weight(1f))
                    OfficeZoomButton(zoom, colors, onClick = navigation::resetZoom)
                }
                OfficeFormat.SLIDES -> {
                    OfficePageBar(navigation, zoom, colors)
                    if (count > 1) {
                        OfficePartTabs(loaded, partSafe, true, navigation::goTo, colors, Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun OfficeLoadingIndicator(color: Color) {
    val label = "Loading document"
    CircularProgressIndicator(Modifier.size(32.dp).semantics { contentDescription = label }, color = color)
}

@Composable
private fun OfficePageBar(
    navigation: OfficePreviewNavigation,
    zoom: Float,
    colors: OfficePreviewColors,
) {
    val page = navigation.index
    val count = navigation.count
    Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp)) {
        if (count > 0) {
            Row(
                Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(GIcon.Back, "Prev", caption = false, enabled = page > 0) { navigation.goTo(page - 1) }
                Text(
                    "${page + 1} / $count",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.content,
                )
                IconAction(GIcon.Chevron, "Next", caption = false, enabled = page + 1 < count) { navigation.goTo(page + 1) }
            }
        }
        OfficeZoomButton(zoom, colors, Modifier.align(Alignment.CenterEnd), navigation::resetZoom)
    }
}

@Composable
private fun OfficeZoomButton(
    zoom: Float,
    colors: OfficePreviewColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val canReset = zoom != 1f
    Box(modifier) {
        IconAction(GIcon.Search, "Reset zoom ${(zoom * 100).roundToInt()}%",
            tint = if (canReset) colors.accent else colors.secondaryContent,
            enabled = canReset, onClick = onClick)
    }
}
@Composable
private fun OfficePartTabs(
    document: OfficeDocument,
    part: Int,
    thumbnails: Boolean,
    onSelect: (Int) -> Unit,
    colors: OfficePreviewColors,
    modifier: Modifier,
) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = part)
    LaunchedEffect(part) {
        if (state.layoutInfo.visibleItemsInfo.none { it.index == part }) state.animateScrollToItem(part)
    }
    LazyRow(
        modifier,
        state = state,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = if (thumbnails) 4.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(document.parts.size, key = { document.parts[it].nativeIndex }) { index ->
            val selected = index == part
            val shape = RoundedCornerShape(6.dp)
            val accent = colors.accent
            val tile = Modifier.clip(shape).selectable(selected, role = Role.Tab, onClick = { onSelect(index) })
            if (thumbnails) {
                Column(
                    tile.width(78.dp).padding(horizontal = 4.dp, vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    OfficeSlideThumbnail(document, index)
                    Text("${index + 1}", style = MaterialTheme.typography.labelSmall, color = if (selected) accent else colors.content)
                    Box(Modifier.fillMaxWidth().height(2.dp)
                        .background(if (selected) accent else Color.Transparent))
                }
            } else {
                Box(
                    tile.height(48.dp).widthIn(min = 56.dp, max = 180.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        document.parts[index].name, style = MaterialTheme.typography.bodyMedium,
                        color = if (selected) accent else colors.content,
                        modifier = Modifier.padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (selected) Box(Modifier.matchParentSize()) {
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(accent))
                    }
                }
            }
        }
    }
}

@Composable
private fun OfficeSlideThumbnail(document: OfficeDocument, part: Int) {
    var thumbnail by remember(document, part) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(document, part) {
        thumbnail = withContext(OfficeRenderer.dispatcher) {
            val extent = document.measure(part)
            val scale = 192f / maxOf(extent.width, extent.height)
            val pixels = IntSize(
                (extent.width * scale).roundToInt().coerceAtLeast(1),
                (extent.height * scale).roundToInt().coerceAtLeast(1),
            )
            document.render(part, OfficeTile(IntOffset.Zero, extent, pixels)).asImageBitmap()
        }
    }
    Box(Modifier.fillMaxWidth().height(40.dp), contentAlignment = Alignment.Center) {
        thumbnail?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

private data class OfficeViewport(
    val zoom: Float = 1f,
    val origin: Offset = Offset.Zero,
    val direction: IntOffset = IntOffset(0, 1),
)

internal data class OfficeTile(val origin: IntOffset, val twips: IntSize, val pixels: IntSize) {
    val area: IntRect get() = IntRect(origin, twips)
    val rasterScale: Float get() = minOf(pixels.width.toFloat() / twips.width, pixels.height.toFloat() / twips.height)
    val pixelCount: Int get() = pixels.width * pixels.height
}

private data class OfficeFrame(val tile: OfficeTile, val bitmap: ImageBitmap, val headers: OfficeGridHeaders?, val part: Int = -1)

private const val SHARP_TILE_SIDE = 768
private const val SHARP_CACHE_PIXELS = 48 * 1024 * 1024 / 4

private fun previewWindow(
    area: IntRect, document: IntSize, direction: IntOffset, ahead: Float, behind: Float,
): IntRect = IntRect(
    left = (area.left - area.width * if (direction.x < 0) ahead else behind)
        .roundToInt().coerceAtLeast(0),
    top = (area.top - area.height * if (direction.y < 0) ahead else behind)
        .roundToInt().coerceAtLeast(0),
    right = (area.right + area.width * if (direction.x > 0) ahead else behind)
        .roundToInt().coerceAtMost(document.width),
    bottom = (area.bottom + area.height * if (direction.y > 0) ahead else behind)
        .roundToInt().coerceAtMost(document.height),
)

private fun IntRect.covers(area: IntRect): Boolean =
    left <= area.left && top <= area.top && right >= area.right && bottom >= area.bottom

private fun missingSharpTile(
    region: IntRect, pages: List<IntRect>, scale: Float, frames: List<OfficeFrame>,
): OfficeTile? {
    val span = (SHARP_TILE_SIDE / scale).toInt().coerceAtLeast(1)
    for (page in pages) {
        val wanted = page.intersect(region)
        if (wanted.width <= 0 || wanted.height <= 0) continue
        val firstX = page.left + (wanted.left - page.left) / span * span
        val firstY = page.top + (wanted.top - page.top) / span * span
        for (y in firstY until wanted.bottom step span) {
            for (x in firstX until wanted.right step span) {
                val extent = IntSize(minOf(span, page.right - x), minOf(span, page.bottom - y))
                val area = IntRect(IntOffset(x, y), extent)
                if (hasSharpCoverage(area.intersect(wanted), scale, frames)) continue
                val pixels = IntSize(
                    ceil(extent.width * scale).toInt().coerceIn(1, SHARP_TILE_SIDE),
                    ceil(extent.height * scale).toInt().coerceIn(1, SHARP_TILE_SIDE),
                )
                return OfficeTile(area.topLeft, extent, pixels)
            }
        }
    }
    return null
}

private fun hasSharpCoverage(area: IntRect, scale: Float, frames: List<OfficeFrame>): Boolean {
    var missing = listOf(area)
    for (frame in frames) {
        if (frame.tile.rasterScale < scale * 0.99f) continue
        val tileArea = frame.tile.area
        missing = missing.flatMap { rect ->
            val overlap = rect.intersect(tileArea)
            if (overlap.width <= 0 || overlap.height <= 0) {
                listOf(rect)
            } else {
                listOf(
                    IntRect(rect.left, rect.top, rect.right, overlap.top),
                    IntRect(rect.left, overlap.bottom, rect.right, rect.bottom),
                    IntRect(rect.left, overlap.top, overlap.left, overlap.bottom),
                    IntRect(overlap.right, overlap.top, rect.right, overlap.bottom),
                ).filter { it.width > 0 && it.height > 0 }
            }
        }
        if (missing.isEmpty()) return true
    }
    return false
}

@Composable
private fun OfficePartSurface(
    document: OfficeDocument,
    format: OfficeFormat,
    part: Int,
    viewportState: MutableState<OfficeViewport>,
    onPageVisible: (Int) -> Unit,
    onSlideSwipe: (Int) -> Unit,
    colors: OfficePreviewColors,
    modifier: Modifier,
) {
    var extent by remember(document, if (format == OfficeFormat.SLIDES) 0 else part) { mutableStateOf<IntSize?>(null) }
    LaunchedEffect(document, part, EditBus.layoutTick) {
        extent = withContext(OfficeRenderer.dispatcher) { document.measure(part) }
    }
    val documentSize = extent
    if (documentSize == null) {
        Box(modifier.background(colors.canvas), contentAlignment = Alignment.Center) {
            OfficeLoadingIndicator(colors.accent)
        }
        return
    }

    val isWorkbook = format == OfficeFormat.WORKBOOK
    val isContinuous = format.isContinuous
    val density = LocalDensity.current
    val gutter = with(density) {
        if (isWorkbook) IntSize(38.dp.roundToPx(), 26.dp.roundToPx()) else IntSize.Zero
    }
    BoxWithConstraints(modifier.clipToBounds()) {
        val viewport = IntSize(constraints.maxWidth - gutter.width, constraints.maxHeight - gutter.height)
        if (viewport.width <= 0 || viewport.height <= 0) return@BoxWithConstraints
        val baseScale = when (format) {
            OfficeFormat.WORKBOOK -> density.density / CALC_TWIPS_PER_PIXEL
            OfficeFormat.WORD, OfficeFormat.PDF -> with(density) {
                (viewport.width - 32.dp.toPx()).coerceAtLeast(1f) / documentSize.width
            }
            OfficeFormat.SLIDES -> minOf(
                viewport.width.toFloat() / documentSize.width,
                viewport.height.toFloat() / documentSize.height,
            )
        }

        // Freeze panes client-side (v0.9.2): main tile is the unfrozen
        // area, shifted right/down by the frozen extent; frozen strips
        // paint over the gap. Origin clamps at the freeze boundary so
        // scrolling never moves frozen rows/cols.
        val nativePart = document.parts.getOrNull(part)?.nativeIndex ?: part
        val freeze = if (isWorkbook) EditBus.freezeFor(nativePart) else (0 to 0)
        var freezeExtent by remember(document, part) { mutableStateOf(0 to 0) } // twips (W,H)
        val freezeW = if (freeze.second > 0) freezeExtent.first else 0
        val freezeH = if (freeze.first > 0) freezeExtent.second else 0
        var freezeHeaders by remember(document, part) { mutableStateOf<OfficeGridHeaders?>(null) }
        // Cap frozen shift at half viewport at CURRENT zoom so zooming
        // in cannot let the strip swallow the sheet.
        fun freezeShiftX(scale: Float) = minOf(freezeW * scale, viewport.width / 2f)
        fun freezeShiftY(scale: Float) = minOf(freezeH * scale, viewport.height / 2f)
        fun clampOrigin(origin: Offset, scale: Float): Offset = Offset(
            origin.x.coerceIn(freezeW.toFloat(), maxOf(freezeW.toFloat(), documentSize.width - (viewport.width - freezeShiftX(scale)) / scale)),
            origin.y.coerceIn(freezeH.toFloat(), maxOf(freezeH.toFloat(), documentSize.height - (viewport.height - freezeShiftY(scale)) / scale)),
        )
        fun contentOffset(scale: Float): Offset = Offset(
            gutter.width + if (isWorkbook) freezeShiftX(scale) else (viewport.width - documentSize.width * scale).coerceAtLeast(0f) / 2f,
            gutter.height + if (isWorkbook) freezeShiftY(scale) else (viewport.height - documentSize.height * scale).coerceAtLeast(0f) / 2f,
        )
        fun transform(focus: Offset, pan: Offset, zoomChange: Float) {
            val (zoom, rawOrigin, direction) = viewportState.value
            val oldScale = baseScale * zoom
            val updatedZoom = (zoom * zoomChange).coerceIn(if (isWorkbook) 0.5f else 1f, 5f)
            val newScale = baseScale * updatedZoom
            val origin = clampOrigin(rawOrigin, oldScale)
            val nextOrigin = origin + (focus - contentOffset(oldScale)) / oldScale -
                (focus + pan - contentOffset(newScale)) / newScale
            val clampedOrigin = clampOrigin(nextOrigin, newScale)
            val movement = clampedOrigin - origin
            val nextDirection = if (updatedZoom == zoom && movement != Offset.Zero) {
                IntOffset(movement.x.sign.toInt(), movement.y.sign.toInt())
            } else direction
            viewportState.value = OfficeViewport(updatedZoom, clampedOrigin, nextDirection)
        }

        val (zoom, requestedOrigin) = viewportState.value
        val scale = baseScale * zoom
        val origin = clampOrigin(requestedOrigin, scale)
        if (isContinuous && document.pageTops.isNotEmpty()) {
            val target = document.pageTops.binarySearchBy(requestedOrigin.y) { it.toFloat() }
            val bottom = documentSize.height - viewport.height / scale
            val visiblePage = when {
                requestedOrigin.y == 0f -> 0
                target >= 0 -> target
                origin.y > 0f && origin.y >= bottom - 1f -> document.pageTops.lastIndex
                else -> {
                    val anchor = origin.y + viewport.height * 0.2f / scale
                    document.pageTops.indexOfLast { it <= anchor }.coerceAtLeast(0)
                }
            }
            LaunchedEffect(visiblePage) { onPageVisible(visiblePage) }
        }
        val visibleWidth = minOf(((viewport.width - freezeShiftX(scale)) / scale).roundToInt(), documentSize.width).coerceAtLeast(1)
        val visibleHeight = minOf(((viewport.height - freezeShiftY(scale)) / scale).roundToInt(), documentSize.height).coerceAtLeast(1)
        val rasterZoom = if (isContinuous) {
            listOf(1f, 1.25f, 1.5f, 2f, 3f, 4f, 5f).first { it >= zoom }
        } else zoom
        val rasterScale = minOf(
            baseScale * rasterZoom,
            2560f / maxOf(visibleWidth, visibleHeight) / if (isWorkbook) 2f else 1f,
            sqrt(3_000_000f / (visibleWidth.toFloat() * visibleHeight)) / if (isWorkbook) 2f else 1f,
        )
        val tile = if (isWorkbook) {
            // Paint margin: tile covers 50% beyond viewport each side so
            // scrolling does not expose blank white while paint runs.
            val mx = visibleWidth / 2; val my = visibleHeight / 2
            val ox = (origin.x.roundToInt() - mx).coerceAtLeast(freezeW)
            val oy = (origin.y.roundToInt() - my).coerceAtLeast(freezeH)
            val tw = minOf(visibleWidth + mx + (origin.x.roundToInt() - ox), documentSize.width - ox).coerceAtLeast(1)
            val th = minOf(visibleHeight + my + (origin.y.roundToInt() - oy), documentSize.height - oy).coerceAtLeast(1)
            OfficeTile(IntOffset(ox, oy), IntSize(tw, th),
                IntSize((tw * rasterScale).roundToInt().coerceAtLeast(1),
                    (th * rasterScale).roundToInt().coerceAtLeast(1)))
        } else OfficeTile(
            IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
            IntSize(visibleWidth, visibleHeight),
            IntSize((visibleWidth * rasterScale).roundToInt().coerceAtLeast(1),
                (visibleHeight * rasterScale).roundToInt().coerceAtLeast(1)),
        )
        // Frozen extent in twips from grid header boundaries at the
        // document origin; fallback estimates if labels do not reach.
        LaunchedEffect(document, part, freeze) {
            if (freeze.first <= 0 && freeze.second <= 0) { freezeExtent = 0 to 0; return@LaunchedEffect }
            val probe = OfficeTile(IntOffset.Zero,
                IntSize(maxOf(visibleWidth, 1), maxOf(visibleHeight, 1)), IntSize(1, 1))
            val headers = withContext(OfficeRenderer.dispatcher) { document.gridHeaders(probe) }
            freezeHeaders = headers
            fun colName(n: Int): String {
                var v = n; var out = ""
                while (v > 0) { v--; out = ('A' + v % 26) + out; v /= 26 }
                return out
            }
            val h = if (freeze.first > 0) headers?.rows?.firstOrNull { it.text == freeze.first.toString() }
                ?.end?.roundToInt() ?: freeze.first * 300 else 0
            val w = if (freeze.second > 0) headers?.columns?.firstOrNull { it.text == colName(freeze.second) }
                ?.end?.roundToInt() ?: freeze.second * 1200 else 0
            freezeExtent = w to h
        }
        var freezeFrames by remember(document, part) { mutableStateOf<List<OfficeFrame>>(emptyList()) }
        // Caret blink: phase resets visible on every caret move/edit so
        // typing feedback is never in the off phase; 530ms half-period.
        var caretBlinkOn by remember { mutableStateOf(true) }
        LaunchedEffect(EditBus.editing, EditBus.cursorRect) {
            caretBlinkOn = true
            if (!EditBus.editing) return@LaunchedEffect
            while (true) {
                kotlinx.coroutines.delay(530)
                caretBlinkOn = !caretBlinkOn
            }
        }
        var rendered by remember(document) { mutableStateOf<OfficeFrame?>(null) }
        var sharpFrames by remember(document, part) { mutableStateOf<List<OfficeFrame>>(emptyList()) }
        var previews by remember(document, part) { mutableStateOf<List<OfficeFrame>>(emptyList()) }
        var settledTile by remember(viewport) { mutableStateOf<OfficeTile?>(null) }
        val latestTile by rememberUpdatedState(tile)
        val latestOrigin by rememberUpdatedState(origin)
        val latestDirection by rememberUpdatedState(viewportState.value.direction)
        val latestScale by rememberUpdatedState(scale)
        val latestSharpScale by rememberUpdatedState(baseScale * rasterZoom)
        val currentSlideSwipe by rememberUpdatedState(onSlideSwipe)
        if (isContinuous) {
            LaunchedEffect(document, part, viewport, EditBus.invalidateTick) {
                snapshotFlow { latestTile }.collectLatest {
                    if (settledTile != null) delay(95)
                    settledTile = it
                }
            }
        }
        LaunchedEffect(document, part, viewport, EditBus.invalidateTick, freeze, freezeExtent) {
            val tickAtStart = EditBus.invalidateTick
            suspend fun paint(requested: OfficeTile): OfficeFrame {
                // Never paintTile while saveAs runs on the same native
                // doc (Sauce save crash): wait out the save, last
                // frame stays on screen meanwhile.
                var waitedMs = 0
                while ((EditBus.saving || EditBus.packageBusy) && waitedMs < 60_000) {
                    kotlinx.coroutines.delay(120); waitedMs += 120
                }
                BgLog.log("paint", "request tick=$tickAtStart part=$part origin=${requested.origin} twips=${requested.twips} px=${requested.pixels}")
                val frame = withContext(OfficeRenderer.dispatcher) {
                    val bitmap = document.render(part, requested).asImageBitmap()
                    val headers = if (isWorkbook) document.gridHeaders(requested) else null
                    OfficeFrame(requested, bitmap, headers, part)
                }
                BgLog.log("paint", "done tick=$tickAtStart origin=${requested.origin}")
                return frame
            }
            if (!isContinuous) {
                // XLSX/PPTX: on an edit tick paint the visible tile directly
                // (no settled gate exists here); old frame stays on screen
                // until the new one is ready, then swaps atomically.
                suspend fun paintStrips(it: OfficeTile, visOrigin: IntOffset = it.origin) {
                    // Frozen strips: top (origin.x,0), left (0,origin.y),
                    // corner (0,0). Same raster scale as main tile.
                    // Painted on edit ticks too, cleared on unfreeze:
                    // stale/ghost strips are a sev1 (checker 0.9.2).
                    if (isWorkbook && (freezeW > 0 || freezeH > 0)) {
                        val rs = if (it.twips.width > 0) it.pixels.width.toFloat() / it.twips.width else 1f
                        fun strip(ox: Int, oy: Int, tw: Int, th: Int) = OfficeTile(
                            IntOffset(ox, oy), IntSize(tw.coerceAtLeast(1), th.coerceAtLeast(1)),
                            IntSize((tw * rs).roundToInt().coerceAtLeast(1),
                                (th * rs).roundToInt().coerceAtLeast(1)))
                        // Cap paint to the visible capped shift: deep
                        // freeze must not allocate a huge bitmap.
                        val capW = minOf(freezeW, (it.pixels.width / 4 / rs).toInt().coerceAtLeast(1))
                        val capH = minOf(freezeH, (it.pixels.height / 4 / rs).toInt().coerceAtLeast(1))
                        val strips = mutableListOf<OfficeFrame>()
                        if (freezeH > 0) strips += paint(strip(visOrigin.x, 0, it.twips.width, capH))
                        if (freezeW > 0) strips += paint(strip(0, visOrigin.y, capW, it.twips.height))
                        if (freezeW > 0 && freezeH > 0) strips += paint(strip(0, 0, capW, capH))
                        freezeFrames = strips
                    } else freezeFrames = emptyList()
                }
                var lastPainted: OfficeTile? = null
                var lastStripOrigin: IntOffset? = null
                if (tickAtStart > 0) {
                    val visible = latestTile
                    rendered = paint(visible)
                    paintStrips(visible, IntOffset(latestOrigin.x.roundToInt(), latestOrigin.y.roundToInt()))
                    lastStripOrigin = IntOffset(latestOrigin.x.roundToInt(), latestOrigin.y.roundToInt())
                    lastPainted = visible
                    BgLog.log("paint", "direct visible tick=$tickAtStart swapped")
                } else if (freezeW <= 0 && freezeH <= 0) {
                    freezeFrames = emptyList()
                }
                snapshotFlow { latestTile }.conflate().collect {
                    val visOrigin = IntOffset(latestOrigin.x.roundToInt(), latestOrigin.y.roundToInt())
                    val covered = lastPainted?.let { lp ->
                        val mx = it.twips.width / 4; val my = it.twips.height / 4
                        lp.area.left <= it.area.left + mx && lp.area.top <= it.area.top + my &&
                        lp.area.right >= it.area.right - mx && lp.area.bottom >= it.area.bottom - my &&
                        lp.rasterScale >= it.rasterScale * 0.99f
                    } == true
                    if (it != lastPainted && !covered) {
                        rendered = paint(it); lastPainted = it
                        paintStrips(it, visOrigin); lastStripOrigin = visOrigin
                    } else if ((freezeW > 0 || freezeH > 0) && lastStripOrigin?.let {
                            kotlin.math.abs(visOrigin.x - it.x) > 300 ||
                            kotlin.math.abs(visOrigin.y - it.y) > 300
                        } != false) {
                        // Margin-covered scroll: main frame tracks origin,
                        // frozen strips must repaint or columns ghost.
                        paintStrips(it, visOrigin); lastStripOrigin = visOrigin
                    }
                }
                return@LaunchedEffect
            }
            if (tickAtStart > 0) {
                // DOCX/PDF edit repaint (v0.7.2): paint every visible sharp
                // tile directly, bypassing the settledTile gate, into a fresh
                // list. The old frames stay drawn until the whole visible
                // area is repainted, then swap in one assignment (no white
                // flash, no blank). Stale offscreen frames are dropped at
                // the swap so a reflowed document cannot resurface old text
                // on scroll; they repaint through the normal path.
                val fresh = mutableListOf<OfficeFrame>()
                var guard = 0
                while (guard++ < 128) {
                    val missing = missingSharpTile(
                        latestTile.area, document.pageFrames, latestSharpScale, fresh)
                        ?: break
                    fresh += paint(missing)
                }
                sharpFrames = fresh
                previews = emptyList()
                BgLog.log("paint", "direct visible tick=$tickAtStart tiles=${fresh.size} swapped")
            }
            var attemptedPreview: OfficeTile? = null
            snapshotFlow { latestTile to settledTile }.conflate().collect {
                while (true) {
                    val visible = latestTile
                    val targetScale = latestSharpScale
                    val missingVisible = missingSharpTile(visible.area, document.pageFrames, targetScale, sharpFrames)
                    val nextSharp = if (missingVisible == null) {
                        val ahead = previewWindow(visible.area, documentSize, latestDirection, 0.30f, 0f)
                        missingSharpTile(ahead, document.pageFrames, targetScale, sharpFrames)
                    } else if (sharpFrames.isEmpty() || visible == settledTile) {
                        missingVisible
                    } else {
                        null
                    }
                    if (nextSharp != null) {
                        val frame = paint(nextSharp)
                        val current = latestTile.area
                        val retainedArea = previewWindow(current, documentSize, latestDirection, 0.30f, 0.35f)
                        val overlap = nextSharp.area.intersect(retainedArea)
                        if (overlap.width <= 0 || overlap.height <= 0) continue
                        val frames = (sharpFrames + frame).toMutableList()
                        var pixels = frames.sumOf { it.tile.pixelCount }
                        while (pixels > SHARP_CACHE_PIXELS) {
                            val index = frames.indexOfFirst {
                                val visibleOverlap = it.tile.area.intersect(current)
                                visibleOverlap.width <= 0 || visibleOverlap.height <= 0
                            }.takeIf { it >= 0 } ?: frames.indexOfFirst {
                                it.tile.rasterScale < latestSharpScale * 0.99f
                            }
                            if (index < 0) break
                            pixels -= frames.removeAt(index).tile.pixelCount
                        }
                        sharpFrames = frames
                        if (frame !in frames && visible == latestTile) break
                        continue
                    }
                    if (missingVisible == null || previews.any {
                            it.tile.area.covers(missingVisible.area.intersect(visible.area))
                        }
                    ) break
                    val area = previewWindow(visible.area, documentSize, latestDirection, 0.90f, 0.35f)
                    val previewScale = minOf(
                        latestScale * 0.5f, 1200f / maxOf(area.width, area.height),
                        sqrt(500_000f / (area.width.toFloat() * area.height)),
                    )
                    val request = OfficeTile(
                        area.topLeft, IntSize(area.width, area.height),
                        IntSize(
                            (area.width * previewScale).roundToInt().coerceAtLeast(1),
                            (area.height * previewScale).roundToInt().coerceAtLeast(1),
                        ),
                    )
                    if (request == attemptedPreview) break
                    attemptedPreview = request
                    val preview = paint(request)
                    val overlap = area.intersect(latestTile.area)
                    if (overlap.width > 0 && overlap.height > 0) {
                        previews = previews.takeLast(1) + preview
                    } else {
                        attemptedPreview = null
                    }
                }
            }
        }

        // Editing invalidation no longer clears frames here (v0.7.2): the
        // old frame stays visible until the paint effect's direct visible
        // repaint swaps in fresh tiles atomically. Clearing first was the
        // white-flash/blank path and, if the repaint then stalled on the
        // settled gate, the stale-or-blank screen the Director reported.
        val headerTextColor = colors.secondaryContent
        val headerText = remember(headerTextColor, density) {
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = headerTextColor.toArgb()
                textAlign = android.graphics.Paint.Align.CENTER
                textSize = with(density) { 11.sp.toPx() }
            }
        }
        val drawOrder = remember(sharpFrames) { sharpFrames.sortedBy { it.tile.rasterScale } }
        val loading = if (isContinuous) drawOrder.isEmpty() else rendered == null || rendered!!.part != part
        val tapTracker = remember { TapTracker() }
        var rangeAnchorPoint by remember { mutableStateOf<IntOffset?>(null) }
        var selectionDrag by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
        LaunchedEffect(part, EditBus.editing) { selectionDrag = null }
        // Cell overlay editor pan (v0.9.1): on edit entry, if the cell
        // is off-viewport or under the IME (imePadding already shrinks
        // this Box above the keyboard, so below-viewport = under IME),
        // pan the origin so the whole cell sits inside with a margin.
        // Restore is not required; mid-edit scrolling never re-pans.
        fun ensureCellVisible(layout: IntRect) {
            val visW = (viewport.width - freezeShiftX(scale)) / scale
            val visH = (viewport.height - freezeShiftY(scale)) / scale
            val margin = with(density) { 12.dp.toPx() } / scale
            var nx = origin.x
            var ny = origin.y
            val frozenX = freezeW > 0 && layout.left < freezeW
            val frozenY = freezeH > 0 && layout.top < freezeH
            if (!frozenX && (layout.width >= visW || layout.left < origin.x + margin)) {
                nx = layout.left - margin
            } else if (!frozenX && layout.right > origin.x + visW - margin) {
                nx = layout.right - visW + margin
            }
            if (!frozenY && (layout.height >= visH || layout.top < origin.y + margin)) {
                ny = layout.top - margin
            } else if (!frozenY && layout.bottom > origin.y + visH - margin) {
                ny = layout.bottom - visH + margin
            }
            val clamped = clampOrigin(Offset(nx, ny), scale)
            if (clamped != viewportState.value.origin) {
                viewportState.value = viewportState.value.copy(origin = clamped)
            }
        }
        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(documentSize, viewport, baseScale, freeze, freezeExtent, part) {
                    // Phase A tap handling: single tap fires on release with
                    // no double-tap-timeout wait (instant cell select +
                    // formula sync); double-tap tracked manually. Drags (past touch slop) and multi-touch are
                    // left to the navigation gesture below.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downOrigin = viewportState.value.origin
                        var moveAt = 0L
                        var maxDist = 0f
                        var multi = false
                        var canceled = false
                        var upPos = down.position
                        var upAt = down.uptimeMillis
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } > 1) multi = true
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // Compose 1.7.6 has no PointerInputChange
                            // .isCanceled; a consumed up (gesture taken
                            // over / canceled by another detector) is
                            // the available cancel signal. A hard system
                            // cancel throws CancellationException out of
                            // awaitPointerEvent, so tap code never runs.
                            if (!change.pressed && change.isConsumed) canceled = true
                            maxDist = maxOf(maxDist, (change.position - down.position).getDistance())
                            if (moveAt == 0L && maxDist > viewConfiguration.touchSlop) moveAt = change.uptimeMillis
                            if (EditBus.editing && change.pressed &&
                                moveAt - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis &&
                                maxDist > viewConfiguration.touchSlop) {
                                if (selectionDrag == null) EditBus.status = "Selecting... release to finish"
                                selectionDrag = down.position to change.position
                            }
                            upPos = change.position; upAt = change.uptimeMillis
                            if (!change.pressed) break
                        }
                        // A canceled gesture or a long hold is not a tap:
                        // neither may select a cell or open cell edit.
                        if (canceled || multi) { selectionDrag = null; return@awaitEachGesture }
                        // Long-press drag = selection handles gesture:
                        // press-hold then drag extends engine selection
                        // from anchor to release point (Word/PPTX/Calc).
                        if (EditBus.editing &&
                            moveAt - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis &&
                            maxDist > viewConfiguration.touchSlop) {
                            EditBus.commitCellEdit()
                            val sc2 = baseScale * viewportState.value.zoom
                            val org2 = clampOrigin(viewportState.value.origin, sc2)
                            val a = document.layoutToDoc(clampOrigin(downOrigin, sc2) + (down.position - contentOffset(sc2)) / sc2)
                            val b = document.layoutToDoc(org2 + (upPos - contentOffset(sc2)) / sc2)
                            selectionDrag = null
                            if (a != null && b != null) {
                                EditBus.status = "Selection extended. Copy, cut, or format it."
                                OfficeRenderer.post { document.mouseDrag(a.x, a.y, b.x, b.y) }
                                EditBus.tapTick++
                            }
                            return@awaitEachGesture
                        }
                        if (maxDist > viewConfiguration.touchSlop ||
                            upAt - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis)
                            return@awaitEachGesture
                        val isDouble = upAt - tapTracker.at in 1..350 &&
                            (upPos - tapTracker.pos).getDistance() < 64.dp.toPx()
                        tapTracker.at = if (isDouble) 0L else upAt
                        tapTracker.pos = upPos
                        if (!EditBus.editing) {
                            if (isDouble) {
                                val currentZoom = viewportState.value.zoom
                                transform(upPos, Offset.Zero, if (currentZoom == 1f) 2f else 1f / currentZoom)
                            }
                            return@awaitEachGesture
                        }
                        val sc = baseScale * viewportState.value.zoom
                        val org = clampOrigin(viewportState.value.origin, sc)
                        // Tap inside a frozen strip maps to frozen doc
                        // coords, not the scrolled main area.
                        val inFreezeTop = freezeH > 0 && upPos.y >= gutter.height &&
                            upPos.y < gutter.height + freezeShiftY(sc)
                        val inFreezeLeft = freezeW > 0 && upPos.x >= gutter.width &&
                            upPos.x < gutter.width + freezeShiftX(sc)
                        val layout = when {
                            inFreezeTop || inFreezeLeft -> Offset(
                                if (inFreezeLeft) (upPos.x - gutter.width) / sc
                                else org.x + (upPos.x - contentOffset(sc).x) / sc,
                                if (inFreezeTop) (upPos.y - gutter.height) / sc
                                else org.y + (upPos.y - contentOffset(sc).y) / sc,
                            )
                            else -> org + (upPos - contentOffset(sc)) / sc
                        }
                        val docPoint = document.layoutToDoc(layout) ?: return@awaitEachGesture
                        when {
                            // Range selection armed from the panel:
                            // first tap anchors, second tap drags the
                            // engine selection to a real range.
                            isWorkbook && EditBus.rangeSelectArmed && !isDouble -> {
                                EditBus.commitCellEdit()
                                if (!EditBus.rangeAnchorSet) {
                                    EditBus.rangeAnchorSet = true
                                    EditBus.status = "Range start set. Tap the opposite corner cell."
                                    OfficeRenderer.post { document.mouse(docPoint.x, docPoint.y, 1) }
                                    rangeAnchorPoint = docPoint
                                } else {
                                    val anchor = rangeAnchorPoint
                                    EditBus.rangeSelectArmed = false
                                    EditBus.rangeAnchorSet = false
                                    EditBus.status = "Range selected. Merge, sort, copy now act on it."
                                    if (anchor != null) OfficeRenderer.post {
                                        document.mouseDrag(anchor.x, anchor.y, docPoint.x, docPoint.y)
                                    }
                                    rangeAnchorPoint = null
                                }
                                EditBus.tapTick++
                            }
                            // Double-tap a cell: surface cell-edit mode
                            // (formula-bar editor, check/X). Engine in-cell
                            // edit (mouse count 2) is the laggy path on
                            // device, so it is not used for sheets.
                            isDouble && isWorkbook -> {
                                EditBus.commitCellEdit()
                                EditBus.tapTick++
                                OfficeRenderer.post { document.mouse(docPoint.x, docPoint.y, 1) }
                                // Draft seeds only after the target cell's
                                // address+formula callbacks sync, never
                                // from the previous cell's stale formula.
                                EditBus.beginCellEdit(awaitingSync = true)
                            }
                            isDouble -> OfficeRenderer.post { document.mouse(docPoint.x, docPoint.y, 2) }
                            else -> {
                                // Tap another cell while editing commits
                                // first, in LOK-queue order (Excel behavior).
                                EditBus.commitCellEdit()
                                EditBus.tapTick++
                                OfficeRenderer.post { document.mouse(docPoint.x, docPoint.y, 1) }
                            }
                        }
                    }
                }
                .pointerInput(documentSize, viewport, baseScale, freeze, freezeExtent, part) {
                    detectOfficeNavigation(
                        slideAtFit = { format == OfficeFormat.SLIDES && viewportState.value.zoom <= 1.01f },
                        onNavigate = { currentSlideSwipe(it) },
                        onTransform = ::transform,
                    )
                },
        ) {
            drawRect(colors.canvas)
            val frame = rendered
            if (!isContinuous && frame == null) return@Canvas
            val offset = contentOffset(scale)
            clipRect(gutter.width.toFloat(), gutter.height.toFloat()) {
                if (isWorkbook) drawRect(Color.White)
                fun drawFrame(image: OfficeFrame) {
                    val left = (image.tile.origin.x - origin.x) * scale + offset.x
                    val top = (image.tile.origin.y - origin.y) * scale + offset.y
                    drawImage(
                        image.bitmap,
                        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                        dstSize = IntSize(
                            ((left + image.tile.twips.width * scale).roundToInt() - left.roundToInt()).coerceAtLeast(1),
                            ((top + image.tile.twips.height * scale).roundToInt() - top.roundToInt()).coerceAtLeast(1),
                        ),
                    )
                }
                if (isContinuous) {
                    for (page in document.pageFrames) {
                        val visible = page.intersect(tile.area)
                        if (visible.width > 0 && visible.height > 0) {
                            drawRect(Color.White,
                                topLeft = (Offset(visible.left.toFloat(), visible.top.toFloat()) - origin) * scale + offset,
                                size = Size(visible.width * scale, visible.height * scale))
                        }
                    }
                    previews.forEach { drawFrame(it) }
                    drawOrder.forEach { sharp ->
                        val overlap = sharp.tile.area.intersect(tile.area)
                        if (overlap.width > 0 && overlap.height > 0) drawFrame(sharp)
                    }
                } else {
                    clipRect(gutter.width + freezeShiftX(scale), gutter.height + freezeShiftY(scale)) {
                        frame?.let { drawFrame(it) }
                    }
                    // Frozen strips pinned at gutter edge + divider.
                    for (strip in if (freezeW > 0 || freezeH > 0) freezeFrames else emptyList()) {
                        val left = if (strip.tile.origin.x == 0) gutter.width.toFloat()
                            else offset.x
                        val top = if (strip.tile.origin.y == 0) gutter.height.toFloat()
                            else offset.y
                        drawImage(strip.bitmap,
                            dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                            dstSize = IntSize(
                                minOf((strip.tile.twips.width * scale).roundToInt(),
                                    if (strip.tile.origin.x == 0) freezeShiftX(scale).roundToInt() else Int.MAX_VALUE)
                                    .coerceAtLeast(1),
                                minOf((strip.tile.twips.height * scale).roundToInt(),
                                    if (strip.tile.origin.y == 0) freezeShiftY(scale).roundToInt() else Int.MAX_VALUE)
                                    .coerceAtLeast(1)))
                    }
                    if (freezeH > 0) drawLine(colors.divider,
                        Offset(gutter.width.toFloat(), gutter.height + freezeShiftY(scale)),
                        Offset(size.width, gutter.height + freezeShiftY(scale)), strokeWidth = 2f)
                    if (freezeW > 0) drawLine(colors.divider,
                        Offset(gutter.width + freezeShiftX(scale), gutter.height.toFloat()),
                        Offset(gutter.width + freezeShiftX(scale), size.height), strokeWidth = 2f)
                }
            }
            // Overlays clipped to the content area: a cell scrolled
            // partly under the row/column gutter must not paint its
            // stroke/selection/caret ghost inside the gutter.
            if (EditBus.editing || EditBus.cellRect != null || EditBus.selectionRects.isNotEmpty()) {
                // Caret (v0.7.3): blue, minimum 2.5px wide in screen pixels.
                // v0.7.2 drew the white theme accent at docToLayout width
                // (min 2 layout units) times scale (~0.06 px/unit on a
                // phone-width page) = sub-pixel white on a white page.
                // Visibility is owned by the local blink + known rect, not
                // the engine CURSOR_VISIBLE signal (latch bug, see EditBus).
                val offset2 = contentOffset(scale)
                // Pin per-axis inside frozen extent (checker sev1):
                // frozen cell stroke/caret sits on its strip, not
                // scrolled off with the main area.
                fun pinnedTopLeft(layout: IntRect): Offset = Offset(
                    if (freezeW > 0 && layout.left < freezeW)
                        gutter.width + layout.left * scale
                    else (layout.left - origin.x) * scale + offset2.x,
                    if (freezeH > 0 && layout.top < freezeH)
                        gutter.height + layout.top * scale
                    else (layout.top - origin.y) * scale + offset2.y,
                )
                fun overlay(rect: IntRect?, fill: Color?, stroke: Color?) {
                    val layout = rect?.let { document.docToLayout(it) } ?: return
                    val tl = pinnedTopLeft(layout)
                    val sz = Size(layout.width * scale, layout.height * scale)
                    // Clip per-axis: frozen rects may paint inside the
                    // strip (gutter clip), scrolled rects stop at the
                    // freeze shift so they never ghost over gutter/strip.
                    val clipL = gutter.width + if (freezeW > 0 && layout.left < freezeW) 0f else freezeShiftX(scale)
                    val clipT = gutter.height + if (freezeH > 0 && layout.top < freezeH) 0f else freezeShiftY(scale)
                    clipRect(clipL, clipT) {
                        if (fill != null) drawRect(fill, topLeft = tl, size = sz)
                        if (stroke != null) drawRect(stroke, topLeft = tl, size = sz,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f))
                    }
                }
                EditBus.selectionRects.forEach { overlay(it, CaretBlue.copy(alpha = 0.42f), CaretBlue) }
                // Visible selection handles at the first/last rect so the
                // selection reads as selected even on pale document text.
                clipRect(gutter.width.toFloat(), gutter.height.toFloat()) {
                val selLayouts = EditBus.selectionRects.mapNotNull { document.docToLayout(it) }
                if (selLayouts.isNotEmpty()) {
                    val first = selLayouts.first(); val last = selLayouts.last()
                    val h1 = pinnedTopLeft(first)
                    val h2 = pinnedTopLeft(last) + Offset(last.width * scale, last.height * scale)
                    for (h in listOf(h1, h2)) {
                        drawCircle(Color.White, radius = 7.dp.toPx(), center = h)
                        drawCircle(CaretBlue, radius = 7.dp.toPx(), center = h,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                        drawCircle(CaretBlue, radius = 3.dp.toPx(), center = h)
                    }
                }
                selectionDrag?.let { (a, b) ->
                    val tl = Offset(minOf(a.x, b.x), minOf(a.y, b.y))
                    val sz = Size(kotlin.math.abs(b.x - a.x), kotlin.math.abs(b.y - a.y))
                    drawRect(CaretBlue.copy(alpha = 0.35f), topLeft = tl, size = sz)
                    drawRect(CaretBlue, topLeft = tl, size = sz,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                    for (h in listOf(a, b)) {
                        drawCircle(Color.White, radius = 8.dp.toPx(), center = h)
                        drawCircle(CaretBlue, radius = 8.dp.toPx(), center = h,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                    }
                }
                }
                overlay(EditBus.cellRect, null, CaretBlue)
                if (EditBus.editing && caretBlinkOn) {
                    val layout = EditBus.cursorRect?.let { document.docToLayout(it) }
                    if (layout != null) {
                        val tl = pinnedTopLeft(layout)
                        val clipL = gutter.width + if (freezeW > 0 && layout.left < freezeW) 0f else freezeShiftX(scale)
                        val clipT = gutter.height + if (freezeH > 0 && layout.top < freezeH) 0f else freezeShiftY(scale)
                        clipRect(clipL, clipT) {
                            drawRect(
                                CaretBlue,
                                topLeft = tl,
                                size = Size(
                                    maxOf(layout.width * scale, 2.5f),
                                    maxOf(layout.height * scale, 12f),
                                ),
                            )
                        }
                    }
                }
            }
            if (isWorkbook) {
                val mainHeaders = frame?.headers
                val mergedHeaders = if (mainHeaders != null && freezeHeaders != null &&
                    (freeze.first > 0 || freeze.second > 0)) OfficeGridHeaders(
                    (freezeHeaders!!.columns.filter { c ->
                        c.text.fold(0) { acc, ch -> acc * 26 + (ch - 'A' + 1) } in 1..freeze.second
                    } + mainHeaders.columns).distinctBy { it.text },
                    (freezeHeaders!!.rows.filter { r ->
                        (r.text.toIntOrNull() ?: 0) in 1..freeze.first
                    } + mainHeaders.rows).distinctBy { it.text },
                ) else mainHeaders
                drawOfficeGridHeaders(mergedHeaders, gutter, scale, origin, headerText, colors.divider, freeze, (freezeShiftX(scale) / scale).toInt(), (freezeShiftY(scale) / scale).toInt())
            }
        }
        if (loading) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            OfficeLoadingIndicator(colors.accent)
        }
        // In-cell overlay editor (v0.9.1): same Box as the Canvas,
        // same docToLayout + scale/origin/contentOffset transform as
        // the cell stroke, so it tracks the cell through zoom/scroll.
        // The engine stays out of edit mode until commit (paste+Enter);
        // the opaque overlay covers the stale rendered value with the
        // live shared draft, formula bar mirroring it.
        if (isWorkbook && EditBus.editing && EditBus.cellEditActive) {
            val layout = EditBus.cellRect?.let { document.docToLayout(it) }
            if (layout != null) {
              val vpPx = IntSize(constraints.maxWidth, constraints.maxHeight)
              val padX = gutter.width + if (freezeW > 0 && layout.left < freezeW) 0 else freezeShiftX(scale).roundToInt()
              val padY = gutter.height + if (freezeH > 0 && layout.top < freezeH) 0 else freezeShiftY(scale).roundToInt()
              Box(Modifier.fillMaxSize().padding(start = with(density){padX.toDp()}, top = with(density){padY.toDp()}).clipToBounds()) {
                Box(Modifier.offset(x = with(density){(-padX).toDp()}, y = with(density){(-padY).toDp()})) {
                CellOverlayEditor(
                    layout = layout,
                    scale = scale,
                    origin = origin,
                    contentOffset = contentOffset(scale),
                    viewportPx = vpPx,
                    gutter = gutter,
                    zoom = zoom,
                    freezeW = freezeW,
                    freezeH = freezeH,
                    onEnsureVisible = { ensureCellVisible(layout) },
                )
                }
              }
            }
        }
    }
}

// In-cell overlay editor (v0.9.1, CELL-OVERLAY-EDITOR-SPEC): one
// BasicTextField drawn exactly over the active cell, bound to the
// shared EditBus TextFieldValue (caret at end on entry, select-all /
// Backspace are standard field semantics). No engine round-trip per
// keystroke, no tile repaint until commit. Single-line v1: long text
// grows the editor rightward past the cell width (Excel behavior),
// capped at the visible width minus gutter, then scrolls inside.
@Composable
private fun CellOverlayEditor(
    layout: IntRect,
    scale: Float,
    origin: Offset,
    contentOffset: Offset,
    viewportPx: IntSize,
    gutter: IntSize,
    zoom: Float,
    freezeW: Int = 0,
    freezeH: Int = 0,
    onEnsureVisible: () -> Unit,
) {
    val density = LocalDensity.current
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val textMeasurer = rememberTextMeasurer()
    val pending = EditBus.cellEditPendingSync
    val draft = EditBus.cellDraftValue

    // Pan once per entry / sync-confirm so the cell sits above the IME;
    // keyed on the entry tick only, so scrolling mid-edit never snaps.
    LaunchedEffect(EditBus.cellEditTick) {
        if (EditBus.cellEditActive && !EditBus.cellEditPendingSync) onEnsureVisible()
    }
    // Overlay owns the keyboard on double-tap entry. Formula-bar entry
    // (cellEditFocusOverlay=false) keeps focus there; tapping either
    // surface mid-edit moves focus naturally, this effect does not
    // re-fire and never steals it back.
    val editorVisible = (layout.right - origin.x) * scale + contentOffset.x > gutter.width &&
        (layout.bottom - origin.y) * scale + contentOffset.y > gutter.height
    LaunchedEffect(EditBus.cellEditTick, pending, editorVisible) {
        if (editorVisible && EditBus.cellEditActive && !pending && EditBus.cellEditFocusOverlay) {
            repeat(8) {
                try { focusRequester.requestFocus(); return@LaunchedEffect }
                catch (_: Throwable) { delay(80) }
            }
        }
    }

    // Pin per-axis inside frozen extent, matching strip draw/tap.
    val topLeft = Offset(
        if (freezeW > 0 && layout.left < freezeW) gutter.width + layout.left * scale
        else (layout.left - origin.x) * scale + contentOffset.x,
        if (freezeH > 0 && layout.top < freezeH) gutter.height + layout.top * scale
        else (layout.top - origin.y) * scale + contentOffset.y,
    )
    val cellWidthPx = layout.width * scale
    val cellHeightPx = layout.height * scale
    val fontSize = (14f * zoom).coerceIn(12f, 20f).sp
    val textStyle = TextStyle(color = Color(0xFF1A1A1A), fontSize = fontSize)
    val minHeightPx = with(density) { 36.dp.toPx() }
    val heightPx = maxOf(cellHeightPx, minHeightPx)
        .coerceAtMost((viewportPx.height - topLeft.y).coerceAtLeast(minHeightPx))
    val widthPx = if (pending) {
        maxOf(cellWidthPx, minHeightPx)
    } else {
        val textWidthPx = textMeasurer.measure(
            AnnotatedString(draft.text), textStyle, maxLines = 1, softWrap = false,
        ).size.width.toFloat()
        val paddingPx = with(density) { 12.dp.toPx() }
        val capPx = (viewportPx.width - maxOf(topLeft.x, gutter.width.toFloat()) -
            with(density) { 4.dp.toPx() })
            .coerceAtLeast(with(density) { 48.dp.toPx() })
        maxOf(cellWidthPx, textWidthPx + paddingPx).coerceAtMost(capPx)
    }

    // Fully scrolled under gutter/freeze strip or offscreen: do not
    // compose an invisible-but-focused editor over the gutter.
    val shiftX = minOf(freezeW * scale, viewportPx.width / 2f)
    val shiftY = minOf(freezeH * scale, viewportPx.height / 2f)
    val clipL = gutter.width + if (freezeW > 0 && layout.left < freezeW) 0f else shiftX
    val clipT = gutter.height + if (freezeH > 0 && layout.top < freezeH) 0f else shiftY
    if (topLeft.x + widthPx <= clipL || topLeft.y + heightPx <= clipT ||
        topLeft.x >= viewportPx.width || topLeft.y >= viewportPx.height) return

    fun commit() {
        if (EditBus.cellEditPendingSync) return
        EditBus.commitCellEdit()
        focusManager.clearFocus()
    }
    fun cancel() {
        EditBus.cancelCellEdit()
        focusManager.clearFocus()
    }

    Box(
        Modifier
            .offset { IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()) }
            .size(with(density) { widthPx.toDp() }, with(density) { heightPx.toDp() })
            .background(Color.White)
            .border(2.dp, CaretBlue),
    ) {
        if (pending) {
            // Target cell not synced yet: cover the rect with a loading
            // state, no field, no focus, keyboard down. The seeded
            // draft appears only after address+formula confirm.
            Box(
                Modifier.fillMaxSize()
                    .semantics { contentDescription = "Loading cell" },
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    Modifier.size(18.dp), color = CaretBlue, strokeWidth = 2.dp)
            }
        } else {
            BasicTextField(
                value = draft,
                onValueChange = { EditBus.updateCellDraft(it) },
                modifier = Modifier.fillMaxSize()
                    .focusRequester(focusRequester)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) false
                        else when (ev.key) {
                            Key.Escape -> { cancel(); true }
                            Key.Enter, Key.NumPadEnter -> { commit(); true }
                            else -> false
                        }
                    }
                    .padding(horizontal = 4.dp)
                    .semantics { contentDescription = "Cell editor" },
                textStyle = textStyle,
                cursorBrush = SolidColor(CaretBlue),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commit() }),
                decorationBox = { inner ->
                    Box(Modifier.fillMaxSize(),
                        contentAlignment = Alignment.CenterStart) { inner() }
                },
            )
        }
    }
}

private suspend fun PointerInputScope.detectOfficeNavigation(
    slideAtFit: () -> Boolean,
    onNavigate: (Int) -> Unit,
    onTransform: (Offset, Offset, Float) -> Unit,
) = coroutineScope {
    var fling: Job? = null
    val touchSlop = viewConfiguration.touchSlop
    val slideThreshold = 32.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        fling?.cancel()
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var totalPan = Offset.Zero
        var totalZoom = 1f
        var dragging = false
        var usedMultipleFingers = false
        var useSlideSwipe = slideAtFit()
        var slideNavigated = false
        var selectionGesture = false
        var firstMoveAt = 0L
        var releasedAt: Long
        var lastMove = down.uptimeMillis
        var focus = down.position
        do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed && it.position != it.previousPosition }) return@awaitEachGesture
            val pressed = event.changes.count { it.pressed }
            if (pressed > 1) {
                usedMultipleFingers = true
                useSlideSwipe = false
            }
            val pan = event.calculatePan()
            val zoom = event.calculateZoom()
            totalPan += pan
            totalZoom *= zoom
            if (pan != Offset.Zero || zoom != 1f) {
                focus = event.calculateCentroid(useCurrent = false)
                if (!usedMultipleFingers) {
                    val change = event.changes.first()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    lastMove = change.uptimeMillis
                }
            }
            if (firstMoveAt == 0L && totalPan.getDistance() > touchSlop)
                firstMoveAt = event.changes.first().uptimeMillis
            if (EditBus.editing && firstMoveAt - down.uptimeMillis >
                    viewConfiguration.longPressTimeoutMillis) selectionGesture = true
            if (!dragging) {
                val zoomMotion = abs(1f - totalZoom) * event.calculateCentroidSize(useCurrent = false)
                dragging = zoomMotion > touchSlop || totalPan.getDistance() > touchSlop
                if (dragging && !useSlideSwipe && !selectionGesture) onTransform(focus, totalPan, totalZoom)
            } else if (!useSlideSwipe && !selectionGesture && (pan != Offset.Zero || zoom != 1f)) {
                onTransform(focus, pan, zoom)
            }
            // Slide swipe fires the moment the horizontal threshold is
            // crossed, not only on release: automated/held swipes and
            // consumed up-events previously ate the navigation.
            if (dragging && useSlideSwipe && !selectionGesture && !slideNavigated &&
                abs(totalPan.x) >= slideThreshold && abs(totalPan.x) > abs(totalPan.y)) {
                slideNavigated = true
                onNavigate(if (totalPan.x < 0) 1 else -1)
            }
            if (dragging) event.changes.forEach {
                if (it.position != it.previousPosition) it.consume()
            }
            releasedAt = event.changes.first().uptimeMillis
        } while (event.changes.any { it.pressed })

        if (dragging && !selectionGesture) {
            if (useSlideSwipe) {
                if (!slideNavigated && abs(totalPan.x) >= slideThreshold && abs(totalPan.x) > abs(totalPan.y)) {
                    onNavigate(if (totalPan.x < 0) 1 else -1)
                }
            } else if (!usedMultipleFingers && releasedAt - lastMove <= 70L) {
                val velocity = tracker.calculateVelocity()
                val distance = Offset(
                    (velocity.x * 0.18f).coerceIn(-size.width.toFloat(), size.width.toFloat()),
                    (velocity.y * 0.18f).coerceIn(-size.height.toFloat(), size.height.toFloat()),
                )
                if (distance.getDistance() > touchSlop) fling = launch {
                    var previous = 0f
                    Animatable(0f).animateTo(1f, tween(300, easing = LinearOutSlowInEasing)) {
                        onTransform(focus, distance * (value - previous), 1f)
                        previous = value
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawOfficeGridHeaders(
    headers: OfficeGridHeaders?,
    gutter: IntSize,
    scale: Float,
    origin: Offset,
    text: android.graphics.Paint,
    border: Color,
    freeze: Pair<Int, Int> = 0 to 0,
    freezeW: Int = 0,
    freezeH: Int = 0,
) {
    val x = gutter.width.toFloat()
    val y = gutter.height.toFloat()
    drawLine(border, Offset(0f, y), Offset(size.width, y))
    drawLine(border, Offset(x, 0f), Offset(x, size.height))
    if (headers == null) return

    val baseline = (text.ascent() + text.descent()) / 2f
    clipRect(left = x, bottom = y) {
        for (label in headers.columns) {
            // Frozen columns pin at the gutter; the rest shift right
            // by the frozen extent to align with the main tile.
            val colIndex = label.text.fold(0) { acc, c -> acc * 26 + (c - 'A' + 1) }
            val pinned = freeze.second > 0 && colIndex in 1..freeze.second
            val start = x + (if (pinned) label.start else label.start - origin.x + freezeW) * scale
            val end = x + (if (pinned) label.end else label.end - origin.x + freezeW) * scale
            if (end <= x || start >= size.width) continue
            drawLine(border, Offset(end, 0f), Offset(end, y))
            val center = (start + end) / 2f
            val halfWidth = text.measureText(label.text) / 2f
            if (center - halfWidth < maxOf(start, x) || center + halfWidth > minOf(end, size.width)) continue
            clipRect(left = start, right = end) {
                drawIntoCanvas { it.nativeCanvas.drawText(label.text, center, y / 2f - baseline, text) }
            }
        }
    }
    clipRect(top = y, right = x) {
        for (label in headers.rows) {
            val rowIndex = label.text.toIntOrNull() ?: 0
            val pinned = freeze.first > 0 && rowIndex in 1..freeze.first
            val start = y + (if (pinned) label.start else label.start - origin.y + freezeH) * scale
            val end = y + (if (pinned) label.end else label.end - origin.y + freezeH) * scale
            if (end <= y || start >= size.height) continue
            drawLine(border, Offset(0f, end), Offset(x, end))
            val center = (start + end) / 2f
            val halfHeight = text.textSize / 2f
            if (center - halfHeight < maxOf(start, y) || center + halfHeight > minOf(end, size.height)) continue
            drawIntoCanvas { it.nativeCanvas.drawText(label.text, x / 2f, center - baseline, text) }
        }
    }
}
