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

    println("ALL PACKAGE OPS TESTS PASS")
}
