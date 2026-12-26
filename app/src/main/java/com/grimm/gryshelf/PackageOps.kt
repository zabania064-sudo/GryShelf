package com.grimm.gryshelf

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

// Full pack (v0.9.4): deferred features whose LibreOffice dispatch
// forms are dialog-only or unverified on the LOK surface (Calc
// conditional formatting + named-range creation, Impress layout /
// transition / shape insert). Instead of fake buttons dispatching
// guessed arguments, these are deterministic OOXML package edits:
// the editor saves first, the op is applied to the saved package,
// disk. v0.10.3: NO editor reload (destroy/open native-crashed on
// device, Sauce 0.10.1/0.10.2). Ops are queued for the session and
// re-applied after every save, so every op MUST be idempotent:
// applying it twice yields the same package as once. Pure JVM
// logic, tested against the heavy stress fixtures.

sealed class PackageOp {
    abstract val label: String
    data class NamedRangeCreate(val name: String, val sheetName: String,
        val range: String) : PackageOp() {
        override val label get() = "Named range $name"
    }
    data class ConditionalFormat(val sheetName: String, val range: String,
        val operator: String, val value: String, val value2: String,
        val fillRgb: String) : PackageOp() {
        override val label get() = "Conditional formatting on $range"
    }
    data class SlideTransition(val slideIndex: Int, val kind: String) : PackageOp() {
        override val label get() = "Slide transition: $kind"
    }
    data class SlideShape(val slideIndex: Int, val kind: String,
        val text: String, val fillRgb: String) : PackageOp() {
        override val label get() = "Insert $kind shape"
    }
    data class SlideBackground(val slideIndex: Int, val fillRgb: String) : PackageOp() {
        override val label get() = "Slide background"
    }
    data class DataValidation(val sheetName: String, val range: String,
        val kind: String, val formula: String) : PackageOp() {
        override val label get() = "Data validation on $range"
    }
    data class SheetProtection(val sheetName: String, val protect: Boolean) : PackageOp() {
        override val label get() = if (protect) "Protect sheet" else "Unprotect sheet"
    }
    data class SlideAnimation(val slideIndex: Int, val kind: String) : PackageOp() {
        override val label get() = "Slide animation: $kind"
    }
    data class ThemeAccent(val fillRgb: String) : PackageOp() {
        override val label get() = "Theme accent color"
    }
    data class WordReview(val trackChanges: Boolean) : PackageOp() {
        override val label get() = if (trackChanges) "Track changes on" else "Track changes off"
    }
    data class WordColumns(val columns: Int) : PackageOp() {
        override val label get() = "Section columns: $columns"
    }
    // Hard pack (v0.10.4), same deferred/idempotent/no-reload rules.
    data class PivotCreate(val sheetName: String, val sourceRange: String,
        val rowField: String, val valueField: String, val agg: String,
        val destCell: String) : PackageOp() {
        override val label get() = "Pivot table at $destCell"
    }
    data class GoalSeek(val sheetName: String, val formulaCell: String,
        val target: Double, val inputCell: String) : PackageOp() {
        override val label get() = "Goal seek $formulaCell"
    }
    data class WordToc(val levels: Int) : PackageOp() {
        override val label get() = "Table of contents"
    }
    data class SlicerFilter(val sheetName: String, val range: String,
        val header: String, val value: String) : PackageOp() {
        override val label get() =
            if (value.isBlank()) "Clear slicer filter"
            else "Slicer filter $header = $value"
    }
    data class WordEquation(val text: String,
        val replaceIndex: Int = -1) : PackageOp() {
        override val label get() = "Equation"
    }
    data class ChartEdit(val chartPart: String, val title: String,
        val seriesName: String, val valuesCsv: String) : PackageOp() {
        override val label get() = "Chart edit"
    }
    data class SlideShapeTransform(val slideIndex: Int, val shapeId: Int,
        val x: Long, val y: Long, val cx: Long, val cy: Long,
        val rotDeg: Int) : PackageOp() {
        override val label get() = "Move/resize shape"
    }
    data class WordComment(val anchorText: String, val text: String,
        val author: String) : PackageOp() {
        override val label get() = "Comment"
    }
    data class SheetComment(val sheetName: String, val cell: String,
        val text: String, val author: String) : PackageOp() {
        override val label get() = "Comment on $cell"
    }
    data class SlideComment(val slideIndex: Int, val text: String,
        val author: String) : PackageOp() {
        override val label get() = "Slide comment"
    }
}

private fun xmlEscape(s: String): String = s
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("'", "&apos;")

private fun attr(xml: String, tag: String, name: String): String? =
    Regex("""<$tag\b[^>]*\b$name="([^"]*)"""").find(xml)?.groupValues?.get(1)

private fun readZip(file: File): LinkedHashMap<String, ByteArray> {
    val out = LinkedHashMap<String, ByteArray>()
    ZipFile(file).use { zip ->
        val entries = zip.entries()
        var total = 0L
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (e.isDirectory) continue
            check(out.size < 10_000) { "package has too many parts" }
            check(e.name !in out) { "package has duplicate part ${e.name}" }
            // Check declared size BEFORE allocating: a single huge
            // entry must not OOM the office process mid-op.
            check(e.size in 0..256L * 1024 * 1024) { "package part too large" }
            total += e.size
            check(total <= 256L * 1024 * 1024) { "package expanded size too large" }
            val bytes = zip.getInputStream(e).use { it.readBytes() }
            out[e.name] = bytes
        }
    }
    return out
}

private fun writeZipAtomic(file: File, parts: Map<String, ByteArray>) {
    val staging = File(file.parentFile, ".gryshelf-pkg-" + file.name)
    ZipOutputStream(staging.outputStream().buffered()).use { zip ->
        for ((name, bytes) in parts) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    check(staging.length() > 0) { "package rewrite produced empty file" }
    // Validate the rewritten package opens and every XML part parses
    // before it replaces the saved document.
    ZipFile(staging).use { zip ->
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            .apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                isExpandEntityReferences = false
            }
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (e.name.endsWith(".xml") || e.name.endsWith(".rels")) {
                zip.getInputStream(e).use { factory.newDocumentBuilder().parse(it) }
            }
        }
    }
    check(staging.renameTo(file)) { "package rewrite rename failed" }
}

private fun partText(parts: Map<String, ByteArray>, name: String): String =
    parts[name]?.toString(Charsets.UTF_8)
        ?: throw IllegalStateException("missing package part $name")

private fun putText(parts: MutableMap<String, ByteArray>, name: String, text: String) {
    parts[name] = text.toByteArray(Charsets.UTF_8)
}

// ---- XLSX helpers ----

private val CELL_REF = Regex("""^\$?([A-Za-z]{1,3})\$?([0-9]{1,7})$""")

/** Normalize "a1:b9" / "A1" to absolute "$A$1:$B$9"; null if invalid. */
fun normalizeRange(range: String): String? {
    val pieces = range.trim().split(":")
    if (pieces.size !in 1..2) return null
    val cells = pieces.map { p ->
        val m = CELL_REF.matchEntire(p.trim()) ?: return null
        val col = m.groupValues[1].uppercase()
        val row = m.groupValues[2].toIntOrNull() ?: return null
        if (row < 1 || row > 1_048_576) return null
        if (col.fold(0) { a, ch -> a * 26 + (ch - 'A' + 1) } > 16_384) return null
        col to row
    }
    fun colNum(c: String) = c.fold(0) { a, ch -> a * 26 + (ch - 'A' + 1) }
    val sorted = cells.sortedWith(compareBy({ it.second }, { colNum(it.first) }))
    // Keep user corner order for columns too: min col/row to max col/row.
    val minCol = cells.minByOrNull { colNum(it.first) }!!.first
    val maxCol = cells.maxByOrNull { colNum(it.first) }!!.first
    val minRow = cells.minOf { it.second }
    val maxRow = cells.maxOf { it.second }
    val a = "\$$minCol\$$minRow"
    val b = "\$$maxCol\$$maxRow"
    return if (a == b) a else "$a:$b"
}

fun validDefinedName(name: String): Boolean {
    val n = name.trim()
    if (n.isEmpty() || n.length > 255) return false
    if (!Regex("""^[A-Za-z_\\][A-Za-z0-9_.]*$""").matches(n)) return false
    // Reject anything that parses as a cell reference (A1, R1C1 style).
    if (CELL_REF.matches(n)) return false
    if (Regex("""^[Rr][0-9]+[Cc][0-9]+$""").matches(n)) return false
    if (n.equals("C", true) || n.equals("R", true)) return false
    if (n.lowercase() in setOf("print_area", "print_titles", "_filterdatabase"))
        return false
    return true
}

private fun sheetPartByName(parts: Map<String, ByteArray>, sheetName: String): String {
    val workbook = partText(parts, "xl/workbook.xml")
    val rels = partText(parts, "xl/_rels/workbook.xml.rels")
    val sheetRe = Regex("""<sheet\b[^>]*>""")
    for (m in sheetRe.findAll(workbook)) {
        val tag = m.value
        val name = Regex("""\bname="([^"]*)"""").find(tag)?.groupValues?.get(1)
            ?.let { it.replace("&quot;", "\"").replace("&amp;", "&") }
        if (name != sheetName) continue
        val rid = Regex("""\br:id="([^"]*)"""").find(tag)?.groupValues?.get(1)
            ?: throw IllegalStateException("sheet $sheetName has no r:id")
        val rel = Regex("""<Relationship\b[^>]*\bId="${Regex.escape(rid)}"[^>]*>""").find(rels)?.value
            ?: throw IllegalStateException("sheet relationship $rid missing")
        val target = Regex("""\bTarget="([^"]*)"""").find(rel)?.groupValues?.get(1)
            ?: throw IllegalStateException("sheet target missing")
        return if (target.startsWith("/")) target.trimStart('/')
            else "xl/" + target.removePrefix("./")
    }
    throw IllegalStateException("sheet not found: $sheetName")
}

private fun applyNamedRange(parts: MutableMap<String, ByteArray>,
                            op: PackageOp.NamedRangeCreate) {
    require(validDefinedName(op.name)) { "invalid name: use letters, digits, _ or ." }
    val range = normalizeRange(op.range)
        ?: throw IllegalArgumentException("invalid range: ${op.range}")
    // Confirm the sheet exists before writing anything.
    sheetPartByName(parts, op.sheetName)
    val quotedSheet = "'" + op.sheetName.replace("'", "''") + "'"
    val refersTo = "$quotedSheet!$range"
    var workbook = partText(parts, "xl/workbook.xml")
    val entry = """<definedName name="${xmlEscape(op.name.trim())}">""" +
        xmlEscape(refersTo) + "</definedName>"
    // Replace only a workbook-scoped same-name definition; sheet-scoped
    // names (localSheetId, print areas) must survive untouched.
    val existing = Regex(
        """<definedName\b(?![^>]*\blocalSheetId=)[^>]*\bname="${Regex.escape(op.name.trim())}"[^>]*>[^<]*</definedName>""",
        RegexOption.IGNORE_CASE)
    workbook = when {
        existing.containsMatchIn(workbook) -> existing.replace(workbook) { entry }
        workbook.contains("</definedNames>") ->
            workbook.replace("</definedNames>", "$entry</definedNames>")
        workbook.contains("<definedNames/>") ->
            workbook.replace("<definedNames/>", "<definedNames>$entry</definedNames>")
        else -> {
            val anchors = listOf("<calcPr", "<oleSize", "<customWorkbookViews",
                "<pivotCaches", "<smartTagPr", "<smartTagTypes", "<webPublishing",
                "<fileRecoveryPr", "<webPublishObjects", "<extLst", "</workbook>")
            val anchor = anchors.firstOrNull { workbook.contains(it) } ?: "</workbook>"
            workbook.replaceFirst(anchor,
                "<definedNames>$entry</definedNames>" + anchor)
        }
    }
    putText(parts, "xl/workbook.xml", workbook)
}

val CONDITIONAL_OPERATORS = listOf(
    "greaterThan" to "Greater than", "lessThan" to "Less than",
    "greaterThanOrEqual" to "Greater or equal",
    "lessThanOrEqual" to "Less or equal",
    "equal" to "Equal to", "notEqual" to "Not equal to",
    "between" to "Between", "notBetween" to "Not between",
)

private fun applyConditional(parts: MutableMap<String, ByteArray>,
                             op: PackageOp.ConditionalFormat) {
    require(op.operator in CONDITIONAL_OPERATORS.map { it.first }) {
        "unknown operator ${op.operator}" }
    val range = normalizeRange(op.range)?.replace("$", "")
        ?: throw IllegalArgumentException("invalid range: ${op.range}")
    val v1 = op.value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        ?: throw IllegalArgumentException("value must be a number")
    val needsSecond = op.operator in listOf("between", "notBetween")
    val v2 = if (needsSecond) op.value2.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        ?: throw IllegalArgumentException("second value must be a number") else null
    val fill = op.fillRgb.trim().uppercase().removePrefix("#")
    require(Regex("""^[0-9A-F]{6}$""").matches(fill)) { "fill must be RRGGBB" }
    // Idempotent (v0.10.3 re-apply-on-save): identical rule already
    // present -> no new dxf, no duplicate rule.
    val sheet0 = partText(parts, sheetPartByName(parts, op.sheetName))
    val formulas0 = "<formula>$v1</formula>" +
        if (v2 != null) "<formula>$v2</formula>" else ""
    val existingRule = Regex(
        """<conditionalFormatting sqref="${Regex.escape(range)}">""" +
        """<cfRule type="cellIs" dxfId="([0-9]+)" priority="[0-9]+" """ +
        """operator="${op.operator}">""" + Regex.escape(formulas0) +
        "</cfRule></conditionalFormatting>").find(sheet0)
    if (existingRule != null) {
        // Same rule, maybe new fill: update its dxf in place.
        val dxfId0 = existingRule.groupValues[1].toInt()
        var styles0 = parts["xl/styles.xml"]?.toString(Charsets.UTF_8) ?: return
        val dxfs = Regex("""<dxf>.*?</dxf>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(styles0).toList()
        val target = dxfs.getOrNull(dxfId0) ?: return
        val updated = target.value.replace(
            Regex("""<bgColor rgb="[0-9A-Fa-f]{8}"/>"""),
            """<bgColor rgb="FF$fill"/>""")
        if (updated != target.value) {
            styles0 = styles0.replaceRange(target.range, updated)
            putText(parts, "xl/styles.xml", styles0)
        }
        return
    }

    // dxf style in xl/styles.xml (create styles part entries if absent).
    var styles = parts["xl/styles.xml"]?.toString(Charsets.UTF_8)
        ?: throw IllegalStateException("workbook has no styles part")
    val dxf = """<dxf><fill><patternFill><bgColor rgb="FF$fill"/></patternFill></fill></dxf>"""
    val dxfId: Int
    val dxfsOpen = Regex("""<dxfs\b[^>]*>""").find(styles)
    val dxfsSelf = Regex("""<dxfs\b[^>]*/>""").find(styles)
    when {
        dxfsOpen != null && !dxfsOpen.value.endsWith("/>") -> {
            val inner = styles.substring(dxfsOpen.range.last + 1,
                styles.indexOf("</dxfs>"))
            dxfId = Regex("<dxf[\\s>]").findAll(inner).count()
            styles = styles.replace(dxfsOpen.value,
                "<dxfs count=\"" + (dxfId + 1) + "\">")
            styles = styles.replace("</dxfs>", "$dxf</dxfs>")
        }
        dxfsSelf != null -> {
            dxfId = 0
            styles = styles.replace(dxfsSelf.value,
                """<dxfs count="1">$dxf</dxfs>""")
        }
        else -> {
            dxfId = 0
            val anchors = listOf("<tableStyles", "<colors", "<extLst",
                "</styleSheet>")
            val anchor = anchors.firstOrNull { styles.contains(it) }
                ?: "</styleSheet>"
            styles = styles.replaceFirst(anchor,
                """<dxfs count="1">$dxf</dxfs>""" + anchor)
        }
    }
    putText(parts, "xl/styles.xml", styles)

    val sheetPart = sheetPartByName(parts, op.sheetName)
    var sheet = partText(parts, sheetPart)
    val priority = (parts.entries
        .filter { it.key.startsWith("xl/worksheets/") && it.key.endsWith(".xml") }
        .flatMap { Regex("""\bpriority="([0-9]+)"""")
            .findAll(it.value.toString(Charsets.UTF_8))
            .mapNotNull { m -> m.groupValues[1].toIntOrNull() } }
        .maxOrNull() ?: 0) + 1
    val formulas = "<formula>$v1</formula>" +
        if (v2 != null) "<formula>$v2</formula>" else ""
    val rule = """<conditionalFormatting sqref="$range">""" +
        """<cfRule type="cellIs" dxfId="$dxfId" priority="$priority" """ +
        """operator="${op.operator}">$formulas</cfRule></conditionalFormatting>"""
    // Schema order: conditionalFormatting sits after mergeCells and
    // before hyperlinks/printOptions/pageMargins/drawing/tableParts.
    val anchors = listOf("<dataValidations", "<hyperlinks", "<printOptions",
        "<pageMargins", "<pageSetup", "<headerFooter", "<rowBreaks",
        "<colBreaks", "<customSheetProperties", "<cellWatches",
        "<ignoredErrors", "<smartTags", "<drawing", "<legacyDrawing",
        "<legacyDrawingHF", "<picture", "<oleObjects", "<controls",
        "<webPublishItems", "<tableParts", "<extLst", "</worksheet>")
    val anchor = anchors.firstOrNull { sheet.contains(it) } ?: "</worksheet>"
    sheet = sheet.replaceFirst(anchor, rule + anchor)
    putText(parts, sheetPart, sheet)
}

// ---- PPTX helpers ----

private fun slidePartByIndex(parts: Map<String, ByteArray>, index: Int): String {
    val pres = partText(parts, "ppt/presentation.xml")
    val rels = partText(parts, "ppt/_rels/presentation.xml.rels")
    val ids = Regex("""<p:sldId\b[^>]*\br:id="([^"]*)"""")
        .findAll(pres).map { it.groupValues[1] }.toList()
    require(index in ids.indices) { "slide ${index + 1} out of range" }
    val rid = ids[index]
    val rel = Regex("""<Relationship\b[^>]*\bId="${Regex.escape(rid)}"[^>]*>""").find(rels)?.value
        ?: throw IllegalStateException("slide relationship $rid missing")
    val target = Regex("""\bTarget="([^"]*)"""").find(rel)?.groupValues?.get(1)
        ?: throw IllegalStateException("slide target missing")
    return if (target.startsWith("/")) target.trimStart('/')
        else "ppt/" + target.removePrefix("./")
}

val SLIDE_TRANSITIONS = listOf(
    "none" to "None", "fade" to "Fade", "push" to "Push",
    "wipe" to "Wipe", "split" to "Split", "cover" to "Cover",
    "cut" to "Cut", "dissolve" to "Dissolve", "wheel" to "Wheel",
)

private fun transitionXml(kind: String): String? = when (kind) {
    "none" -> null
    "fade" -> """<p:transition spd="med"><p:fade thruBlk="1"/></p:transition>"""
    "push" -> """<p:transition spd="med"><p:push/></p:transition>"""
    "wipe" -> """<p:transition spd="med"><p:wipe/></p:transition>"""
    "split" -> """<p:transition spd="med"><p:split orient="horz" dir="out"/></p:transition>"""
    "cover" -> """<p:transition spd="med"><p:cover/></p:transition>"""
    "cut" -> """<p:transition spd="slow"><p:cut thruBlk="1"/></p:transition>"""
    "dissolve" -> """<p:transition spd="med"><p:dissolve/></p:transition>"""
    "wheel" -> """<p:transition spd="med"><p:wheel spokes="4"/></p:transition>"""
    else -> throw IllegalArgumentException("unknown transition $kind")
}

private fun applySlideTransition(parts: MutableMap<String, ByteArray>,
                                 op: PackageOp.SlideTransition) {
    val slidePart = slidePartByIndex(parts, op.slideIndex)
    var slide = partText(parts, slidePart)
    // Drop any existing transition (plain or mc:AlternateContent form).
    slide = slide.replace(
        Regex("""<mc:AlternateContent>.*?</mc:AlternateContent>""",
            RegexOption.DOT_MATCHES_ALL)) { m ->
        if (m.value.contains("<p:transition")) "" else m.value
    }
    slide = slide.replace(
        Regex("""<p:transition\b[^>]*(/>|>.*?</p:transition>)""",
            RegexOption.DOT_MATCHES_ALL), "")
    val xml = transitionXml(op.kind)
    if (xml != null) {
        // Schema order: cSld, clrMapOvr, transition, timing.
        check(slide.contains("</p:cSld>")) { "slide has no cSld" }
        slide = if (slide.contains("</p:clrMapOvr>"))
            slide.replaceFirst("</p:clrMapOvr>", "</p:clrMapOvr>$xml")
        else slide.replaceFirst("</p:cSld>", "</p:cSld>$xml")
    }
    putText(parts, slidePart, slide)
}

val SLIDE_SHAPES = listOf(
    "rect" to "Rectangle", "roundRect" to "Rounded rectangle",
    "ellipse" to "Ellipse", "triangle" to "Triangle",
    "diamond" to "Diamond", "rightArrow" to "Arrow",
    "line" to "Line", "textbox" to "Text box",
)

private fun applySlideShape(parts: MutableMap<String, ByteArray>,
                            op: PackageOp.SlideShape) {
    require(op.kind in SLIDE_SHAPES.map { it.first }) { "unknown shape ${op.kind}" }
    val fill = op.fillRgb.trim().uppercase().removePrefix("#")
    require(Regex("""^[0-9A-F]{6}$""").matches(fill)) { "fill must be RRGGBB" }
    val slidePart = slidePartByIndex(parts, op.slideIndex)
    var slide = partText(parts, slidePart)
    if (slide.contains("<p:spTree/>"))
        slide = slide.replace("<p:spTree/>", "<p:spTree></p:spTree>")
    check(slide.contains("</p:spTree>")) { "slide has no shape tree" }
    // Idempotent (v0.10.3): deterministic tag; re-apply replaces the
    // previously inserted shape instead of stacking a duplicate.
    val tag = "GryShelfOp-" + (op.slideIndex.toString() + "|" + op.kind +
        "|" + op.text.trim() + "|" + fill).hashCode().toUInt().toString(16)
    slide = slide.replace(Regex(
        """<p:(sp|cxnSp)>(?:(?!</p:\1>).)*?name="$tag"(?:(?!</p:\1>).)*?</p:\1>""",
        RegexOption.DOT_MATCHES_ALL), "")
    val nextId = (Regex("""<p:cNvPr\b[^>]*\bid="([0-9]+)"""").findAll(slide)
        .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 1) + 1
    val text = xmlEscape(op.text.trim().take(500))
    val textBody = if (text.isEmpty() && op.kind != "textbox") ""
        else """<p:txBody><a:bodyPr wrap="square"><a:normAutofit/></a:bodyPr>""" +
            """<a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r>""" +
            """<a:rPr lang="en-US" sz="1800"/><a:t>$text</a:t></a:r></a:p></p:txBody>"""
    // Centered default placement (EMU; 914400 per inch).
    val xfrm = """<a:xfrm><a:off x="2743200" y="2286000"/>""" +
        """<a:ext cx="3657600" cy="1828800"/></a:xfrm>"""
    val shape = if (op.kind == "line") {
        """<p:cxnSp><p:nvCxnSpPr><p:cNvPr id="$nextId" name="$tag"/>""" +
        """<p:cNvCxnSpPr/><p:nvPr/></p:nvCxnSpPr><p:spPr>$xfrm""" +
        """<a:prstGeom prst="line"><a:avLst/></a:prstGeom>""" +
        """<a:ln w="38100"><a:solidFill><a:srgbClr val="$fill"/></a:solidFill></a:ln>""" +
        """</p:spPr></p:cxnSp>"""
    } else if (op.kind == "textbox") {
        """<p:sp><p:nvSpPr><p:cNvPr id="$nextId" name="$tag"/>""" +
        """<p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr><p:spPr>$xfrm""" +
        """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/></p:spPr>""" +
        textBody + "</p:sp>"
    } else {
        """<p:sp><p:nvSpPr><p:cNvPr id="$nextId" name="$tag"/>""" +
        """<p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr>$xfrm""" +
        """<a:prstGeom prst="${op.kind}"><a:avLst/></a:prstGeom>""" +
        """<a:solidFill><a:srgbClr val="$fill"/></a:solidFill>""" +
        """<a:ln><a:solidFill><a:srgbClr val="$fill"/></a:solidFill></a:ln></p:spPr>""" +
        textBody + "</p:sp>"
    }
    slide = slide.replaceFirst("</p:spTree>", "$shape</p:spTree>")
    putText(parts, slidePart, slide)
}

private fun applySlideBackground(parts: MutableMap<String, ByteArray>,
                                 op: PackageOp.SlideBackground) {
    val fill = op.fillRgb.trim().uppercase().removePrefix("#")
    require(Regex("""^[0-9A-F]{6}$""").matches(fill)) { "fill must be RRGGBB" }
    val slidePart = slidePartByIndex(parts, op.slideIndex)
    var slide = partText(parts, slidePart)
    slide = slide.replace(
        Regex("""<p:bg>.*?</p:bg>""", RegexOption.DOT_MATCHES_ALL), "")
    val bg = """<p:bg><p:bgPr><a:solidFill><a:srgbClr val="$fill"/>""" +
        """</a:solidFill><a:effectLst/></p:bgPr></p:bg>"""
    // p:bg is the first child of p:cSld.
    if (Regex("""<p:cSld\b[^>]*/>""").containsMatchIn(slide))
        slide = slide.replace(Regex("""<p:cSld(\b[^>]*)/>""")) {
            "<p:cSld" + it.groupValues[1] + "></p:cSld>" }
    val csld = Regex("""<p:cSld\b[^>]*>""").find(slide)
        ?: throw IllegalStateException("slide has no cSld")
    slide = slide.replaceRange(csld.range.last + 1, csld.range.last + 1, bg)
    putText(parts, slidePart, slide)
}


// ---- All-out pack (v0.10.0) ----
private fun applyDataValidation(parts: MutableMap<String, ByteArray>, op: PackageOp.DataValidation) {
    require(op.kind in listOf("list","decimal","whole","date","textLength")) { "unknown validation ${op.kind}" }
    val range = normalizeRange(op.range)?.replace("$","") ?: throw IllegalArgumentException("invalid range: ${op.range}")
    val formula = op.formula.trim().take(255)
    require(formula.isNotEmpty()) { "validation rule is empty" }
    if (op.kind != "list") require(formula.toDoubleOrNull()?.isFinite() == true || op.kind=="date") { "rule must be a number" }
    val sheetPart = sheetPartByName(parts, op.sheetName)
    var sheet = partText(parts, sheetPart)
    val f = if (op.kind=="list") "\""+xmlEscape(formula)+"\"" else xmlEscape(formula)
    val oper = if (op.kind=="list") "" else " operator=\"greaterThanOrEqual\""
    val dv = """<dataValidation type="${op.kind}"$oper allowBlank="1" showDropDown="0" showErrorMessage="1" sqref="$range"><formula1>$f</formula1></dataValidation>"""
    sheet = sheet.replace(Regex("""<dataValidation\b[^>]*\bsqref="${Regex.escape(range)}"[^>]*(/>|>.*?</dataValidation>)""", RegexOption.DOT_MATCHES_ALL), "")
    val open = Regex("""<dataValidations\b[^>]*>""").find(sheet)
    val self = Regex("""<dataValidations\b[^>]*/>""").find(sheet)
    sheet = when {
        open != null && !open.value.endsWith("/>") -> {
            val count = Regex("<dataValidation[\\s>]").findAll(sheet).count()
            sheet.replace(open.value, "<dataValidations count=\""+(count+1)+"\">")
                 .replace("</dataValidations>", "$dv</dataValidations>")
        }
        self != null -> sheet.replace(self.value, "<dataValidations count=\"1\">$dv</dataValidations>")
        else -> {
            val anchors=listOf("<hyperlinks","<printOptions","<pageMargins","<pageSetup","<headerFooter","<rowBreaks","<colBreaks","<customSheetProperties","<cellWatches","<ignoredErrors","<smartTags","<drawing","<legacyDrawing","<legacyDrawingHF","<picture","<oleObjects","<controls","<webPublishItems","<tableParts","<extLst","</worksheet>")
            val a=anchors.firstOrNull{sheet.contains(it)}?:"</worksheet>"
            sheet.replaceFirst(a, "<dataValidations count=\"1\">$dv</dataValidations>"+a)
        }
    }
    putText(parts, sheetPart, sheet)
}
private fun applySheetProtection(parts: MutableMap<String, ByteArray>, op: PackageOp.SheetProtection) {
    val sheetPart = sheetPartByName(parts, op.sheetName)
    var sheet = partText(parts, sheetPart)
    sheet = sheet.replace(Regex("""<sheetProtection\b[^>]*/>"""), "")
    if (op.protect) {
        val tag = """<sheetProtection sheet="1" objects="1" scenarios="1"/>"""
        // CT_Worksheet order: sheetData, sheetCalcPr, sheetProtection.
        val anchors=listOf("<protectedRanges","<scenarios","<autoFilter","<sortState","<dataConsolidate","<customSheetViews","<mergeCells","<phoneticPr","<conditionalFormatting","<dataValidations","<hyperlinks","<printOptions","<pageMargins","<drawing","<tableParts","<extLst","</worksheet>")
        val a=anchors.firstOrNull{sheet.contains(it)}?:"</worksheet>"
        sheet = sheet.replaceFirst(a, tag+a)
    }
    putText(parts, sheetPart, sheet)
}
val SLIDE_ANIMATIONS = listOf("none" to "None","fade" to "Fade in","fly" to "Fly in","zoom" to "Zoom","wipe" to "Wipe")
private fun applySlideAnimation(parts: MutableMap<String, ByteArray>, op: PackageOp.SlideAnimation) {
    require(op.kind in SLIDE_ANIMATIONS.map{it.first}) { "unknown animation ${op.kind}" }
    val slidePart = slidePartByIndex(parts, op.slideIndex)
    var slide = partText(parts, slidePart)
    slide = slide.replace(Regex("""<p:timing\b[^>]*(/>|>.*?</p:timing>)""", RegexOption.DOT_MATCHES_ALL), "")
    if (op.kind != "none") {
        val spid = Regex("""<p:cNvPr\b[^>]*\bid="([0-9]+)"""").findAll(slide)
            .mapNotNull{it.groupValues[1].toIntOrNull()}.filter{it>1}.minOrNull()
            ?: throw IllegalStateException("slide has no shape to animate")
        // Correct PowerPoint preset/filter/subtype triples. The old
        // fly=5 + filter="$filter" mismatch (5 is not Fly In; fly is 2
        // with a slide filter) produced timing LibreOffice crashed
        // importing on reload (Sauce 0.10.1 Fly in crash).
        val (preset, subtype, filter) = when(op.kind){
            "fade"->Triple(10,0,"fade")
            "fly"->Triple(2,4,"slide(fromBottom)")
            "zoom"->Triple(23,0,"image")
            else->Triple(22,1,"wipe(left)")}
        val timing = """<p:timing><p:tnLst><p:par><p:cTn id="1" dur="indefinite" restart="never" nodeType="tmRoot"><p:childTnLst><p:seq concurrent="1" nextAc="seek"><p:cTn id="2" dur="indefinite" nodeType="mainSeq"><p:childTnLst><p:par><p:cTn id="3" fill="hold"><p:stCondLst><p:cond delay="indefinite" evt="onClick"><p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:stCondLst><p:childTnLst><p:par><p:cTn id="4" presetID="$preset" presetClass="entr" presetSubtype="$subtype" dur="700" fill="hold" grpId="0" nodeType="clickEffect"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst><p:set><p:cBhvr><p:cTn id="5" dur="1" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst></p:cTn><p:tgtEl><p:spTgt spid="$spid"/></p:tgtEl><p:attrNameLst><p:attrName>style.visibility</p:attrName></p:attrNameLst></p:cBhvr><p:to><p:strVal val="visible"/></p:to></p:set><p:animEffect transition="in" filter="$filter"><p:cBhvr><p:cTn id="6" dur="700"/><p:tgtEl><p:spTgt spid="$spid"/></p:tgtEl></p:cBhvr></p:animEffect></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn><p:prevCondLst><p:cond delay="indefinite" evt="onPrevClick"><p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:prevCondLst><p:nextCondLst><p:cond delay="indefinite" evt="onNextClick"><p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:nextCondLst></p:seq></p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>"""
        check(slide.contains("</p:sld>")) { "slide has no closing tag" }
        slide = if (slide.contains("<p:extLst")) slide.replaceFirst("<p:extLst", timing+"<p:extLst")
                else slide.replaceFirst("</p:sld>", timing+"</p:sld>")
    }
    putText(parts, slidePart, slide)
}
private fun applyThemeAccent(parts: MutableMap<String, ByteArray>, op: PackageOp.ThemeAccent) {
    val fill = op.fillRgb.trim().uppercase().removePrefix("#")
    require(Regex("""^[0-9A-F]{6}$""").matches(fill)) { "fill must be RRGGBB" }
    val themePart = parts.keys.firstOrNull{ it.endsWith("theme/theme1.xml") }
        ?: throw IllegalStateException("no theme part in this file")
    var theme = partText(parts, themePart)
    val re = Regex("""(<a:accent1>\s*<a:srgbClr val=")[0-9A-Fa-f]{6}(")""")
    check(re.containsMatchIn(theme)) { "theme has no editable accent1" }
    theme = re.replace(theme) { it.groupValues[1]+fill+it.groupValues[2] }
    putText(parts, themePart, theme)
}
private fun applyWordReview(parts: MutableMap<String, ByteArray>, op: PackageOp.WordReview) {
    // LOK saveAs may omit word/settings.xml entirely; create it with
    // its content-type override + document relationship instead of
    // failing (or writing an orphan part the engine then chokes on).
    if ("word/settings.xml" !in parts) {
        if (!op.trackChanges) return
        putText(parts, "word/settings.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<w:settings xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">""" +
            """<w:trackRevisions/></w:settings>""")
        var ct = partText(parts, "[Content_Types].xml")
        if (!ct.contains("/word/settings.xml")) {
            check(ct.contains("</Types>")) { "content types malformed" }
            ct = ct.replace("</Types>",
                """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""")
            putText(parts, "[Content_Types].xml", ct)
        }
        val relsName = "word/_rels/document.xml.rels"
        var rels = parts[relsName]?.toString(Charsets.UTF_8)
            ?: """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
               """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"></Relationships>"""
        if (!rels.contains("settings.xml")) {
            val nextId = (Regex("""\bId="rId([0-9]+)"""").findAll(rels)
                .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0) + 1
            check(rels.contains("</Relationships>")) { "document rels malformed" }
            rels = rels.replace("</Relationships>",
                """<Relationship Id="rId$nextId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""")
            putText(parts, relsName, rels)
        }
        return
    }
    var settings = partText(parts, "word/settings.xml")
    settings = settings.replace(Regex("""<w:trackRevisions\b[^>]*(/>|>.*?</w:trackRevisions>)""", RegexOption.DOT_MATCHES_ALL), "")
    if (op.trackChanges) {
        if (Regex("""<w:settings\b[^>]*/>""").containsMatchIn(settings))
            settings = settings.replace(Regex("""<w:settings(\b[^>]*)/>""")) { "<w:settings"+it.groupValues[1]+"></w:settings>" }
        // CT_Settings is a strict sequence: trackRevisions sits after
        // revisionView and BEFORE doNotTrackMoves/documentProtection/
        // defaultTabStop/characterSpacingControl/savePreviewPicture/
        // compat/rsids/... The old anchor list inserted before compat,
        // i.e. after defaultTabStop, an invalid order LibreOffice
        // crashed importing on reload (Sauce 0.10.1 Track on crash).
        // Insert before the earliest successor present in the document.
        val successors = listOf("doNotTrackMoves","doNotTrackFormatting",
            "documentProtection","autoFormatOverride","styleLockTheme",
            "styleLockQFSet","defaultTabStop","autoHyphenation",
            "characterSpacingControl","savePreviewPicture","compat",
            "useFELayout","docVars","rsids","mathPr","uiCompat97To2003",
            "attachedSchema","themeFontLang","clrSchemeMapping",
            "doNotIncludeSubdocsInStats","doNotAutoCompressPictures",
            "forceUpgrade","captions","readModeInkLockDown","smartTagType",
            "shapeDefaults","decimalSymbol","listSeparator")
        var insertAt = settings.indexOf("</w:settings>")
        check(insertAt >= 0) { "settings part malformed" }
        for (name in successors) {
            val idx = settings.indexOf("<w:$name")
            if (idx >= 0 && idx < insertAt) insertAt = idx
        }
        settings = settings.substring(0, insertAt) + "<w:trackRevisions/>" +
            settings.substring(insertAt)
    }
    putText(parts, "word/settings.xml", settings)
}
private fun applyWordColumns(parts: MutableMap<String, ByteArray>, op: PackageOp.WordColumns) {
    require(op.columns in 1..4) { "columns must be 1 to 4" }
    var doc = partText(parts, "word/document.xml")
    val cols = """<w:cols w:space="708" w:num="${op.columns}"/>"""
    val sectMatches = Regex("""<w:sectPr\b[^>]*(/>|>.*?</w:sectPr>)""", RegexOption.DOT_MATCHES_ALL).findAll(doc).toList()
    val sect = sectMatches.lastOrNull() ?: throw IllegalStateException("document has no section properties")
    var sectXml = sect.value
    if (sectXml.endsWith("/>")) sectXml = sectXml.dropLast(2)+"></w:sectPr>"
    sectXml = sectXml.replace(Regex("""<w:cols\b[^>]*(/>|>.*?</w:cols>)""", RegexOption.DOT_MATCHES_ALL), "")
    val anchors=listOf("<w:formProt","<w:vAlign","<w:noEndnote","<w:titlePg","<w:textDirection","<w:bidi","<w:rtlGutter","<w:docGrid","<w:printerSettings","<w:sectPrChange","</w:sectPr>")
    val a=anchors.firstOrNull{sectXml.contains(it)}?:"</w:sectPr>"
    sectXml = sectXml.replaceFirst(a, cols+a)
    doc = doc.replaceRange(sect.range.first, sect.range.last+1, sectXml)
    putText(parts, "word/document.xml", doc)
}

/**
 * Apply [op] to the saved package at [file] in place, atomically.
 * Throws with a user-readable message on invalid input; the file is
 * untouched unless the rewritten package validates.
 */
fun applyPackageOp(file: File, op: PackageOp) {
    val parts = readZip(file)
    when (op) {
        is PackageOp.NamedRangeCreate -> applyNamedRange(parts, op)
        is PackageOp.ConditionalFormat -> applyConditional(parts, op)
        is PackageOp.SlideTransition -> applySlideTransition(parts, op)
        is PackageOp.SlideShape -> applySlideShape(parts, op)
        is PackageOp.SlideBackground -> applySlideBackground(parts, op)
        is PackageOp.DataValidation -> applyDataValidation(parts, op)
        is PackageOp.SheetProtection -> applySheetProtection(parts, op)
        is PackageOp.SlideAnimation -> applySlideAnimation(parts, op)
        is PackageOp.ThemeAccent -> applyThemeAccent(parts, op)
        is PackageOp.WordReview -> applyWordReview(parts, op)
        is PackageOp.WordColumns -> applyWordColumns(parts, op)
        is PackageOp.PivotCreate -> applyPivotCreate(parts, op)
        is PackageOp.GoalSeek -> applyGoalSeek(parts, op)
        is PackageOp.WordToc -> applyWordToc(parts, op)
        is PackageOp.SlicerFilter -> applySlicerFilter(parts, op)
        is PackageOp.WordEquation -> applyWordEquation(parts, op)
        is PackageOp.ChartEdit -> applyChartEdit(parts, op)
        is PackageOp.SlideShapeTransform -> applyShapeTransform(parts, op)
        is PackageOp.WordComment -> applyWordComment(parts, op)
        is PackageOp.SheetComment -> applySheetComment(parts, op)
        is PackageOp.SlideComment -> applySlideComment(parts, op)
    }
    writeZipAtomic(file, parts)
}

/** Session-queue identity: a newer op with the same key replaces the
 *  older queued one (Track on then off, animation kind change). */
fun packageOpKey(op: PackageOp): String = when (op) {
    is PackageOp.NamedRangeCreate -> "named:" + op.name.lowercase()
    is PackageOp.ConditionalFormat -> "cf:" + op.sheetName + ":" + op.range +
        ":" + op.operator + ":" + op.value + ":" + op.value2 + ":" + op.fillRgb
    is PackageOp.SlideTransition -> "transition:" + op.slideIndex
    is PackageOp.SlideShape -> "shape:" + op.slideIndex + ":" + op.kind +
        ":" + op.text + ":" + op.fillRgb
    is PackageOp.SlideBackground -> "bg:" + op.slideIndex
    is PackageOp.DataValidation -> "dv:" + op.sheetName + ":" + op.range
    is PackageOp.SheetProtection -> "protect:" + op.sheetName
    is PackageOp.SlideAnimation -> "anim:" + op.slideIndex
    is PackageOp.ThemeAccent -> "theme"
    is PackageOp.WordReview -> "track"
    is PackageOp.WordColumns -> "columns"
    is PackageOp.PivotCreate -> "pivot:" + op.sheetName + ":" +
        op.destCell.uppercase()
    is PackageOp.GoalSeek -> "goalseek:" + op.sheetName + ":" +
        op.formulaCell.uppercase() + ":" + op.inputCell.uppercase()
    is PackageOp.WordToc -> "toc"
    is PackageOp.SlicerFilter -> "slicer:" + op.sheetName + ":" +
        op.range.uppercase() + ":" + op.header.lowercase()
    is PackageOp.WordEquation -> "equation"
    is PackageOp.ChartEdit -> "chart:" + op.chartPart
    is PackageOp.SlideShapeTransform -> "shape-xform:" +
        op.slideIndex + ":" + op.shapeId
    is PackageOp.WordComment -> "wcomment:" +
        (op.anchorText + "|" + op.text).hashCode()
    is PackageOp.SheetComment -> "scomment:" + op.sheetName + ":" +
        op.cell.uppercase() + ":" + op.text.hashCode()
    is PackageOp.SlideComment -> "pcomment:" + op.slideIndex + ":" +
        op.text.hashCode()
}

/** Apply every queued op in order; first failure stops and throws,
 *  file keeps the ops applied before it (each op is atomic). */
fun applyPackageOps(file: File, ops: List<PackageOp>) {
    for (op in ops) applyPackageOp(file, op)
}

// ---- Hard pack (v0.10.4) ----
// Pivot create, goal seek, TOC insert, slicer-filter workaround,
// equation edit, chart edit, shape handles, comments. All deferred
// session ops: applied to the saved package, re-applied after every
// save, idempotent, no editor reload. Anything that cannot be done
// honestly throws a plain reason and stays queued for Save retry.

private const val REL_NS =
    "http://schemas.openxmlformats.org/package/2006/relationships"
private const val REL_BASE =
    "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

private fun ensureContentType(parts: MutableMap<String, ByteArray>,
                              part: String, contentType: String) {
    var ct = partText(parts, "[Content_Types].xml")
    if (ct.contains("PartName=\"/$part\"")) return
    check(ct.contains("</Types>")) { "content types malformed" }
    ct = ct.replace("</Types>",
        "<Override PartName=\"/$part\" ContentType=\"$contentType\"/></Types>")
    putText(parts, "[Content_Types].xml", ct)
}

/** Relationship id for type+target in a .rels part, creating as needed. */
private fun ensureRel(parts: MutableMap<String, ByteArray>, relsPart: String,
                      type: String, target: String): String {
    var rels = parts[relsPart]?.toString(Charsets.UTF_8)
        ?: """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
           """<Relationships xmlns="$REL_NS"></Relationships>"""
    val existing = Regex("""<Relationship\b[^>]*>""").findAll(rels)
        .map { it.value }.firstOrNull {
            it.contains("Type=\"$type\"") && it.contains("Target=\"$target\"")
        }
    if (existing != null) {
        if (relsPart !in parts) putText(parts, relsPart, rels)
        return Regex("""\bId="([^"]*)"""").find(existing)!!.groupValues[1]
    }
    val nextId = (Regex("""\bId="rId([0-9]+)"""").findAll(rels)
        .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0) + 1
    check(rels.contains("</Relationships>")) { "relationships part malformed" }
    rels = rels.replace("</Relationships>",
        """<Relationship Id="rId$nextId" Type="$type" Target="$target"/></Relationships>""")
    putText(parts, relsPart, rels)
    return "rId$nextId"
}

private fun relTarget(parts: Map<String, ByteArray>, relsPart: String,
                      rid: String): String? {
    val rels = parts[relsPart]?.toString(Charsets.UTF_8) ?: return null
    val rel = Regex("""<Relationship\b[^>]*\bId="${Regex.escape(rid)}"[^>]*>""")
        .find(rels)?.value ?: return null
    return Regex("""\bTarget="([^"]*)"""").find(rel)?.groupValues?.get(1)
}

private fun relsPartFor(part: String): String {
    val dir = part.substringBeforeLast('/', "")
    val name = part.substringAfterLast('/')
    return if (dir.isEmpty()) "_rels/$name.rels" else "$dir/_rels/$name.rels"
}

private fun resolveTarget(fromPart: String, target: String): String {
    if (target.startsWith("/")) return target.trimStart('/')
    val dir = fromPart.substringBeforeLast('/', "")
    val joined = if (dir.isEmpty()) target else "$dir/$target"
    val out = ArrayDeque<String>()
    for (seg in joined.split("/")) when (seg) {
        "", "." -> {}
        ".." -> if (out.isNotEmpty()) out.removeLast()
        else -> out.addLast(seg)
    }
    return out.joinToString("/")
}

private fun nextPartNumber(parts: Map<String, ByteArray>,
                           prefix: String, suffix: String): Int {
    val re = Regex("^" + Regex.escape(prefix) + "([0-9]+)" +
        Regex.escape(suffix) + "$")
    return (parts.keys.mapNotNull { re.matchEntire(it)?.groupValues?.get(1)
        ?.toIntOrNull() }.maxOrNull() ?: 0) + 1
}

private fun sheetCells(parts: Map<String, ByteArray>,
                       sheetName: String): Pair<String, Map<String, SheetCell>> {
    val part = sheetPartByName(parts, sheetName)
    val shared = parseSharedStrings(
        parts["xl/sharedStrings.xml"]?.toString(Charsets.UTF_8))
    return part to parseSheetCells(partText(parts, part), shared)
}

private data class CellWrite(val value: Double? = null,
                             val text: String? = null,
                             val clear: Boolean = false)

/**
 * Batch-write cells into a worksheet part in one pass. Preserves row
 * attributes and existing cell styles; creates missing rows/cells in
 * sorted order. Clearing removes the cell element.
 */
private fun writeSheetCells(parts: MutableMap<String, ByteArray>,
                            sheetPart: String,
                            writes: Map<String, CellWrite>) {
    if (writes.isEmpty()) return
    var sheet = partText(parts, sheetPart)
    if (sheet.contains("<sheetData/>"))
        sheet = sheet.replace("<sheetData/>", "<sheetData></sheetData>")
    val dataOpen = Regex("""<sheetData\b[^>]*>""").find(sheet)
        ?: throw IllegalStateException("sheet has no sheetData")
    val dataClose = sheet.indexOf("</sheetData>", dataOpen.range.last)
    check(dataClose > 0) { "sheetData malformed" }
    val inner = sheet.substring(dataOpen.range.last + 1, dataClose)
    val byRow = writes.entries.groupBy { parseCellRef(it.key)!!.row }
    val rowRe = Regex("""<row\b([^>]*?)(/>|>(.*?)</row>)""",
        RegexOption.DOT_MATCHES_ALL)
    val seenRows = HashSet<Int>()
    val rebuilt = StringBuilder()
    var cursor = 0
    fun cellXml(ref: String, write: CellWrite, style: String?): String {
        val s = style?.let { " s=\"$it\"" } ?: ""
        return when {
            write.clear -> ""
            write.text != null -> """<c r="$ref"$s t="inlineStr"><is><t xml:space="preserve">""" +
                xmlEscape(write.text) + "</t></is></c>"
            else -> """<c r="$ref"$s><v>${trimNumber(write.value ?: 0.0)}</v></c>"""
        }
    }
    fun mergeRow(rowNum: Int, attrs: String, rowInner: String): String {
        val rowWrites = byRow[rowNum] ?: return "<row$attrs>$rowInner</row>"
        val cellRe = Regex("""<c\b([^>]*?)(/>|>(.*?)</c>)""",
            RegexOption.DOT_MATCHES_ALL)
        val cells = LinkedHashMap<String, String>()
        for (cm in cellRe.findAll(rowInner)) {
            val ref = Regex("""\br="([^"]*)"""").find(cm.groupValues[1])
                ?.groupValues?.get(1)?.uppercase()?.replace("$", "")
                ?: continue
            cells[ref] = cm.value
        }
        for ((ref, write) in rowWrites) {
            val style = cells[ref]?.let {
                Regex("""\bs="([0-9]+)"""").find(it)?.groupValues?.get(1) }
            val xml = cellXml(ref, write, style)
            if (xml.isEmpty()) cells.remove(ref) else cells[ref] = xml
        }
        val sorted = cells.entries.sortedBy {
            parseCellRef(it.key)?.col ?: Int.MAX_VALUE }
        val cleanAttrs = attrs.replace(
            Regex("\\s*spans=\"[^\"]*\""), "")
        return "<row$cleanAttrs>" +
            sorted.joinToString("") { it.value } + "</row>"
    }
    for (rm in rowRe.findAll(inner)) {
        val rowNum = Regex("""\br="([0-9]+)"""").find(rm.groupValues[1])
            ?.groupValues?.get(1)?.toIntOrNull() ?: continue
        // Insert any missing written rows that sort before this row.
        for (missing in byRow.keys.filter { it < rowNum && it !in seenRows }
                .sorted()) {
            seenRows += missing
            rebuilt.append(mergeRow(missing, " r=\"$missing\"", ""))
        }
        rebuilt.append(inner.substring(cursor, rm.range.first))
        seenRows += rowNum
        rebuilt.append(mergeRow(rowNum, rm.groupValues[1], rm.groupValues[3]))
        cursor = rm.range.last + 1
    }
    rebuilt.append(inner.substring(cursor))
    for (missing in byRow.keys.filter { it !in seenRows }.sorted())
        rebuilt.append(mergeRow(missing, " r=\"$missing\"", ""))
    sheet = sheet.substring(0, dataOpen.range.last + 1) + rebuilt +
        sheet.substring(dataClose)
    // Grow the dimension so readers do not clip the new cells.
    val dim = Regex("""<dimension\b[^>]*\bref="([^"]*)"[^>]*/>""").find(sheet)
    if (dim != null) {
        val cur = parseRangeRef(dim.groupValues[1])
        val pts = writes.keys.mapNotNull { parseCellRef(it) }
        if (cur != null && pts.isNotEmpty()) {
            val minC = minOf(cur.first.col, pts.minOf { it.col })
            val minR = minOf(cur.first.row, pts.minOf { it.row })
            val maxC = maxOf(cur.second.col, pts.maxOf { it.col })
            val maxR = maxOf(cur.second.row, pts.maxOf { it.row })
            val ref = if (minC == maxC && minR == maxR)
                CellPos(minC, minR).ref
                else CellPos(minC, minR).ref + ":" + CellPos(maxC, maxR).ref
            sheet = sheet.replace(dim.value,
                dim.value.replace(dim.groupValues[1], ref))
        }
    }
    putText(parts, sheetPart, sheet)
}

// ---- Pivot create ----
// Real OOXML pivot: cache definition + records + pivot table
// definition, plus the cached summary cells Excel itself stores
// under the pivot location, so every reader shows the result even
// before a refresh. Re-apply replaces the GryShelfPivot in place.

val PIVOT_AGGREGATES = listOf(
    "sum" to "Sum", "count" to "Count", "average" to "Average",
    "min" to "Min", "max" to "Max",
)

private fun applyPivotCreate(parts: MutableMap<String, ByteArray>,
                             op: PackageOp.PivotCreate) {
    require(op.agg in PIVOT_AGGREGATES.map { it.first }) {
        "unknown pivot aggregate ${op.agg}" }
    val (srcA, srcB) = parseRangeRef(op.sourceRange)
        ?: throw IllegalArgumentException("invalid source range: ${op.sourceRange}")
    val dest = parseCellRef(op.destCell)
        ?: throw IllegalArgumentException("invalid destination cell: ${op.destCell}")
    require(srcB.row > srcA.row) { "source range needs a header row plus data" }
    require(srcB.row - srcA.row <= 20_000) {
        "pivot source over 20,000 rows; narrow the range" }
    require(dest.col !in srcA.col..srcB.col || dest.row !in srcA.row..srcB.row) {
        "destination $dest is inside the source range" }
    val (sheetPart, cells) = sheetCells(parts, op.sheetName)
    val headers = (srcA.col..srcB.col).map {
        cells[CellPos(it, srcA.row).ref]?.display?.trim().orEmpty() }
    require(headers.all { it.isNotEmpty() }) {
        "every source column needs a header in row ${srcA.row}" }
    require(headers.distinct().size == headers.size) {
        "source headers must be unique for a pivot" }
    val rowIdx = headers.indexOfFirst {
        it.equals(op.rowField.trim(), ignoreCase = true) }
    val valIdx = headers.indexOfFirst {
        it.equals(op.valueField.trim(), ignoreCase = true) }
    require(rowIdx >= 0) { "row field '${op.rowField}' is not a header" }
    require(valIdx >= 0) { "value field '${op.valueField}' is not a header" }
    require(rowIdx != valIdx) { "row and value fields must differ" }

    // Source rows as display values; aggregate the value field.
    data class Agg(var sum: Double = 0.0, var count: Int = 0,
                   var min: Double = Double.POSITIVE_INFINITY,
                   var max: Double = Double.NEGATIVE_INFINITY)
    val groups = LinkedHashMap<String, Agg>()
    val records = mutableListOf<List<String?>>()
    val fieldValues = headers.indices.map { LinkedHashSet<String?>() }
    for (row in (srcA.row + 1)..srcB.row) {
        val values = headers.indices.map { i ->
            val cell = cells[CellPos(srcA.col + i, row).ref]
            val display = cell?.display?.trim().orEmpty()
            if (display.isEmpty()) null else display
        }
        if (values.all { it == null }) continue
        records += values
        values.forEachIndexed { i, v -> fieldValues[i] += v }
        val key = values[rowIdx] ?: "(blank)"
        val agg = groups.getOrPut(key) { Agg() }
        val num = cells[CellPos(srcA.col + valIdx, row).ref]?.value
            ?: values[valIdx]?.toDoubleOrNull()
        if (op.agg == "count") { agg.count++; agg.sum += 1 }
        else if (num != null) {
            agg.sum += num; agg.count++
            agg.min = minOf(agg.min, num); agg.max = maxOf(agg.max, num)
        }
    }
    require(records.isNotEmpty()) { "source range has no data rows" }
    require(groups.size <= 500) { "pivot has over 500 groups; narrow the source" }
    fun aggValue(a: Agg): Double = when (op.agg) {
        "count" -> a.count.toDouble()
        "average" -> if (a.count == 0) 0.0 else a.sum / a.count
        "min" -> if (a.count == 0) 0.0 else a.min
        "max" -> if (a.count == 0) 0.0 else a.max
        else -> a.sum
    }
    val grand = Agg()
    for (a in groups.values) {
        grand.sum += a.sum; grand.count += a.count
        grand.min = minOf(grand.min, a.min); grand.max = maxOf(grand.max, a.max)
    }

    // Reuse the existing GryShelfPivot parts/cache on re-apply.
    var tablePart: String? = null
    var cacheId: Int? = null
    var oldLocation: Pair<CellPos, CellPos>? = null
    for ((name, bytes) in parts) {
        if (!Regex("""^xl/pivotTables/pivotTable[0-9]+\.xml$""").matches(name))
            continue
        val xml = bytes.toString(Charsets.UTF_8)
        if (!xml.contains("name=\"GryShelfPivot\"")) continue
        tablePart = name
        cacheId = Regex("""\bcacheId="([0-9]+)"""").find(xml)
            ?.groupValues?.get(1)?.toIntOrNull()
        oldLocation = Regex("""<location\b[^>]*\bref="([^"]*)"""").find(xml)
            ?.groupValues?.get(1)?.let { parseRangeRef(it) }
        break
    }
    var workbook = partText(parts, "xl/workbook.xml")
    val existingCacheIds = Regex("""<pivotCache\b[^>]*\bcacheId="([0-9]+)"""")
        .findAll(workbook).mapNotNull { it.groupValues[1].toIntOrNull() }.toSet()
    if (cacheId == null)
        cacheId = (existingCacheIds.maxOrNull() ?: -1) + 1
    val cacheRid = Regex(
        """<pivotCache\b[^>]*\bcacheId="$cacheId"[^>]*\br:id="([^"]*)"""")
        .find(workbook)?.groupValues?.get(1)
        ?: Regex("""<pivotCache\b[^>]*\br:id="([^"]*)"[^>]*\bcacheId="$cacheId"""")
            .find(workbook)?.groupValues?.get(1)
    var cacheDefPart = cacheRid?.let {
        relTarget(parts, "xl/_rels/workbook.xml.rels", it)
            ?.let { t -> resolveTarget("xl/workbook.xml", t) } }
    if (tablePart == null)
        tablePart = "xl/pivotTables/pivotTable" +
            nextPartNumber(parts, "xl/pivotTables/pivotTable", ".xml") + ".xml"
    if (cacheDefPart == null)
        cacheDefPart = "xl/pivotCache/pivotCacheDefinition" +
            nextPartNumber(parts, "xl/pivotCache/pivotCacheDefinition", ".xml") +
            ".xml"
    val cacheNum = Regex("""pivotCacheDefinition([0-9]+)\.xml$""")
        .find(cacheDefPart)?.groupValues?.get(1) ?: "1"
    val cacheRecPart = "xl/pivotCache/pivotCacheRecords$cacheNum.xml"

    // Cache definition + records. Shared items per field; records are
    // indices into them, exactly the form Excel writes.
    val sharedIndex = fieldValues.map { values ->
        values.withIndex().associate { (i, v) -> v to i } }
    val cacheFields = headers.mapIndexed { i, header ->
        val values = fieldValues[i].toList()
        val numeric = values.filterNotNull().isNotEmpty() &&
            values.filterNotNull().all { it.toDoubleOrNull() != null }
        val items = values.joinToString("") { v ->
            when {
                v == null -> "<m/>"
                numeric -> "<n v=\"${trimNumber(v.toDouble())}\"/>"
                else -> "<s v=\"${xmlEscape(v)}\"/>"
            }
        }
        val flags = if (numeric)
            "containsSemiMixedTypes=\"0\" containsString=\"0\" " +
                "containsNumber=\"1\" containsInteger=\"0\""
            else "containsSemiMixedTypes=\"0\" containsString=\"1\" " +
                "containsNumber=\"0\" containsInteger=\"0\""
        // name + caption: Excel reads caption, LibreOffice's importer
        // keys fields by name (verified: caption-only drops the
        // row/data orientation on LO import).
        "<cacheField name=\"${xmlEscape(header)}\" " +
            "caption=\"${xmlEscape(header)}\" numFmtId=\"0\">" +
            "<sharedItems $flags>$items</sharedItems></cacheField>"
    }.joinToString("")
    val srcRef = srcA.ref + ":" + srcB.ref
    val recordsRid = ensureRel(parts, relsPartFor(cacheDefPart),
        "$REL_BASE/pivotCacheRecords",
        "pivotCacheRecords$cacheNum.xml")
    putText(parts, cacheDefPart,
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
        """<pivotCacheDefinition xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" """ +
        """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """ +
        """r:id="$recordsRid" refreshedBy="GryShelf" refreshOnLoad="1">""" +
        """<cacheSource type="worksheet"><worksheetSource ref="$srcRef" """ +
        """sheet="${xmlEscape(op.sheetName)}"/></cacheSource>""" +
        """<cacheFields count="${headers.size}">$cacheFields</cacheFields>""" +
        "</pivotCacheDefinition>")
    val recordXml = records.joinToString("") { values ->
        "<r>" + values.mapIndexed { i, v ->
            "<x v=\"${sharedIndex[i][v] ?: 0}\"/>" }.joinToString("") + "</r>"
    }
    putText(parts, cacheRecPart,
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
        """<pivotCacheRecords xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" """ +
        """count="${records.size}">$recordXml</pivotCacheRecords>""")

    // Pivot table definition.
    val groupKeys = groups.keys.toList()
    val rowFieldItems = groupKeys.joinToString("") { key ->
        val sharedIdx = sharedIndex[rowIdx][if (key == "(blank)") null else key]
            ?: 0
        "<item x=\"$sharedIdx\"/>"
    } + "<item t=\"default\"/>"
    val pivotFields = headers.indices.joinToString("") { i ->
        when (i) {
            rowIdx -> "<pivotField axis=\"axisRow\" showAll=\"0\" " +
                "defaultSubtotal=\"0\" sortType=\"manual\">" +
                "<items count=\"${groupKeys.size + 1}\">$rowFieldItems</items>" +
                "</pivotField>"
            valIdx -> "<pivotField dataField=\"1\" showAll=\"0\" " +
                "defaultSubtotal=\"0\"><items count=\"1\">" +
                "<item t=\"default\"/></items></pivotField>"
            else -> "<pivotField showAll=\"0\" defaultSubtotal=\"0\">" +
                "<items count=\"1\"><item t=\"default\"/></items></pivotField>"
        }
    }
    val rowItems = groupKeys.indices.joinToString("") {
        "<i><x v=\"$it\"/></i>" } + "<i t=\"grand\"><x/></i>"
    val locEnd = CellPos(dest.col + 1, dest.row + groupKeys.size + 1)
    val aggLabel = PIVOT_AGGREGATES.first { it.first == op.agg }.second
    putText(parts, tablePart,
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
        """<pivotTableDefinition xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" """ +
        """name="GryShelfPivot" cacheId="$cacheId" dataCaption="Values" """ +
        """rowGrandTotals="1" colGrandTotals="0" showDrill="1" """ +
        """useAutoFormatting="1" itemPrintTitles="1" createdVersion="6" """ +
        """updatedVersion="6" minRefreshableVersion="3" showDataTips="0" """ +
        """showDrillTips="1" showMemberPropertyTips="1" showEmptyRow="0" """ +
        """showEmptyCol="0" showHeaders="1" compact="1" outline="1" """ +
        """outlineData="1" compactData="1" published="0" gridDropZones="0" """ +
        """immersive="0" multipleFieldFilters="0" chartFormat="0" """ +
        """rowHeaderCaption="${xmlEscape(headers[rowIdx])}">""" +
        """<location ref="${dest.ref}:${locEnd.ref}" firstHeaderRow="1" """ +
        """firstDataRow="2" firstDataCol="1"/>""" +
        """<pivotFields count="${headers.size}">$pivotFields</pivotFields>""" +
        """<rowFields count="1"><field x="$rowIdx"/></rowFields>""" +
        """<rowItems count="${groupKeys.size + 1}">$rowItems</rowItems>""" +
        """<colFields count="1"><field x="-2"/></colFields>""" +
        """<colItems count="1"><i><x/></i></colItems>""" +
        """<dataFields count="1"><dataField """ +
        """name="${xmlEscape("$aggLabel of ${headers[valIdx]}")}" """ +
        """fld="$valIdx" baseField="0" baseItem="0" subtotal="${op.agg}"/>""" +
        "</dataFields>" +
        """<pivotTableStyleInfo name="PivotStyleLight9" showRowHeaders="1" """ +
        """showColHeaders="1" showRowStripes="0" showColStripes="0" """ +
        """showLastColumn="0"/></pivotTableDefinition>""")

    // Workbook pivotCaches entry + relationships + content types.
    val defRid = ensureRel(parts, "xl/_rels/workbook.xml.rels",
        "$REL_BASE/pivotCacheDefinition",
        cacheDefPart.removePrefix("xl/"))
    val cacheEntry = "<pivotCache cacheId=\"$cacheId\" r:id=\"$defRid\"/>"
    workbook = partText(parts, "xl/workbook.xml")
    val existingEntry = Regex(
        """<pivotCache\b[^>]*\bcacheId="$cacheId"[^>]*/>""").find(workbook)
    workbook = when {
        existingEntry != null ->
            workbook.replace(existingEntry.value, cacheEntry)
        workbook.contains("</pivotCaches>") ->
            workbook.replace("</pivotCaches>", "$cacheEntry</pivotCaches>")
        workbook.contains("<pivotCaches/>") ->
            workbook.replace("<pivotCaches/>",
                "<pivotCaches>$cacheEntry</pivotCaches>")
        else -> {
            val anchors = listOf("<smartTagPr", "<smartTagTypes",
                "<webPublishing", "<fileRecoveryPr", "<webPublishObjects",
                "<extLst", "</workbook>")
            val anchor = anchors.firstOrNull { workbook.contains(it) }
                ?: "</workbook>"
            workbook.replaceFirst(anchor,
                "<pivotCaches>$cacheEntry</pivotCaches>" + anchor)
        }
    }
    putText(parts, "xl/workbook.xml", workbook)
    ensureRel(parts, relsPartFor(sheetPart), "$REL_BASE/pivotTable",
        "../pivotTables/" + tablePart.substringAfterLast('/'))
    ensureContentType(parts, tablePart,
        "application/vnd.openxmlformats-officedocument.spreadsheetml.pivotTable+xml")
    ensureContentType(parts, cacheDefPart,
        "application/vnd.openxmlformats-officedocument.spreadsheetml.pivotCacheDefinition+xml")
    ensureContentType(parts, cacheRecPart,
        "application/vnd.openxmlformats-officedocument.spreadsheetml.pivotCacheRecords+xml")

    // Cached summary cells under the pivot location (what Excel
    // stores). Clear the previous location first so stale groups go.
    val writes = LinkedHashMap<String, CellWrite>()
    if (oldLocation != null) {
        for (r in oldLocation.first.row..oldLocation.second.row)
            for (c in oldLocation.first.col..oldLocation.second.col)
                writes[CellPos(c, r).ref] = CellWrite(clear = true)
    }
    writes[dest.ref] = CellWrite(text = headers[rowIdx])
    writes[CellPos(dest.col + 1, dest.row).ref] =
        CellWrite(text = "$aggLabel of ${headers[valIdx]}")
    groupKeys.forEachIndexed { i, key ->
        writes[CellPos(dest.col, dest.row + 1 + i).ref] = CellWrite(text = key)
        writes[CellPos(dest.col + 1, dest.row + 1 + i).ref] =
            CellWrite(value = aggValue(groups[key]!!))
    }
    writes[CellPos(dest.col, locEnd.row).ref] = CellWrite(text = "Grand Total")
    writes[CellPos(dest.col + 1, locEnd.row).ref] =
        CellWrite(value = aggValue(grand))
    writeSheetCells(parts, sheetPart, writes)
}

// ---- Goal seek ----
// Computed from the just-saved package (session edits included),
// then the solved input value is written back. fullCalcOnLoad makes
// Excel/LibreOffice refresh dependent formula caches on open.

private fun applyGoalSeek(parts: MutableMap<String, ByteArray>,
                          op: PackageOp.GoalSeek) {
    val formulaRef = parseCellRef(op.formulaCell)?.ref
        ?: throw IllegalArgumentException("invalid formula cell: ${op.formulaCell}")
    val inputRef = parseCellRef(op.inputCell)?.ref
        ?: throw IllegalArgumentException("invalid input cell: ${op.inputCell}")
    require(formulaRef != inputRef) {
        "formula cell and input cell must differ" }
    val wb = partText(parts, "xl/workbook.xml")
    val rels = partText(parts, "xl/_rels/workbook.xml.rels")
    val shared = parseSharedStrings(
        parts["xl/sharedStrings.xml"]?.toString(Charsets.UTF_8))
    val sheets = sheetPartsFromWorkbook(wb, rels).mapValues { (_, part) ->
        parseSheetCells(partText(parts, part), shared) }
    require(op.sheetName in sheets) { "sheet not found: ${op.sheetName}" }
    val solved = try {
        solveGoalSeek(sheets, op.sheetName, formulaRef, inputRef, op.target)
    } catch (e: FormulaException) {
        throw IllegalStateException(e.message)
    }
    val sheetPart = sheetPartByName(parts, op.sheetName)
    writeSheetCells(parts, sheetPart,
        mapOf(inputRef to CellWrite(value = solved)))
    var workbook = partText(parts, "xl/workbook.xml")
    val calcPr = Regex("""<calcPr\b[^>]*/>""").find(workbook)
    workbook = when {
        calcPr != null -> {
            var tag = calcPr.value.replace(
                Regex("\\s*fullCalcOnLoad=\"[^\"]*\""), "")
            tag = tag.replace("/>", " fullCalcOnLoad=\"1\"/>")
            workbook.replace(calcPr.value, tag)
        }
        else -> {
            val anchors = listOf("<oleSize", "<customWorkbookViews",
                "<pivotCaches", "<smartTagPr", "<smartTagTypes",
                "<webPublishing", "<fileRecoveryPr", "<webPublishObjects",
                "<extLst", "</workbook>")
            val anchor = anchors.firstOrNull { workbook.contains(it) }
                ?: "</workbook>"
            workbook.replaceFirst(anchor,
                "<calcPr calcId=\"191029\" fullCalcOnLoad=\"1\"/>" + anchor)
        }
    }
    putText(parts, "xl/workbook.xml", workbook)
}

// ---- Slicer workaround ----
// Real slicers need table/pivot slicer caches the engine drops on
// save. The workaround does what a slicer does to the data: an
// autoFilter criteria on the column plus hidden non-matching rows,
// driven by tap-a-value chips in the dialog. No floating slicer box;
// the dialog says so plainly.

private fun applySlicerFilter(parts: MutableMap<String, ByteArray>,
                              op: PackageOp.SlicerFilter) {
    val (a, b) = parseRangeRef(op.range)
        ?: throw IllegalArgumentException("invalid range: ${op.range}")
    require(b.row > a.row) { "range needs a header row plus data" }
    require(b.row - a.row <= 50_000) { "slicer range over 50,000 rows" }
    val (sheetPart, cells) = sheetCells(parts, op.sheetName)
    val col = (a.col..b.col).firstOrNull {
        cells[CellPos(it, a.row).ref]?.display?.trim()
            ?.equals(op.header.trim(), ignoreCase = true) == true
    } ?: throw IllegalArgumentException(
        "header '${op.header}' not found in row ${a.row} of ${op.range}")
    var sheet = partText(parts, sheetPart)
    val rangeRef = a.ref + ":" + b.ref
    val existingFilter = Regex(
        """<autoFilter\b[^>]*(/>|>.*?</autoFilter>)""",
        RegexOption.DOT_MATCHES_ALL).find(sheet)
    val clear = op.value.isBlank()
    if (clear) {
        if (existingFilter != null &&
            existingFilter.value.contains("ref=\"$rangeRef\""))
            sheet = sheet.replace(existingFilter.value, "")
    } else {
        val filterXml = "<autoFilter ref=\"$rangeRef\">" +
            "<filterColumn colId=\"${col - a.col}\"><filters>" +
            "<filter val=\"${xmlEscape(op.value.trim())}\"/>" +
            "</filters></filterColumn></autoFilter>"
        sheet = if (existingFilter != null)
            sheet.replace(existingFilter.value, filterXml)
        else {
            val anchors = listOf("<sortState", "<dataConsolidate",
                "<customSheetViews", "<mergeCells", "<phoneticPr",
                "<conditionalFormatting", "<dataValidations", "<hyperlinks",
                "<printOptions", "<pageMargins", "<pageSetup",
                "<headerFooter", "<drawing", "<legacyDrawing",
                "<tableParts", "<extLst", "</worksheet>")
            val anchor = anchors.firstOrNull { sheet.contains(it) }
                ?: "</worksheet>"
            sheet.replaceFirst(anchor, filterXml + anchor)
        }
    }
    putText(parts, sheetPart, sheet)

    // Hide non-matching data rows (or unhide all on clear). Rows that
    // do not exist yet are created empty with the hidden flag.
    val wanted = op.value.trim()
    val wantedNum = wanted.toDoubleOrNull()
    val hidden = HashMap<Int, Boolean>()
    for (row in (a.row + 1)..b.row) {
        hidden[row] = if (clear) false else {
            val cell = cells[CellPos(col, row).ref]
            val display = cell?.display?.trim().orEmpty()
            val matches = display.equals(wanted, ignoreCase = true) ||
                (wantedNum != null && cell?.value == wantedNum)
            !matches
        }
    }
    sheet = partText(parts, sheetPart)
    if (sheet.contains("<sheetData/>"))
        sheet = sheet.replace("<sheetData/>", "<sheetData></sheetData>")
    val dataOpen = Regex("""<sheetData\b[^>]*>""").find(sheet)
        ?: throw IllegalStateException("sheet has no sheetData")
    val dataClose = sheet.indexOf("</sheetData>", dataOpen.range.last)
    check(dataClose > 0) { "sheetData malformed" }
    val inner = sheet.substring(dataOpen.range.last + 1, dataClose)
    val rowRe = Regex("""<row\b([^>]*?)(/>|>(.*?)</row>)""",
        RegexOption.DOT_MATCHES_ALL)
    fun rowWithHidden(rowNum: Int, attrs: String, rowInner: String): String {
        val hide = hidden[rowNum] ?: return "<row$attrs>$rowInner</row>"
        var clean = attrs.replace(Regex("\\s*hidden=\"[^\"]*\""), "")
        if (!Regex("""\br="""").containsMatchIn(clean))
            clean = " r=\"$rowNum\"" + clean
        if (hide) clean += " hidden=\"1\""
        return if (rowInner.isEmpty() && !hide && attrs.contains("/>"))
            "<row$clean/>" else "<row$clean>$rowInner</row>"
    }
    val seen = HashSet<Int>()
    val rebuilt = StringBuilder()
    var cursor = 0
    for (rm in rowRe.findAll(inner)) {
        val rowNum = Regex("""\br="([0-9]+)"""").find(rm.groupValues[1])
            ?.groupValues?.get(1)?.toIntOrNull() ?: continue
        for (missing in hidden.keys.filter { it < rowNum && it !in seen }
                .sorted()) {
            seen += missing
            if (hidden[missing] == true)
                rebuilt.append("<row r=\"$missing\" hidden=\"1\"/>")
        }
        rebuilt.append(inner.substring(cursor, rm.range.first))
        seen += rowNum
        rebuilt.append(rowWithHidden(rowNum, rm.groupValues[1],
            rm.groupValues[3]))
        cursor = rm.range.last + 1
    }
    rebuilt.append(inner.substring(cursor))
    for (missing in hidden.keys.filter { it !in seen }.sorted())
        if (hidden[missing] == true)
            rebuilt.append("<row r=\"$missing\" hidden=\"1\"/>")
    sheet = sheet.substring(0, dataOpen.range.last + 1) + rebuilt +
        sheet.substring(dataClose)
    putText(parts, sheetPart, sheet)
}

// ---- Word helpers ----

/** Top-level w:p spans (depth-aware, so textbox paragraphs nest). */
private fun paragraphSpans(xml: String): List<IntRange> {
    val tokenRe = Regex("""<w:p\b[^>]*/>|<w:p\b[^>]*>|</w:p>""")
    val spans = mutableListOf<IntRange>()
    var depth = 0; var start = -1
    for (m in tokenRe.findAll(xml)) {
        when {
            m.value.endsWith("/>") -> if (depth == 0) spans += m.range
            m.value == "</w:p>" -> {
                depth--
                if (depth == 0 && start >= 0) { spans += start..m.range.last; start = -1 }
                if (depth < 0) depth = 0
            }
            else -> { if (depth == 0) start = m.range.first; depth++ }
        }
    }
    return spans
}

private fun paragraphText(pXml: String): String =
    Regex("""<w:t[^>]*>([^<]*)</w:t>""").findAll(pXml)
        .joinToString("") { it.groupValues[1] }
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")
        .replace("&amp;", "&")

private fun ensureWordSettings(parts: MutableMap<String, ByteArray>) {
    if ("word/settings.xml" in parts) return
    putText(parts, "word/settings.xml",
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
        """<w:settings xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"></w:settings>""")
    ensureContentType(parts, "word/settings.xml",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml")
    ensureRel(parts, "word/_rels/document.xml.rels",
        "$REL_BASE/settings", "settings.xml")
}

/** Insert a settings element at its CT_Settings sequence position. */
private fun insertSettingsElement(parts: MutableMap<String, ByteArray>,
                                  element: String,
                                  successors: List<String>) {
    ensureWordSettings(parts)
    var settings = partText(parts, "word/settings.xml")
    val tag = element.substring(1).substringBefore(' ')
        .substringBefore('/').substringBefore('>')
    settings = settings.replace(
        Regex("""<$tag\b[^>]*(/>|>.*?</$tag>)""", RegexOption.DOT_MATCHES_ALL),
        "")
    if (Regex("""<w:settings\b[^>]*/>""").containsMatchIn(settings))
        settings = settings.replace(Regex("""<w:settings(\b[^>]*)/>""")) {
            "<w:settings" + it.groupValues[1] + "></w:settings>" }
    var insertAt = settings.indexOf("</w:settings>")
    check(insertAt >= 0) { "settings part malformed" }
    for (name in successors) {
        val idx = settings.indexOf("<w:$name")
        if (idx >= 0 && idx < insertAt) insertAt = idx
    }
    settings = settings.substring(0, insertAt) + element +
        settings.substring(insertAt)
    putText(parts, "word/settings.xml", settings)
}

private fun ensureWordStyles(parts: MutableMap<String, ByteArray>,
                             styles: List<Pair<String, String>>) {
    // styles: styleId -> style XML. Creates the styles part if absent.
    if ("word/styles.xml" !in parts) {
        putText(parts, "word/styles.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">""" +
            """<w:style w:type="paragraph" w:default="1" w:styleId="Normal">""" +
            """<w:name w:val="Normal"/></w:style></w:styles>""")
        ensureContentType(parts, "word/styles.xml",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml")
        ensureRel(parts, "word/_rels/document.xml.rels",
            "$REL_BASE/styles", "styles.xml")
    }
    var xml = partText(parts, "word/styles.xml")
    val missing = styles.filter { (id, _) ->
        !xml.contains("w:styleId=\"$id\"") }
    if (missing.isEmpty()) return
    check(xml.contains("</w:styles>")) { "styles part malformed" }
    xml = xml.replace("</w:styles>",
        missing.joinToString("") { it.second } + "</w:styles>")
    putText(parts, "word/styles.xml", xml)
}

private fun nextBookmarkId(doc: String): Int =
    (Regex("""<w:bookmarkStart\b[^>]*\bw:id="([0-9]+)"""").findAll(doc)
        .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0) + 1

// ---- TOC insert ----
// Real TOC field with cached entries built from Heading styles,
// hyperlinked to bookmarks planted at each heading. updateFields
// makes Word/LibreOffice fill page numbers on open. Re-apply
// replaces the marked TOC block and re-plants heading bookmarks.

private fun applyWordToc(parts: MutableMap<String, ByteArray>,
                         op: PackageOp.WordToc) {
    require(op.levels in 1..3) { "TOC levels must be 1 to 3" }
    var doc = partText(parts, "word/document.xml")
    // Remove the previous GryShelf TOC block, if any.
    val tocMark = doc.indexOf("w:name=\"GryShelfTOC\"")
    if (tocMark >= 0) {
        val spans = paragraphSpans(doc)
        val startSpan = spans.firstOrNull { tocMark in it }
        val endMark = doc.indexOf("w:name=\"GryShelfTOCEnd\"")
        val endSpan = if (endMark >= 0)
            spans.firstOrNull { endMark in it } else startSpan
        if (startSpan != null && endSpan != null)
            doc = doc.removeRange(startSpan.first, endSpan.last + 1)
    }
    // Strip old heading bookmarks (start + matching end by id).
    val oldBookmarks = Regex(
        """<w:bookmarkStart\b[^>]*\bw:id="([0-9]+)"[^>]*\bw:name="GryShelfTocH[0-9]+"[^>]*/>""")
        .findAll(doc).map { it.groupValues[1] }.toList()
    for (id in oldBookmarks) {
        doc = doc.replace(Regex(
            """<w:bookmarkStart\b[^>]*\bw:id="$id"[^>]*/>"""), "")
        doc = doc.replace(Regex(
            """<w:bookmarkEnd\b[^>]*\bw:id="$id"[^>]*/>"""), "")
    }
    // Style id -> heading level, via styles.xml names when present.
    val styleLevels = HashMap<String, Int>()
    parts["word/styles.xml"]?.toString(Charsets.UTF_8)?.let { stylesXml ->
        for (m in Regex("""<w:style\b[^>]*\bw:styleId="([^"]*)"[^>]*>(.*?)</w:style>""",
                RegexOption.DOT_MATCHES_ALL).findAll(stylesXml)) {
            val name = Regex("""<w:name\b[^>]*\bw:val="([^"]*)"""")
                .find(m.groupValues[2])?.groupValues?.get(1)?.lowercase()
                ?.replace(" ", "") ?: continue
            val level = Regex("""^heading([1-3])$""").matchEntire(name)
                ?.groupValues?.get(1)?.toIntOrNull() ?: continue
            styleLevels[m.groupValues[1]] = level
        }
    }
    data class Heading(val level: Int, val text: String, val span: IntRange)
    val headings = mutableListOf<Heading>()
    for (span in paragraphSpans(doc)) {
        val p = doc.substring(span)
        val styleId = Regex("""<w:pStyle\b[^>]*\bw:val="([^"]*)"""")
            .find(p)?.groupValues?.get(1) ?: continue
        val level = styleLevels[styleId]
            ?: Regex("""(?i)^heading\s?([1-3])$""").matchEntire(styleId)
                ?.groupValues?.get(1)?.toIntOrNull()
            ?: continue
        if (level > op.levels) continue
        val text = paragraphText(p).trim()
        if (text.isEmpty()) continue
        headings += Heading(level, text.take(300), span)
        if (headings.size >= 500) break
    }
    require(headings.isNotEmpty()) {
        "no Heading 1-${op.levels} paragraphs found; style your headings first" }

    // Plant a bookmark at each heading (back to front keeps spans valid).
    var bookmarkId = nextBookmarkId(doc)
    val tocStartId = bookmarkId++
    val tocEndId = bookmarkId++
    val headingIds = headings.map { bookmarkId++ }
    for (i in headings.indices.reversed()) {
        val span = headings[i].span
        val p = doc.substring(span)
        val pPrEnd = p.indexOf("</w:pPr>")
        val insertAt = if (pPrEnd >= 0) pPrEnd + "</w:pPr>".length
            else p.indexOf('>') + 1
        val marks = "<w:bookmarkStart w:id=\"${headingIds[i]}\" " +
            "w:name=\"GryShelfTocH${i + 1}\"/>" +
            "<w:bookmarkEnd w:id=\"${headingIds[i]}\"/>"
        doc = doc.substring(0, span.first + insertAt) + marks +
            doc.substring(span.first + insertAt)
    }

    ensureWordStyles(parts, listOf(
        "TOCHeading" to """<w:style w:type="paragraph" w:styleId="TOCHeading"><w:name w:val="TOC Heading"/><w:basedOn w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="480" w:after="240"/></w:pPr><w:rPr><w:b/><w:sz w:val="32"/></w:rPr></w:style>""",
        "TOC1" to """<w:style w:type="paragraph" w:styleId="TOC1"><w:name w:val="toc 1"/><w:basedOn w:val="Normal"/><w:pPr><w:tabs><w:tab w:val="right" w:leader="dot" w:pos="9350"/></w:tabs></w:pPr></w:style>""",
        "TOC2" to """<w:style w:type="paragraph" w:styleId="TOC2"><w:name w:val="toc 2"/><w:basedOn w:val="Normal"/><w:pPr><w:tabs><w:tab w:val="right" w:leader="dot" w:pos="9350"/></w:tabs><w:ind w:left="360"/></w:pPr></w:style>""",
        "TOC3" to """<w:style w:type="paragraph" w:styleId="TOC3"><w:name w:val="toc 3"/><w:basedOn w:val="Normal"/><w:pPr><w:tabs><w:tab w:val="right" w:leader="dot" w:pos="9350"/></w:tabs><w:ind w:left="720"/></w:pPr></w:style>""",
        "Hyperlink" to """<w:style w:type="character" w:styleId="Hyperlink"><w:name w:val="Hyperlink"/><w:rPr><w:color w:val="0563C1"/><w:u w:val="single"/></w:rPr></w:style>""",
    ))
    insertSettingsElement(parts, "<w:updateFields w:val=\"true\"/>",
        listOf("hdrShapeDefaults", "footnotePr", "endnotePr", "compat",
            "docVars", "rsids", "mathPr", "attachedSchema",
            "themeFontLang", "clrSchemeMapping", "captions",
            "shapeDefaults", "decimalSymbol", "listSeparator"))

    val entries = headings.mapIndexed { i, h ->
        "<w:p><w:pPr><w:pStyle w:val=\"TOC${h.level}\"/></w:pPr>" +
            "<w:hyperlink w:anchor=\"GryShelfTocH${i + 1}\" w:history=\"1\">" +
            "<w:r><w:rPr><w:rStyle w:val=\"Hyperlink\"/></w:rPr>" +
            "<w:t xml:space=\"preserve\">${xmlEscape(h.text)}</w:t></w:r>" +
            "</w:hyperlink></w:p>"
    }.joinToString("")
    val tocBlock =
        "<w:p><w:pPr><w:pStyle w:val=\"TOCHeading\"/></w:pPr>" +
            "<w:bookmarkStart w:id=\"$tocStartId\" w:name=\"GryShelfTOC\"/>" +
            "<w:r><w:t>Contents</w:t></w:r></w:p>" +
        "<w:p><w:r><w:fldChar w:fldCharType=\"begin\"/></w:r>" +
            "<w:r><w:instrText xml:space=\"preserve\"> TOC \\o \"1-${op.levels}\" \\h \\z \\u </w:instrText></w:r>" +
            "<w:r><w:fldChar w:fldCharType=\"separate\"/></w:r></w:p>" +
        entries +
        "<w:p><w:r><w:fldChar w:fldCharType=\"end\"/></w:r>" +
            "<w:bookmarkEnd w:id=\"$tocStartId\"/>" +
            "<w:bookmarkStart w:id=\"$tocEndId\" w:name=\"GryShelfTOCEnd\"/>" +
            "<w:bookmarkEnd w:id=\"$tocEndId\"/></w:p>"
    if (doc.contains("<w:body/>"))
        doc = doc.replace("<w:body/>", "<w:body></w:body>")
    val bodyOpen = Regex("""<w:body\b[^>]*>""").find(doc)
        ?: throw IllegalStateException("document has no body")
    doc = doc.substring(0, bodyOpen.range.last + 1) + tocBlock +
        doc.substring(bodyOpen.range.last + 1)
    putText(parts, "word/document.xml", doc)
}

// ---- Equation edit (Word OMML) ----
// Linear text -> OMML paragraph. Edit loads an existing equation's
// linear form (MediumPack.readEquations) and replaces that
// paragraph; a fresh equation appends before the final section
// properties, marked so re-apply replaces instead of stacking.

private fun applyWordEquation(parts: MutableMap<String, ByteArray>,
                              op: PackageOp.WordEquation) {
    val omml = equationToOmml(op.text) // throws plain reason on bad input
    var doc = partText(parts, "word/document.xml")
    if (!doc.contains("xmlns:m=")) {
        val root = Regex("""<w:document\b[^>]*>""").find(doc)
            ?: throw IllegalStateException("document root malformed")
        doc = doc.replace(root.value, root.value.dropLast(1) +
            " xmlns:m=\"http://schemas.openxmlformats.org/officeDocument/2006/math\">")
    }
    val spans = paragraphSpans(doc)
    val marked = spans.firstOrNull {
        doc.substring(it).contains("w:name=\"GryShelfEquation\"") }
    val equationParas = spans.filter {
        doc.substring(it).contains("<m:oMath") }
    val target = marked ?: equationParas.getOrNull(op.replaceIndex)
    if (target != null) {
        val p = doc.substring(target)
        val replaced = when {
            p.contains("<m:oMathPara>") -> p.replace(
                Regex("""<m:oMathPara>.*?</m:oMathPara>""",
                    RegexOption.DOT_MATCHES_ALL),
                "<m:oMathPara>$omml</m:oMathPara>")
            else -> p.replace(
                Regex("""<m:oMath\b[^>]*>.*?</m:oMath>""",
                    RegexOption.DOT_MATCHES_ALL), omml)
        }
        val withMark = if (replaced.contains("GryShelfEquation")) replaced
            else {
                val id = nextBookmarkId(doc)
                val pPrEnd = replaced.indexOf("</w:pPr>")
                val at = if (pPrEnd >= 0) pPrEnd + "</w:pPr>".length
                    else replaced.indexOf('>') + 1
                replaced.substring(0, at) +
                    "<w:bookmarkStart w:id=\"$id\" w:name=\"GryShelfEquation\"/>" +
                    "<w:bookmarkEnd w:id=\"$id\"/>" +
                    replaced.substring(at)
            }
        doc = doc.substring(0, target.first) + withMark +
            doc.substring(target.last + 1)
    } else {
        val id = nextBookmarkId(doc)
        val para = "<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr>" +
            "<w:bookmarkStart w:id=\"$id\" w:name=\"GryShelfEquation\"/>" +
            "<m:oMathPara>$omml</m:oMathPara>" +
            "<w:bookmarkEnd w:id=\"$id\"/></w:p>"
        val bodyClose = doc.lastIndexOf("</w:body>")
        check(bodyClose > 0) { "document has no body close" }
        // Final sectPr must stay last: insert before it when it is
        // the trailing body child.
        val sectStart = doc.lastIndexOf("<w:sectPr", bodyClose)
        val insertAt = if (sectStart >= 0) {
            val sectEnd = doc.indexOf("</w:sectPr>", sectStart)
            if (sectEnd >= 0 &&
                doc.substring(sectEnd + "</w:sectPr>".length, bodyClose)
                    .isBlank()) sectStart else bodyClose
        } else bodyClose
        doc = doc.substring(0, insertAt) + para + doc.substring(insertAt)
    }
    putText(parts, "word/document.xml", doc)
}

// ---- Comments ----
// Word: comments.xml + range markers on the anchor paragraph.
// Excel: legacy comments part + VML note shapes (what Excel writes).
// PowerPoint: commentAuthors + per-slide comments part.
// All dedupe on author+text(+anchor/cell/slide) so re-apply after
// every save never stacks copies.

private fun commentDate(): String =
    java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'",
        java.util.Locale.US).apply {
        timeZone = java.util.TimeZone.getTimeZone("UTC")
    }.format(java.util.Date())

private fun applyWordComment(parts: MutableMap<String, ByteArray>,
                             op: PackageOp.WordComment) {
    val text = op.text.trim().take(2000)
    require(text.isNotEmpty()) { "comment text is empty" }
    val author = op.author.trim().ifBlank { "GryShelf" }.take(50)
    var doc = partText(parts, "word/document.xml")
    var comments = parts["word/comments.xml"]?.toString(Charsets.UTF_8)
        ?: """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
           """<w:comments xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"></w:comments>"""
    // Dedupe: same author + same text already present.
    val existingId = Regex(
        """<w:comment\b[^>]*\bw:id="([0-9]+)"[^>]*\bw:author="${Regex.escape(xmlEscape(author))}"[^>]*>(.*?)</w:comment>""",
        RegexOption.DOT_MATCHES_ALL).findAll(comments).firstOrNull { m ->
        paragraphText(m.groupValues[2]).trim() == text
    }?.groupValues?.get(1)?.toIntOrNull()
    val commentId = existingId ?: ((Regex(
        """<w:comment\b[^>]*\bw:id="([0-9]+)"""").findAll(comments)
        .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: -1) + 1)
    if (existingId == null) {
        val paras = text.split("\n").joinToString("") { line ->
            "<w:p><w:r><w:t xml:space=\"preserve\">" +
                xmlEscape(line) + "</w:t></w:r></w:p>"
        }
        check(comments.contains("</w:comments>")) { "comments part malformed" }
        comments = comments.replace("</w:comments>",
            "<w:comment w:id=\"$commentId\" w:author=\"${xmlEscape(author)}\" " +
                "w:date=\"${commentDate()}\" w:initials=\"G\">$paras</w:comment>" +
                "</w:comments>")
        putText(parts, "word/comments.xml", comments)
        ensureContentType(parts, "word/comments.xml",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.comments+xml")
        ensureRel(parts, "word/_rels/document.xml.rels",
            "$REL_BASE/comments", "comments.xml")
    }
    // Anchor: paragraph containing the anchor text, else last
    // non-empty paragraph. Skip if already anchored.
    if (doc.contains("<w:commentRangeStart w:id=\"$commentId\"")) return
    val spans = paragraphSpans(doc)
    val anchor = op.anchorText.trim()
    val target = (if (anchor.isNotEmpty()) spans.firstOrNull {
            paragraphText(doc.substring(it))
                .contains(anchor, ignoreCase = true) } else null)
        ?: spans.lastOrNull { paragraphText(doc.substring(it)).isNotBlank() }
        ?: throw IllegalStateException("document has no paragraph to anchor to")
    val p = doc.substring(target)
    val pPrEnd = p.indexOf("</w:pPr>")
    val startAt = if (pPrEnd >= 0) pPrEnd + "</w:pPr>".length
        else p.indexOf('>') + 1
    val anchored = p.substring(0, startAt) +
        "<w:commentRangeStart w:id=\"$commentId\"/>" +
        p.substring(startAt, p.length - "</w:p>".length) +
        "<w:commentRangeEnd w:id=\"$commentId\"/>" +
        "<w:r><w:commentReference w:id=\"$commentId\"/></w:r></w:p>"
    doc = doc.substring(0, target.first) + anchored +
        doc.substring(target.last + 1)
    putText(parts, "word/document.xml", doc)
}

// ---- Chart edit ----
// Title + first-series name + first-series values. Values are
// written to the cells the series actually references (workbook
// sheet for XLSX, embedded workbook for PPTX/DOCX) and the chart
// cache is updated to match, so the edit survives a refresh.

private fun parseChartRef(ref: String): Triple<String, CellPos, CellPos>? {
    // Sheet1!$B$2:$B$5 | 'My Sheet'!$B$2:$E$2 | Sheet1!$C$1
    val bang = ref.lastIndexOf('!')
    if (bang < 0) return null
    var sheet = ref.substring(0, bang).trim()
    if (sheet.startsWith("'") && sheet.endsWith("'"))
        sheet = sheet.drop(1).dropLast(1).replace("''", "'")
    sheet = sheet.substringAfterLast(']')
    val range = parseRangeRef(ref.substring(bang + 1)) ?: return null
    return Triple(sheet, range.first, range.second)
}

private fun applyChartEdit(parts: MutableMap<String, ByteArray>,
                           op: PackageOp.ChartEdit) {
    require(Regex("""^(xl|ppt|word)/charts/chart[0-9]+\.xml$""")
        .matches(op.chartPart)) { "not a chart part: ${op.chartPart}" }
    var chart = partText(parts, op.chartPart)
    if (!chart.contains("xmlns:a=")) {
        val root = Regex("""<c:chartSpace\b[^>]*>""").find(chart)
            ?: throw IllegalStateException("chart part malformed")
        chart = chart.replace(root.value, root.value.dropLast(1) +
            " xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">")
    }
    val values = op.valuesCsv.split(",").map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { it.toDoubleOrNull()?.takeIf { v -> v.isFinite() }
            ?: throw IllegalArgumentException("chart values must be numbers") }
    require(values.size <= 500) { "chart series over 500 values" }

    // Title: replace with a literal rich-text title.
    val title = op.title.trim().take(200)
    if (title.isNotEmpty()) {
        val titleXml = "<c:title><c:tx><c:rich><a:bodyPr/><a:lstStyle/>" +
            "<a:p><a:pPr><a:defRPr/></a:pPr><a:r><a:rPr lang=\"en-US\"/>" +
            "<a:t>${xmlEscape(title)}</a:t></a:r></a:p></c:rich></c:tx>" +
            "<c:layout/><c:overlay val=\"0\"/></c:title>"
        val existing = Regex("""<c:title>.*?</c:title>""",
            RegexOption.DOT_MATCHES_ALL).find(chart)
        chart = if (existing != null) chart.replace(existing.value, titleXml)
            else {
                check(chart.contains("<c:chart>")) { "chart has no c:chart" }
                chart.replaceFirst("<c:chart>", "<c:chart>$titleXml")
            }
        chart = chart.replace(
            Regex("""<c:autoTitleDeleted\b[^>]*val="1"[^>]*/>"""),
            "<c:autoTitleDeleted val=\"0\"/>")
    }

    val serMatch = Regex("""<c:ser>.*?</c:ser>""", RegexOption.DOT_MATCHES_ALL)
        .find(chart)
    if (serMatch != null && (op.seriesName.isNotBlank() || values.isNotEmpty())) {
        var ser = serMatch.value
        // Series name: update cache, keep the reference, write the
        // referenced cell too when it resolves.
        val name = op.seriesName.trim().take(200)
        var nameRef: String? = null
        if (name.isNotEmpty()) {
            val tx = Regex("""<c:tx>.*?</c:tx>""", RegexOption.DOT_MATCHES_ALL)
                .find(ser)
            nameRef = tx?.value?.let {
                Regex("""<c:f>([^<]*)</c:f>""").find(it)?.groupValues?.get(1)
                    ?.replace("&amp;", "&") }
            val txXml = if (nameRef != null)
                "<c:tx><c:strRef><c:f>${xmlEscape(nameRef)}</c:f>" +
                    "<c:strCache><c:ptCount val=\"1\"/>" +
                    "<c:pt idx=\"0\"><c:v>${xmlEscape(name)}</c:v></c:pt>" +
                    "</c:strCache></c:strRef></c:tx>"
                else "<c:tx><c:v>${xmlEscape(name)}</c:v></c:tx>"
            ser = if (tx != null) ser.replace(tx.value, txXml)
                else {
                    val idxTag = Regex("""<c:idx\b[^>]*/>""").find(ser)
                    if (idxTag != null)
                        ser.substring(0, idxTag.range.last + 1) + txXml +
                            ser.substring(idxTag.range.last + 1)
                    else ser
                }
        }
        // Values: update the numeric cache in place.
        var valueRef: String? = null
        if (values.isNotEmpty()) {
            val valBlock = Regex("""<c:val>.*?</c:val>""",
                RegexOption.DOT_MATCHES_ALL).find(ser)
                ?: throw IllegalStateException("chart series has no values")
            valueRef = Regex("""<c:f>([^<]*)</c:f>""").find(valBlock.value)
                ?.groupValues?.get(1)?.replace("&amp;", "&")
            val cache = "<c:numCache><c:formatCode>General</c:formatCode>" +
                "<c:ptCount val=\"${values.size}\"/>" +
                values.mapIndexed { i, v ->
                    "<c:pt idx=\"$i\"><c:v>${trimNumber(v)}</c:v></c:pt>"
                }.joinToString("") + "</c:numCache>"
            val newVal = if (valueRef != null)
                "<c:val><c:numRef><c:f>${xmlEscape(valueRef)}</c:f>$cache</c:numRef></c:val>"
                else "<c:val><c:numLit>$cache</c:numLit></c:val>"
            ser = ser.replace(valBlock.value, newVal)
        }
        chart = chart.replace(serMatch.value, ser)
        putText(parts, op.chartPart, chart)

        // Write referenced source cells so a refresh keeps the edit.
        val cellWrites = LinkedHashMap<String, CellWrite>()
        var targetSheet: String? = null
        if (name.isNotEmpty() && nameRef != null)
            parseChartRef(nameRef)?.let { (sheet, a, _) ->
                targetSheet = sheet
                cellWrites[a.ref] = CellWrite(text = name) }
        if (values.isNotEmpty() && valueRef != null) {
            val parsed = parseChartRef(valueRef)
                ?: throw IllegalStateException(
                    "cannot resolve chart data reference $valueRef")
            val (sheet, a, b) = parsed
            val cellsInRef = (b.col - a.col + 1) * (b.row - a.row + 1)
            require(cellsInRef == values.size) {
                "chart reads $cellsInRef cells but ${values.size} values given" }
            targetSheet = sheet
            var i = 0
            for (row in a.row..b.row) for (col in a.col..b.col)
                cellWrites[CellPos(col, row).ref] =
                    CellWrite(value = values[i++])
        }
        if (cellWrites.isNotEmpty() && targetSheet != null) {
            if (op.chartPart.startsWith("xl/")) {
                writeSheetCells(parts,
                    sheetPartByName(parts, targetSheet!!), cellWrites)
            } else {
                // Embedded workbook (PPTX/DOCX chart data).
                val relsPart = relsPartFor(op.chartPart)
                val rels = parts[relsPart]?.toString(Charsets.UTF_8)
                    ?: throw IllegalStateException(
                        "chart has no embedded data workbook")
                val embedRel = Regex("""<Relationship\b[^>]*>""")
                    .findAll(rels).map { it.value }.firstOrNull {
                        it.contains("/package\"") ||
                            it.contains("embeddings/") }
                    ?: throw IllegalStateException(
                        "chart has no embedded data workbook")
                val target = Regex("""\bTarget="([^"]*)"""").find(embedRel)
                    ?.groupValues?.get(1)
                    ?: throw IllegalStateException("embedded workbook target missing")
                val embedPart = resolveTarget(op.chartPart, target)
                val embedBytes = parts[embedPart]
                    ?: throw IllegalStateException("embedded workbook missing")
                val inner = LinkedHashMap<String, ByteArray>()
                java.util.zip.ZipInputStream(embedBytes.inputStream()).use { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        if (!e.isDirectory) inner[e.name] = zip.readBytes()
                        e = zip.nextEntry
                    }
                }
                val innerWb = inner["xl/workbook.xml"]
                    ?.toString(Charsets.UTF_8)
                val innerRels = inner["xl/_rels/workbook.xml.rels"]
                    ?.toString(Charsets.UTF_8)
                val innerSheetPart = if (innerWb != null && innerRels != null)
                    sheetPartsFromWorkbook(innerWb, innerRels)[targetSheet]
                        ?: sheetPartsFromWorkbook(innerWb, innerRels)
                            .values.firstOrNull()
                    else inner.keys.firstOrNull {
                        it.startsWith("xl/worksheets/") && it.endsWith(".xml") }
                val sheetPart = innerSheetPart
                    ?: throw IllegalStateException("embedded workbook has no sheet")
                writeSheetCells(inner, sheetPart, cellWrites)
                val bos = java.io.ByteArrayOutputStream()
                java.util.zip.ZipOutputStream(bos).use { zip ->
                    for ((n, bytes) in inner) {
                        zip.putNextEntry(java.util.zip.ZipEntry(n))
                        zip.write(bytes); zip.closeEntry()
                    }
                }
                parts[embedPart] = bos.toByteArray()
            }
        }
    } else {
        putText(parts, op.chartPart, chart)
    }
}

// ---- Shape handles (PPTX transform) ----
// The dialog's drag handles / steppers produce an absolute EMU
// transform; the op sets a:off/a:ext (and rotation) on the shape
// with the matching cNvPr id. Absolute values make re-apply a no-op.

private fun applyShapeTransform(parts: MutableMap<String, ByteArray>,
                                op: PackageOp.SlideShapeTransform) {
    require(op.cx > 0 && op.cy > 0) { "shape size must be positive" }
    val slidePart = slidePartByIndex(parts, op.slideIndex)
    var slide = partText(parts, slidePart)
    val blockRe = Regex("""<p:(sp|cxnSp|pic)>(.*?)</p:\1>""",
        RegexOption.DOT_MATCHES_ALL)
    val block = blockRe.findAll(slide).firstOrNull { m ->
        Regex("""<p:cNvPr\b[^>]*\bid="${op.shapeId}" """)
            .containsMatchIn(m.value) ||
            Regex("""<p:cNvPr\b[^>]*\bid="${op.shapeId}"""")
                .containsMatchIn(m.value)
    } ?: throw IllegalStateException(
        "shape ${op.shapeId} not found on slide ${op.slideIndex + 1}; save and reopen the tools")
    var shape = block.value
    val rot = if (op.rotDeg % 360 == 0) ""
        else " rot=\"${(op.rotDeg % 360) * 60000}\""
    val xfrm = "<a:xfrm$rot><a:off x=\"${op.x}\" y=\"${op.y}\"/>" +
        "<a:ext cx=\"${op.cx}\" cy=\"${op.cy}\"/></a:xfrm>"
    val existingXfrm = Regex("""<a:xfrm\b[^>]*(/>|>.*?</a:xfrm>)""",
        RegexOption.DOT_MATCHES_ALL).find(shape)
    shape = when {
        existingXfrm != null -> shape.replace(existingXfrm.value, xfrm)
        shape.contains("<p:spPr>") ->
            shape.replaceFirst("<p:spPr>", "<p:spPr>$xfrm")
        shape.contains("<p:spPr/>") ->
            shape.replaceFirst("<p:spPr/>", "<p:spPr>$xfrm</p:spPr>")
        else -> throw IllegalStateException("shape has no properties to move")
    }
    slide = slide.substring(0, block.range.first) + shape +
        slide.substring(block.range.last + 1)
    putText(parts, slidePart, slide)
}

// ---- Excel comment (legacy notes) ----

private fun applySheetComment(parts: MutableMap<String, ByteArray>,
                              op: PackageOp.SheetComment) {
    val text = op.text.trim().take(2000)
    require(text.isNotEmpty()) { "comment text is empty" }
    val author = op.author.trim().ifBlank { "GryShelf" }.take(50)
    val pos = parseCellRef(op.cell)
        ?: throw IllegalArgumentException("invalid cell: ${op.cell}")
    val sheetPart = sheetPartByName(parts, op.sheetName)
    val sheetRels = relsPartFor(sheetPart)
    // Existing comments/VML parts for this sheet, else allocate.
    val existingCommentsRel = parts[sheetRels]?.toString(Charsets.UTF_8)
        ?.let { rels ->
            Regex("""<Relationship\b[^>]*>""").findAll(rels)
                .map { it.value }.firstOrNull {
                    it.contains("Type=\"$REL_BASE/comments\"") } }
    val commentsPart = existingCommentsRel?.let {
        Regex("""\bTarget="([^"]*)"""").find(it)?.groupValues?.get(1)
            ?.let { t -> resolveTarget(sheetPart, t) } }
        ?: "xl/comments" + nextPartNumber(parts, "xl/comments", ".xml") + ".xml"
    val existingVmlRel = parts[sheetRels]?.toString(Charsets.UTF_8)
        ?.let { rels ->
            Regex("""<Relationship\b[^>]*>""").findAll(rels)
                .map { it.value }.firstOrNull {
                    it.contains("Type=\"$REL_BASE/vmlDrawing\"") } }
    val vmlPart = existingVmlRel?.let {
        Regex("""\bTarget="([^"]*)"""").find(it)?.groupValues?.get(1)
            ?.let { t -> resolveTarget(sheetPart, t) } }
        ?: "xl/drawings/vmlDrawing" +
            nextPartNumber(parts, "xl/drawings/vmlDrawing", ".vml") + ".vml"

    var comments = parts[commentsPart]?.toString(Charsets.UTF_8)
        ?: """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
           """<comments xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
           """<authors></authors><commentList></commentList></comments>"""
    val already = Regex(
        """<comment\b[^>]*\bref="${pos.ref}"[^>]*>(.*?)</comment>""",
        RegexOption.DOT_MATCHES_ALL).findAll(comments).any { m ->
        Regex("""<t[^>]*>([^<]*)</t>""").findAll(m.groupValues[1])
            .joinToString("") { it.groupValues[1] }
            .replace("&amp;", "&").trim() == text
    }
    if (!already) {
        // Author index.
        val authors = Regex("""<author>([^<]*)</author>""")
            .findAll(comments).map { it.groupValues[1] }.toList()
        var authorId = authors.indexOf(xmlEscape(author))
        if (authorId < 0) {
            authorId = authors.size
            comments = if (comments.contains("</authors>"))
                comments.replace("</authors>",
                    "<author>${xmlEscape(author)}</author></authors>")
                else comments.replace("<authors/>",
                    "<authors><author>${xmlEscape(author)}</author></authors>")
        }
        val commentXml = "<comment ref=\"${pos.ref}\" authorId=\"$authorId\">" +
            "<text><r><rPr><sz val=\"9\"/><rFont val=\"Calibri\"/></rPr>" +
            "<t xml:space=\"preserve\">${xmlEscape(text)}</t></r></text></comment>"
        comments = when {
            comments.contains("</commentList>") ->
                comments.replace("</commentList>", "$commentXml</commentList>")
            comments.contains("<commentList/>") ->
                comments.replace("<commentList/>",
                    "<commentList>$commentXml</commentList>")
            else -> throw IllegalStateException("comments part malformed")
        }
        putText(parts, commentsPart, comments)
    }
    ensureContentType(parts, commentsPart,
        "application/vnd.openxmlformats-officedocument.spreadsheetml.comments+xml")
    if (!partText(parts, "[Content_Types].xml")
            .contains("Extension=\"vml\"")) {
        var ct = partText(parts, "[Content_Types].xml")
        ct = ct.replace("</Types>",
            "<Default Extension=\"vml\" ContentType=" +
                "\"application/vnd.openxmlformats-officedocument.vmlDrawing\"/></Types>")
        putText(parts, "[Content_Types].xml", ct)
    }
    ensureRel(parts, sheetRels, "$REL_BASE/comments",
        "../" + commentsPart.removePrefix("xl/"))
    val vmlRid = ensureRel(parts, sheetRels, "$REL_BASE/vmlDrawing",
        "../drawings/" + vmlPart.substringAfterLast('/'))

    // VML note shape for this cell (skip if one already anchors here).
    var vml = parts[vmlPart]?.toString(Charsets.UTF_8)
        ?: """<xml xmlns:v="urn:schemas-microsoft-com:vml" """ +
           """xmlns:o="urn:schemas-microsoft-com:office:office" """ +
           """xmlns:x="urn:schemas-microsoft-com:office:excel">""" +
           """<o:shapelayout v:ext="edit"><o:idmap v:ext="edit" data="1"/></o:shapelayout>""" +
           """<v:shapetype id="_x0000_t202" coordsize="21600,21600" o:spt="202" """ +
           """path="m,l,21600r21600,l21600,xe"><v:stroke joinstyle="miter"/>""" +
           """<v:path gradientshapeok="t" o:connecttype="rect"/></v:shapetype></xml>"""
    val col0 = pos.col - 1; val row0 = pos.row - 1
    val anchored = vml.contains("<x:Row>$row0</x:Row>") &&
        Regex("""<x:Column>$col0</x:Column>""").containsMatchIn(vml) &&
        Regex("""<v:shape\b[^>]*>.*?<x:Row>$row0</x:Row>.*?<x:Column>$col0</x:Column>""",
            RegexOption.DOT_MATCHES_ALL).containsMatchIn(vml)
    if (!anchored) {
        val shapeNum = 1025 + Regex("""<v:shape\b""").findAll(vml).count()
        val shape = """<v:shape id="_x0000_s$shapeNum" type="#_x0000_t202" """ +
            """style="position:absolute;margin-left:${59.25 + col0 * 48}pt;""" +
            """margin-top:${row0 * 12.75}pt;width:108pt;height:59.25pt;""" +
            """z-index:${shapeNum - 1024};visibility:hidden" """ +
            """fillcolor="#ffffe1" o:insetmode="auto">""" +
            """<v:fill color2="#ffffe1"/><v:shadow color="black" obscured="t"/>""" +
            """<v:path o:connecttype="none"/>""" +
            """<v:textbox style="mso-direction-alt:auto">""" +
            """<div style="text-align:left"></div></v:textbox>""" +
            """<x:ClientData ObjectType="Note"><x:MoveWithCells/>""" +
            """<x:SizeWithCells/>""" +
            """<x:Anchor>$col0, 15, $row0, 2, ${col0 + 2}, 15, ${row0 + 4}, 16</x:Anchor>""" +
            """<x:AutoFill>False</x:AutoFill><x:Row>$row0</x:Row>""" +
            """<x:Column>$col0</x:Column></x:ClientData></v:shape>"""
        check(vml.contains("</xml>")) { "vml part malformed" }
        vml = vml.replace("</xml>", "$shape</xml>")
        putText(parts, vmlPart, vml)
    } else if (vmlPart !in parts) {
        putText(parts, vmlPart, vml)
    }

    // legacyDrawing element in the sheet (schema order after drawing).
    var sheet = partText(parts, sheetPart)
    if (!sheet.contains("<legacyDrawing")) {
        val anchors = listOf("<legacyDrawingHF", "<picture", "<oleObjects",
            "<controls", "<webPublishItems", "<tableParts", "<extLst",
            "</worksheet>")
        val anchor = anchors.firstOrNull { sheet.contains(it) }
            ?: "</worksheet>"
        // r namespace must be declared for r:id.
        if (!sheet.contains("xmlns:r=")) {
            val root = Regex("""<worksheet\b[^>]*>""").find(sheet)
                ?: throw IllegalStateException("worksheet root malformed")
            sheet = sheet.replace(root.value, root.value.dropLast(1) +
                " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">")
        }
        sheet = sheet.replaceFirst(anchor,
            "<legacyDrawing r:id=\"$vmlRid\"/>" + anchor)
        putText(parts, sheetPart, sheet)
    }
}

// ---- PowerPoint comment ----

private fun applySlideComment(parts: MutableMap<String, ByteArray>,
                              op: PackageOp.SlideComment) {
    val text = op.text.trim().take(2000)
    require(text.isNotEmpty()) { "comment text is empty" }
    val author = op.author.trim().ifBlank { "GryShelf" }.take(50)
    val slidePart = slidePartByIndex(parts, op.slideIndex)
    val slideRels = relsPartFor(slidePart)
    val ns = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""

    // Comment authors part (presentation-level).
    var authors = parts["ppt/commentAuthors.xml"]?.toString(Charsets.UTF_8)
        ?: """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
           """<p:cmAuthorLst $ns></p:cmAuthorLst>"""
    val authorMatch = Regex(
        """<p:cmAuthor\b[^>]*\bid="([0-9]+)"[^>]*\bname="${Regex.escape(xmlEscape(author))}"[^>]*/>""")
        .find(authors)
    val authorId = authorMatch?.groupValues?.get(1)?.toIntOrNull()
        ?: ((Regex("""<p:cmAuthor\b[^>]*\bid="([0-9]+)"""").findAll(authors)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: -1) + 1)
    if (authorMatch == null) {
        check(authors.contains("</p:cmAuthorLst>")) {
            "comment authors part malformed" }
        authors = authors.replace("</p:cmAuthorLst>",
            "<p:cmAuthor id=\"$authorId\" name=\"${xmlEscape(author)}\" " +
                "initials=\"G\" lastIdx=\"0\" clrIdx=\"0\"/></p:cmAuthorLst>")
    }
    // Per-slide comments part.
    val existingRel = parts[slideRels]?.toString(Charsets.UTF_8)?.let { rels ->
        Regex("""<Relationship\b[^>]*>""").findAll(rels)
            .map { it.value }.firstOrNull {
                it.contains("Type=\"$REL_BASE/comments\"") } }
    val commentsPart = existingRel?.let {
        Regex("""\bTarget="([^"]*)"""").find(it)?.groupValues?.get(1)
            ?.let { t -> resolveTarget(slidePart, t) } }
        ?: "ppt/comments/comment" +
            nextPartNumber(parts, "ppt/comments/comment", ".xml") + ".xml"
    var comments = parts[commentsPart]?.toString(Charsets.UTF_8)
        ?: """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
           """<p:cmLst $ns></p:cmLst>"""
    val already = Regex("""<p:cm\b[^>]*>(.*?)</p:cm>""",
        RegexOption.DOT_MATCHES_ALL).findAll(comments).any { m ->
        Regex("""<p:text>([^<]*)</p:text>""").find(m.groupValues[1])
            ?.groupValues?.get(1)?.replace("&amp;", "&")?.trim() == text
    }
    if (!already) {
        val idx = (Regex("""<p:cm\b[^>]*\bidx="([0-9]+)"""")
            .findAll(comments)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0) + 1
        check(comments.contains("</p:cmLst>")) { "comments part malformed" }
        comments = comments.replace("</p:cmLst>",
            "<p:cm authorId=\"$authorId\" dt=\"${commentDate()}\" idx=\"$idx\">" +
                "<p:pos x=\"914400\" y=\"914400\"/>" +
                "<p:text>${xmlEscape(text)}</p:text></p:cm></p:cmLst>")
        putText(parts, commentsPart, comments)
        // Bump author lastIdx.
        authors = authors.replace(
            Regex("""(<p:cmAuthor\b[^>]*\bid="$authorId"[^>]*\blastIdx=")[0-9]+(")""")) {
            it.groupValues[1] + idx + it.groupValues[2] }
    }
    putText(parts, "ppt/commentAuthors.xml", authors)
    ensureContentType(parts, "ppt/commentAuthors.xml",
        "application/vnd.openxmlformats-officedocument.presentationml.commentAuthors+xml")
    ensureContentType(parts, commentsPart,
        "application/vnd.openxmlformats-officedocument.presentationml.comments+xml")
    ensureRel(parts, "ppt/_rels/presentation.xml.rels",
        "$REL_BASE/commentAuthors", "commentAuthors.xml")
    ensureRel(parts, slideRels, "$REL_BASE/comments",
        "../comments/" + commentsPart.substringAfterLast('/'))
}
