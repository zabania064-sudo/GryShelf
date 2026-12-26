package com.grimm.gryshelf

// On-device OCR for scanned PDFs: Tesseract 5 via Tesseract4Android
// 4.7.0 (Apache-2.0, non-OpenMP arm64 build for low-end stability),
// tessdata_fast eng + fil bundled in assets (size accepted).
// Recognized words are written back as an invisible text layer
// (rendering mode 3) positioned over the scan, so the page becomes
// searchable/selectable without changing how it looks.
import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

object PdfOcr {

    data class Word(
        val text: String,
        val left: Int, val top: Int, val right: Int, val bottom: Int,
        val confidence: Float,
    )

    data class PageResult(
        val words: List<Word>,
        val text: String,
        val meanConfidence: Int,
        val imageWidth: Int,
        val imageHeight: Int,
    )

    val LANGUAGES = listOf("eng" to "English", "eng+fil" to "English + Filipino")

    /** Copy bundled traineddata to app storage once (Tesseract needs
     *  real files). Returns the base dir containing tessdata/. */
    fun ensureData(context: Context): File {
        val base = File(context.filesDir, "tesseract")
        val dir = File(base, "tessdata").apply { mkdirs() }
        for (lang in listOf("eng", "fil")) {
            val dest = File(dir, "$lang.traineddata")
            val assetSize = try {
                context.assets.openFd("tessdata/$lang.traineddata").use { it.length }
            } catch (_: Throwable) { -1L }
            if (dest.exists() && assetSize > 0 && dest.length() == assetSize) continue
            val temp = File(dir, "$lang.traineddata.tmp")
            context.assets.open("tessdata/$lang.traineddata").use { input ->
                temp.outputStream().use { input.copyTo(it) }
            }
            check(temp.length() > 0) { "OCR language data copy failed for $lang" }
            if (dest.exists()) dest.delete()
            check(temp.renameTo(dest)) { "OCR language data install failed for $lang" }
        }
        return base
    }

    /** Render one page for OCR: ~300 DPI, capped so a huge page
     *  cannot exhaust memory on a low-end phone. GRAY keeps the
     *  bitmap small; Tesseract binarizes internally. */
    fun renderPage(doc: PDDocument, pageIndex: Int): Bitmap {
        val page = doc.getPage(pageIndex)
        val widthPts = page.cropBox.width.coerceAtLeast(1f)
        val dpi = minOf(300f, 2600f * 72f / widthPts)
        return PDFRenderer(doc).renderImageWithDPI(pageIndex, dpi, ImageType.GRAY)
    }

    fun recognize(context: Context, bitmap: Bitmap, languages: String): PageResult {
        val base = ensureData(context)
        val api = TessBaseAPI()
        try {
            check(api.init(base.absolutePath, languages)) {
                "OCR engine failed to start for $languages"
            }
            api.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
            api.setImage(bitmap)
            val text = api.utF8Text ?: ""
            val mean = try { api.meanConfidence() } catch (_: Throwable) { 0 }
            val words = mutableListOf<Word>()
            val iterator = api.resultIterator
            if (iterator != null) {
                try {
                    iterator.begin()
                    val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
                    do {
                        val wordText = iterator.getUTF8Text(level)?.trim().orEmpty()
                        if (wordText.isNotEmpty()) {
                            val box = iterator.getBoundingBox(level)
                            if (box != null && box.size >= 4) {
                                words += Word(
                                    wordText, box[0], box[1], box[2], box[3],
                                    iterator.confidence(level))
                            }
                        }
                    } while (iterator.next(level) && words.size < 5000)
                } finally {
                    try { iterator.delete() } catch (_: Throwable) {}
                }
            }
            return PageResult(words, text.trim(), mean, bitmap.width, bitmap.height)
        } finally {
            try { api.recycle() } catch (_: Throwable) {}
        }
    }

    /** True when the page already carries extractable text, so OCR
     *  would duplicate a layer. Short stray text (page numbers on a
     *  scan) does not count. */
    fun pageHasText(doc: PDDocument, pageIndex: Int): Boolean {
        return try {
            val stripper = PDFTextStripper().apply {
                startPage = pageIndex + 1
                endPage = pageIndex + 1
            }
            stripper.getText(doc).count { !it.isWhitespace() } >= 40
        } catch (_: Throwable) { false }
    }

    /** Append the invisible OCR text layer for one page. Word boxes
     *  are image pixels (top-left origin); they are mapped into page
     *  points (bottom-left origin, crop box aware) and each word is
     *  horizontally scaled to its box so selection/search highlight
     *  lands on the scanned word. Rotated pages are refused: the
     *  box mapping would be wrong, same rule as text-snap features.
     *  Returns the number of words written. */
    fun addTextLayer(doc: PDDocument, pageIndex: Int, result: PageResult): Int {
        val page = doc.getPage(pageIndex)
        require(page.rotation % 360 == 0) {
            "OCR text layer refuses rotated pages in this build"
        }
        val crop = page.cropBox
        val scaleX = crop.width / result.imageWidth.coerceAtLeast(1)
        val scaleY = crop.height / result.imageHeight.coerceAtLeast(1)
        var written = 0
        PDPageContentStream(doc, page,
            PDPageContentStream.AppendMode.APPEND, true).use { cs ->
            cs.beginText()
            cs.setRenderingMode(RenderingMode.NEITHER)
            for (word in result.words) {
                val clean = winAnsiStampText(word.text).replace("\n", " ").trim()
                if (clean.isEmpty() || clean.all { it == '?' }) continue
                val boxWidthPts = (word.right - word.left) * scaleX
                val boxHeightPts = (word.bottom - word.top) * scaleY
                if (boxWidthPts < 1f || boxHeightPts < 1f) continue
                val fontSize = boxHeightPts.coerceIn(4f, 72f)
                val naturalWidth = try {
                    PDType1Font.HELVETICA.getStringWidth(clean) / 1000f * fontSize
                } catch (_: Throwable) { 0f }
                if (naturalWidth <= 0f) continue
                val x = crop.lowerLeftX + word.left * scaleX
                // Baseline sits near the bottom of the word box.
                val y = crop.lowerLeftY + crop.height -
                    word.bottom * scaleY + boxHeightPts * 0.15f
                cs.setFont(PDType1Font.HELVETICA, fontSize)
                cs.setHorizontalScaling(
                    (100f * boxWidthPts / naturalWidth).coerceIn(20f, 400f))
                cs.setTextMatrix(com.tom_roush.pdfbox.util.Matrix(
                    1f, 0f, 0f, 1f, x, y))
                cs.showText(clean)
                written++
            }
            cs.endText()
        }
        return written
    }
}
