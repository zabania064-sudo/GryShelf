package com.grimm.gryshelf

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Medium pack (v0.9.3) pure logic: UNO argument builders, Calc function
// catalog/autocomplete, named-range parsing, and blank-document package
// generators. No Android dependencies so this file is JVM-testable
// (see fixtures/medium_pack_test.kt). UNO command names were verified
// against the shipped engine registry (writer/calc/impress.xcd in the
// OpenPane runtime assets); argument shapes follow the documented
// LOK/Collabora dispatch forms. Device verification still owed.

fun unoJsonEscape(s: String): String = s
    .replace("\\", "\\\\").replace("\"", "\\\"")
    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")

private fun unoProp(name: String, type: String, value: String) =
    "\"$name\":{\"type\":\"$type\",\"value\":$value}"

/** .uno:ExecuteSearch args. command: 0 find next, 2 replace, 3 replace all. */
fun searchArgs(find: String, replace: String, command: Int, matchCase: Boolean, wholeWords: Boolean): String =
    "{" + listOf(
        unoProp("SearchItem.SearchString", "string", "\"${unoJsonEscape(find)}\""),
        unoProp("SearchItem.ReplaceString", "string", "\"${unoJsonEscape(replace)}\""),
        unoProp("SearchItem.Command", "long", command.toString()),
        unoProp("SearchItem.SearchCaseSensitive", "boolean", matchCase.toString()),
        unoProp("SearchItem.SearchWords", "boolean", wholeWords.toString()),
    ).joinToString(",") + "}"

/** .uno:InsertTable args (Writer + Impress). */
fun insertTableArgs(columns: Int, rows: Int): String =
    "{" + listOf(
        unoProp("Columns", "long", columns.coerceIn(1, 20).toString()),
        unoProp("Rows", "long", rows.coerceIn(1, 50).toString()),
    ).joinToString(",") + "}"

/** .uno:InsertGraphic args; fileUri must be a file:// URI the engine can read. */
fun insertGraphicArgs(fileUri: String): String =
    "{" + unoProp("FileName", "string", "\"${unoJsonEscape(fileUri)}\"") + "}"

/**
 * .uno:PageDialog args. Dimensions are 1/100 mm longs, the unit the
 * Writer page dialog dispatch uses. Paper presets in mm (w x h).
 */
fun pageSetupArgs(paperWidthMm: Int, paperHeightMm: Int, marginMm: Int): String {
    val m = marginMm.coerceIn(5, 50) * 100
    return "{" + listOf(
        unoProp("PageWidth", "long", (paperWidthMm * 100).toString()),
        unoProp("PageHeight", "long", (paperHeightMm * 100).toString()),
        unoProp("PageLeftMargin", "long", m.toString()),
        unoProp("PageRightMargin", "long", m.toString()),
        unoProp("PageTopMargin", "long", m.toString()),
        unoProp("PageBottomMargin", "long", m.toString()),
    ).joinToString(",") + "}"
}

val PAPER_PRESETS = listOf(
    Triple("A4", 210, 297),
    Triple("Letter", 216, 279),
    Triple("Legal", 216, 356),
    Triple("A5", 148, 210),
)

// ---- Calc function autocomplete ----
data class CalcFunction(val name: String, val syntax: String, val hint: String)

val CALC_FUNCTIONS = listOf(
    CalcFunction("SUM", "SUM(range)", "Add numbers"),
    CalcFunction("AVERAGE", "AVERAGE(range)", "Mean of numbers"),
    CalcFunction("COUNT", "COUNT(range)", "Count numbers"),
    CalcFunction("COUNTA", "COUNTA(range)", "Count non-empty cells"),
    CalcFunction("COUNTIF", "COUNTIF(range; criteria)", "Count matching cells"),
    CalcFunction("COUNTIFS", "COUNTIFS(range; criteria; ...)", "Count matching several rules"),
    CalcFunction("SUMIF", "SUMIF(range; criteria; sum_range)", "Add matching cells"),
    CalcFunction("SUMIFS", "SUMIFS(sum_range; range; criteria; ...)", "Add cells matching several rules"),
    CalcFunction("MIN", "MIN(range)", "Smallest value"),
    CalcFunction("MAX", "MAX(range)", "Largest value"),
    CalcFunction("IF", "IF(test; then; else)", "Choose by condition"),
    CalcFunction("IFS", "IFS(test; value; ...)", "Several conditions"),
    CalcFunction("AND", "AND(test; ...)", "All true"),
    CalcFunction("OR", "OR(test; ...)", "Any true"),
    CalcFunction("NOT", "NOT(test)", "Invert true/false"),
    CalcFunction("IFERROR", "IFERROR(value; fallback)", "Fallback on error"),
    CalcFunction("VLOOKUP", "VLOOKUP(value; range; column; 0)", "Look up in a table"),
    CalcFunction("HLOOKUP", "HLOOKUP(value; range; row; 0)", "Look up across a row"),
    CalcFunction("INDEX", "INDEX(range; row; column)", "Value at position"),
    CalcFunction("MATCH", "MATCH(value; range; 0)", "Position of a value"),
    CalcFunction("ROUND", "ROUND(number; places)", "Round to places"),
    CalcFunction("ROUNDUP", "ROUNDUP(number; places)", "Round away from zero"),
    CalcFunction("ROUNDDOWN", "ROUNDDOWN(number; places)", "Round toward zero"),
    CalcFunction("ABS", "ABS(number)", "Absolute value"),
    CalcFunction("SQRT", "SQRT(number)", "Square root"),
    CalcFunction("POWER", "POWER(base; exponent)", "Raise to a power"),
    CalcFunction("MOD", "MOD(number; divisor)", "Remainder"),
    CalcFunction("INT", "INT(number)", "Round down to integer"),
    CalcFunction("TODAY", "TODAY()", "Current date"),
    CalcFunction("NOW", "NOW()", "Current date and time"),
    CalcFunction("DATE", "DATE(year; month; day)", "Build a date"),
    CalcFunction("YEAR", "YEAR(date)", "Year of a date"),
    CalcFunction("MONTH", "MONTH(date)", "Month of a date"),
    CalcFunction("DAY", "DAY(date)", "Day of a date"),
    CalcFunction("TEXT", "TEXT(value; format)", "Format as text"),
    CalcFunction("CONCAT", "CONCAT(text; ...)", "Join text"),
    CalcFunction("LEFT", "LEFT(text; count)", "First characters"),
    CalcFunction("RIGHT", "RIGHT(text; count)", "Last characters"),
    CalcFunction("MID", "MID(text; start; count)", "Middle characters"),
    CalcFunction("LEN", "LEN(text)", "Character count"),
    CalcFunction("TRIM", "TRIM(text)", "Remove extra spaces"),
    CalcFunction("UPPER", "UPPER(text)", "All caps"),
    CalcFunction("LOWER", "LOWER(text)", "All small"),
    CalcFunction("PROPER", "PROPER(text)", "Title case"),
    CalcFunction("SUBSTITUTE", "SUBSTITUTE(text; old; new)", "Replace text"),
    CalcFunction("MEDIAN", "MEDIAN(range)", "Middle value"),
    CalcFunction("STDEV", "STDEV(range)", "Standard deviation (sample)"),
    CalcFunction("RANK", "RANK(value; range)", "Rank in a list"),
    CalcFunction("LARGE", "LARGE(range; k)", "k-th largest"),
    CalcFunction("SMALL", "SMALL(range; k)", "k-th smallest"),
)

/** Function-name token immediately before [caret], or null outside a formula. */
fun formulaTokenAt(draft: String, caret: Int): Pair<Int, String>? {
    if (!draft.startsWith("=")) return null
    val end = caret.coerceIn(0, draft.length)
    var start = end
    while (start > 0 && (draft[start - 1].isLetterOrDigit() || draft[start - 1] == '_' || draft[start - 1] == '.')) start--
    if (start == end) return null
    val token = draft.substring(start, end)
    if (!token.first().isLetter()) return null
    // A token right after a cell-reference-like pattern (e.g. A1) is not a
    // function name being typed; require the char before it to be an
    // operator, bracket, separator, or the leading =.
    if (start > 1 && draft[start - 1] !in "=+-*/^(;,:<> ") return null
    return start to token
}

fun functionSuggestions(draft: String, caret: Int, limit: Int = 6): List<CalcFunction> {
    val (_, token) = formulaTokenAt(draft, caret) ?: return emptyList()
    val up = token.uppercase()
    return CALC_FUNCTIONS.filter { it.name.startsWith(up) && it.name != up }.take(limit)
}

/** Replace the token at [caret] with NAME( and return text to new caret. */
fun insertFunction(draft: String, caret: Int, name: String): Pair<String, Int> {
    val (start, _) = formulaTokenAt(draft, caret) ?: return draft to caret
    val end = caret.coerceIn(0, draft.length)
    val inserted = "$name("
    return (draft.substring(0, start) + inserted + draft.substring(end)) to (start + inserted.length)
}

// ---- Named ranges (read from the workbook package) ----
data class NamedRange(val name: String, val refersTo: String)

private fun xmlUnescape(s: String): String = s
    .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
    .replace("&apos;", "'").replace("&amp;", "&")

/** Parse <definedNames> out of xl/workbook.xml text. Pure for testing. */
fun parseDefinedNames(workbookXml: String): List<NamedRange> {
    val out = mutableListOf<NamedRange>()
    val re = Regex("""<definedName\b([^>]*)>([^<]*)</definedName>""")
    val nameRe = Regex("""\bname="([^"]*)"""")
    for (m in re.findAll(workbookXml)) {
        val name = nameRe.find(m.groupValues[1])?.groupValues?.get(1) ?: continue
        // Skip print areas/titles and other _xlnm built-ins.
        if (name.startsWith("_xlnm")) continue
        out += NamedRange(xmlUnescape(name), xmlUnescape(m.groupValues[2].trim()))
        if (out.size >= 200) break
    }
    return out
}

fun readNamedRanges(xlsx: File): List<NamedRange> = try {
    java.util.zip.ZipFile(xlsx).use { zip ->
        val entry = zip.getEntry("xl/workbook.xml") ?: return emptyList()
        val xml = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
        parseDefinedNames(xml)
    }
} catch (t: Throwable) { emptyList() }

// ---- Blank document generators (create new) ----
private fun zipBytes(files: List<Pair<String, String>>): ByteArray {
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

private const val XML_DECL = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""

fun blankDocx(): ByteArray = zipBytes(listOf(
    "[Content_Types].xml" to XML_DECL + """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>""",
    "_rels/.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""",
    "word/_rels/document.xml.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""",
    "word/document.xml" to XML_DECL + """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:pPr><w:rPr><w:color w:val="000000"/><w:sz w:val="22"/></w:rPr></w:pPr><w:r><w:rPr><w:color w:val="000000"/><w:sz w:val="22"/></w:rPr><w:t xml:space="preserve"></w:t></w:r></w:p><w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="720" w:footer="720"/></w:sectPr></w:body></w:document>""",
    "word/styles.xml" to XML_DECL + """<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/><w:color w:val="000000"/><w:sz w:val="22"/></w:rPr></w:rPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="480" w:after="0"/></w:pPr><w:rPr><w:b/><w:sz w:val="32"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="360" w:after="0"/></w:pPr><w:rPr><w:b/><w:sz w:val="26"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:basedOn w:val="Normal"/><w:rPr><w:b/><w:sz w:val="24"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:rPr><w:sz w:val="56"/></w:rPr></w:style></w:styles>""",
))

fun blankXlsx(): ByteArray = zipBytes(listOf(
    "[Content_Types].xml" to XML_DECL + """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""",
    "_rels/.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
    "xl/workbook.xml" to XML_DECL + """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets></workbook>""",
    "xl/_rels/workbook.xml.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""",
    "xl/worksheets/sheet1.xml" to XML_DECL + """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetViews><sheetView workbookViewId="0"/></sheetViews><sheetFormatPr defaultRowHeight="15"/><sheetData/></worksheet>""",
    "xl/styles.xml" to XML_DECL + """<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs></styleSheet>""",
))

fun blankPptx(): ByteArray {
    val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    val r = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    val p = "http://schemas.openxmlformats.org/presentationml/2006/main"
    fun placeholder(id: Int, name: String, type: String, idx: String, x: Long, y: Long, cx: Long, cy: Long, text: String, sz: Int) =
        """<p:sp><p:nvSpPr><p:cNvPr id="$id" name="$name"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph type="$type"$idx/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm></p:spPr><p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="en-US" sz="$sz"/><a:t>$text</a:t></a:r></a:p></p:txBody></p:sp>"""
    val title = placeholder(2, "Title 1", "title", "", 457200, 274638, 8229600, 1143000, "Title", 4400)
    val body = placeholder(3, "Content Placeholder 2", "body", """ idx="1"""", 457200, 1600200, 8229600, 4525963, "Tap to edit", 2400)
    val layoutTitle = placeholder(2, "Title 1", "title", "", 457200, 274638, 8229600, 1143000, "", 4400)
    val layoutBody = placeholder(3, "Content Placeholder 2", "body", """ idx="1"""", 457200, 1600200, 8229600, 4525963, "", 2400)
    val theme = XML_DECL + """<a:theme xmlns:a="$a" name="GryShelf"><a:themeElements><a:clrScheme name="GryShelf"><a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1><a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="1F497D"/></a:dk2><a:lt2><a:srgbClr val="EEECE1"/></a:lt2><a:accent1><a:srgbClr val="4F81BD"/></a:accent1><a:accent2><a:srgbClr val="C0504D"/></a:accent2><a:accent3><a:srgbClr val="9BBB59"/></a:accent3><a:accent4><a:srgbClr val="8064A2"/></a:accent4><a:accent5><a:srgbClr val="4BACC6"/></a:accent5><a:accent6><a:srgbClr val="F79646"/></a:accent6><a:hlink><a:srgbClr val="0000FF"/></a:hlink><a:folHlink><a:srgbClr val="800080"/></a:folHlink></a:clrScheme><a:fontScheme name="GryShelf"><a:majorFont><a:latin typeface="Calibri Light"/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/></a:minorFont></a:fontScheme><a:fmtScheme name="GryShelf"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
    return zipBytes(listOf(
        "[Content_Types].xml" to XML_DECL + """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/><Override PartName="/ppt/slides/slide1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/><Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/><Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/><Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/></Types>""",
        "_rels/.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/officeDocument" Target="ppt/presentation.xml"/></Relationships>""",
        "ppt/presentation.xml" to XML_DECL + """<p:presentation xmlns:a="$a" xmlns:r="$r" xmlns:p="$p"><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst><p:sldId id="256" r:id="rId2"/></p:sldIdLst><p:sldSz cx="9144000" cy="6858000" type="screen4x3"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""",
        "ppt/_rels/presentation.xml.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/slideMaster" Target="slideMasters/slideMaster1.xml"/><Relationship Id="rId2" Type="$r/slide" Target="slides/slide1.xml"/><Relationship Id="rId3" Type="$r/theme" Target="theme/theme1.xml"/></Relationships>""",
        "ppt/slides/slide1.xml" to XML_DECL + """<p:sld xmlns:a="$a" xmlns:r="$r" xmlns:p="$p"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>$title$body</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>""",
        "ppt/slides/_rels/slide1.xml.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>""",
        "ppt/slideLayouts/slideLayout1.xml" to XML_DECL + """<p:sldLayout xmlns:a="$a" xmlns:r="$r" xmlns:p="$p" type="titleAndContent" preserve="1"><p:cSld name="Title and Content"><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>$layoutTitle$layoutBody</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>""",
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>""",
        "ppt/slideMasters/slideMaster1.xml" to XML_DECL + """<p:sldMaster xmlns:a="$a" xmlns:r="$r" xmlns:p="$p"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle/><p:bodyStyle/><p:otherStyle/></p:txStyles></p:sldMaster>""",
        "ppt/slideMasters/_rels/slideMaster1.xml.rels" to XML_DECL + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$r/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="$r/theme" Target="../theme/theme1.xml"/></Relationships>""",
        "ppt/theme/theme1.xml" to theme,
    ))
}

/** Minimal one-page PDF with a title line, hand-built (no library needed). */
fun blankPdf(title: String): ByteArray {
    val safe = title.replace("\\", "").replace("(", "").replace(")", "")
        .filter { it.code in 32..126 }.ifBlank { "Untitled" }
    val content = "BT /F1 24 Tf 72 720 Td ($safe) Tj ET"
    val objs = listOf(
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
        "<< /Length ${content.length} >>\nstream\n$content\nendstream",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    )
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

fun blankDocumentBytes(type: String, title: String): ByteArray = when (type) {
    "DOCX" -> blankDocx()
    "XLSX" -> blankXlsx()
    "PPTX" -> blankPptx()
    else -> blankPdf(title)
}
