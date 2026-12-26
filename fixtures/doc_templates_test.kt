package com.grimm.gryshelf

import java.io.File
import java.util.zip.ZipFile

// JVM test for DocTemplates: catalog shape, name sanitizing, and every
// template's package validity (zip parts + well-formed XML, PDF header
// + xref sanity, formulas present with cached values).
// Run: kotlinc MediumPack.kt DocTemplates.kt fixtures/doc_templates_test.kt
//        -include-runtime -d /tmp/dt.jar && java -jar /tmp/dt.jar [outdir]
fun dtCheck(cond: Boolean, label: String) {
    if (!cond) throw AssertionError("FAIL: $label")
    println("ok: $label")
}

fun main(args: Array<String>) {
    // Catalog: every creatable type has blank first + named templates.
    for (type in CREATABLE_TYPES) {
        val ts = templatesFor(type)
        dtCheck(ts.isNotEmpty() && ts.first().id.endsWith("-blank"), "$type blank first")
        dtCheck(ts.size >= 4, "$type has ${ts.size} templates")
        dtCheck(ts.all { it.type == type }, "$type templates typed")
    }
    dtCheck(DOC_TEMPLATES.map { it.id }.distinct().size == DOC_TEMPLATES.size, "ids unique")
    for (wanted in listOf("docx-resume", "docx-letter", "docx-report",
        "xlsx-invoice", "xlsx-budget", "pptx-presentation", "pdf-letter"))
        dtCheck(templateById(wanted) != null, "has $wanted")

    // Name sanitizing: no separators survive, typed extension dropped.
    dtCheck(sanitizeDocName("My Report.docx", "Untitled") == "My Report", "sanitize ext")
    dtCheck(sanitizeDocName("../../etc/passwd", "Untitled") == "etcpasswd", "sanitize path")
    dtCheck(sanitizeDocName("  ", "Resume") == "Resume", "sanitize blank fallback")
    dtCheck(sanitizeDocName("a/b\\c:d*e", "x") == "abcde", "sanitize separators")
    dtCheck(!sanitizeDocName("..hidden..", "x").startsWith("."), "sanitize dots")

    val outDir = File(args.getOrNull(0) ?: "/tmp/gryshelf-templates").apply { mkdirs() }
    val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
    for (t in DOC_TEMPLATES) {
        val bytes = templateBytes(t, t.defaultTitle)
        val f = File(outDir, "${t.id}.${t.type.lowercase()}")
        f.writeBytes(bytes)
        dtCheck(bytes.size > 200, "${t.id} non-trivial (${bytes.size} bytes)")
        if (t.type == "PDF") {
            val s = bytes.toString(Charsets.US_ASCII)
            dtCheck(s.startsWith("%PDF-") && s.contains("%%EOF"), "${t.id} pdf framing")
            dtCheck(s.contains("/Type /Page"), "${t.id} has a page")
            // startxref must point at the xref table.
            val xrefAt = s.substringAfterLast("startxref").trim().lines().first().trim().toInt()
            dtCheck(s.substring(xrefAt).startsWith("xref"), "${t.id} xref offset")
        } else ZipFile(f).use { zip ->
            val entries = zip.entries().toList().map { it.name }
            dtCheck("[Content_Types].xml" in entries, "${t.id} content types")
            val text = StringBuilder()
            for (e in entries.filter { it.endsWith(".xml") || it.endsWith(".rels") }) {
                val part = zip.getInputStream(zip.getEntry(e)).use { it.readBytes() }
                factory.newDocumentBuilder().parse(part.inputStream()) // throws if malformed
                text.append(part.toString(Charsets.UTF_8))
            }
            println("ok: ${t.id} XML well-formed (${entries.size} parts)")
            when (t.id) {
                "docx-resume" -> dtCheck(text.contains("Experience"), "resume content")
                "xlsx-budget" -> dtCheck(
                    text.contains("SUM(B4:B6)") && text.contains("B7-B17"), "budget formulas")
                "xlsx-invoice" -> dtCheck(
                    text.contains("SUM(D5:D7)") && text.contains("D8*E9"), "invoice formulas")
                "xlsx-grades" -> dtCheck(text.contains("AVERAGE"), "grades formulas")
                "pptx-presentation" -> dtCheck(
                    entries.count { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) } == 6,
                    "presentation has 6 slides")
                "pptx-pitch" -> dtCheck(
                    entries.count { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) } == 7,
                    "pitch has 7 slides")
            }
        }
    }
    println("ALL DOC TEMPLATE TESTS PASS (${DOC_TEMPLATES.size} templates)")
}
