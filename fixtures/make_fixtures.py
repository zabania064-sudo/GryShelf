import zipfile, os
os.chdir(os.path.dirname(os.path.abspath(__file__)))
def z(name, files):
    with zipfile.ZipFile(name,'w',zipfile.ZIP_DEFLATED) as f:
        for k,v in files.items(): f.writestr(k,v)
z('sample.docx',{'word/document.xml':'<?xml version="1.0"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>'
 '<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Chapter &amp; One</w:t></w:r></w:p>'
 '<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Bold </w:t></w:r><w:r><w:t>plain</w:t></w:r></w:p>'
 '<w:tbl><w:tr><w:tc><w:p><w:r><w:t>A1</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>B1</w:t></w:r></w:p></w:tc></w:tr></w:tbl>'
 '</w:body></w:document>'})
z('sample.xlsx',{
 'xl/workbook.xml':'<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Grades" sheetId="1" r:id="rId1"/></sheets></workbook>',
 'xl/_rels/workbook.xml.rels':'<Relationships><Relationship Id="rId1" Type="x/worksheet" Target="worksheets/sheet1.xml"/></Relationships>',
 'xl/sharedStrings.xml':'<sst><si><t>Name</t></si><si><t>Grimm</t></si></sst>',
 'xl/worksheets/sheet1.xml':'<worksheet><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1"><v>95</v></c></row><row r="2"><c r="A2" t="s"><v>1</v></c><c r="C2"><f>B1+5</f><v>100</v></c></row></sheetData></worksheet>'})
z('sample.pptx',{
 'ppt/slides/slide1.xml':'<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:p><a:r><a:t>Title Slide</a:t></a:r></a:p><a:p><a:r><a:t>Bullet one</a:t></a:r></a:p></p:sld>',
 'ppt/slides/slide2.xml':'<p:sld xmlns:a="x"><a:p><a:r><a:t>Second</a:t></a:r></a:p></p:sld>'})
# minimal pdf
objs=[b"<< /Type /Catalog /Pages 2 0 R >>",b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
 b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
 b"<< /Length 44 >>\nstream\nBT /F1 24 Tf 72 720 Td (Hello GryShelf) Tj ET\nendstream",
 b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]
out=b"%PDF-1.4\n"; offs=[]
for i,o in enumerate(objs,1):
    offs.append(len(out)); out+=b"%d 0 obj\n"%i+o+b"\nendobj\n"
x=len(out); out+=b"xref\n0 6\n0000000000 65535 f \n"
for o in offs: out+=b"%010d 00000 n \n"%o
out+=b"trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF"%x
open('sample.pdf','wb').write(out)
print(os.listdir('.'))
