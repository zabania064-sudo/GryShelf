package com.grimm.gryshelf

import java.io.File
import java.util.zip.ZipFile

// JVM test for MediumPack pure logic + blank generators.
// Run: kotlinc MediumPack.kt fixtures/medium_pack_test.kt -include-runtime -d /tmp/mp.jar && java -jar /tmp/mp.jar [outdir]
fun check(cond: Boolean, label: String) {
    if (!cond) throw AssertionError("FAIL: $label")
    println("ok: $label")
}

fun main(args: Array<String>) {
    // UNO arg builders
    val search = searchArgs("a\"b", "c\\d", 3, true, false)
    check(search.contains("SearchItem.Command") && search.contains("\"value\":3"), "search args command")
    check(search.contains("a\\\"b") && search.contains("c\\\\d"), "search args escaping")
    check(insertTableArgs(3, 4).contains("\"Columns\""), "table args")
    check(insertTableArgs(99, 99).contains("\"value\":20"), "table args clamp")
    check(pageSetupArgs(210, 297, 25).contains("\"value\":21000"), "page setup 1/100mm")
    check(insertGraphicArgs("file:///tmp/a b.png").contains("FileName"), "graphic args")

    // Function autocomplete
    check(functionSuggestions("=SU", 3).any { it.name == "SUM" }, "autocomplete SU->SUM")
    check(functionSuggestions("=SUM(A1)+AV", 11).any { it.name == "AVERAGE" }, "autocomplete after operator")
    check(functionSuggestions("hello", 5).isEmpty(), "no autocomplete outside formula")
    check(functionSuggestions("=A1", 3).isEmpty(), "no autocomplete on cell ref")
    val (inserted, caret) = insertFunction("=SU", 3, "SUM")
    check(inserted == "=SUM(" && caret == 5, "insert function caret")

    // Named ranges parse
    val xml = """<workbook><definedNames>
        <definedName name="Grades">Sheet1!A1:B9</definedName>
        <definedName name="_xlnm.Print_Area">Sheet1!A1</definedName>
        <definedName name="Tax_Rate">Sheet1!D1</definedName>
        </definedNames></workbook>"""
    val names = parseDefinedNames(xml)
    check(names.size == 2 && names[0].name == "Grades" && names[1].refersTo.contains("D1"), "named ranges parse")

    // Blank generators: valid zips with required parts
    val outDir = File(args.getOrNull(0) ?: "/tmp/gryshelf-medium").apply { mkdirs() }
    val cases = listOf(
        "blank.docx" to blankDocx(), "blank.xlsx" to blankXlsx(),
        "blank.pptx" to blankPptx(), "blank.pdf" to blankPdf("Stress Title"),
    )
    for ((name, bytes) in cases) {
        val f = File(outDir, name); f.writeBytes(bytes)
        check(bytes.isNotEmpty(), "$name non-empty (${bytes.size} bytes)")
        if (name.endsWith(".pdf")) {
            check(bytes.toString(Charsets.US_ASCII).startsWith("%PDF-"), "pdf header")
            check(bytes.toString(Charsets.US_ASCII).contains("%%EOF"), "pdf eof")
        } else ZipFile(f).use { zip ->
            val entries = zip.entries().toList().map { it.name }
            check("[Content_Types].xml" in entries, "$name content types")
            check(entries.size >= 5, "$name parts=${entries.size}")
            // Every XML part must be well-formed.
            val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            for (e in entries.filter { it.endsWith(".xml") || it.endsWith(".rels") }) {
                zip.getInputStream(zip.getEntry(e)).use {
                    factory.newDocumentBuilder().parse(it)
                }
            }
            println("ok: $name XML well-formed (${entries.size} parts)")
        }
    }
    // Hard pack: formula evaluator + goal seek
    val cells = mapOf(
        "A1" to SheetCell("A1", 2.0, null, null),
        "A2" to SheetCell("A2", 3.0, null, null),
        "A3" to SheetCell("A3", 4.0, null, null),
        "B1" to SheetCell("B1", 7.0, null, "A1*3+1"),
        "B2" to SheetCell("B2", 9.0, null, "SUM(A1:A3)"),
        "B3" to SheetCell("B3", 1.0, null, "IF(A1>1,SUM(A1:A3),0)"),
        "B4" to SheetCell("B4", 7.0, null, "SUMIF(A1:A3,\">2\")"),
    )
    val sheets = mapOf("Sheet1" to cells)
    check(evaluateWithInput(sheets, "Sheet1", "B1", "A1", 5.0) == 16.0,
        "formula eval with input override")
    check(evaluateWithInput(sheets, "Sheet1", "B2", "A1", 10.0) == 17.0,
        "formula SUM range")
    check(evaluateWithInput(sheets, "Sheet1", "B3", "A1", 0.0) == 0.0,
        "formula IF lazy branch")
    check(evaluateWithInput(sheets, "Sheet1", "B4", "A1", 10.0) == 17.0,
        "formula SUMIF criteria")
    val solved = solveGoalSeek(sheets, "Sheet1", "B1", "A1", 16.0)
    check(kotlin.math.abs(solved - 5.0) < 1e-6, "goal seek solves A1=5 ($solved)")
    val noSolve = try {
        solveGoalSeek(sheets, "Sheet1", "B1", "A2", 16.0); false
    } catch (e: FormulaException) {
        e.message!!.contains("does not change") }
    check(noSolve, "goal seek rejects independent input")
    val unsupported = try {
        val bad = mapOf("Sheet1" to mapOf(
            "A1" to SheetCell("A1", 1.0, null, null),
            "B1" to SheetCell("B1", 1.0, null, "VLOOKUP(A1,A1:A3,1)")))
        solveGoalSeek(bad, "Sheet1", "B1", "A1", 2.0); false
    } catch (e: FormulaException) {
        e.message!!.contains("VLOOKUP") }
    check(unsupported, "goal seek names unsupported function")

    // Hard pack: equation linear -> OMML
    val omml = equationToOmml("x^2 + (a+b)/2 = sqrt(y) + alpha_1")
    check(omml.contains("<m:oMath>") && omml.contains("<m:sSup>"),
        "equation superscript OMML")
    check(omml.contains("<m:f>") && omml.contains("<m:rad>"),
        "equation fraction + radical OMML")
    check(omml.contains("<m:sSub>") && omml.contains("α"),
        "equation subscript + greek OMML")
    val badEq = try { equationToOmml("x +"); false }
        catch (e: IllegalArgumentException) { true }
    check(badEq, "equation rejects trailing operator")
    check(equationToOmml("frac(a, b)").contains("<m:f>"), "equation frac()")

    // Hard pack: chart + shape readers
    val chartXml = """<c:chartSpace xmlns:c="urn:c" xmlns:a="urn:a"><c:chart>""" +
        """<c:title><c:tx><c:rich><a:p><a:r><a:t>Sales</a:t></a:r></a:p></c:rich></c:tx></c:title>""" +
        """<c:plotArea><c:barChart><c:ser><c:idx val="0"/>""" +
        """<c:tx><c:strRef><c:f>Sheet1!${'$'}C${'$'}1</c:f><c:strCache><c:pt idx="0"><c:v>Amount</c:v></c:pt></c:strCache></c:strRef></c:tx>""" +
        """<c:val><c:numRef><c:f>Sheet1!${'$'}C${'$'}2:${'$'}C${'$'}3</c:f>""" +
        """<c:numCache><c:pt idx="0"><c:v>10</c:v></c:pt><c:pt idx="1"><c:v>20</c:v></c:pt></c:numCache>""" +
        """</c:numRef></c:val></c:ser></c:barChart></c:plotArea></c:chart></c:chartSpace>"""
    val info = parseChartInfo("xl/charts/chart1.xml", chartXml)
    check(info.title == "Sales" && info.seriesName == "Amount",
        "chart info title/series")
    check(info.values == listOf(10.0, 20.0) && info.valueRef.contains("C"),
        "chart info values/ref")
    val pptxFile = File(outDir, "blank.pptx")
    val shapes = readSlideShapes(pptxFile, 0)
    check(shapes.size == 2 && shapes[0].kind == "shape",
        "slide shapes read: $shapes")
    check(readSlideSize(pptxFile).first == 9144000L, "slide size read")
    check(parseRangeRef("b9:a1")!!.first.ref == "A1", "range corners")
    check(colLetters(28) == "AB" && colIndex("AB") == 28, "column letters")

    println("ALL MEDIUM PACK TESTS PASS")
}
