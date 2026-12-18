package com.grimm.gryshelf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

// Thumbnails: cached, capture-on-display/open, never render during scan.
// PDF page0 via PdfRenderer; OOXML embedded docProps/thumbnail.* then first media.
fun thumbFile(ctx: Context, d: Doc): File {
    val dir = File(ctx.filesDir, "thumbs").apply { mkdirs() }
    return File(dir, "${hash(d.uri + d.mtime + d.size)}.jpg")
}

fun ensureThumb(ctx: Context, d: Doc): String {
    if (d.coverPath.isNotBlank() && File(d.coverPath).exists()) return d.coverPath
    val out = thumbFile(ctx, d)
    if (out.exists() && out.length() > 0) return out.absolutePath
    if (d.type !in setOf("PDF","DOCX","PPTX","XLSX","EPUB")) return ""
    return try {
        val parsed = Uri.parse(d.uri)
        val src = if (parsed.scheme == "file") File(parsed.path ?: return "") else copyToCache(ctx, d.uri, d.ext.ifBlank { "bin" }) ?: return ""
        val bmp: Bitmap? = when (d.type) {
            "PDF" -> pdfThumb(src)
            "DOCX", "PPTX", "XLSX", "EPUB" -> zipThumb(src)
            else -> null
        }
        if (bmp == null) "" else {
            val tmp = File.createTempFile(out.name, ".tmp", out.parentFile)
            FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite=true); tmp.delete() }
            bmp.recycle(); out.absolutePath
        }
    } catch (t: Throwable) { ErrLog.add("thumb", t); "" }
}

private fun pdfThumb(src: File): Bitmap? {
    val fd = ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY)
    val r = PdfRenderer(fd)
    try {
        if (r.pageCount == 0) return null
        val pg = r.openPage(0)
        val w = 256; val h = (w.toFloat() * pg.height / pg.width).toInt().coerceIn(64, 384)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE)
        pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        pg.close(); return bmp
    } finally { r.close(); fd.close() }
}

private fun zipThumb(src: File): Bitmap? {
    ZipFile(src).use { zip ->
        if (zip.size() > 4000) return null // zip preflight cap
        val entries = zip.entries().toList()
        if (entries.any { it.size < 0 }) return null
        val total = entries.sumOf { it.size }
        if (total > 300L * 1024 * 1024) return null
        val cand = entries.firstOrNull { it.name.startsWith("docProps/thumbnail.") }
            ?: entries.filter { e ->
                (e.name.contains("/media/") || e.name.startsWith("media/")) &&
                e.name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp") &&
                e.size in 2000..8_000_000
            }.maxByOrNull { it.size }
            ?: return null
        if (cand.size > 12_000_000) return null
        val bytes = zip.getInputStream(cand).use { it.readNBytes(12_000_001) }; if (bytes.size > 12_000_000) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth < 24 || bounds.outHeight < 24) return null
        var sample = 1
        while (bounds.outWidth / sample > 384 || bounds.outHeight / sample > 384) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
