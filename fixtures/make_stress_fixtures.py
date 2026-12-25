#!/usr/bin/env python3
"""Heavy real-file stress fixtures for GryShelf (v0.9.3).

Generates, into fixtures/stress/ (gitignored outputs, script committed):
  stress.xlsx  10,000 rows x 8 cols, formulas, named range, hidden sheet,
               freeze pane, merged title, conditional-format-free
  stress.docx  200 pages (page breaks), headings, table, 20 embedded PNGs
  stress.pdf   100 pages, outline, annotations, AcroForm fields, rotated page
  stress.pptx  60 slides with title/body text
Pure stdlib. Usage: python3 fixtures/make_stress_fixtures.py
"""
import os, struct, zipfile, zlib

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "stress")
os.makedirs(OUT, exist_ok=True)
DECL = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'

def zwrite(name, files):
    path = os.path.join(OUT, name)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as f:
        for k, v in files.items():
            f.writestr(k, v)
    print(name, os.path.getsize(path), "bytes")
    return path

def png(w=64, h=48, rgb=(70, 120, 180)):
    def chunk(tag, data):
        c = struct.pack(">I", len(data)) + tag + data
        return c + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    # Deterministic gradient+noise so PNGs do not compress to nothing.
    raw = b"".join(
        b"\x00" + b"".join(bytes(((rgb[0] + x) % 256, (rgb[1] + y) % 256,
                                  (rgb[2] + x * y) % 256)) for x in range(w))
        for y in range(h))
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw))
            + chunk(b"IEND", b""))

# ---------------- XLSX: 10k rows ----------------
def make_xlsx(rows=10000):
    shared, index = [], {}
    def s(text):
        if text not in index:
            index[text] = len(shared); shared.append(text)
        return index[text]
    headers = ["Name", "Score", "Qty", "Price", "Total", "Date", "Passed", "Note"]
    body = ['<row r="1"><c r="A1" t="s"><v>%d</v></c></row>' % s("GRYSHELF STRESS GRADES")]
    body.append('<row r="2">' + "".join(
        '<c r="%s2" t="s"><v>%d</v></c>' % (chr(65 + i), s(h))
        for i, h in enumerate(headers)) + "</row>")
    for r in range(3, rows + 3):
        score = (r * 37) % 101
        qty = (r % 9) + 1
        price = 10 + (r % 50)
        body.append(
            '<row r="{r}">'
            '<c r="A{r}" t="s"><v>{name}</v></c>'
            '<c r="B{r}"><v>{score}</v></c>'
            '<c r="C{r}"><v>{qty}</v></c>'
            '<c r="D{r}"><v>{price}</v></c>'
            '<c r="E{r}"><f>C{r}*D{r}</f><v>{total}</v></c>'
            '<c r="F{r}"><v>{date}</v></c>'
            '<c r="G{r}"><f>IF(B{r}&gt;=75,"Yes","No")</f><v>Yes</v></c>'
            '<c r="H{r}" t="s"><v>{note}</v></c>'
            "</row>".format(r=r, name=s("Student %d" % r), score=score, qty=qty,
                            price=price, total=qty * price, date=45000 + (r % 365),
                            note=s("row %d" % r)))
    sheet = (DECL + '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
             '<sheetViews><sheetView workbookViewId="0">'
             '<pane ySplit="2" topLeftCell="A3" activePane="bottomLeft" state="frozen"/>'
             '</sheetView></sheetViews>'
             '<sheetFormatPr defaultRowHeight="15"/>'
             '<mergeCells count="1"><mergeCell ref="A1:H1"/></mergeCells>'
             "<sheetData>" + "".join(body) + "</sheetData></worksheet>")
    hidden = (DECL + '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
              "<sheetData><row r=\"1\"><c r=\"A1\"><v>42</v></c></row></sheetData></worksheet>")
    sst = (DECL + '<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" '
           'count="%d" uniqueCount="%d">%s</sst>' % (
               len(shared), len(shared),
               "".join("<si><t>%s</t></si>" % t for t in shared)))
    zwrite("stress.xlsx", {
        "[Content_Types].xml": DECL + '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>',
        "_rels/.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>',
        "xl/workbook.xml": DECL + '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Grades" sheetId="1" r:id="rId1"/><sheet name="HiddenData" sheetId="2" state="hidden" r:id="rId2"/></sheets><definedNames><definedName name="AllScores">Grades!$B$3:$B$10002</definedName><definedName name="Tax_Rate">HiddenData!$A$1</definedName></definedNames></workbook>',
        "xl/_rels/workbook.xml.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/><Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>',
        "xl/worksheets/sheet1.xml": sheet,
        "xl/worksheets/sheet2.xml": hidden,
        "xl/sharedStrings.xml": sst,
        "xl/styles.xml": DECL + '<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs></styleSheet>',
    })

# ---------------- DOCX: 200 pages + images ----------------
def make_docx(pages=200, images=20):
    paras = []
    for i in range(1, pages + 1):
        paras.append('<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr>'
                     '<w:r><w:t>Chapter %d</w:t></w:r></w:p>' % i)
        for j in range(6):
            paras.append("<w:p><w:r><w:t>Page %d paragraph %d. The quick brown fox "
                         "jumps over the lazy dog. GryShelf stress text for "
                         "find replace and reflow checks.</w:t></w:r></w:p>" % (i, j))
        if i % 10 == 0 and i // 10 <= images:
            rid = "rId%d" % (i // 10)
            paras.append(
                '<w:p><w:r><w:drawing>'
                '<wp:inline xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">'
                '<wp:extent cx="1828800" cy="1371600"/>'
                '<a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">'
                '<a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">'
                '<pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">'
                '<pic:nvPicPr><pic:cNvPr id="0" name="img.png"/><pic:cNvPicPr/></pic:nvPicPr>'
                '<pic:blipFill><a:blip r:embed="%s" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"/>'
                '<a:stretch><a:fillRect/></a:stretch></pic:blipFill>'
                '<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1828800" cy="1371600"/></a:xfrm>'
                '<a:prstGeom prst="rect"/></pic:spPr></pic:pic></a:graphicData></a:graphic>'
                "</wp:inline></w:drawing></w:r></w:p>" % rid)
        if i < pages:
            paras.append('<w:p><w:r><w:br w:type="page"/></w:r></w:p>')
    doc = (DECL + '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
           "<w:body>" + "".join(paras) +
           '<w:sectPr><w:pgSz w:w="11906" w:h="16838"/>'
           '<w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>'
           "</w:body></w:document>")
    rels = "".join(
        '<Relationship Id="rId%d" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/image%d.png"/>' % (k, k)
        for k in range(1, images + 1))
    files = {
        "[Content_Types].xml": DECL + '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="png" ContentType="image/png"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>',
        "_rels/.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>',
        "word/document.xml": doc,
        "word/_rels/document.xml.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' + rels + "</Relationships>",
        "word/styles.xml": DECL + '<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:rPr><w:b/><w:sz w:val="32"/></w:rPr></w:style></w:styles>',
    }
    for k in range(1, images + 1):
        # Varied 512x384 images so the file is genuinely heavy.
        files["word/media/image%d.png" % k] = png(
            512, 384, ((k * 37) % 256, (k * 91) % 256, (k * 53) % 256))
    zwrite("stress.docx", files)

# ---------------- PDF: 100 pages, outline, annots, form ----------------
def make_pdf(pages=100):
    objs = []  # (body bytes)
    def add(body):
        objs.append(body if isinstance(body, bytes) else body.encode())
        return len(objs)
    # Reserve: 1 catalog, 2 pages, 3 font, 4 outline root, 5 form field text, 6 checkbox
    catalog = add(""); pages_obj = add(""); font = add(
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
    outline_root = add(""); field_text = add(""); field_check = add("")
    page_ids, outline_ids = [], []
    for i in range(1, pages + 1):
        text = "Stress page %d GryShelf searchable banana" % i
        content = ("BT /F1 18 Tf 72 720 Td (%s) Tj ET\n"
                   "BT /F1 12 Tf 72 690 Td (Line two of page %d with more words to highlight.) Tj ET"
                   % (text, i)).encode()
        cid = add(b"<< /Length %d >>\nstream\n%s\nendstream" % (len(content), content))
        annots = ""
        if i == 1:
            note = add("<< /Type /Annot /Subtype /Text /Rect [100 600 120 620] "
                       "/Contents (First page note) /Title (GryShelf) /Open false >>")
            hl = add("<< /Type /Annot /Subtype /Highlight /Rect [72 712 320 732] "
                     "/QuadPoints [72 732 320 732 72 712 320 712] /C [1 0.85 0.3] >>")
            annots = " /Annots [%d 0 R %d 0 R %d 0 R %d 0 R]" % (
                note, hl, field_text, field_check)
        rotate = " /Rotate 90" if i == 50 else ""
        pid = add("<< /Type /Page /Parent %d 0 R /MediaBox [0 0 612 792] "
                  "/Contents %d 0 R /Resources << /Font << /F1 %d 0 R >> >>%s%s >>"
                  % (pages_obj, cid, font, annots, rotate))
        page_ids.append(pid)
        if i % 10 == 1:
            outline_ids.append((i, add("")))
    for j, (page_no, oid) in enumerate(outline_ids):
        nxt = " /Next %d 0 R" % outline_ids[j + 1][1] if j + 1 < len(outline_ids) else ""
        prv = " /Prev %d 0 R" % outline_ids[j - 1][1] if j > 0 else ""
        objs[oid - 1] = ("<< /Title (Section page %d) /Parent %d 0 R%s%s "
                         "/Dest [%d 0 R /XYZ 0 792 null] >>"
                         % (page_no, outline_root, prv, nxt, page_ids[page_no - 1])).encode()
    objs[outline_root - 1] = ("<< /Type /Outlines /First %d 0 R /Last %d 0 R /Count %d >>"
                              % (outline_ids[0][1], outline_ids[-1][1],
                                 len(outline_ids))).encode()
    objs[field_text - 1] = ("<< /Type /Annot /Subtype /Widget /FT /Tx /T (student_name) "
                            "/V (Grimm) /Rect [72 600 300 625] /F 4 "
                            "/DA (/Helv 12 Tf 0 g) /P %d 0 R >>" % page_ids[0]).encode()
    objs[field_check - 1] = ("<< /Type /Annot /Subtype /Widget /FT /Btn /T (passed) "
                             "/V /Off /AS /Off /Rect [72 560 92 580] /F 4 /P %d 0 R >>"
                             % page_ids[0]).encode()
    objs[pages_obj - 1] = ("<< /Type /Pages /Kids [%s] /Count %d >>"
                           % (" ".join("%d 0 R" % p for p in page_ids), pages)).encode()
    objs[catalog - 1] = ("<< /Type /Catalog /Pages %d 0 R /Outlines %d 0 R "
                         "/AcroForm << /Fields [%d 0 R %d 0 R] /DA (/Helv 12 Tf 0 g) >> >>"
                         % (pages_obj, outline_root, field_text, field_check)).encode()
    out = bytearray(b"%PDF-1.4\n")
    offsets = []
    for i, body in enumerate(objs, 1):
        offsets.append(len(out))
        out += b"%d 0 obj\n" % i + body + b"\nendobj\n"
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1)
    for o in offsets:
        out += b"%010d 00000 n \n" % o
    out += (b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF"
            % (len(objs) + 1, xref))
    path = os.path.join(OUT, "stress.pdf")
    open(path, "wb").write(out)
    print("stress.pdf", len(out), "bytes")

# ---------------- PPTX: 60 slides ----------------
def make_pptx(slides=60):
    # Reuse the blank generator shape by importing MediumPack output is
    # overkill; build minimal multi-slide package directly.
    a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    r = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    p = "http://schemas.openxmlformats.org/presentationml/2006/main"
    def ph(pid, name, typ, idx, y, text, sz):
        return ('<p:sp><p:nvSpPr><p:cNvPr id="%d" name="%s"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr>'
                '<p:nvPr><p:ph type="%s"%s/></p:nvPr></p:nvSpPr>'
                '<p:spPr><a:xfrm><a:off x="457200" y="%d"/><a:ext cx="8229600" cy="1143000"/></a:xfrm></p:spPr>'
                '<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="en-US" sz="%d"/>'
                "<a:t>%s</a:t></a:r></a:p></p:txBody></p:sp>"
                % (pid, name, typ, idx, y, sz, text))
    files = {}
    sld_ids, pres_rels, overrides = [], [], []
    for i in range(1, slides + 1):
        title = ph(2, "Title 1", "title", "", 274638, "Slide %d title" % i, 4400)
        body = ph(3, "Content 2", "body", ' idx="1"', 1600200,
                  "Bullet text for slide %d. Present mode and notes stress." % i, 2400)
        files["ppt/slides/slide%d.xml" % i] = (
            DECL + '<p:sld xmlns:a="%s" xmlns:r="%s" xmlns:p="%s"><p:cSld><p:spTree>'
            '<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>'
            '<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/>'
            '<a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>'
            "%s%s</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"
            % (a, r, p, title, body))
        files["ppt/slides/_rels/slide%d.xml.rels" % i] = (
            DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            '<Relationship Id="rId1" Type="%s/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>' % r)
        sld_ids.append('<p:sldId id="%d" r:id="rId%d"/>' % (255 + i, i + 1))
        pres_rels.append('<Relationship Id="rId%d" Type="%s/slide" Target="slides/slide%d.xml"/>'
                         % (i + 1, r, i))
        overrides.append('<Override PartName="/ppt/slides/slide%d.xml" '
                         'ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>' % i)
    layout = (DECL + '<p:sldLayout xmlns:a="%s" xmlns:r="%s" xmlns:p="%s" type="titleAndContent" preserve="1">'
              '<p:cSld name="Title and Content"><p:spTree>'
              '<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>'
              '<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/>'
              '<a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>'
              "%s%s</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"
              % (a, r, p, ph(2, "Title 1", "title", "", 274638, "", 4400),
                 ph(3, "Content 2", "body", ' idx="1"', 1600200, "", 2400)))
    files.update({
        "[Content_Types].xml": DECL + '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>' + "".join(overrides) + '<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/><Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/><Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/></Types>',
        "_rels/.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="%s/officeDocument" Target="ppt/presentation.xml"/></Relationships>' % r,
        "ppt/presentation.xml": DECL + '<p:presentation xmlns:a="%s" xmlns:r="%s" xmlns:p="%s"><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>%s</p:sldIdLst><p:sldSz cx="9144000" cy="6858000" type="screen4x3"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>' % (a, r, p, "".join(sld_ids)),
        "ppt/_rels/presentation.xml.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="%s/slideMaster" Target="slideMasters/slideMaster1.xml"/>%s<Relationship Id="rId%d" Type="%s/theme" Target="theme/theme1.xml"/></Relationships>' % (r, "".join(pres_rels), slides + 2, r),
        "ppt/slideLayouts/slideLayout1.xml": layout,
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="%s/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>' % r,
        "ppt/slideMasters/slideMaster1.xml": DECL + '<p:sldMaster xmlns:a="%s" xmlns:r="%s" xmlns:p="%s"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle/><p:bodyStyle/><p:otherStyle/></p:txStyles></p:sldMaster>' % (a, r, p),
        "ppt/slideMasters/_rels/slideMaster1.xml.rels": DECL + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="%s/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="%s/theme" Target="../theme/theme1.xml"/></Relationships>' % (r, r),
        "ppt/theme/theme1.xml": DECL + '<a:theme xmlns:a="%s" name="GryShelf"><a:themeElements><a:clrScheme name="GryShelf"><a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1><a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="1F497D"/></a:dk2><a:lt2><a:srgbClr val="EEECE1"/></a:lt2><a:accent1><a:srgbClr val="4F81BD"/></a:accent1><a:accent2><a:srgbClr val="C0504D"/></a:accent2><a:accent3><a:srgbClr val="9BBB59"/></a:accent3><a:accent4><a:srgbClr val="8064A2"/></a:accent4><a:accent5><a:srgbClr val="4BACC6"/></a:accent5><a:accent6><a:srgbClr val="F79646"/></a:accent6><a:hlink><a:srgbClr val="0000FF"/></a:hlink><a:folHlink><a:srgbClr val="800080"/></a:folHlink></a:clrScheme><a:fontScheme name="GryShelf"><a:majorFont><a:latin typeface="Calibri Light"/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/></a:minorFont></a:fontScheme><a:fmtScheme name="GryShelf"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>' % a,
    })
    zwrite("stress.pptx", files)

if __name__ == "__main__":
    make_xlsx(); make_docx(); make_pdf(); make_pptx()
    print("stress fixtures in", OUT)
