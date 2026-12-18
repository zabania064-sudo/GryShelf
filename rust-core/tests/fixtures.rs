use gryshelf_core::*;
fn p(n:&str)->String{ format!("{}/../fixtures/{n}", env!("CARGO_MANIFEST_DIR")) }
#[test] fn docx_fixture(){ let j=docx_json(&p("sample.docx")); assert!(j.contains("Chapter & One"),"{j}"); assert!(j.contains("\"h1\"")); assert!(j.contains("table")); assert!(j.contains("A1")); }
#[test] fn xlsx_fixture(){ let j=xlsx_json(&p("sample.xlsx")); assert!(j.contains("Grades"),"{j}"); assert!(j.contains("Grimm")); assert!(j.contains("100")); }
#[test] fn pptx_fixture(){ let j=pptx_json(&p("sample.pptx")); assert!(j.contains("Title Slide"),"{j}"); assert!(j.contains("Second")); }
