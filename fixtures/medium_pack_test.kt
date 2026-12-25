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
    println("ALL MEDIUM PACK TESTS PASS")
}
