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

// ---- Hard pack (v0.10.4): pivot / goal seek / TOC / slicer /
// equation / chart / shape handles / comments. Pure logic here:
// sheet cell parsing, a formula evaluator + goal-seek solver,
// linear-equation -> OMML, chart/shape/table readers for dialogs.
// Package mutation lives in PackageOps.kt; every op there is a
// deferred session op (applied after save, idempotent, no reload).

fun colIndex(letters: String): Int =
    letters.uppercase().fold(0) { a, ch -> a * 26 + (ch - 'A' + 1) }

fun colLetters(index: Int): String {
    var n = index; val sb = StringBuilder()
    while (n > 0) { val r = (n - 1) % 26; sb.append('A' + r); n = (n - 1) / 26 }
    return sb.reverse().toString()
}

data class CellPos(val col: Int, val row: Int) {
    val ref: String get() = colLetters(col) + row
}

fun parseCellRef(ref: String): CellPos? {
    val m = Regex("""^\$?([A-Za-z]{1,3})\$?([0-9]{1,7})$""")
        .matchEntire(ref.trim()) ?: return null
    val row = m.groupValues[2].toIntOrNull() ?: return null
    val col = colIndex(m.groupValues[1])
    if (row < 1 || row > 1_048_576 || col > 16_384) return null
    return CellPos(col, row)
}

/** "b9:a1" -> (A1, B9) min/max corners; null if invalid. */
fun parseRangeRef(range: String): Pair<CellPos, CellPos>? {
    val pieces = range.trim().split(":")
    if (pieces.size !in 1..2) return null
    val a = parseCellRef(pieces[0]) ?: return null
    val b = if (pieces.size == 2) parseCellRef(pieces[1]) ?: return null else a
    return CellPos(minOf(a.col, b.col), minOf(a.row, b.row)) to
        CellPos(maxOf(a.col, b.col), maxOf(a.row, b.row))
}

data class SheetCell(val ref: String, val value: Double?,
                     val text: String?, val formula: String?) {
    val display: String get() = text ?: value?.let { trimNumber(it) } ?: ""
}

fun trimNumber(v: Double): String {
    if (!v.isFinite()) return v.toString()
    if (v == v.toLong().toDouble() && kotlin.math.abs(v) < 1e15)
        return v.toLong().toString()
    return java.math.BigDecimal(v.toString()).stripTrailingZeros()
        .toPlainString()
}

fun parseSharedStrings(xml: String?): List<String> {
    if (xml == null) return emptyList()
    return Regex("""<si>(.*?)</si>""", RegexOption.DOT_MATCHES_ALL)
        .findAll(xml).map { si ->
            Regex("""<t[^>]*>([^<]*)</t>""").findAll(si.groupValues[1])
                .joinToString("") { xmlUnescape(it.groupValues[1]) }
        }.toList()
}

/** Parse worksheet cells: numeric, shared/inline/str text, formulas. */
fun parseSheetCells(sheetXml: String, shared: List<String>): Map<String, SheetCell> {
    val out = LinkedHashMap<String, SheetCell>()
    val cellRe = Regex("""<c\b([^>]*?)(/>|>(.*?)</c>)""", RegexOption.DOT_MATCHES_ALL)
    for (m in cellRe.findAll(sheetXml)) {
        val attrs = m.groupValues[1]
        val ref = Regex("""\br="([^"]*)"""").find(attrs)?.groupValues?.get(1)
            ?.uppercase()?.replace("$", "") ?: continue
        val type = Regex("""\bt="([^"]*)"""").find(attrs)?.groupValues?.get(1)
        val inner = m.groupValues[3]
        val formula = Regex("""<f\b[^>]*>([^<]*)</f>""").find(inner)
            ?.groupValues?.get(1)?.let { xmlUnescape(it) }
        val v = Regex("""<v>([^<]*)</v>""").find(inner)?.groupValues?.get(1)
        var value: Double? = null; var text: String? = null
        when (type) {
            "s" -> text = v?.toIntOrNull()?.let { shared.getOrNull(it) }
            "inlineStr" -> text = Regex("""<t[^>]*>([^<]*)</t>""")
                .findAll(inner).joinToString("") { xmlUnescape(it.groupValues[1]) }
            "str", "e" -> text = v?.let { xmlUnescape(it) }
            "b" -> { text = if (v == "1") "TRUE" else "FALSE"
                     value = if (v == "1") 1.0 else 0.0 }
            else -> value = v?.toDoubleOrNull()
        }
        out[ref] = SheetCell(ref, value, text, formula)
    }
    return out
}

/** Sheet name -> part path from workbook.xml + its rels. */
fun sheetPartsFromWorkbook(workbookXml: String, relsXml: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (m in Regex("""<sheet\b[^>]*>""").findAll(workbookXml)) {
        val tag = m.value
        val name = Regex("""\bname="([^"]*)"""").find(tag)?.groupValues?.get(1)
            ?.let { xmlUnescape(it) } ?: continue
        val rid = Regex("""\br:id="([^"]*)"""").find(tag)?.groupValues?.get(1)
            ?: continue
        val rel = Regex("""<Relationship\b[^>]*\bId="${Regex.escape(rid)}"[^>]*>""")
            .find(relsXml)?.value ?: continue
        val target = Regex("""\bTarget="([^"]*)"""").find(rel)
            ?.groupValues?.get(1) ?: continue
        out[name] = if (target.startsWith("/")) target.trimStart('/')
            else "xl/" + target.removePrefix("./")
    }
    return out
}

private fun zipPartText(file: File, part: String): String? = try {
    java.util.zip.ZipFile(file).use { zip ->
        zip.getEntry(part)?.let {
            zip.getInputStream(it).use { s -> s.readBytes().toString(Charsets.UTF_8) } }
    }
} catch (t: Throwable) { null }

/** Cells of one sheet read from a saved workbook file (dialog data). */
fun readSheetCells(file: File, sheetName: String): Map<String, SheetCell> {
    val wb = zipPartText(file, "xl/workbook.xml") ?: return emptyMap()
    val rels = zipPartText(file, "xl/_rels/workbook.xml.rels") ?: return emptyMap()
    val part = sheetPartsFromWorkbook(wb, rels)[sheetName] ?: return emptyMap()
    val sheet = zipPartText(file, part) ?: return emptyMap()
    return parseSheetCells(sheet,
        parseSharedStrings(zipPartText(file, "xl/sharedStrings.xml")))
}

/** Header labels of a table range (first row), from the saved file. */
fun readTableHeaders(file: File, sheetName: String, range: String): List<String> {
    val (a, b) = parseRangeRef(range) ?: return emptyList()
    val cells = readSheetCells(file, sheetName)
    return (a.col..b.col).map { cells[CellPos(it, a.row).ref]?.display ?: "" }
        .filter { it.isNotBlank() }
}

/** Distinct values under a header in a table range (slicer chips). */
fun distinctColumnValues(file: File, sheetName: String, range: String,
                         header: String, limit: Int = 24): List<String> {
    val (a, b) = parseRangeRef(range) ?: return emptyList()
    val cells = readSheetCells(file, sheetName)
    val col = (a.col..b.col).firstOrNull {
        cells[CellPos(it, a.row).ref]?.display
            ?.equals(header.trim(), ignoreCase = true) == true
    } ?: return emptyList()
    val seen = LinkedHashSet<String>()
    for (row in (a.row + 1)..b.row) {
        val v = cells[CellPos(col, row).ref]?.display?.trim().orEmpty()
        if (v.isNotEmpty()) seen += v
        if (seen.size >= limit) break
    }
    return seen.toList()
}

// ---- Formula evaluator (goal seek) ----
// Subset with honest failures: arithmetic, comparisons, cell/range
// refs (sheet-qualified), SUM/AVERAGE/MIN/MAX/COUNT/COUNTA/PRODUCT,
// SUMIF/COUNTIF, IF/IFERROR (lazy), AND/OR/NOT, ABS/SQRT/POWER/
// ROUND family, INT/MOD, EXP/LN/LOG/LOG10, trig, PI/TRUE/FALSE.
// Anything else throws FormulaException naming the unsupported part;
// goal seek never guesses a value it cannot compute.

class FormulaException(message: String) : Exception(message)

private sealed class FNode {
    data class Num(val v: Double) : FNode()
    data class Str(val v: String) : FNode()
    data class Ref(val sheet: String?, val ref: String) : FNode()
    data class Range(val sheet: String?, val from: CellPos, val to: CellPos) : FNode()
    data class Unary(val op: String, val a: FNode) : FNode()
    data class Binary(val op: String, val a: FNode, val b: FNode) : FNode()
    data class Call(val name: String, val args: List<FNode>) : FNode()
}

private class FormulaParser(private val s: String) {
    private var pos = 0
    fun parse(): FNode {
        val n = comparison(); skipWs()
        if (pos < s.length) throw FormulaException(
            "unsupported formula near '${s.substring(pos).take(12)}'")
        return n
    }
    private fun skipWs() { while (pos < s.length && s[pos] == ' ') pos++ }
    private fun peek(): Char? { skipWs(); return s.getOrNull(pos) }
    private fun eat(c: Char): Boolean =
        if (peek() == c) { pos++; true } else false
    private fun comparison(): FNode {
        var left = additive()
        while (true) {
            skipWs()
            val op = listOf("<>", "<=", ">=", "=", "<", ">")
                .firstOrNull { s.startsWith(it, pos) } ?: return left
            pos += op.length
            left = FNode.Binary(op, left, additive())
        }
    }
    private fun additive(): FNode {
        var left = multiplicative()
        while (true) {
            left = when {
                eat('+') -> FNode.Binary("+", left, multiplicative())
                eat('-') -> FNode.Binary("-", left, multiplicative())
                else -> return left
            }
        }
    }
    private fun multiplicative(): FNode {
        var left = power()
        while (true) {
            left = when {
                eat('*') -> FNode.Binary("*", left, power())
                eat('/') -> FNode.Binary("/", left, power())
                else -> return left
            }
        }
    }
    private fun power(): FNode {
        val base = unary()
        return if (eat('^')) FNode.Binary("^", base, power()) else base
    }
    private fun unary(): FNode = when {
        eat('-') -> FNode.Unary("-", unary())
        eat('+') -> unary()
        else -> postfix()
    }
    private fun postfix(): FNode {
        var n = primary()
        while (eat('%')) n = FNode.Unary("%", n)
        return n
    }
    private fun primary(): FNode {
        skipWs()
        if (pos >= s.length) throw FormulaException("formula ends early")
        val c = s[pos]
        if (c == '(') {
            pos++; val n = comparison()
            if (!eat(')')) throw FormulaException("missing ) in formula")
            return n
        }
        if (c == '"') {
            pos++; val sb = StringBuilder()
            while (pos < s.length) {
                if (s[pos] == '"') {
                    if (s.getOrNull(pos + 1) == '"') { sb.append('"'); pos += 2 }
                    else { pos++; return FNode.Str(sb.toString()) }
                } else sb.append(s[pos++])
            }
            throw FormulaException("unterminated string in formula")
        }
        if (c.isDigit() || (c == '.' && s.getOrNull(pos + 1)?.isDigit() == true)) {
            val m = Regex("""[0-9]*\.?[0-9]+([eE][+-]?[0-9]+)?""")
                .find(s, pos)?.takeIf { it.range.first == pos }
                ?: throw FormulaException("bad number in formula")
            pos = m.range.last + 1
            return FNode.Num(m.value.toDouble())
        }
        // Quoted sheet name: 'My Sheet'!A1
        var sheet: String? = null
        if (c == '\'') {
            val end = s.indexOf('\'', pos + 1)
            if (end < 0 || s.getOrNull(end + 1) != '!')
                throw FormulaException("unsupported quoted name in formula")
            sheet = s.substring(pos + 1, end).replace("''", "'")
            pos = end + 2
        }
        val ident = Regex("""\$?[A-Za-z_][A-Za-z0-9_.$]*""").find(s, pos)
            ?.takeIf { it.range.first == pos }
            ?: throw FormulaException("unsupported formula near '${s.substring(pos).take(12)}'")
        var word = ident.value; pos = ident.range.last + 1
        // Unquoted sheet prefix: Sheet1!A1 (word may itself look like a ref)
        if (sheet == null && peek() == '!') {
            sheet = word.replace("$", ""); pos++
            val refIdent = Regex("""\$?[A-Za-z]{1,3}\$?[0-9]+""").find(s, pos)
                ?.takeIf { it.range.first == pos }
                ?: throw FormulaException("bad cell reference after !")
            word = refIdent.value; pos = refIdent.range.last + 1
        }
        if (sheet == null && peek() == '(') {
            pos++
            val args = mutableListOf<FNode>()
            if (!eat(')')) {
                while (true) {
                    args += comparison()
                    if (eat(';') || eat(',')) continue
                    if (eat(')')) break
                    throw FormulaException("bad arguments for $word")
                }
            }
            return FNode.Call(word.uppercase().replace("$", ""), args)
        }
        val cell = parseCellRef(word)
            ?: throw FormulaException("unsupported name '$word' in formula")
        if (eat(':')) {
            skipWs()
            // Range end may repeat the sheet prefix; accept and ignore it.
            val sheet2 = Regex("""('[^']+'|[A-Za-z0-9_.]+)!""").find(s, pos)
                ?.takeIf { it.range.first == pos }
            if (sheet2 != null) pos = sheet2.range.last + 1
            val endIdent = Regex("""\$?[A-Za-z]{1,3}\$?[0-9]+""").find(s, pos)
                ?.takeIf { it.range.first == pos }
                ?: throw FormulaException("bad range end in formula")
            pos = endIdent.range.last + 1
            val endCell = parseCellRef(endIdent.value)
                ?: throw FormulaException("bad range end in formula")
            return FNode.Range(sheet,
                CellPos(minOf(cell.col, endCell.col), minOf(cell.row, endCell.row)),
                CellPos(maxOf(cell.col, endCell.col), maxOf(cell.row, endCell.row)))
        }
        return FNode.Ref(sheet, cell.ref)
    }
}

private class FormulaEval(
    private val sheets: Map<String, Map<String, SheetCell>>,
    private val overrides: Map<Pair<String, String>, Double>,
) {
    private val memo = HashMap<Pair<String, String>, Double>()
    private val visiting = HashSet<Pair<String, String>>()

    fun cellValue(sheet: String, ref: String): Double {
        val key = sheet to ref
        overrides[key]?.let { return it }
        memo[key]?.let { return it }
        val cell = sheets[sheet]?.get(ref) ?: return 0.0
        val v = when {
            cell.formula != null -> {
                if (!visiting.add(key))
                    throw FormulaException("circular reference at $ref")
                try { eval(FormulaParser(cell.formula).parse(), sheet) }
                finally { visiting.remove(key) }
            }
            cell.value != null -> cell.value
            cell.text.isNullOrBlank() -> 0.0
            else -> cell.text.trim().toDoubleOrNull()
                ?: throw FormulaException("cell $ref holds text, not a number")
        }
        memo[key] = v
        return v
    }

    private fun rangeCells(node: FNode.Range, sheet: String): List<Pair<String, SheetCell?>> {
        val sh = node.sheet ?: sheet
        val count = (node.to.col - node.from.col + 1).toLong() *
            (node.to.row - node.from.row + 1)
        if (count > 200_000) throw FormulaException("range too large to evaluate")
        val out = ArrayList<Pair<String, SheetCell?>>(count.toInt())
        for (row in node.from.row..node.to.row)
            for (col in node.from.col..node.to.col) {
                val ref = CellPos(col, row).ref
                out += ref to sheets[sh]?.get(ref)
            }
        return out
    }

    private fun rangeNumbers(node: FNode, sheet: String): List<Double> =
        when (node) {
            is FNode.Range -> rangeCells(node, sheet).mapNotNull { (ref, cell) ->
                val sh = node.sheet ?: sheet
                when {
                    overrides.containsKey(sh to ref) -> overrides[sh to ref]
                    cell == null -> null
                    cell.formula != null || cell.value != null ->
                        cellValue(sh, ref)
                    else -> cell.text?.trim()?.toDoubleOrNull()
                }
            }
            else -> listOf(eval(node, sheet))
        }

    fun eval(node: FNode, sheet: String): Double = when (node) {
        is FNode.Num -> node.v
        is FNode.Str -> node.v.trim().toDoubleOrNull()
            ?: throw FormulaException("text '${node.v.take(20)}' is not a number")
        is FNode.Ref -> cellValue(node.sheet ?: sheet, node.ref)
        is FNode.Range -> throw FormulaException("range used as a single value")
        is FNode.Unary -> when (node.op) {
            "-" -> -eval(node.a, sheet)
            "%" -> eval(node.a, sheet) / 100.0
            else -> throw FormulaException("unsupported operator ${node.op}")
        }
        is FNode.Binary -> {
            val a = eval(node.a, sheet); val b = eval(node.b, sheet)
            when (node.op) {
                "+" -> a + b; "-" -> a - b; "*" -> a * b
                "/" -> if (b == 0.0) throw FormulaException("division by zero")
                       else a / b
                "^" -> Math.pow(a, b)
                "=" -> if (a == b) 1.0 else 0.0
                "<>" -> if (a != b) 1.0 else 0.0
                "<" -> if (a < b) 1.0 else 0.0
                ">" -> if (a > b) 1.0 else 0.0
                "<=" -> if (a <= b) 1.0 else 0.0
                ">=" -> if (a >= b) 1.0 else 0.0
                else -> throw FormulaException("unsupported operator ${node.op}")
            }
        }
        is FNode.Call -> call(node, sheet)
    }

    private fun criteriaMatch(value: Double, criteria: FNode, sheet: String): Boolean {
        if (criteria is FNode.Str) {
            val t = criteria.v.trim()
            val m = Regex("""^(>=|<=|<>|>|<|=)?\s*(.+)$""").matchEntire(t)
            val num = m?.groupValues?.get(2)?.toDoubleOrNull()
            if (m != null && num != null) return when (m.groupValues[1]) {
                ">" -> value > num; "<" -> value < num
                ">=" -> value >= num; "<=" -> value <= num
                "<>" -> value != num; else -> value == num
            }
            throw FormulaException("unsupported criteria '$t'")
        }
        return value == eval(criteria, sheet)
    }

    private fun call(node: FNode.Call, sheet: String): Double {
        val args = node.args
        fun arg(i: Int): Double = eval(args.getOrNull(i)
            ?: throw FormulaException("${node.name} needs more arguments"), sheet)
        fun nums(i: Int): List<Double> = rangeNumbers(args.getOrNull(i)
            ?: throw FormulaException("${node.name} needs a range"), sheet)
        return when (node.name) {
            "SUM" -> args.flatMap { rangeNumbers(it, sheet) }.sum()
            "PRODUCT" -> args.flatMap { rangeNumbers(it, sheet) }
                .fold(1.0) { a, b -> a * b }
            "AVERAGE" -> nums(0).let {
                if (it.isEmpty()) throw FormulaException("AVERAGE of no numbers")
                it.average() }
            "MIN" -> nums(0).minOrNull() ?: 0.0
            "MAX" -> nums(0).maxOrNull() ?: 0.0
            "COUNT" -> nums(0).size.toDouble()
            "COUNTA" -> (args[0] as? FNode.Range)?.let { r ->
                rangeCells(r, sheet).count { (ref, cell) ->
                    overrides.containsKey((r.sheet ?: sheet) to ref) ||
                        (cell != null && (cell.value != null ||
                            !cell.text.isNullOrBlank() || cell.formula != null))
                }.toDouble()
            } ?: 1.0
            "SUMIF", "COUNTIF" -> {
                val range = args.getOrNull(0) as? FNode.Range
                    ?: throw FormulaException("${node.name} needs a range first")
                val criteria = args.getOrNull(1)
                    ?: throw FormulaException("${node.name} needs criteria")
                val sumRange = args.getOrNull(2) as? FNode.Range
                val cells = rangeCells(range, sheet)
                var total = 0.0
                cells.forEachIndexed { i, (ref, _) ->
                    val v = cellValue(range.sheet ?: sheet, ref)
                    if (criteriaMatch(v, criteria, sheet)) {
                        total += if (node.name == "COUNTIF") 1.0
                        else if (sumRange != null) {
                            val w = sumRange.to.col - sumRange.from.col + 1
                            val target = CellPos(
                                sumRange.from.col + i % w,
                                sumRange.from.row + i / w)
                            cellValue(sumRange.sheet ?: sheet, target.ref)
                        } else v
                    }
                }
                total
            }
            "IF" -> if (arg(0) != 0.0) arg(1)
                    else if (args.size > 2) arg(2) else 0.0
            "IFERROR" -> try { arg(0) } catch (e: FormulaException) { arg(1) }
            "AND" -> if (args.all { eval(it, sheet) != 0.0 }) 1.0 else 0.0
            "OR" -> if (args.any { eval(it, sheet) != 0.0 }) 1.0 else 0.0
            "NOT" -> if (arg(0) == 0.0) 1.0 else 0.0
            "ABS" -> kotlin.math.abs(arg(0))
            "SQRT" -> if (arg(0) < 0) throw FormulaException("SQRT of negative")
                      else kotlin.math.sqrt(arg(0))
            "POWER" -> Math.pow(arg(0), arg(1))
            "ROUND" -> {
                val p = Math.pow(10.0, if (args.size > 1) arg(1) else 0.0)
                Math.round(arg(0) * p) / p }
            "ROUNDUP" -> {
                val p = Math.pow(10.0, if (args.size > 1) arg(1) else 0.0)
                kotlin.math.ceil(kotlin.math.abs(arg(0)) * p) / p *
                    if (arg(0) < 0) -1 else 1 }
            "ROUNDDOWN" -> {
                val p = Math.pow(10.0, if (args.size > 1) arg(1) else 0.0)
                kotlin.math.floor(kotlin.math.abs(arg(0)) * p) / p *
                    if (arg(0) < 0) -1 else 1 }
            "INT" -> kotlin.math.floor(arg(0))
            "MOD" -> if (arg(1) == 0.0) throw FormulaException("MOD by zero")
                     else arg(0) - arg(1) * kotlin.math.floor(arg(0) / arg(1))
            "EXP" -> Math.exp(arg(0))
            "LN" -> if (arg(0) <= 0) throw FormulaException("LN of non-positive")
                    else Math.log(arg(0))
            "LOG" -> Math.log10(arg(0)) /
                Math.log10(if (args.size > 1) arg(1) else 10.0)
            "LOG10" -> Math.log10(arg(0))
            "SIN" -> Math.sin(arg(0)); "COS" -> Math.cos(arg(0))
            "TAN" -> Math.tan(arg(0))
            "PI" -> Math.PI
            "TRUE" -> 1.0; "FALSE" -> 0.0
            else -> throw FormulaException(
                "goal seek cannot evaluate ${node.name}() yet")
        }
    }
}

/** Evaluate a formula cell with one input cell overridden. */
fun evaluateWithInput(sheets: Map<String, Map<String, SheetCell>>,
                      sheet: String, formulaRef: String,
                      inputRef: String, inputValue: Double): Double =
    FormulaEval(sheets, mapOf((sheet to inputRef) to inputValue))
        .cellValue(sheet, formulaRef)

/**
 * Solve formulaCell == target by varying inputCell (secant, then
 * bracket+bisection). Throws FormulaException with a plain reason
 * when there is no solution or the formula is unsupported.
 */
fun solveGoalSeek(sheets: Map<String, Map<String, SheetCell>>,
                  sheet: String, formulaRef: String,
                  inputRef: String, target: Double): Double {
    val formulaCell = sheets[sheet]?.get(formulaRef)
        ?: throw FormulaException("$formulaRef is empty; pick a formula cell")
    if (formulaCell.formula == null)
        throw FormulaException("$formulaRef has no formula; goal seek needs one")
    if (!target.isFinite()) throw FormulaException("target must be a number")
    fun f(x: Double): Double =
        evaluateWithInput(sheets, sheet, formulaRef, inputRef, x) - target
    val x0 = sheets[sheet]?.get(inputRef)?.value ?: 0.0
    val tol = 1e-9 * maxOf(1.0, kotlin.math.abs(target))
    val f0 = f(x0)
    if (kotlin.math.abs(f0) <= tol) return x0
    // Dependence probe: a formula that ignores the input has no solve.
    val probe = x0 + maxOf(1.0, kotlin.math.abs(x0) * 0.1)
    if (f(probe) == f0)
        throw FormulaException(
            "$formulaRef does not change when $inputRef changes")
    // Secant from x0 and probe.
    var xa = x0; var fa = f0; var xb = probe; var fb = f(probe)
    repeat(100) {
        if (kotlin.math.abs(fb) <= tol) return xb
        val denom = fb - fa
        if (denom == 0.0 || !denom.isFinite()) return@repeat
        val xc = xb - fb * (xb - xa) / denom
        if (!xc.isFinite() || kotlin.math.abs(xc) > 1e15) return@repeat
        xa = xb; fa = fb; xb = xc
        fb = try { f(xb) } catch (e: FormulaException) { return@repeat }
    }
    if (kotlin.math.abs(fb) <= tol * 100) return xb
    // Bracket scan + bisection fallback.
    var prevX = x0; var prevF = f0
    val steps = listOf(1.0, -1.0, 2.0, -2.0, 5.0, -5.0, 10.0, -10.0,
        100.0, -100.0, 1000.0, -1000.0, 1e4, -1e4, 1e5, -1e5, 1e6, -1e6)
    for (step in steps) {
        val x = x0 + step * maxOf(1.0, kotlin.math.abs(x0))
        val fx = try { f(x) } catch (e: FormulaException) { continue }
        if (kotlin.math.abs(fx) <= tol) return x
        if ((fx < 0) != (prevF < 0)) {
            var lo = prevX; var hi = x; var flo = prevF
            repeat(200) {
                val mid = (lo + hi) / 2
                val fm = f(mid)
                if (kotlin.math.abs(fm) <= tol) return mid
                if ((fm < 0) == (flo < 0)) { lo = mid; flo = fm } else hi = mid
            }
            return (lo + hi) / 2
        }
        prevX = x; prevF = fx
    }
    throw FormulaException(
        "no value of $inputRef makes $formulaRef reach ${trimNumber(target)}")
}

// ---- Equation: linear text -> OMML (Word m:oMath) ----
// Grammar: + - = < > <= >= !=, implicit multiplication, a/b
// fractions, x^2 / x_1 / x_1^2 scripts, sqrt(x), frac(a,b),
// ( ) [ ] delimiters, { } grouping, Greek names (alpha, pi, ...),
// sum/prod/int/inf symbols, sin/cos/log/... upright functions.

private val GREEK = mapOf(
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
    "epsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ",
    "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
    "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ",
    "phi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
    "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
    "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Phi" to "Φ",
    "Psi" to "Ψ", "Omega" to "Ω",
    "inf" to "∞", "sum" to "∑", "prod" to "∏", "int" to "∫",
    "partial" to "∂", "nabla" to "∇", "approx" to "≈",
    "times" to "×", "cdot" to "·", "pm" to "±", "leq" to "≤",
    "geq" to "≥", "neq" to "≠", "to" to "→", "in" to "∈",
)
private val EQ_FUNCTIONS = setOf("sin", "cos", "tan", "log", "ln",
    "exp", "lim", "min", "max", "det", "gcd")

private fun ommlRun(text: String, upright: Boolean = false): String {
    val esc = text.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;")
    val rPr = if (upright) "<m:rPr><m:sty m:val=\"p\"/></m:rPr>" else ""
    val space = if (text.startsWith(" ") || text.endsWith(" "))
        " xml:space=\"preserve\"" else ""
    // Word writes Cambria Math run fonts on every math run.
    return "<m:r>$rPr<w:rPr><w:rFonts w:ascii=\"Cambria Math\" " +
        "w:hAnsi=\"Cambria Math\"/></w:rPr><m:t$space>$esc</m:t></m:r>"
}

private class EquationParser(private val s: String) {
    private var pos = 0
    fun parse(): String {
        val out = expr()
        skipWs()
        if (pos < s.length) throw IllegalArgumentException(
            "equation: unexpected '${s.substring(pos).take(10)}'")
        if (out.isBlank()) throw IllegalArgumentException("equation is empty")
        return out
    }
    private fun skipWs() { while (pos < s.length && s[pos] == ' ') pos++ }
    private fun peek(): Char? { skipWs(); return s.getOrNull(pos) }
    private fun eat(c: Char): Boolean =
        if (peek() == c) { pos++; true } else false

    private fun expr(): String {
        var left = term()
        while (true) {
            skipWs()
            val op = listOf("<=", ">=", "!=", "->", "+", "-", "=", "<", ">")
                .firstOrNull { s.startsWith(it, pos) } ?: return left
            pos += op.length
            val symbol = when (op) {
                "<=" -> "≤"; ">=" -> "≥"; "!=" -> "≠"; "->" -> "→"
                else -> op
            }
            left += ommlRun(" $symbol ") + term()
        }
    }
    private fun term(): String {
        var left = factor()
        while (true) {
            when {
                eat('*') -> left += ommlRun("·") + factor()
                eat('/') -> {
                    val den = factor()
                    left = "<m:f><m:num>$left</m:num><m:den>$den</m:den></m:f>"
                }
                peek()?.let { it.isLetterOrDigit() || it == '(' || it == '[' } == true ->
                    left += factor() // implicit multiplication
                else -> return left
            }
        }
    }
    private fun scriptArg(): String {
        if (eat('{')) {
            val inner = expr()
            if (!eat('}')) throw IllegalArgumentException("equation: missing }")
            return inner
        }
        return primary()
    }
    private fun factor(): String {
        var base = primary()
        var sup: String? = null; var sub: String? = null
        while (true) {
            when {
                eat('^') -> sup = scriptArg()
                eat('_') -> sub = scriptArg()
                else -> break
            }
        }
        base = when {
            sup != null && sub != null ->
                "<m:sSubSup><m:e>$base</m:e><m:sub>$sub</m:sub>" +
                    "<m:sup>$sup</m:sup></m:sSubSup>"
            sup != null -> "<m:sSup><m:e>$base</m:e><m:sup>$sup</m:sup></m:sSup>"
            sub != null -> "<m:sSub><m:e>$base</m:e><m:sub>$sub</m:sub></m:sSub>"
            else -> base
        }
        return base
    }
    private fun delimited(open: Char, close: Char): String {
        pos++ // consume open (peek already skipped ws)
        val inner = expr()
        if (!eat(close)) throw IllegalArgumentException(
            "equation: missing $close")
        return "<m:d><m:dPr><m:begChr m:val=\"$open\"/>" +
            "<m:endChr m:val=\"$close\"/></m:dPr><m:e>$inner</m:e></m:d>"
    }
    private fun primary(): String {
        skipWs()
        if (pos >= s.length)
            throw IllegalArgumentException("equation ends early")
        val c = s[pos]
        if (c == '(') return delimited('(', ')')
        if (c == '[') return delimited('[', ']')
        if (c == '{') {
            pos++; val inner = expr()
            if (!eat('}')) throw IllegalArgumentException("equation: missing }")
            return inner
        }
        if (c == '-') { pos++; return ommlRun("-") + primary() }
        if (c == '+') { pos++; return primary() }
        if (c.isDigit() || (c == '.' && s.getOrNull(pos + 1)?.isDigit() == true)) {
            val m = Regex("""[0-9]*\.?[0-9]+""").find(s, pos)!!
            pos = m.range.last + 1
            return ommlRun(m.value)
        }
        if (c.isLetter()) {
            val m = Regex("""[A-Za-z]+""").find(s, pos)!!
            val word = m.value; pos = m.range.last + 1
            if ((word == "sqrt" || word == "frac") && peek() == '(') {
                pos++
                val first = expr()
                return if (word == "sqrt") {
                    if (!eat(')')) throw IllegalArgumentException(
                        "equation: sqrt needs )")
                    "<m:rad><m:radPr><m:degHide m:val=\"1\"/></m:radPr>" +
                        "<m:deg/><m:e>$first</m:e></m:rad>"
                } else {
                    if (!eat(',')) throw IllegalArgumentException(
                        "equation: frac(a, b) needs a comma")
                    val second = expr()
                    if (!eat(')')) throw IllegalArgumentException(
                        "equation: frac needs )")
                    "<m:f><m:num>$first</m:num><m:den>$second</m:den></m:f>"
                }
            }
            GREEK[word]?.let { return ommlRun(it) }
            if (word in EQ_FUNCTIONS) return ommlRun(word, upright = true)
            // Multi-letter variables read as separate italic letters.
            return word.map { ommlRun(it.toString()) }.joinToString("")
        }
        throw IllegalArgumentException("equation: unexpected '$c'")
    }
}

/** Linear equation text -> <m:oMath> OMML. Throws with a plain reason. */
fun equationToOmml(text: String): String {
    val t = text.trim().take(500)
    if (t.isEmpty()) throw IllegalArgumentException("equation is empty")
    return "<m:oMath>" + EquationParser(t).parse() + "</m:oMath>"
}

// OMML -> linear text, so existing equations can be loaded for edit.
private data class XmlNode(val tag: String, val children: List<XmlNode>,
                           val text: String)

private fun parseXmlTree(xml: String): XmlNode? {
    val tokenRe = Regex("""<([^>]+)>|([^<]+)""")
    val stack = ArrayDeque<MutableList<XmlNode>>()
    val tags = ArrayDeque<String>()
    var root: XmlNode? = null
    var pendingText = ""
    fun flush(tag: String, children: List<XmlNode>): XmlNode =
        XmlNode(tag, children, pendingText).also { pendingText = "" }
    for (m in tokenRe.findAll(xml)) {
        val tagContent = m.groupValues[1]
        if (tagContent.isEmpty()) { pendingText += m.groupValues[2]; continue }
        val t = tagContent.trim()
        when {
            t.startsWith("?") || t.startsWith("!") -> {}
            t.startsWith("/") -> {
                val children = if (stack.isEmpty()) emptyList()
                    else stack.removeLast()
                val openTag = if (tags.isEmpty()) t.drop(1) else tags.removeLast()
                val node = flush(openTag, children)
                if (stack.isEmpty()) root = node else stack.last() += node
            }
            t.endsWith("/") -> {
                val name = t.dropLast(1).trim().substringBefore(' ')
                val node = XmlNode(name, emptyList(), "")
                if (stack.isEmpty()) root = node else stack.last() += node
            }
            else -> {
                tags.addLast(t.substringBefore(' '))
                stack.addLast(mutableListOf())
            }
        }
    }
    return root
}

private fun ommlLinear(node: XmlNode): String {
    fun child(tag: String): String =
        node.children.firstOrNull { it.tag == tag }
            ?.let { ommlLinear(it) } ?: ""
    fun all(): String = node.children.joinToString("") { ommlLinear(it) }
    return when (node.tag) {
        "m:t" -> {
            var t = xmlUnescape(node.text)
            for ((name, symbol) in GREEK) t = t.replace(symbol, name)
            t.replace("·", "*").replace("≤", "<=").replace("≥", ">=")
                .replace("≠", "!=").replace("→", "->")
        }
        "m:f" -> "(${child("m:num")})/(${child("m:den")})"
        "m:rad" -> "sqrt(${child("m:e")})"
        "m:sSup" -> "${child("m:e")}^(${child("m:sup")})"
        "m:sSub" -> "${child("m:e")}_(${child("m:sub")})"
        "m:sSubSup" -> "${child("m:e")}_(${child("m:sub")})^(${child("m:sup")})"
        "m:d" -> "(${child("m:e")})"
        "m:rPr", "m:fPr", "m:radPr", "m:dPr", "m:ctrlPr", "m:deg" -> ""
        else -> all()
    }
}

/** Existing OMML equations in a saved DOCX, as linear text for edit. */
fun readEquations(file: File): List<String> {
    val doc = zipPartText(file, "word/document.xml") ?: return emptyList()
    return Regex("""<m:oMath\b[^>]*>.*?</m:oMath>""", RegexOption.DOT_MATCHES_ALL)
        .findAll(doc).mapNotNull { m ->
            parseXmlTree(m.value)?.let { ommlLinear(it).trim() }
                ?.takeIf { it.isNotEmpty() }
        }.take(50).toList()
}

// ---- Charts (read for edit dialog) ----
data class ChartInfo(val part: String, val title: String,
                     val seriesName: String, val values: List<Double>,
                     val valueRef: String, val seriesCount: Int)

fun parseChartInfo(part: String, xml: String): ChartInfo {
    val titleBlock = Regex("""<c:title>.*?</c:title>""", RegexOption.DOT_MATCHES_ALL)
        .find(xml)?.value ?: ""
    val title = Regex("""<a:t>([^<]*)</a:t>""").findAll(titleBlock)
        .joinToString("") { xmlUnescape(it.groupValues[1]) }
        .ifBlank {
            Regex("""<c:v>([^<]*)</c:v>""").find(titleBlock)
                ?.groupValues?.get(1)?.let { xmlUnescape(it) } ?: ""
        }
    val series = Regex("""<c:ser>.*?</c:ser>""", RegexOption.DOT_MATCHES_ALL)
        .findAll(xml).map { it.value }.toList()
    val first = series.firstOrNull() ?: ""
    val txBlock = Regex("""<c:tx>.*?</c:tx>""", RegexOption.DOT_MATCHES_ALL)
        .find(first)?.value ?: ""
    val seriesName = Regex("""<c:v>([^<]*)</c:v>""").find(txBlock)
        ?.groupValues?.get(1)?.let { xmlUnescape(it) } ?: ""
    val valBlock = Regex("""<c:val>.*?</c:val>""", RegexOption.DOT_MATCHES_ALL)
        .find(first)?.value ?: ""
    val valueRef = Regex("""<c:f>([^<]*)</c:f>""").find(valBlock)
        ?.groupValues?.get(1)?.let { xmlUnescape(it) } ?: ""
    val cache = Regex("""<c:numCache>.*?</c:numCache>""", RegexOption.DOT_MATCHES_ALL)
        .find(valBlock)?.value ?: valBlock
    val values = Regex("""<c:pt\b[^>]*>\s*<c:v>([^<]*)</c:v>""")
        .findAll(cache).mapNotNull { it.groupValues[1].toDoubleOrNull() }
        .toList()
    return ChartInfo(part, title, seriesName, values, valueRef, series.size)
}

/** Charts in a saved XLSX/PPTX/DOCX file, in part order. */
fun readCharts(file: File): List<ChartInfo> = try {
    java.util.zip.ZipFile(file).use { zip ->
        zip.entries().toList()
            .map { it.name }
            .filter { Regex("""^(xl|ppt|word)/charts/chart[0-9]+\.xml$""").matches(it) }
            .sorted()
            .map { part ->
                parseChartInfo(part, zip.getInputStream(zip.getEntry(part))
                    .use { it.readBytes().toString(Charsets.UTF_8) })
            }
    }
} catch (t: Throwable) { emptyList() }

// ---- Slide shapes (read for shape handles) ----
data class SlideShapeInfo(val id: Int, val name: String, val kind: String,
                          val x: Long, val y: Long,
                          val cx: Long, val cy: Long, val rotDeg: Int)

private fun slidePartFromParts(presXml: String, relsXml: String,
                               index: Int): String? {
    val ids = Regex("""<p:sldId\b[^>]*\br:id="([^"]*)"""")
        .findAll(presXml).map { it.groupValues[1] }.toList()
    val rid = ids.getOrNull(index) ?: return null
    val rel = Regex("""<Relationship\b[^>]*\bId="${Regex.escape(rid)}"[^>]*>""")
        .find(relsXml)?.value ?: return null
    val target = Regex("""\bTarget="([^"]*)"""").find(rel)
        ?.groupValues?.get(1) ?: return null
    return if (target.startsWith("/")) target.trimStart('/')
        else "ppt/" + target.removePrefix("./")
}

fun readSlideSize(file: File): Pair<Long, Long> {
    val pres = zipPartText(file, "ppt/presentation.xml")
        ?: return 12192000L to 6858000L
    val m = Regex("""<p:sldSz\b[^>]*\bcx="([0-9]+)"[^>]*\bcy="([0-9]+)"""")
        .find(pres) ?: return 12192000L to 6858000L
    // Coerced: a malformed cx/cy of 0 would divide-by-zero the shape
    // canvas aspect ratio in OfficeActivity (checker sev2, v0.11.0).
    return (m.groupValues[1].toLongOrNull() ?: 12192000L)
        .coerceAtLeast(914400L) to
        (m.groupValues[2].toLongOrNull() ?: 6858000L)
            .coerceAtLeast(914400L)
}

/** Shapes on one slide of a saved PPTX (id, name, EMU transform). */
fun readSlideShapes(file: File, slideIndex: Int): List<SlideShapeInfo> {
    val pres = zipPartText(file, "ppt/presentation.xml") ?: return emptyList()
    val rels = zipPartText(file, "ppt/_rels/presentation.xml.rels")
        ?: return emptyList()
    val part = slidePartFromParts(pres, rels, slideIndex) ?: return emptyList()
    val slide = zipPartText(file, part) ?: return emptyList()
    val out = mutableListOf<SlideShapeInfo>()
    val blockRe = Regex("""<p:(sp|cxnSp|pic)>(.*?)</p:\1>""",
        RegexOption.DOT_MATCHES_ALL)
    for (m in blockRe.findAll(slide)) {
        val block = m.value
        val cnv = Regex("""<p:cNvPr\b[^>]*>""").find(block)?.value ?: continue
        val id = Regex("""\bid="([0-9]+)"""").find(cnv)?.groupValues?.get(1)
            ?.toIntOrNull() ?: continue
        if (id <= 1) continue
        val name = Regex("""\bname="([^"]*)"""").find(cnv)?.groupValues?.get(1)
            ?.let { xmlUnescape(it) }?.ifBlank { "Shape $id" } ?: "Shape $id"
        val kind = when {
            m.groupValues[1] == "pic" -> "picture"
            block.contains("txBox=\"1\"") -> "textbox"
            else -> Regex("""<a:prstGeom\b[^>]*\bprst="([^"]*)"""")
                .find(block)?.groupValues?.get(1) ?: "shape"
        }
        val off = Regex("""<a:off\b[^>]*\bx="(-?[0-9]+)"[^>]*\by="(-?[0-9]+)"""")
            .find(block)
        val ext = Regex("""<a:ext\b[^>]*\bcx="([0-9]+)"[^>]*\bcy="([0-9]+)"""")
            .find(block)
        val rot = Regex("""<a:xfrm\b[^>]*\brot="(-?[0-9]+)"""").find(block)
            ?.groupValues?.get(1)?.toLongOrNull()?.div(60000)?.toInt() ?: 0
        out += SlideShapeInfo(id, name, kind,
            off?.groupValues?.get(1)?.toLongOrNull() ?: 914400L,
            off?.groupValues?.get(2)?.toLongOrNull() ?: 914400L,
            ext?.groupValues?.get(1)?.toLongOrNull() ?: 2743200L,
            ext?.groupValues?.get(2)?.toLongOrNull() ?: 1371600L,
            rot)
        if (out.size >= 100) break
    }
    return out
}
