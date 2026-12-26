package com.grimm.gryshelf

import java.io.File
import java.util.zip.ZipFile

// JVM test for PackageOps against copies of the heavy stress fixtures.
// Run: kotlinc MediumPack.kt PackageOps.kt fixtures/package_ops_test.kt
//   -include-runtime -d /tmp/po.jar && java -jar /tmp/po.jar fixtures/stress /tmp/po-out
fun check(cond: Boolean, label: String) {
    if (!cond) throw AssertionError("FAIL: $label")
    println("ok: $label")
}

fun partText(file: File, part: String): String = ZipFile(file).use { zip ->
    zip.getInputStream(zip.getEntry(part)).use { it.readBytes().toString(Charsets.UTF_8) }
}

fun validateXml(file: File) {
    val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
    ZipFile(file).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (e.name.endsWith(".xml") || e.name.endsWith(".rels")) {
                zip.getInputStream(e).use { factory.newDocumentBuilder().parse(it) }
            }
        }
    }
}

fun writePackage(file: File, parts: Map<String, String>) {
    java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
        for ((name, text) in parts) {
            zip.putNextEntry(java.util.zip.ZipEntry(name))
            zip.write(text.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }
}

fun readParts(file: File): LinkedHashMap<String, String> {
    val out = LinkedHashMap<String, String>()
    ZipFile(file).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (!e.isDirectory) out[e.name] =
                zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
        }
    }
    return out
}

fun partNames(file: File): List<String> =
    ZipFile(file).use { zip -> zip.entries().toList().map { it.name } }

/** Small workbook: Region/Product/Amount table + goal-seek cells + chart. */
fun freshDataWorkbook(file: File) {
    fun s(ref: String, text: String) =
        "<c r=\"$ref\" t=\"inlineStr\"><is><t>$text</t></is></c>"
    fun n(ref: String, v: Int) = "<c r=\"$ref\"><v>$v</v></c>"
    val sheet = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
        """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" """ +
        """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""" +
        """<sheetViews><sheetView workbookViewId="0"/></sheetViews>""" +
        """<sheetFormatPr defaultRowHeight="15"/><sheetData>""" +
        "<row r=\"1\">" + s("A1", "Region") + s("B1", "Product") +
            s("C1", "Amount") + s("E1", "Input") + "</row>" +
        "<row r=\"2\">" + s("A2", "North") + s("B2", "Apples") + n("C2", 10) +
            n("E2", 2) + "</row>" +
        "<row r=\"3\">" + s("A3", "South") + s("B3", "Apples") + n("C3", 20) +
            "<c r=\"E3\"><f>E2*3+1</f><v>7</v></c></row>" +
        "<row r=\"4\">" + s("A4", "North") + s("B4", "Pears") + n("C4", 5) + "</row>" +
        "<row r=\"5\">" + s("A5", "South") + s("B5", "Pears") + n("C5", 7) + "</row>" +
        "</sheetData></worksheet>"
    val chart = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
        """<c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" """ +
        """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">""" +
        """<c:chart><c:title><c:tx><c:rich><a:bodyPr/><a:lstStyle/>""" +
        """<a:p><a:r><a:t>Old title</a:t></a:r></a:p></c:rich></c:tx>""" +
        """<c:layout/><c:overlay val="0"/></c:title><c:autoTitleDeleted val="0"/>""" +
        """<c:plotArea><c:barChart><c:barDir val="col"/><c:ser><c:idx val="0"/>""" +
        """<c:tx><c:strRef><c:f>Sheet1!${'$'}C${'$'}1</c:f><c:strCache>""" +
        """<c:ptCount val="1"/><c:pt idx="0"><c:v>Amount</c:v></c:pt>""" +
        """</c:strCache></c:strRef></c:tx>""" +
        """<c:val><c:numRef><c:f>Sheet1!${'$'}C${'$'}2:${'$'}C${'$'}5</c:f>""" +
        """<c:numCache><c:formatCode>General</c:formatCode><c:ptCount val="4"/>""" +
        """<c:pt idx="0"><c:v>10</c:v></c:pt><c:pt idx="1"><c:v>20</c:v></c:pt>""" +
        """<c:pt idx="2"><c:v>5</c:v></c:pt><c:pt idx="3"><c:v>7</c:v></c:pt>""" +
        """</c:numCache></c:numRef></c:val></c:ser></c:barChart></c:plotArea>""" +
        """</c:chart></c:chartSpace>"""
    writePackage(file, mapOf(
        "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
            """<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
            """<Default Extension="xml" ContentType="application/xml"/>""" +
            """<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""" +
            """<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""" +
            """<Override PartName="/xl/charts/chart1.xml" ContentType="application/vnd.openxmlformats-officedocument.drawingml.chart+xml"/></Types>""",
        "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
        "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" """ +
            """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""" +
            """<sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets></workbook>""",
        "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
        "xl/worksheets/sheet1.xml" to sheet,
        "xl/charts/chart1.xml" to chart,
    ))
}

fun main(args: Array<String>) {
    val stressDir = File(args.getOrNull(0) ?: "fixtures/stress")
    val outDir = File(args.getOrNull(1) ?: "/tmp/gryshelf-package-ops").apply { mkdirs() }

    // Pure validation helpers
    check(normalizeRange("b9:a1") == "\$A\$1:\$B\$9", "normalize range corners")
    check(normalizeRange("A1") == "\$A\$1", "normalize single cell")
    check(normalizeRange("nope") == null, "reject bad range")
    check(validDefinedName("Sales_Data"), "valid name")
    check(!validDefinedName("A1"), "reject cell-like name")
    check(!validDefinedName("has space"), "reject spaced name")

    // XLSX heavy: named range + conditional formatting on 10k-row file
    val xlsx = File(outDir, "stress-ops.xlsx")
    File(stressDir, "stress.xlsx").copyTo(xlsx, overwrite = true)
    val t0 = System.nanoTime()
    applyPackageOp(xlsx, PackageOp.NamedRangeCreate("Heavy_Data", "Grades", "A1:H10000"))
    applyPackageOp(xlsx, PackageOp.ConditionalFormat(
        "Grades", "C2:C10000", "greaterThan", "500", "", "FFC7CE"))
    applyPackageOp(xlsx, PackageOp.ConditionalFormat(
        "Grades", "D2:D10000", "between", "10", "90", "C6EFCE"))
    val xlsxMs = (System.nanoTime() - t0) / 1_000_000
    validateXml(xlsx)
    val names = readNamedRanges(xlsx)
    check(names.any { it.name == "Heavy_Data" && it.refersTo.contains("A\$1") },
        "named range written: $names")
    val sheet = partText(xlsx, "xl/worksheets/sheet1.xml")
    check(sheet.contains("conditionalFormatting") && sheet.contains("greaterThan"),
        "conditional rule written")
    check(sheet.contains("between"), "between rule written")
    val styles = partText(xlsx, "xl/styles.xml")
    check(styles.contains("<dxfs") && styles.contains("FFFFC7CE"), "dxf fill written")
    println("xlsx heavy ops ${xlsxMs}ms size=${xlsx.length()}")

    // Redefine same name replaces, does not duplicate
    applyPackageOp(xlsx, PackageOp.NamedRangeCreate("Heavy_Data", "Grades", "A1:B2"))
    check(readNamedRanges(xlsx).count { it.name == "Heavy_Data" } == 1,
        "named range redefine replaces")

    // Invalid ops leave the file untouched
    val before = xlsx.readBytes()
    val rejected = try {
        applyPackageOp(xlsx, PackageOp.NamedRangeCreate("A1", "Grades", "A1:B2")); false
    } catch (t: Throwable) { true }
    check(rejected && before.contentEquals(xlsx.readBytes()), "invalid op untouched")

    // PPTX heavy: layout, transition, shape, background on 60-slide deck
    val pptx = File(outDir, "stress-ops.pptx")
    File(stressDir, "stress.pptx").copyTo(pptx, overwrite = true)
    val t1 = System.nanoTime()
    applyPackageOp(pptx, PackageOp.SlideTransition(1, "fade"))
    applyPackageOp(pptx, PackageOp.SlideTransition(2, "push"))
    applyPackageOp(pptx, PackageOp.SlideShape(0, "roundRect", "GryShelf shape", "4F81BD"))
    applyPackageOp(pptx, PackageOp.SlideShape(0, "line", "", "C0504D"))
    applyPackageOp(pptx, PackageOp.SlideShape(3, "textbox", "Text box here", "000000"))
    applyPackageOp(pptx, PackageOp.SlideBackground(4, "1A1A1A"))
    applyPackageOp(pptx, PackageOp.SlideTransition(1, "none"))
    val pptxMs = (System.nanoTime() - t1) / 1_000_000
    validateXml(pptx)
    // Slide parts in presentation order (stress generator: slide1..slide60)
    val slide1 = partText(pptx, "ppt/slides/slide1.xml")
    check(slide1.contains("GryShelf shape") && slide1.contains("roundRect"),
        "shape inserted slide1")
    check(slide1.contains("GryShelfOp-"), "line inserted slide1")
    check(!partText(pptx, "ppt/slides/slide2.xml").contains("<p:transition"),
        "transition removed slide2")
    check(partText(pptx, "ppt/slides/slide3.xml").contains("<p:push"),
        "push transition slide3")
    check(partText(pptx, "ppt/slides/slide4.xml").contains("Text box here"),
        "textbox slide4")
    check(partText(pptx, "ppt/slides/slide5.xml").contains("<p:bg>"),
        "background slide5")
    println("pptx heavy ops ${pptxMs}ms size=${pptx.length()}")

    // v0.10.2 crash regressions: Word Track on + PPTX Fly in
    val docx = File(outDir, "stress-track.docx")
    File(stressDir, "stress.docx").copyTo(docx, overwrite = true)
    applyPackageOp(docx, PackageOp.WordReview(true))
    validateXml(docx)
    val settings = partText(docx, "word/settings.xml")
    check(settings.contains("<w:trackRevisions/>"), "trackRevisions written")
    val trackIdx = settings.indexOf("<w:trackRevisions")
    for (succ in listOf("<w:defaultTabStop", "<w:compat", "<w:rsids")) {
        val idx = settings.indexOf(succ)
        check(idx < 0 || trackIdx < idx, "trackRevisions before $succ (schema order)")
    }
    check(partText(docx, "[Content_Types].xml").contains("/word/settings.xml"),
        "settings content type present")
    applyPackageOp(docx, PackageOp.WordReview(false))
    check(!partText(docx, "word/settings.xml").contains("trackRevisions"),
        "trackRevisions removed")

    applyPackageOp(pptx, PackageOp.SlideAnimation(0, "fly"))
    validateXml(pptx)
    val anim = partText(pptx, "ppt/slides/slide1.xml")
    check(anim.contains("presetID=\"2\"") && anim.contains("presetSubtype=\"4\""),
        "fly preset 2 subtype 4")
    check(anim.contains("filter=\"slide(fromBottom)\""),
        "fly slide filter, not fade")
    applyPackageOp(pptx, PackageOp.SlideAnimation(0, "fade"))
    check(partText(pptx, "ppt/slides/slide1.xml").contains("presetID=\"10\""),
        "fade preset 10 replaces fly")



    // v0.10.3 idempotency: queued ops re-apply after EVERY save, so
    // applying the same op twice must equal applying it once.
    val x2 = File(outDir, "stress-idem.xlsx")
    File(stressDir, "stress.xlsx").copyTo(x2, overwrite = true)
    val cf = PackageOp.ConditionalFormat("Grades", "C2:C10000",
        "greaterThan", "500", "", "FFC7CE")
    val ops = listOf<PackageOp>(cf,
        PackageOp.NamedRangeCreate("Heavy_Data", "Grades", "A1:H10000"),
        PackageOp.DataValidation("Grades", "B2:B100", "list", "Yes,No"),
        PackageOp.SheetProtection("Grades", true))
    applyPackageOps(x2, ops); applyPackageOps(x2, ops); applyPackageOps(x2, ops)
    validateXml(x2)
    val sh2 = partText(x2, "xl/worksheets/sheet1.xml")
    // stress.xlsx ships with its own CF rules; ours adds exactly one
    // opening+closing tag pair however many times it re-applies.
    val baseCf = Regex("conditionalFormatting").findAll(
        partText(File(stressDir, "stress.xlsx"),
            "xl/worksheets/sheet1.xml")).count()
    check(Regex("conditionalFormatting").findAll(sh2).count() == baseCf + 2,
        "CF not duplicated on re-apply base=$baseCf")
    check(Regex("<dataValidation ").findAll(sh2).count() == 1,
        "validation single on re-apply")
    check(Regex("<sheetProtection").findAll(sh2).count() == 1,
        "protection single on re-apply")
    check(Regex("Heavy_Data").findAll(partText(x2, "xl/workbook.xml")).count() == 1,
        "named range single on re-apply")

    val p2 = File(outDir, "stress-idem.pptx")
    File(stressDir, "stress.pptx").copyTo(p2, overwrite = true)
    val pops = listOf<PackageOp>(
        PackageOp.SlideShape(0, "rect", "Hello", "E4632A"),
        PackageOp.SlideShape(0, "line", "", "1A1A1A"),
        PackageOp.SlideAnimation(0, "fly"),
        PackageOp.SlideTransition(0, "fade"),
        PackageOp.SlideBackground(0, "F7F3E8"))
    applyPackageOps(p2, pops); applyPackageOps(p2, pops)
    validateXml(p2)
    val sl2 = partText(p2, "ppt/slides/slide1.xml")
    check(Regex("GryShelfOp-").findAll(sl2).count() == 2,
        "shapes not duplicated on re-apply")
    check(Regex("<p:timing").findAll(sl2).count() == 1, "timing single")
    check(Regex("<p:transition").findAll(sl2).count() == 1, "transition single")
    check(Regex("<p:bg>").findAll(sl2).count() == 1, "background single")

    val d2 = File(outDir, "stress-idem.docx")
    File(stressDir, "stress.docx").copyTo(d2, overwrite = true)
    val dops = listOf<PackageOp>(PackageOp.WordReview(true),
        PackageOp.WordColumns(2))
    applyPackageOps(d2, dops); applyPackageOps(d2, dops)
    validateXml(d2)
    check(Regex("trackRevisions").findAll(
        partText(d2, "word/settings.xml")).count() == 1, "track single")
    check(Regex("<w:cols ").findAll(
        partText(d2, "word/document.xml")).count() == 1, "cols single")
    check(packageOpKey(PackageOp.WordReview(true)) ==
        packageOpKey(PackageOp.WordReview(false)), "track key replaces")
    check(packageOpKey(PackageOp.SlideAnimation(0, "fly")) ==
        packageOpKey(PackageOp.SlideAnimation(0, "fade")), "anim key replaces")

    // ---- Hard pack (v0.10.4) on crafted fixtures ----
    val data = File(outDir, "hard-data.xlsx"); freshDataWorkbook(data)
    check(readTableHeaders(data, "Sheet1", "A1:C5") ==
        listOf("Region", "Product", "Amount"), "table headers read")
    check(distinctColumnValues(data, "Sheet1", "A1:C5", "Region") ==
        listOf("North", "South"), "distinct slicer values")

    // Pivot create: real cache/table parts + cached summary, idempotent.
    val pivotOp = PackageOp.PivotCreate("Sheet1", "A1:C5",
        "Region", "Amount", "sum", "G1")
    applyPackageOp(data, pivotOp); applyPackageOp(data, pivotOp)
    validateXml(data)
    val pivotParts = partNames(data).filter { it.contains("pivot") }
    check(pivotParts.count { it.endsWith(".xml") } == 3,
        "pivot parts written: $pivotParts")
    check(partText(data, "xl/workbook.xml").contains("<pivotCaches>"),
        "workbook pivotCaches entry")
    val pivotSheet = partText(data, "xl/worksheets/sheet1.xml")
    check(pivotSheet.contains("North") && pivotSheet.contains("<v>15</v>"),
        "pivot summary North=15")
    check(pivotSheet.contains("<v>27</v>") && pivotSheet.contains("<v>42</v>"),
        "pivot summary South=27 grand=42")
    check(Regex("GryShelfPivot").findAll(
        partText(data, pivotParts.first { it.contains("pivotTables") }))
        .count() == 1, "pivot single on re-apply")
    val badPivot = try {
        applyPackageOp(data, PackageOp.PivotCreate("Sheet1", "A1:C5",
            "Nope", "Amount", "sum", "G1")); false
    } catch (t: Throwable) { t.message!!.contains("not a header") }
    check(badPivot, "pivot rejects unknown field")

    // Goal seek: E3 = E2*3+1, target 16 -> E2 = 5. Idempotent.
    val gs = File(outDir, "hard-goalseek.xlsx"); freshDataWorkbook(gs)
    val gsOp = PackageOp.GoalSeek("Sheet1", "E3", 16.0, "E2")
    applyPackageOp(gs, gsOp); applyPackageOp(gs, gsOp)
    validateXml(gs)
    check(partText(gs, "xl/worksheets/sheet1.xml")
        .contains("<c r=\"E2\"><v>5</v></c>"), "goal seek wrote E2=5")
    check(partText(gs, "xl/workbook.xml").contains("fullCalcOnLoad=\"1\""),
        "goal seek fullCalcOnLoad")

    // Slicer workaround: filter North hides South rows; clear restores.
    val sl = File(outDir, "hard-slicer.xlsx"); freshDataWorkbook(sl)
    val slOp = PackageOp.SlicerFilter("Sheet1", "A1:C5", "Region", "North")
    applyPackageOp(sl, slOp); applyPackageOp(sl, slOp)
    validateXml(sl)
    var slSheet = partText(sl, "xl/worksheets/sheet1.xml")
    check(slSheet.contains("<autoFilter ref=\"A1:C5\">") &&
        slSheet.contains("<filter val=\"North\"/>"), "slicer autoFilter criteria")
    check(Regex("hidden=\"1\"").findAll(slSheet).count() == 2,
        "slicer hides 2 South rows")
    applyPackageOp(sl, PackageOp.SlicerFilter("Sheet1", "A1:C5", "Region", ""))
    slSheet = partText(sl, "xl/worksheets/sheet1.xml")
    check(!slSheet.contains("<autoFilter") &&
        !slSheet.contains("hidden=\"1\""), "slicer clear restores rows")

    // Chart edit: title, series name cell, value cells + cache.
    val ch = File(outDir, "hard-chart.xlsx"); freshDataWorkbook(ch)
    val chOp = PackageOp.ChartEdit("xl/charts/chart1.xml",
        "Revenue by region", "Revenue", "11, 21, 6, 8")
    applyPackageOp(ch, chOp); applyPackageOp(ch, chOp)
    validateXml(ch)
    val chartInfo = readCharts(ch).single()
    check(chartInfo.title == "Revenue by region" &&
        chartInfo.seriesName == "Revenue", "chart title/series edited")
    check(chartInfo.values == listOf(11.0, 21.0, 6.0, 8.0),
        "chart cache values edited")
    val chSheet = partText(ch, "xl/worksheets/sheet1.xml")
    check(chSheet.contains("Revenue") && chSheet.contains("<v>11</v>") &&
        chSheet.contains("<v>21</v>"), "chart source cells edited")

    // Excel comment: comments part + VML + legacyDrawing, idempotent.
    val cm = File(outDir, "hard-comment.xlsx"); freshDataWorkbook(cm)
    val cmOp = PackageOp.SheetComment("Sheet1", "B2",
        "Check this figure", "GryShelf")
    applyPackageOp(cm, cmOp); applyPackageOp(cm, cmOp)
    validateXml(cm)
    check(partNames(cm).any { it.startsWith("xl/comments") },
        "sheet comment part")
    check(partNames(cm).any { it.endsWith(".vml") }, "sheet comment VML")
    check(partText(cm, "xl/worksheets/sheet1.xml")
        .contains("<legacyDrawing"), "sheet legacyDrawing")
    check(Regex("<comment ").findAll(
        partText(cm, partNames(cm).first { it.startsWith("xl/comments") }))
        .count() == 1, "sheet comment single on re-apply")

    // Word: TOC + equation + comment on a crafted document.
    val docFile = File(outDir, "hard-word.docx")
    docFile.writeBytes(blankDocx())
    val docParts = readParts(docFile)
    docParts["word/document.xml"] =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
        """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>""" +
        """<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Chapter One</w:t></w:r></w:p>""" +
        """<w:p><w:r><w:t>Body text about apples.</w:t></w:r></w:p>""" +
        """<w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>Section A</w:t></w:r></w:p>""" +
        """<w:p><w:r><w:t>More body.</w:t></w:r></w:p>""" +
        """<w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr></w:body></w:document>"""
    writePackage(docFile, docParts)
    val tocOp = PackageOp.WordToc(3)
    applyPackageOp(docFile, tocOp); applyPackageOp(docFile, tocOp)
    validateXml(docFile)
    var docXml = partText(docFile, "word/document.xml")
    check(docXml.contains("TOC \\o"), "TOC field instruction")
    check(docXml.contains("Chapter One") && docXml.contains("Section A"),
        "TOC cached entries")
    check(Regex("GryShelfTOC\"").findAll(docXml).count() == 1,
        "TOC single on re-apply")
    check(partText(docFile, "word/settings.xml").contains("updateFields"),
        "TOC updateFields setting")
    check(partText(docFile, "word/styles.xml").contains("TOC1"),
        "TOC styles added")

    val eqOp = PackageOp.WordEquation("E = m*c^2 + sqrt(x)/2")
    applyPackageOp(docFile, eqOp)
    docXml = partText(docFile, "word/document.xml")
    check(docXml.contains("<m:oMath>") && docXml.contains("<m:sSup>"),
        "equation OMML inserted")
    check(readEquations(docFile).any { it.contains("E") },
        "equation read back: ${readEquations(docFile)}")
    applyPackageOp(docFile, PackageOp.WordEquation("y = x^3", 0))
    applyPackageOp(docFile, PackageOp.WordEquation("y = x^3", 0))
    docXml = partText(docFile, "word/document.xml")
    check(Regex("<m:oMath>").findAll(docXml).count() == 1,
        "equation edit replaces, single")
    check(docXml.indexOf("<m:oMathPara>") < docXml.indexOf("<w:sectPr>"),
        "equation before final sectPr")

    val wcOp = PackageOp.WordComment("apples", "Verify this claim", "GryShelf")
    applyPackageOp(docFile, wcOp); applyPackageOp(docFile, wcOp)
    validateXml(docFile)
    check(partText(docFile, "word/comments.xml")
        .contains("Verify this claim"), "word comment part")
    docXml = partText(docFile, "word/document.xml")
    check(Regex("commentRangeStart").findAll(docXml).count() == 1,
        "word comment anchored once")

    // PowerPoint: shape handles transform + slide comment.
    val pptFile = File(outDir, "hard-ppt.pptx")
    pptFile.writeBytes(blankPptx())
    val shapeId = readSlideShapes(pptFile, 0).first().id
    val xform = PackageOp.SlideShapeTransform(0, shapeId,
        1828800, 914400, 4572000, 2286000, 15)
    applyPackageOp(pptFile, xform); applyPackageOp(pptFile, xform)
    validateXml(pptFile)
    val moved = readSlideShapes(pptFile, 0).first { it.id == shapeId }
    check(moved.x == 1828800L && moved.cx == 4572000L && moved.rotDeg == 15,
        "shape transform applied: $moved")
    val pcOp = PackageOp.SlideComment(0, "Tighten this slide", "GryShelf")
    applyPackageOp(pptFile, pcOp); applyPackageOp(pptFile, pcOp)
    validateXml(pptFile)
    check(partNames(pptFile).any { it == "ppt/commentAuthors.xml" },
        "slide comment authors part")
    check(partNames(pptFile).any { it.startsWith("ppt/comments/") },
        "slide comments part")
    check(Regex("<p:cm ").findAll(partText(pptFile,
        partNames(pptFile).first { it.startsWith("ppt/comments/") }))
        .count() == 1, "slide comment single on re-apply")

    // Hard pack on heavy stress fixtures.
    val stressPivot = File(outDir, "stress-pivot.xlsx")
    File(stressDir, "stress.xlsx").copyTo(stressPivot, overwrite = true)
    val tp = System.nanoTime()
    applyPackageOp(stressPivot, PackageOp.PivotCreate("Grades",
        "A2:H1002", "Passed", "Score", "average", "J2"))
    val pivotMs = (System.nanoTime() - tp) / 1_000_000
    validateXml(stressPivot)
    check(partNames(stressPivot).any { it.contains("pivotTables") },
        "stress pivot parts")
    println("stress pivot 1000 rows ${pivotMs}ms size=${stressPivot.length()}")
    val stressToc = File(outDir, "stress-toc.docx")
    File(stressDir, "stress.docx").copyTo(stressToc, overwrite = true)
    applyPackageOp(stressToc, PackageOp.WordToc(2))
    validateXml(stressToc)
    check(partText(stressToc, "word/document.xml").contains("TOC \\o"),
        "stress TOC field")

    println("ALL PACKAGE OPS TESTS PASS")
}
