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
}

/** Apply every queued op in order; first failure stops and throws,
 *  file keeps the ops applied before it (each op is atomic). */
fun applyPackageOps(file: File, ops: List<PackageOp>) {
    for (op in ops) applyPackageOp(file, op)
}
