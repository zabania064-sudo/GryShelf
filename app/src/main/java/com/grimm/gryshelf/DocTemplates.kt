package com.grimm.gryshelf

import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Document creation: blank + starter templates for DOCX / XLSX / PPTX /
// PDF. Pure logic, no Android dependencies, JVM-testable (see
// fixtures/doc_templates_test.kt). Blank files delegate to the proven
// MediumPack generators; templates build the same minimal OOXML/PDF
// packages with real starter content: headings, tables, working sheet
// formulas with correct cached values, multi-slide decks, laid-out PDF
// pages. MainActivity owns saving + opening; nothing here touches the
// Office or PDF editor internals.

data class DocTemplate(
    val id: String,          // stable key, e.g. "docx-resume"
    val type: String,        // DOCX | XLSX | PPTX | PDF
    val name: String,        // picker label
    val description: String, // one-line picker subtitle
    val defaultTitle: String // prefilled file name (no extension)
)

val CREATABLE_TYPES = listOf("DOCX", "XLSX", "PPTX", "PDF")

val DOC_TEMPLATES: List<DocTemplate> = listOf(
    // ---- DOCX ----
    DocTemplate("docx-blank", "DOCX", "Blank document", "Empty page, ready to write", "Untitled"),
    DocTemplate("docx-resume", "DOCX", "Resume", "Name, summary, experience, skills", "Resume"),
    DocTemplate("docx-letter", "DOCX", "Letter", "Formal letter with addresses and sign-off", "Letter"),
    DocTemplate("docx-report", "DOCX", "Report", "Title page, sections, findings table", "Report"),
    DocTemplate("docx-invoice", "DOCX", "Invoice", "Bill-to block and itemized table", "Invoice"),
    DocTemplate("docx-meeting", "DOCX", "Meeting notes", "Agenda, decisions, action items", "Meeting notes"),
    // ---- XLSX ----
    DocTemplate("xlsx-blank", "XLSX", "Blank workbook", "One empty sheet", "Untitled"),
    DocTemplate("xlsx-budget", "XLSX", "Monthly budget", "Income, expenses, remaining balance", "Monthly budget"),
    DocTemplate("xlsx-invoice", "XLSX", "Invoice", "Line items with totals and tax", "Invoice"),
    DocTemplate("xlsx-expenses", "XLSX", "Expense tracker", "Dated expenses with running total", "Expense tracker"),
    DocTemplate("xlsx-inventory", "XLSX", "Inventory", "Stock counts and stock value", "Inventory"),
    DocTemplate("xlsx-grades", "XLSX", "Grade tracker", "Scores, averages, pass remarks", "Grade tracker"),
    // ---- PPTX ----
    DocTemplate("pptx-blank", "PPTX", "Blank presentation", "One title slide", "Untitled"),
    DocTemplate("pptx-presentation", "PPTX", "Presentation", "Title, agenda, content, closing", "Presentation"),
    DocTemplate("pptx-pitch", "PPTX", "Pitch deck", "Problem, solution, market, ask", "Pitch deck"),
    DocTemplate("pptx-lesson", "PPTX", "Lesson", "Objectives, discussion, activity, recap", "Lesson"),
    DocTemplate("pptx-update", "PPTX", "Project update", "Status, done, next, blockers", "Project update"),
    // ---- PDF ----
    DocTemplate("pdf-blank", "PDF", "Blank PDF", "One page with your title", "Untitled"),
    DocTemplate("pdf-letter", "PDF", "Letter", "Formal letter, ready to annotate or share", "Letter"),
    DocTemplate("pdf-report", "PDF", "Report", "Title, summary, sections", "Report"),
    DocTemplate("pdf-invoice", "PDF", "Invoice", "Itemized bill with total", "Invoice"),
    DocTemplate("pdf-certificate", "PDF", "Certificate", "Award certificate with signature line", "Certificate"),
)

fun templatesFor(type: String): List<DocTemplate> =
    DOC_TEMPLATES.filter { it.type == type }

fun templateById(id: String): DocTemplate? = DOC_TEMPLATES.firstOrNull { it.id == id }

/**
 * Safe file base name from user input: strips path separators and
 * control characters, a trailing extension the user may have typed,
 * and leading/trailing dots and spaces. Falls back when nothing usable
 * remains. Never returns a name containing a separator, so it cannot
 * escape the creation folder.
 */
fun sanitizeDocName(raw: String, fallback: String): String {
    var s = raw.filter { it.code >= 32 && it !in "\\/:*?\"<>|" }.trim()
    val ext = s.substringAfterLast('.', "").lowercase()
    if (ext in listOf("docx", "xlsx", "pptx", "pdf")) s = s.dropLast(ext.length + 1)
    s = s.trim().trim('.').trim().take(80).trim()
    return s.ifBlank { fallback }
}

/** Bytes for [template]; [title] is the chosen file base name. */
fun templateBytes(template: DocTemplate, title: String): ByteArray =
    when (template.id) {
        "docx-resume" -> docxResume()
        "docx-letter" -> docxLetter()
        "docx-report" -> docxReport(title)
        "docx-invoice" -> docxInvoice()
        "docx-meeting" -> docxMeeting()
        "xlsx-budget" -> xlsxBudget()
        "xlsx-invoice" -> xlsxInvoice()
        "xlsx-expenses" -> xlsxExpenses()
        "xlsx-inventory" -> xlsxInventory()
        "xlsx-grades" -> xlsxGrades()
        "pptx-presentation" -> pptxDeck(presentationSlides(title))
        "pptx-pitch" -> pptxDeck(pitchSlides(title))
        "pptx-lesson" -> pptxDeck(lessonSlides(title))
        "pptx-update" -> pptxDeck(updateSlides(title))
        "pdf-letter" -> pdfLetter()
        "pdf-report" -> pdfReport(title)
        "pdf-invoice" -> pdfInvoice()
        "pdf-certificate" -> pdfCertificate()
        else -> blankDocumentBytes(template.type, title) // every *-blank
    }

private fun today(): String =
    LocalDate.now().format(DateTimeFormatter.ofPattern("MMMM d, yyyy"))

// ---------------------------------------------------------------------
// Shared package helpers
// ---------------------------------------------------------------------

private const val DECL = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""

private fun zipOf(files: List<Pair<String, String>>): ByteArray {
    val bos = ByteArrayOutputStream()
    ZipOutputStream(bos).use { zip ->
        for ((name, content) in files) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }
    return bos.toByteArray()
}

private fun esc(s: String): String = s
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;")

// ---------------------------------------------------------------------
// DOCX
// ---------------------------------------------------------------------

private sealed class Block
private data class Para(
    val text: String,
    val style: String? = null,       // Title | Heading1 | Heading2
    val bold: Boolean = false,
    val italic: Boolean = false,
    val sizePt: Int = 11,
    val align: String? = null,       // center | right | both
    val spaceAfterPt: Int = 6,
    val bullet: Boolean = false,
    val color: String? = null,
) : Block()
private data class Table(val rows: List<List<String>>, val widths: List<Int>) : Block()

private fun paraXml(p: Para): String {
    val pPr = StringBuilder("<w:pPr>")
    if (p.style != null) pPr.append("""<w:pStyle w:val="${p.style}"/>""")
    if (p.bullet) pPr.append("""<w:ind w:left="360" w:hanging="180"/>""")
    if (p.align != null) pPr.append("""<w:jc w:val="${p.align}"/>""")
    pPr.append("""<w:spacing w:after="${p.spaceAfterPt * 20}"/>""")
    pPr.append("</w:pPr>")
    val rPr = StringBuilder("<w:rPr>")
    if (p.bold) rPr.append("<w:b/>")
    if (p.italic) rPr.append("<w:i/>")
    if (p.color != null) rPr.append("""<w:color w:val="${p.color}"/>""")
    rPr.append("""<w:sz w:val="${p.sizePt * 2}"/></w:rPr>""")
    val text = if (p.bullet) "•  ${p.text}" else p.text
    return "<w:p>$pPr<w:r>$rPr<w:t xml:space=\"preserve\">${esc(text)}</w:t></w:r></w:p>"
}

private fun tableXml(t: Table): String {
    val borders = listOf("top", "left", "bottom", "right", "insideH", "insideV")
        .joinToString("") { """<w:$it w:val="single" w:sz="4" w:color="B0B7C3"/>""" }
    val grid = t.widths.joinToString("") { """<w:gridCol w:w="$it"/>""" }
    val rows = t.rows.mapIndexed { r, row ->
        val cells = row.mapIndexed { c, cell ->
            val shade = if (r == 0) """<w:shd w:val="clear" w:fill="D9E2F3"/>""" else ""
            val tcPr = """<w:tcPr><w:tcW w:w="${t.widths.getOrElse(c) { 2000 }}" w:type="dxa"/>$shade</w:tcPr>"""
            tcPr + paraXml(Para(cell, bold = r == 0, spaceAfterPt = 2))
        }.joinToString("") { "<w:tc>$it</w:tc>" }
        "<w:tr>$cells</w:tr>"
    }.joinToString("")
    return """<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblBorders>$borders</w:tblBorders></w:tblPr><w:tblGrid>$grid</w:tblGrid>$rows</w:tbl>"""
}

private fun docxOf(blocks: List<Block>): ByteArray {
    val body = blocks.joinToString("") {
        when (it) { is Para -> paraXml(it); is Table -> tableXml(it) }
    }
    // Same styles part as the blank generator, headings tinted slate blue.
    val styles = DECL + """<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/><w:color w:val="000000"/><w:sz w:val="22"/></w:rPr></w:rPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="360" w:after="120"/></w:pPr><w:rPr><w:b/><w:color w:val="1F497D"/><w:sz w:val="32"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="280" w:after="80"/></w:pPr><w:rPr><w:b/><w:color w:val="1F497D"/><w:sz w:val="26"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="120"/></w:pPr><w:rPr><w:b/><w:color w:val="1F497D"/><w:sz w:val="52"/></w:rPr></w:style></w:styles>"""
    return zipOf(listOf(
        "[Content_Types].xml" to DECL + """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>""",
        "_rels/.rels" to DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""",
        "word/_rels/document.xml.rels" to DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""",
        "word/document.xml" to DECL + """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="720" w:footer="720"/></w:sectPr></w:body></w:document>""",
        "word/styles.xml" to styles,
    ))
}

private fun docxResume() = docxOf(listOf(
    Para("[Your Name]", style = "Title", spaceAfterPt = 2),
    Para("[Job title]  ·  [City]  ·  [email]  ·  [phone]", color = "595959", spaceAfterPt = 12),
    Para("Summary", style = "Heading1"),
    Para("Two or three sentences about your experience, your strongest skills, and the role you want next."),
    Para("Experience", style = "Heading1"),
    Para("[Job title] — [Company]", bold = true, spaceAfterPt = 0),
    Para("[Start] – [End]  ·  [City]", italic = true, color = "595959", spaceAfterPt = 4),
    Para("What you did and the result it produced, with numbers where you can.", bullet = true),
    Para("Another responsibility or achievement worth naming.", bullet = true),
    Para("[Earlier job title] — [Company]", bold = true, spaceAfterPt = 0),
    Para("[Start] – [End]  ·  [City]", italic = true, color = "595959", spaceAfterPt = 4),
    Para("What you did and the result it produced.", bullet = true),
    Para("Education", style = "Heading1"),
    Para("[Degree] — [School], [Year]"),
    Para("Skills", style = "Heading1"),
    Para("[Skill one]", bullet = true),
    Para("[Skill two]", bullet = true),
    Para("[Skill three]", bullet = true),
))

private fun docxLetter() = docxOf(listOf(
    Para("[Your name]", spaceAfterPt = 0),
    Para("[Your address]", spaceAfterPt = 0),
    Para("[City, ZIP]", spaceAfterPt = 12),
    Para(today(), spaceAfterPt = 12),
    Para("[Recipient name]", spaceAfterPt = 0),
    Para("[Recipient address]", spaceAfterPt = 0),
    Para("[City, ZIP]", spaceAfterPt = 12),
    Para("Dear [Recipient],", spaceAfterPt = 12),
    Para("Opening paragraph: say why you are writing in one or two sentences.", align = "both"),
    Para("Body paragraph: the details, in the order the reader needs them. Keep each paragraph to one idea.", align = "both"),
    Para("Closing paragraph: what you are asking for, or what happens next, and by when.", align = "both"),
    Para("Sincerely,", spaceAfterPt = 24),
    Para("[Your name]", spaceAfterPt = 0),
))

private fun docxReport(title: String) = docxOf(listOf(
    Para(title.ifBlank { "Report" }, style = "Title", spaceAfterPt = 2),
    Para("[Author]  ·  ${today()}", color = "595959", spaceAfterPt = 12),
    Para("Summary", style = "Heading1"),
    Para("The whole report in three sentences: what was asked, what you found, and what you recommend.", align = "both"),
    Para("Background", style = "Heading1"),
    Para("Why this report exists and what it covers. Name the scope so the reader knows what is out of bounds.", align = "both"),
    Para("Findings", style = "Heading1"),
    Para("First finding, stated plainly, with the evidence behind it.", bullet = true),
    Para("Second finding, stated plainly, with the evidence behind it.", bullet = true),
    Para("Third finding, stated plainly, with the evidence behind it.", bullet = true),
    Para("Data", style = "Heading2"),
    Table(listOf(
        listOf("Item", "Value", "Notes"),
        listOf("[Item one]", "[0]", "[Note]"),
        listOf("[Item two]", "[0]", "[Note]"),
        listOf("[Item three]", "[0]", "[Note]"),
    ), widths = listOf(3200, 1800, 4026)),
    Para("", spaceAfterPt = 6),
    Para("Recommendations", style = "Heading1"),
    Para("What should happen next, who owns it, and by when.", bullet = true),
    Para("Conclusion", style = "Heading1"),
    Para("Restate the answer in one short paragraph.", align = "both"),
))

private fun docxInvoice() = docxOf(listOf(
    Para("Invoice", style = "Title", spaceAfterPt = 2),
    Para("Invoice no. [0001]  ·  ${today()}", color = "595959", spaceAfterPt = 12),
    Para("From", style = "Heading2"),
    Para("[Your name / business]", spaceAfterPt = 0),
    Para("[Address]  ·  [email]  ·  [phone]", spaceAfterPt = 12),
    Para("Bill to", style = "Heading2"),
    Para("[Client name]", spaceAfterPt = 0),
    Para("[Client address]", spaceAfterPt = 12),
    Table(listOf(
        listOf("Description", "Qty", "Unit price", "Amount"),
        listOf("[Service or item]", "1", "0.00", "0.00"),
        listOf("[Service or item]", "1", "0.00", "0.00"),
        listOf("", "", "Subtotal", "0.00"),
        listOf("", "", "Tax", "0.00"),
        listOf("", "", "Total due", "0.00"),
    ), widths = listOf(4200, 900, 1900, 2026)),
    Para("", spaceAfterPt = 12),
    Para("Payment due within [14] days. Thank you for your business.", italic = true),
))

private fun docxMeeting() = docxOf(listOf(
    Para("Meeting notes", style = "Title", spaceAfterPt = 2),
    Para("${today()}  ·  [Location / call link]", color = "595959", spaceAfterPt = 4),
    Para("Attendees: [names]", spaceAfterPt = 12),
    Para("Agenda", style = "Heading1"),
    Para("[Topic one]", bullet = true),
    Para("[Topic two]", bullet = true),
    Para("[Topic three]", bullet = true),
    Para("Discussion", style = "Heading1"),
    Para("Notes on what was said, kept short enough to reread.", align = "both"),
    Para("Decisions", style = "Heading1"),
    Para("[Decision] — agreed by [who].", bullet = true),
    Para("Action items", style = "Heading1"),
    Table(listOf(
        listOf("Action", "Owner", "Due"),
        listOf("[Action]", "[Name]", "[Date]"),
        listOf("[Action]", "[Name]", "[Date]"),
    ), widths = listOf(5026, 2000, 2000)),
))

// ---------------------------------------------------------------------
// XLSX
// ---------------------------------------------------------------------

private sealed class Cell
private data class Txt(val v: String, val style: Int = 0) : Cell()
private data class Num(val v: Double, val style: Int = 3) : Cell()
private data class Formula(val f: String, val cached: Double, val style: Int = 4) : Cell()
private data class FormulaTxt(val f: String, val cached: String, val style: Int = 0) : Cell()

// Style indexes shared by every template sheet.
private const val S_NORMAL = 0
private const val S_HEADER = 1   // bold, shaded
private const val S_TITLE = 2    // bold 16pt
private const val S_MONEY = 3    // peso, 2 decimals
private const val S_MONEY_B = 4  // peso bold (totals)
private const val S_BOLD = 5
private const val S_NUM = 6      // plain number, 2 decimals
private const val S_PCT = 7

private data class Sheet(
    val name: String,
    val widths: List<Double>,
    val rows: List<List<Cell?>>,
    val freezeRows: Int = 0,
    val filterRef: String? = null,
)

private fun colName(i: Int): String {
    var n = i + 1; var s = ""
    while (n > 0) { val m = (n - 1) % 26; s = ('A' + m) + s; n = (n - 1) / 26 }
    return s
}

private fun sheetXml(sheet: Sheet): String {
    val cols = sheet.widths.mapIndexed { i, w ->
        """<col min="${i + 1}" max="${i + 1}" width="$w" customWidth="1"/>"""
    }.joinToString("")
    val rows = sheet.rows.mapIndexed { r, row ->
        val cells = row.mapIndexedNotNull { c, cell ->
            if (cell == null) null else {
                val ref = "${colName(c)}${r + 1}"
                when (cell) {
                    is Txt -> """<c r="$ref" t="inlineStr" s="${cell.style}"><is><t xml:space="preserve">${esc(cell.v)}</t></is></c>"""
                    is Num -> """<c r="$ref" s="${cell.style}"><v>${cell.v}</v></c>"""
                    is Formula -> """<c r="$ref" s="${cell.style}"><f>${esc(cell.f)}</f><v>${cell.cached}</v></c>"""
                    is FormulaTxt -> """<c r="$ref" t="str" s="${cell.style}"><f>${esc(cell.f)}</f><v>${esc(cell.cached)}</v></c>"""
                }
            }
        }.joinToString("")
        """<row r="${r + 1}">$cells</row>"""
    }.joinToString("")
    val pane = if (sheet.freezeRows > 0)
        """<pane ySplit="${sheet.freezeRows}" topLeftCell="A${sheet.freezeRows + 1}" activePane="bottomLeft" state="frozen"/><selection pane="bottomLeft" activeCell="A${sheet.freezeRows + 1}" sqref="A${sheet.freezeRows + 1}"/>"""
    else ""
    val filter = if (sheet.filterRef != null) """<autoFilter ref="${sheet.filterRef}"/>""" else ""
    return DECL + """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetViews><sheetView workbookViewId="0">$pane</sheetView></sheetViews><sheetFormatPr defaultRowHeight="15"/><cols>$cols</cols><sheetData>$rows</sheetData>$filter</worksheet>"""
}

private fun xlsxOf(sheets: List<Sheet>): ByteArray {
    val sheetTags = sheets.mapIndexed { i, s ->
        """<sheet name="${esc(s.name)}" sheetId="${i + 1}" r:id="rId${i + 1}"/>"""
    }.joinToString("")
    val rels = sheets.mapIndexed { i, _ ->
        """<Relationship Id="rId${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${i + 1}.xml"/>"""
    }.joinToString("") +
        """<Relationship Id="rId${sheets.size + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>"""
    val overrides = sheets.mapIndexed { i, _ ->
        """<Override PartName="/xl/worksheets/sheet${i + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"""
    }.joinToString("")
    val styles = DECL + """<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="1"><numFmt numFmtId="164" formatCode="₱#,##0.00"/></numFmts><fonts count="3"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="16"/><color rgb="FF1F497D"/><name val="Calibri"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFD9E2F3"/><bgColor rgb="FFD9E2F3"/></patternFill></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="8"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/><xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1"/><xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="164" fontId="1" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyFont="1"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/><xf numFmtId="2" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="9" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/></cellXfs></styleSheet>"""
    val files = mutableListOf(
        "[Content_Types].xml" to DECL + """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>$overrides<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""",
        "_rels/.rels" to DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
        "xl/workbook.xml" to DECL + """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>$sheetTags</sheets></workbook>""",
        "xl/_rels/workbook.xml.rels" to DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$rels</Relationships>""",
        "xl/styles.xml" to styles,
    )
    sheets.forEachIndexed { i, s -> files += "xl/worksheets/sheet${i + 1}.xml" to sheetXml(s) }
    return zipOf(files)
}

private fun xlsxBudget(): ByteArray {
    val income = listOf("Salary" to 25000.0, "Side income" to 3000.0, "Other" to 0.0)
    val expenses = listOf(
        "Rent" to 8000.0, "Food" to 6000.0, "Transport" to 2000.0,
        "Utilities" to 2500.0, "Phone / internet" to 1000.0,
        "Savings" to 3000.0, "Other" to 1000.0,
    )
    val incTotal = income.sumOf { it.second }
    val expTotal = expenses.sumOf { it.second }
    // Rows: 1 title, 2 blank, 3 Income header, 4-6 income, 7 total income,
    // 8 blank, 9 Expenses header, 10-16 expenses, 17 total expenses, 18 remaining.
    val rows: MutableList<List<Cell?>> = mutableListOf()
    rows += listOf(Txt("Monthly budget", S_TITLE))
    rows.add(emptyList())
    rows += listOf(Txt("Income", S_HEADER), Txt("Amount", S_HEADER))
    income.forEach { rows += listOf(Txt(it.first), Num(it.second)) }
    rows += listOf(Txt("Total income", S_BOLD), Formula("SUM(B4:B6)", incTotal))
    rows.add(emptyList())
    rows += listOf(Txt("Expenses", S_HEADER), Txt("Amount", S_HEADER))
    expenses.forEach { rows += listOf(Txt(it.first), Num(it.second)) }
    rows += listOf(Txt("Total expenses", S_BOLD), Formula("SUM(B10:B16)", expTotal))
    rows += listOf(Txt("Remaining", S_BOLD), Formula("B7-B17", incTotal - expTotal))
    return xlsxOf(listOf(Sheet("Budget", listOf(28.0, 18.0), rows)))
}

private fun xlsxInvoice(): ByteArray {
    val items = listOf(
        Triple("[Service or item]", 1.0, 1500.0),
        Triple("[Service or item]", 2.0, 500.0),
        Triple("[Service or item]", 1.0, 750.0),
    )
    val subtotal = items.sumOf { it.second * it.third }
    val taxRate = 0.12
    val tax = subtotal * taxRate
    // Rows: 1 title, 2 meta, 3 blank, 4 header, 5-7 items, 8 subtotal,
    // 9 tax (rate in C9), 10 total.
    val rows: MutableList<List<Cell?>> = mutableListOf()
    rows += listOf(Txt("Invoice", S_TITLE))
    rows += listOf(Txt("Invoice no. [0001]  ·  ${today()}  ·  Bill to: [Client]"))
    rows.add(emptyList())
    rows += listOf(Txt("Description", S_HEADER), Txt("Qty", S_HEADER),
        Txt("Unit price", S_HEADER), Txt("Amount", S_HEADER))
    items.forEachIndexed { i, (desc, qty, price) ->
        val r = 5 + i
        rows += listOf(Txt(desc), Num(qty, S_NUM), Num(price),
            Formula("B$r*C$r", qty * price, S_MONEY))
    }
    rows += listOf(null, null, Txt("Subtotal", S_BOLD), Formula("SUM(D5:D7)", subtotal))
    // Tax rate sits in E9 next to the tax amount; the formula reads it.
    rows += listOf(null, null, Txt("Tax", S_BOLD),
        Formula("D8*E9", tax), Num(taxRate, S_PCT))
    rows += listOf(null, null, Txt("Total due", S_BOLD), Formula("D8+D9", subtotal + tax))
    return xlsxOf(listOf(Sheet("Invoice", listOf(36.0, 10.0, 16.0, 18.0, 10.0), rows)))
}

private fun xlsxExpenses(): ByteArray {
    val seed = listOf(
        listOf<Cell?>(Txt(today()), Txt("Food"), Txt("[Lunch]"), Num(150.0)),
        listOf<Cell?>(Txt(today()), Txt("Transport"), Txt("[Fare]"), Num(60.0)),
        listOf<Cell?>(Txt(today()), Txt("Bills"), Txt("[Load / data]"), Num(100.0)),
    )
    val total = 310.0
    val rows: MutableList<List<Cell?>> = mutableListOf()
    rows += listOf(Txt("Expense tracker", S_TITLE))
    rows += listOf(Txt("Date", S_HEADER), Txt("Category", S_HEADER),
        Txt("Description", S_HEADER), Txt("Amount", S_HEADER))
    rows += seed
    repeat(7) { rows += listOf(null, null, null, null) }
    // Header row 2, data 3-12, total row 13.
    rows += listOf(null, null, Txt("Total", S_BOLD), Formula("SUM(D3:D12)", total))
    return xlsxOf(listOf(Sheet("Expenses", listOf(18.0, 18.0, 36.0, 16.0), rows,
        freezeRows = 2, filterRef = "A2:D12")))
}

private fun xlsxInventory(): ByteArray {
    val items = listOf(
        Triple("[Item one]", 24.0, 85.0),
        Triple("[Item two]", 12.0, 150.0),
        Triple("[Item three]", 40.0, 45.0),
    )
    val total = items.sumOf { it.second * it.third }
    val rows: MutableList<List<Cell?>> = mutableListOf()
    rows += listOf(Txt("Inventory", S_TITLE))
    rows += listOf(Txt("Item", S_HEADER), Txt("SKU", S_HEADER), Txt("Quantity", S_HEADER),
        Txt("Unit cost", S_HEADER), Txt("Stock value", S_HEADER))
    items.forEachIndexed { i, (name, qty, cost) ->
        val r = 3 + i
        rows += listOf(Txt(name), Txt("[SKU]"), Num(qty, S_NUM), Num(cost),
            Formula("C$r*D$r", qty * cost, S_MONEY))
    }
    repeat(5) { rows += listOf(null, null, null, null, null) }
    // Data 3-10, total row 11.
    rows += listOf(null, null, null, Txt("Total value", S_BOLD),
        Formula("SUM(E3:E10)", total))
    return xlsxOf(listOf(Sheet("Inventory", listOf(32.0, 14.0, 12.0, 16.0, 18.0), rows,
        freezeRows = 2, filterRef = "A2:E10")))
}

private fun xlsxGrades(): ByteArray {
    val students = listOf(
        "[Student one]" to listOf(88.0, 92.0, 85.0),
        "[Student two]" to listOf(74.0, 79.0, 81.0),
        "[Student three]" to listOf(95.0, 90.0, 93.0),
    )
    val rows: MutableList<List<Cell?>> = mutableListOf()
    rows += listOf(Txt("Grade tracker", S_TITLE))
    rows += listOf(Txt("Student", S_HEADER), Txt("Quiz 1", S_HEADER), Txt("Quiz 2", S_HEADER),
        Txt("Quiz 3", S_HEADER), Txt("Average", S_HEADER), Txt("Remarks", S_HEADER))
    students.forEachIndexed { i, (name, scores) ->
        val r = 3 + i
        val avg = scores.average()
        rows += listOf(Txt(name)) + scores.map { Num(it, S_NUM) } + listOf(
            Formula("AVERAGE(B$r:D$r)", avg, S_NUM),
            FormulaTxt("IF(E$r>=75,\"Passed\",\"Failed\")",
                if (avg >= 75) "Passed" else "Failed"),
        )
    }
    repeat(7) { rows += listOf(null, null, null, null, null, null) }
    // Class average over the seeded rows; extend the range as rows fill.
    val classAvg = students.flatMap { it.second }.average()
    rows += listOf(Txt("Class average", S_BOLD), null, null, null,
        Formula("AVERAGE(E3:E5)", classAvg, S_NUM))
    return xlsxOf(listOf(Sheet("Grades", listOf(30.0, 12.0, 12.0, 12.0, 14.0, 14.0), rows,
        freezeRows = 2, filterRef = "A2:F12")))
}

// ---------------------------------------------------------------------
// PPTX
// ---------------------------------------------------------------------

private data class Slide(val title: String, val lines: List<String>, val titleSlide: Boolean = false)

private fun presentationSlides(title: String) = listOf(
    Slide(title.ifBlank { "Presentation" },
        listOf("[Your name]", today()), titleSlide = true),
    Slide("Agenda", listOf("•  [First topic]", "•  [Second topic]", "•  [Third topic]")),
    Slide("[First topic]", listOf("•  [Key point]", "•  [Supporting detail]", "•  [Example]")),
    Slide("[Second topic]", listOf("•  [Key point]", "•  [Supporting detail]", "•  [Example]")),
    Slide("Summary", listOf("•  [Main takeaway]", "•  [What happens next]")),
    Slide("Thank you", listOf("Questions?", "[email / contact]"), titleSlide = true),
)

private fun pitchSlides(title: String) = listOf(
    Slide(title.ifBlank { "Pitch deck" },
        listOf("[One line: what it is and who it is for]"), titleSlide = true),
    Slide("The problem", listOf("•  [Who hurts, and how often]", "•  [What it costs them today]")),
    Slide("The solution", listOf("•  [What you built]", "•  [Why it works better]")),
    Slide("How it works", listOf("•  [Step one]", "•  [Step two]", "•  [Step three]")),
    Slide("Market", listOf("•  [Who buys]", "•  [How many, and what they pay now]")),
    Slide("Traction", listOf("•  [Users, sales, or proof so far]", "•  [Growth or repeat use]")),
    Slide("The ask", listOf("•  [What you need]", "•  [What it unlocks]")),
)

private fun lessonSlides(title: String) = listOf(
    Slide(title.ifBlank { "Lesson" },
        listOf("[Subject]  ·  [Class]", today()), titleSlide = true),
    Slide("Objectives", listOf("By the end of this lesson, you can:", "•  [Objective one]", "•  [Objective two]")),
    Slide("Discussion", listOf("•  [Key idea]", "•  [Example on the board]", "•  [Common mistake to avoid]")),
    Slide("Activity", listOf("•  [What to do]", "•  [Pairs or solo, and how long]")),
    Slide("Recap", listOf("•  [The one thing to remember]", "•  [Homework or next lesson]")),
)

private fun updateSlides(title: String) = listOf(
    Slide(title.ifBlank { "Project update" },
        listOf(today(), "[Team / owner]"), titleSlide = true),
    Slide("Status", listOf("•  [On track / at risk / blocked]", "•  [The headline number or milestone]")),
    Slide("Done since last update", listOf("•  [Finished item]", "•  [Finished item]")),
    Slide("Next", listOf("•  [Next item and date]", "•  [Next item and date]")),
    Slide("Blockers", listOf("•  [Blocker and who can unblock it]", "•  [Decision needed]")),
)

private fun pptxDeck(slides: List<Slide>): ByteArray {
    val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    val r = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    val p = "http://schemas.openxmlformats.org/presentationml/2006/main"
    // 16:9 canvas, matching the placeholder geometry below.
    fun shape(id: Int, name: String, type: String, idx: String,
              x: Long, y: Long, cx: Long, cy: Long,
              paras: List<Pair<String, Int>>, boldFirst: Boolean = false): String {
        val ps = paras.joinToString("") { (text, sz) ->
            val b = if (boldFirst && text == paras.first().first) """ b="1"""" else ""
            """<a:p><a:r><a:rPr lang="en-US" sz="$sz"$b/><a:t>${esc(text)}</a:t></a:r></a:p>"""
        }
        return """<p:sp><p:nvSpPr><p:cNvPr id="$id" name="$name"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph type="$type"$idx/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm></p:spPr><p:txBody><a:bodyPr wrap="square"><a:normAutofit/></a:bodyPr><a:lstStyle/>$ps</p:txBody></p:sp>"""
    }
    fun slideXml(s: Slide): String {
        val title = shape(2, "Title 1", "title", "", 685800, 457200, 10820400, 1371600,
            listOf(s.title to if (s.titleSlide) 4400 else 3600), boldFirst = true)
        val body = shape(3, "Content Placeholder 2", "body", """ idx="1"""",
            685800, 2057400, 10820400, 4114800,
            s.lines.map { it to if (s.titleSlide) 2400 else 2200 })
        return DECL + """<p:sld xmlns:a="$a" xmlns:r="$r" xmlns:p="$p"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>$title$body</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"""
    }
    val layoutTitle = shape(2, "Title 1", "title", "", 685800, 457200, 10820400, 1371600,
        listOf("" to 3600))
    val layoutBody = shape(3, "Content Placeholder 2", "body", """ idx="1"""",
        685800, 2057400, 10820400, 4114800, listOf("" to 2200))
    val theme = DECL + """<a:theme xmlns:a="$a" name="GryShelf"><a:themeElements><a:clrScheme name="GryShelf"><a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1><a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="1F497D"/></a:dk2><a:lt2><a:srgbClr val="EEECE1"/></a:lt2><a:accent1><a:srgbClr val="4F81BD"/></a:accent1><a:accent2><a:srgbClr val="C0504D"/></a:accent2><a:accent3><a:srgbClr val="9BBB59"/></a:accent3><a:accent4><a:srgbClr val="8064A2"/></a:accent4><a:accent5><a:srgbClr val="4BACC6"/></a:accent5><a:accent6><a:srgbClr val="F79646"/></a:accent6><a:hlink><a:srgbClr val="0000FF"/></a:hlink><a:folHlink><a:srgbClr val="800080"/></a:folHlink></a:clrScheme><a:fontScheme name="GryShelf"><a:majorFont><a:latin typeface="Calibri Light"/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/></a:minorFont></a:fontScheme><a:fmtScheme name="GryShelf"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
    val slideOverrides = slides.indices.joinToString("") {
        """<Override PartName="/ppt/slides/slide${it + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>"""
    }
    val sldIds = slides.indices.joinToString("") {
        """<p:sldId id="${256 + it}" r:id="rId${it + 2}"/>"""
    }
    val presRels = """<Relationship Id="rId1" Type="$r/slideMaster" Target="slideMasters/slideMaster1.xml"/>""" +
        slides.indices.joinToString("") {
            """<Relationship Id="rId${it + 2}" Type="$r/slide" Target="slides/slide${it + 1}.xml"/>"""
        } +
        """<Relationship Id="rId${slides.size + 2}" Type="$r/theme" Target="theme/theme1.xml"/>"""
    val files = mutableListOf(
        "[Content_Types].xml" to DECL + """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>$slideOverrides<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/><Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/><Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/></Types>""",
        "_rels/.rels" to DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/officeDocument" Target="ppt/presentation.xml"/></Relationships>""",
        "ppt/presentation.xml" to DECL + """<p:presentation xmlns:a="$a" xmlns:r="$r" xmlns:p="$p"><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>$sldIds</p:sldIdLst><p:sldSz cx="12192000" cy="6858000" type="screen16x9"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""",
        "ppt/_rels/presentation.xml.rels" to DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$presRels</Relationships>""",
        "ppt/slideLayouts/slideLayout1.xml" to DECL + """<p:sldLayout xmlns:a="$a" xmlns:r="$r" xmlns:p="$p" type="titleAndContent" preserve="1"><p:cSld name="Title and Content"><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>$layoutTitle$layoutBody</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>""",
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>""",
        "ppt/slideMasters/slideMaster1.xml" to DECL + """<p:sldMaster xmlns:a="$a" xmlns:r="$r" xmlns:p="$p"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle/><p:bodyStyle/><p:otherStyle/></p:txStyles></p:sldMaster>""",
        "ppt/slideMasters/_rels/slideMaster1.xml.rels" to DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="$r/theme" Target="../theme/theme1.xml"/></Relationships>""",
        "ppt/theme/theme1.xml" to theme,
    )
    slides.forEachIndexed { i, s ->
        files += "ppt/slides/slide${i + 1}.xml" to slideXml(s)
        files += "ppt/slides/_rels/slide${i + 1}.xml.rels" to DECL +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>"""
    }
    return zipOf(files)
}

// ---------------------------------------------------------------------
// PDF
// ---------------------------------------------------------------------

private data class PdfLine(
    val text: String,
    val size: Int = 11,
    val bold: Boolean = false,
    val gapBefore: Int = 6,
    val center: Boolean = false,
)

private fun pdfEscape(s: String): String = s
    .replace("₱", "PHP ").replace("—", "-").replace("–", "-").replace("·", "-")
    .filter { it.code in 32..126 }
    .replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")

/** Letter pages (612x792), Helvetica / Helvetica-Bold, flowing lines. */
private fun pdfOf(pages: List<List<PdfLine>>): ByteArray {
    fun content(lines: List<PdfLine>): String {
        val sb = StringBuilder()
        var y = 720
        for (line in lines) {
            y -= line.gapBefore + line.size
            if (y < 64) break // templates are sized to fit; never draw off-page
            val font = if (line.bold) "/F2" else "/F1"
            val x = if (line.center)
                maxOf(72, (612 - line.text.length * line.size * 55 / 100) / 2) else 72
            sb.append("BT $font ${line.size} Tf $x $y Td (${pdfEscape(line.text)}) Tj ET\n")
        }
        return sb.toString()
    }
    // Objects: 1 catalog, 2 pages, 3/4 fonts, then page+content pairs.
    val pageIds = pages.indices.map { 5 + it * 2 }
    val objs = mutableListOf(
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [${pageIds.joinToString(" ") { "$it 0 R" }}] /Count ${pages.size} >>",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>",
    )
    pages.forEachIndexed { i, lines ->
        val stream = content(lines)
        objs += "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
            "/Contents ${pageIds[i] + 1} 0 R " +
            "/Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> >>"
        objs += "<< /Length ${stream.length} >>\nstream\n${stream}endstream"
    }
    val out = StringBuilder("%PDF-1.4\n")
    val offsets = mutableListOf<Int>()
    objs.forEachIndexed { i, body ->
        offsets += out.length
        out.append("${i + 1} 0 obj\n$body\nendobj\n")
    }
    val xref = out.length
    out.append("xref\n0 ${objs.size + 1}\n0000000000 65535 f \n")
    for (o in offsets) out.append("%010d 00000 n \n".format(o))
    out.append("trailer\n<< /Size ${objs.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF")
    return out.toString().toByteArray(Charsets.US_ASCII)
}

private fun pdfLetter() = pdfOf(listOf(listOf(
    PdfLine("[Your name]", gapBefore = 0),
    PdfLine("[Your address]"),
    PdfLine("[City, ZIP]", gapBefore = 18),
    PdfLine(today(), gapBefore = 18),
    PdfLine("[Recipient name]", gapBefore = 18),
    PdfLine("[Recipient address]"),
    PdfLine("[City, ZIP]", gapBefore = 18),
    PdfLine("Dear [Recipient],", gapBefore = 18),
    PdfLine("Opening paragraph: say why you are writing in one or two", gapBefore = 18),
    PdfLine("sentences."),
    PdfLine("Body paragraph: the details, in the order the reader needs", gapBefore = 12),
    PdfLine("them. Keep each paragraph to one idea."),
    PdfLine("Closing paragraph: what you are asking for, or what happens", gapBefore = 12),
    PdfLine("next, and by when."),
    PdfLine("Sincerely,", gapBefore = 18),
    PdfLine("[Your name]", gapBefore = 36),
)))

private fun pdfReport(title: String) = pdfOf(listOf(listOf(
    PdfLine(title.ifBlank { "Report" }, size = 26, bold = true, gapBefore = 0),
    PdfLine("[Author]  -  ${today()}", size = 12, gapBefore = 10),
    PdfLine("Summary", size = 16, bold = true, gapBefore = 28),
    PdfLine("The whole report in three sentences: what was asked, what", gapBefore = 10),
    PdfLine("you found, and what you recommend."),
    PdfLine("Background", size = 16, bold = true, gapBefore = 24),
    PdfLine("Why this report exists and what it covers. Name the scope", gapBefore = 10),
    PdfLine("so the reader knows what is out of bounds."),
    PdfLine("Findings", size = 16, bold = true, gapBefore = 24),
    PdfLine("-  First finding, stated plainly, with its evidence.", gapBefore = 10),
    PdfLine("-  Second finding, stated plainly, with its evidence."),
    PdfLine("-  Third finding, stated plainly, with its evidence."),
    PdfLine("Recommendations", size = 16, bold = true, gapBefore = 24),
    PdfLine("-  What should happen next, who owns it, and by when.", gapBefore = 10),
    PdfLine("Conclusion", size = 16, bold = true, gapBefore = 24),
    PdfLine("Restate the answer in one short paragraph.", gapBefore = 10),
)))

private fun pdfInvoice() = pdfOf(listOf(listOf(
    PdfLine("Invoice", size = 26, bold = true, gapBefore = 0),
    PdfLine("Invoice no. [0001]  -  ${today()}", size = 12, gapBefore = 10),
    PdfLine("From: [Your name / business]", gapBefore = 24),
    PdfLine("Bill to: [Client name]", gapBefore = 6),
    PdfLine("Description                              Qty      Amount", bold = true, gapBefore = 28),
    PdfLine("---------------------------------------------------------------"),
    PdfLine("[Service or item]                          1      PHP 0.00"),
    PdfLine("[Service or item]                          1      PHP 0.00"),
    PdfLine("[Service or item]                          1      PHP 0.00"),
    PdfLine("---------------------------------------------------------------"),
    PdfLine("Subtotal                                              PHP 0.00", gapBefore = 10),
    PdfLine("Tax                                                   PHP 0.00"),
    PdfLine("Total due                                             PHP 0.00", bold = true, gapBefore = 10),
    PdfLine("Payment due within [14] days. Thank you for your business.", gapBefore = 28),
)))

private fun pdfCertificate() = pdfOf(listOf(listOf(
    PdfLine("Certificate of Achievement", size = 28, bold = true, gapBefore = 90, center = true),
    PdfLine("This certificate is proudly presented to", size = 13, gapBefore = 36, center = true),
    PdfLine("[Recipient Name]", size = 24, bold = true, gapBefore = 30, center = true),
    PdfLine("for [achievement or completion of ...]", size = 13, gapBefore = 30, center = true),
    PdfLine("Given this [day] of [month], [year].", size = 12, gapBefore = 24, center = true),
    PdfLine("___________________________", gapBefore = 90, center = true),
    PdfLine("[Name and title]", size = 12, gapBefore = 8, center = true),
)))
