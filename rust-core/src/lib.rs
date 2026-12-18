// GryShelf Rust core: zip + OOXML/EPUB parsing, bookmaker. Hard caps everywhere.
use std::collections::HashMap;
use std::io::Read;

pub const MAX_ENTRIES: usize = 4096;
pub const MAX_ENTRY: u64 = 64 * 1024 * 1024;
pub const MAX_TOTAL: u64 = 256 * 1024 * 1024;

// ---------- zip ----------
#[derive(Clone, Debug)]
pub struct Entry { pub name: String, pub method: u16, pub comp: u64, pub uncomp: u64, pub local_off: u64 }
pub struct Zip { data: Vec<u8>, pub entries: Vec<Entry> }

fn u16le(d: &[u8], o: usize) -> u16 { u16::from_le_bytes([d[o], d[o + 1]]) }
fn u32le(d: &[u8], o: usize) -> u32 { u32::from_le_bytes([d[o], d[o + 1], d[o + 2], d[o + 3]]) }

impl Zip {
    pub fn open(path: &str) -> Result<Zip, String> {
        let data = std::fs::read(path).map_err(|e| format!("read: {e}"))?;
        if data.len() > 512 * 1024 * 1024 { return Err("file too large".into()); }
        Self::from_bytes(data)
    }
    pub fn from_bytes(data: Vec<u8>) -> Result<Zip, String> {
        if data.len() < 22 { return Err("not a zip".into()); }
        // find EOCD
        let mut eocd = None;
        let start = data.len().saturating_sub(22 + 65536);
        for i in (start..=data.len() - 22).rev() {
            if &data[i..i + 4] == b"PK\x05\x06" { eocd = Some(i); break; }
        }
        let eocd = eocd.ok_or("no end-of-central-directory")?;
        let count = u16le(&data, eocd + 10) as usize;
        if count > MAX_ENTRIES { return Err(format!("too many entries: {count}")); }
        let mut off = u32le(&data, eocd + 16) as usize;
        let mut entries = Vec::new();
        let mut total: u64 = 0;
        for _ in 0..count {
            if off + 46 > data.len() || &data[off..off + 4] != b"PK\x01\x02" { return Err("bad central directory".into()); }
            let method = u16le(&data, off + 10);
            let comp = u32le(&data, off + 20) as u64;
            let uncomp = u32le(&data, off + 24) as u64;
            let nlen = u16le(&data, off + 28) as usize;
            let elen = u16le(&data, off + 30) as usize;
            let clen = u16le(&data, off + 32) as usize;
            let local_off = u32le(&data, off + 42) as u64;
            if off + 46 + nlen > data.len() { return Err("truncated name".into()); }
            let name = String::from_utf8_lossy(&data[off + 46..off + 46 + nlen]).into_owned();
            if uncomp > MAX_ENTRY { return Err(format!("entry too large: {name}")); }
            total = total.saturating_add(uncomp);
            if total > MAX_TOTAL { return Err("declared uncompressed total too large (zip bomb guard)".into()); }
            if comp > 0 && uncomp / comp.max(1) > 200 && uncomp > 10 * 1024 * 1024 {
                return Err(format!("suspicious compression ratio: {name}"));
            }
            entries.push(Entry { name, method, comp, uncomp, local_off });
            off += 46 + nlen + elen + clen;
        }
        Ok(Zip { data, entries })
    }
    pub fn read(&self, name: &str) -> Result<Vec<u8>, String> {
        let e = self.entries.iter().find(|e| e.name == name)
            .or_else(|| self.entries.iter().find(|e| e.name.eq_ignore_ascii_case(name)))
            .ok_or_else(|| format!("entry not found: {name}"))?;
        self.read_entry(e)
    }
    pub fn read_entry(&self, e: &Entry) -> Result<Vec<u8>, String> {
        let off = e.local_off as usize;
        if off + 30 > self.data.len() || &self.data[off..off + 4] != b"PK\x03\x04" { return Err("bad local header".into()); }
        let nlen = u16le(&self.data, off + 26) as usize;
        let elen = u16le(&self.data, off + 28) as usize;
        let start = off + 30 + nlen + elen;
        let end = start + e.comp as usize;
        if end > self.data.len() { return Err("truncated entry data".into()); }
        let raw = &self.data[start..end];
        let out = match e.method {
            0 => raw.to_vec(),
            8 => {
                let mut dec = flate2::read::DeflateDecoder::new(raw);
                let mut buf = Vec::with_capacity((e.uncomp as usize).min(MAX_ENTRY as usize));
                let mut limited = (&mut dec).take(MAX_ENTRY + 1);
                limited.read_to_end(&mut buf).map_err(|x| format!("inflate: {x}"))?;
                if buf.len() as u64 > MAX_ENTRY { return Err("inflated entry exceeds cap".into()); }
                buf
            }
            m => return Err(format!("unsupported compression method {m}")),
        };
        Ok(out)
    }
    pub fn read_text(&self, name: &str) -> Result<String, String> {
        Ok(String::from_utf8_lossy(&self.read(name)?).into_owned())
    }
    pub fn has(&self, name: &str) -> bool { self.entries.iter().any(|e| e.name == name) }
}

// ---------- text / xml helpers ----------
pub fn decode_entities(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(i) = rest.find('&') {
        out.push_str(&rest[..i]);
        let tail = &rest[i..];
        if let Some(end) = tail.find(';').filter(|&e| e <= 12) {
            let ent = &tail[1..end];
            let rep: Option<String> = match ent {
                "amp" => Some("&".into()), "lt" => Some("<".into()), "gt" => Some(">".into()),
                "quot" => Some("\"".into()), "apos" => Some("'".into()), "nbsp" => Some("\u{00a0}".into()),
                _ if ent.starts_with("#x") || ent.starts_with("#X") =>
                    u32::from_str_radix(&ent[2..], 16).ok().and_then(char::from_u32).map(|c| c.to_string()),
                _ if ent.starts_with('#') =>
                    ent[1..].parse::<u32>().ok().and_then(char::from_u32).map(|c| c.to_string()),
                _ => None,
            };
            if let Some(r) = rep { out.push_str(&r); rest = &tail[end + 1..]; continue; }
        }
        out.push('&'); rest = &tail[1..];
    }
    out.push_str(rest); out
}
pub fn strip_tags(s: &str) -> String {
    let mut out = String::new(); let mut in_tag = false;
    for c in s.chars() {
        match c { '<' => in_tag = true, '>' => in_tag = false, _ if !in_tag => out.push(c), _ => {} }
    }
    decode_entities(&out)
}
/// attribute value from a tag string like `<item id="x" href='y'/>`
pub fn attr(tag: &str, name: &str) -> Option<String> {
    for q in ['"', '\''] {
        let pat = format!("{name}={q}");
        if let Some(i) = tag.find(&pat) {
            // ensure name is not suffix of longer attr (e.g. xml:id vs id is ok to match id part? require boundary)
            let before = if i == 0 { ' ' } else { tag[..i].chars().last().unwrap() };
            if before.is_alphanumeric() || before == '-' || before == '_' { continue; }
            let rest = &tag[i + pat.len()..];
            if let Some(e) = rest.find(q) { return Some(decode_entities(&rest[..e])); }
        }
    }
    None
}
/// all `<local ...>` tags (namespace prefix ignored) as raw tag strings
pub fn tags<'a>(xml: &'a str, local: &str) -> Vec<&'a str> {
    let mut out = Vec::new(); let mut rest = xml;
    while let Some(i) = rest.find('<') {
        let tail = &rest[i..];
        if let Some(e) = tail.find('>') {
            let tag = &tail[..=e];
            let inner = tag.trim_start_matches('<').trim_start_matches('/');
            let name = inner.split(|c: char| c.is_whitespace() || c == '/' || c == '>').next().unwrap_or("");
            let lname = name.rsplit(':').next().unwrap_or(name);
            if lname == local && !tag.starts_with("</") { out.push(tag); }
            rest = &tail[e + 1..];
        } else { break; }
    }
    out
}
/// inner text of first `<local>...</local>`
pub fn inner_text(xml: &str, local: &str) -> Option<String> {
    let mut rest = xml;
    while let Some(i) = rest.find('<') {
        let tail = &rest[i..];
        let e = tail.find('>')?;
        let tag = &tail[..=e];
        let inner = tag.trim_start_matches('<');
        let name = inner.split(|c: char| c.is_whitespace() || c == '/' || c == '>').next().unwrap_or("");
        if name.rsplit(':').next() == Some(local) && !tag.ends_with("/>") {
            let after = &tail[e + 1..];
            // find matching close (no nesting assumed for leaf-ish elements; handle simple nesting count)
            let mut depth = 1usize; let mut scan = after;
            loop {
                let lt = scan.find('<')?;
                let t = &scan[lt..];
                let te = t.find('>')?;
                let ttag = &t[..=te];
                let tname = ttag.trim_start_matches('<').trim_start_matches('/')
                    .split(|c: char| c.is_whitespace() || c == '/' || c == '>').next().unwrap_or("");
                if tname.rsplit(':').next() == Some(local) {
                    if ttag.starts_with("</") { depth -= 1; if depth == 0 {
                        return Some(strip_tags(&after[..after.len() - scan.len() + lt]).trim().to_string());
                    } } else if !ttag.ends_with("/>") { depth += 1; }
                }
                scan = &t[te + 1..];
            }
        }
        rest = &tail[e + 1..];
    }
    None
}
/// split xml into chunks each starting at `<local` open tag, ending before next sibling open or parent close approximation:
/// returns (open_tag, inner_xml) using depth counting on same local name.
pub fn elements(xml: &str, local: &str) -> Vec<(String, String)> {
    let mut out = Vec::new(); let mut rest = xml;
    while let Some(i) = rest.find('<') {
        let tail = &rest[i..];
        let Some(e) = tail.find('>') else { break };
        let tag = &tail[..=e];
        let name = tag.trim_start_matches('<').trim_start_matches('/')
            .split(|c: char| c.is_whitespace() || c == '/' || c == '>').next().unwrap_or("");
        if name.rsplit(':').next() == Some(local) && !tag.starts_with("</") {
            if tag.ends_with("/>") { out.push((tag.to_string(), String::new())); rest = &tail[e + 1..]; continue; }
            let after = &tail[e + 1..];
            let mut depth = 1usize; let mut scan = after; let mut found = None;
            while let Some(lt) = scan.find('<') {
                let t = &scan[lt..]; let Some(te) = t.find('>') else { break };
                let ttag = &t[..=te];
                let tname = ttag.trim_start_matches('<').trim_start_matches('/')
                    .split(|c: char| c.is_whitespace() || c == '/' || c == '>').next().unwrap_or("");
                if tname.rsplit(':').next() == Some(local) {
                    if ttag.starts_with("</") { depth -= 1; if depth == 0 { found = Some(after.len() - scan.len() + lt); break; } }
                    else if !ttag.ends_with("/>") { depth += 1; }
                }
                scan = &t[te + 1..];
            }
            match found {
                Some(end) => { out.push((tag.to_string(), after[..end].to_string())); rest = &after[end..]; }
                None => break,
            }
        } else { rest = &tail[e + 1..]; }
    }
    out
}

// ---------- json out ----------
pub fn jesc(s: &str) -> String {
    let mut o = String::with_capacity(s.len() + 2);
    for c in s.chars() {
        match c {
            '"' => o.push_str("\\\""), '\\' => o.push_str("\\\\"),
            '\n' => o.push_str("\\n"), '\r' => o.push_str("\\r"), '\t' => o.push_str("\\t"),
            c if (c as u32) < 0x20 => o.push_str(&format!("\\u{:04x}", c as u32)),
            c => o.push(c),
        }
    }
    o
}
pub fn jstr(s: &str) -> String { format!("\"{}\"", jesc(s)) }
pub fn jerr(e: &str) -> String { format!("{{\"error\":{}}}", jstr(e)) }

// ---------- epub ----------
fn resolve(base_dir: &str, href: &str) -> String {
    let href = href.split('#').next().unwrap_or(href);
    let decoded = percent_decode(href);
    if decoded.starts_with('/') { return decoded.trim_start_matches('/').to_string(); }
    let mut parts: Vec<&str> = if base_dir.is_empty() { vec![] } else { base_dir.split('/').collect() };
    for p in decoded.split('/') {
        match p { "" | "." => {}, ".." => { parts.pop(); }, x => parts.push(x) }
    }
    parts.join("/")
}
pub fn percent_decode(s: &str) -> String {
    let b = s.as_bytes(); let mut out = Vec::new(); let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Ok(v) = u8::from_str_radix(&s[i + 1..i + 3], 16) { out.push(v); i += 3; continue; }
        }
        out.push(b[i]); i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}
fn dir_of(p: &str) -> String { p.rfind('/').map(|i| p[..i].to_string()).unwrap_or_default() }

pub fn epub_meta(path: &str) -> String {
    match epub_meta_inner(path) { Ok(s) => s, Err(e) => jerr(&e) }
}
fn epub_meta_inner(path: &str) -> Result<String, String> {
    let z = Zip::open(path)?;
    let container = z.read_text("META-INF/container.xml")?;
    let opf_path = tags(&container, "rootfile").first()
        .and_then(|t| attr(t, "full-path")).ok_or("no rootfile in container.xml")?;
    let opf = z.read_text(&opf_path)?;
    let base = dir_of(&opf_path);
    let title = inner_text(&opf, "title").unwrap_or_default();
    let author = inner_text(&opf, "creator").unwrap_or_default();
    // manifest
    let mut items: HashMap<String, (String, String, String)> = HashMap::new(); // id -> href, media, props
    for t in tags(&opf, "item") {
        if let (Some(id), Some(href)) = (attr(t, "id"), attr(t, "href")) {
            items.insert(id, (resolve(&base, &href), attr(t, "media-type").unwrap_or_default(), attr(t, "properties").unwrap_or_default()));
        }
    }
    // cover: properties=cover-image, else meta name=cover content=id, else first image named cover
    let mut cover = String::new();
    for (_, (href, _, props)) in &items { if props.contains("cover-image") { cover = href.clone(); } }
    if cover.is_empty() {
        for t in tags(&opf, "meta") {
            if attr(t, "name").as_deref() == Some("cover") {
                if let Some(id) = attr(t, "content") { if let Some((h, _, _)) = items.get(&id) { cover = h.clone(); } }
            }
        }
    }
    if cover.is_empty() {
        if let Some(e) = z.entries.iter().find(|e| {
            let n = e.name.to_lowercase();
            n.contains("cover") && (n.ends_with(".jpg") || n.ends_with(".jpeg") || n.ends_with(".png") || n.ends_with(".webp"))
        }) { cover = e.name.clone(); }
    }
    // spine
    let mut spine = Vec::new();
    for t in tags(&opf, "itemref") {
        if let Some(id) = attr(t, "idref") {
            if let Some((href, _, _)) = items.get(&id) { spine.push(href.clone()); }
        }
    }
    if spine.is_empty() { return Err("empty spine (DRM or malformed EPUB?)".into()); }
    // chapter titles: try nav/ncx labels by href, else first heading text lazily skipped (Kotlin shows Chapter N)
    let spine_json: Vec<String> = spine.iter().enumerate()
        .map(|(i, h)| format!("{{\"href\":{},\"title\":{}}}", jstr(h), jstr(&format!("Chapter {}", i + 1)))).collect();
    Ok(format!("{{\"title\":{},\"author\":{},\"cover\":{},\"spine\":[{}]}}",
        jstr(&title), jstr(&author), jstr(&cover), spine_json.join(",")))
}

pub fn sanitize_html(html: &str) -> String {
    // remove script/style/iframe/object/embed/form blocks and on* attrs, javascript: urls
    let mut s = html.to_string();
    for tag in ["script", "style", "iframe", "object", "embed", "form", "link", "meta", "base"] {
        loop {
            let lower = s.to_lowercase();
            let Some(i) = lower.find(&format!("<{tag}")) else { break };
            let close = format!("</{tag}>");
            if let Some(j) = lower[i..].find(&close) {
                s.replace_range(i..i + j + close.len(), "");
            } else if let Some(j) = s[i..].find('>') {
                s.replace_range(i..i + j + 1, "");
            } else { break; }
        }
    }
    // strip event handler attributes and javascript: hrefs (simple scan)
    let mut out = String::with_capacity(s.len());
    let mut rest = s.as_str();
    while let Some(i) = rest.find('<') {
        out.push_str(&rest[..i]);
        let tail = &rest[i..];
        let Some(e) = tail.find('>') else { out.push_str(tail); rest = ""; break };
        let mut tag = tail[..=e].to_string();
        // remove onxxx=... attributes
        loop {
            let lower = tag.to_lowercase();
            let mut removed = false;
            for pat in [" on", "\ton"] {
                if let Some(p) = lower.find(pat) {
                    // find = then quoted/unquoted value
                    if let Some(eq) = tag[p..].find('=') {
                        let vstart = p + eq + 1;
                        let vend = if tag[vstart..].starts_with('"') {
                            tag[vstart + 1..].find('"').map(|x| vstart + 1 + x + 1)
                        } else if tag[vstart..].starts_with('\'') {
                            tag[vstart + 1..].find('\'').map(|x| vstart + 1 + x + 1)
                        } else {
                            tag[vstart..].find(|c: char| c.is_whitespace() || c == '>').map(|x| vstart + x)
                        };
                        if let Some(vend) = vend { tag.replace_range(p..vend, ""); removed = true; break; }
                    }
                }
            }
            if !removed { break; }
        }
        if tag.to_lowercase().contains("javascript:") {
            tag = tag.replace("javascript:", "blocked:").replace("JavaScript:", "blocked:");
        }
        out.push_str(&tag);
        rest = &tail[e + 1..];
    }
    out.push_str(rest);
    out
}

pub fn epub_chapter(path: &str, href: &str) -> String {
    match Zip::open(path).and_then(|z| z.read_text(href)) {
        Ok(html) => {
            // extract body if present
            let body = inner_raw(&html, "body").unwrap_or(html);
            sanitize_html(&body)
        }
        Err(e) => format!("<p>Could not read chapter: {}</p>", jesc(&e)),
    }
}
fn inner_raw(xml: &str, local: &str) -> Option<String> {
    elements(xml, local).into_iter().next().map(|(_, inner)| inner)
}

pub fn extract_entry(path: &str, entry: &str, out: &str) -> bool {
    // traversal guard on entry name and output is app-chosen cache path
    if entry.contains("..") || entry.starts_with('/') || entry.contains('\\') { return false; }
    match Zip::open(path).and_then(|z| z.read(entry)) {
        Ok(bytes) => std::fs::write(out, bytes).is_ok(),
        Err(_) => false,
    }
}

// ---------- docx ----------
pub fn docx_json(path: &str) -> String {
    match docx_inner(path) { Ok(s) => s, Err(e) => jerr(&e) }
}
fn docx_inner(path: &str) -> Result<String, String> {
    let z = Zip::open(path)?;
    let xml = z.read_text("word/document.xml")?;
    let mut blocks: Vec<String> = Vec::new();
    // walk top-level: paragraphs and tables in document order by scanning positions
    let mut pos = 0usize;
    let bytes = xml.as_str();
    while pos < bytes.len() {
        let next_p = find_open(bytes, pos, "p");
        let next_tbl = find_open(bytes, pos, "tbl");
        let (kind, start) = match (next_p, next_tbl) {
            (Some(p), Some(t)) => if p < t { ("p", p) } else { ("tbl", t) },
            (Some(p), None) => ("p", p),
            (None, Some(t)) => ("tbl", t),
            (None, None) => break,
        };
        let Some((open_tag, inner, end)) = element_at(bytes, start, kind) else { break };
        let _ = open_tag;
        if kind == "tbl" {
            let mut rows_json = Vec::new();
            for (_, tr) in elements(&inner, "tr") {
                let mut cells = Vec::new();
                for (_, tc) in elements(&tr, "tc") {
                    let texts: Vec<String> = elements(&tc, "p").iter().map(|(_, p)| para_text(p)).collect();
                    cells.push(jstr(&texts.join("\n")));
                }
                rows_json.push(format!("[{}]", cells.join(",")));
            }
            blocks.push(format!("{{\"kind\":\"table\",\"rows\":[{}]}}", rows_json.join(",")));
        } else {
            let style = elements(&inner, "pStyle").first()
                .and_then(|(t, _)| attr(t, "val")).unwrap_or_default();
            let is_list = inner.contains("numPr") || style.to_lowercase().contains("list");
            let kind_s = if style.to_lowercase().starts_with("heading1") || style == "Title" { "h1" }
                else if style.to_lowercase().starts_with("heading2") { "h2" }
                else if style.to_lowercase().starts_with("heading") { "h3" }
                else if is_list { "li" } else { "p" };
            let runs = para_runs(&inner);
            if !runs.is_empty() {
                blocks.push(format!("{{\"kind\":{},\"runs\":[{}]}}", jstr(kind_s), runs.join(",")));
            }
        }
        pos = end;
        if blocks.len() > 20000 { break; }
    }
    Ok(format!("{{\"blocks\":[{}]}}", blocks.join(",")))
}
fn find_open(xml: &str, from: usize, local: &str) -> Option<usize> {
    let mut rest = &xml[from..]; let mut base = from;
    while let Some(i) = rest.find('<') {
        let tail = &rest[i..];
        let name = tail.trim_start_matches('<')
            .split(|c: char| c.is_whitespace() || c == '/' || c == '>').next().unwrap_or("");
        if name.rsplit(':').next() == Some(local) && !tail.starts_with("</") {
            // avoid matching pStyle/pPr when looking for p: exact local already ensures that
            return Some(base + i);
        }
        base += i + 1; rest = &xml[base..];
    }
    None
}
fn element_at(xml: &str, start: usize, local: &str) -> Option<(String, String, usize)> {
    let tail = &xml[start..];
    let e = tail.find('>')?;
    let open = tail[..=e].to_string();
    if open.ends_with("/>") { return Some((open, String::new(), start + e + 1)); }
    let after = &tail[e + 1..];
    let mut depth = 1usize; let mut scan = after;
    while let Some(lt) = scan.find('<') {
        let t = &scan[lt..]; let te = t.find('>')?;
        let ttag = &t[..=te];
        let tname = ttag.trim_start_matches('<').trim_start_matches('/')
            .split(|c: char| c.is_whitespace() || c == '/' || c == '>').next().unwrap_or("");
        if tname.rsplit(':').next() == Some(local) {
            if ttag.starts_with("</") { depth -= 1; if depth == 0 {
                let inner_end = after.len() - scan.len() + lt;
                return Some((open, after[..inner_end].to_string(), start + e + 1 + inner_end + te + 1));
            } } else if !ttag.ends_with("/>") { depth += 1; }
        }
        scan = &t[te + 1..];
    }
    None
}
fn para_text(p_inner: &str) -> String {
    elements(p_inner, "t").iter().map(|(_, t)| strip_tags(t)).collect::<Vec<_>>().join("")
}
fn para_runs(p_inner: &str) -> Vec<String> {
    let mut runs = Vec::new();
    for (_, r) in elements(p_inner, "r") {
        let text: String = {
            let mut s = String::new();
            // t, tab, br in order: simple scan
            let mut rest = r.as_str();
            while let Some(i) = rest.find('<') {
                let tail = &rest[i..]; let Some(e) = tail.find('>') else { break };
                let tag = &tail[..=e];
                let name = tag.trim_start_matches('<').trim_start_matches('/')
                    .split(|c: char| c.is_whitespace() || c == '/' || c == '>').next().unwrap_or("");
                match name.rsplit(':').next() {
                    Some("t") if !tag.starts_with("</") && !tag.ends_with("/>") => {
                        if let Some(close) = tail[e + 1..].find("</") {
                            s.push_str(&decode_entities(&tail[e + 1..e + 1 + close]));
                        }
                    }
                    Some("tab") => s.push('\t'),
                    Some("br") => s.push('\n'),
                    _ => {}
                }
                rest = &tail[e + 1..];
            }
            s
        };
        if text.is_empty() { continue; }
        let rpr = inner_raw(&r, "rPr").unwrap_or_default();
        let b = has_toggle(&rpr, "b"); let i = has_toggle(&rpr, "i"); let u = rpr.contains(":u ") || rpr.contains("<w:u") || rpr.contains("<u ");
        let size = tags(&rpr, "sz").first().and_then(|t| attr(t, "val"))
            .and_then(|v| v.parse::<f32>().ok()).map(|v| v / 2.0).unwrap_or(0.0);
        runs.push(format!("{{\"text\":{},\"b\":{},\"i\":{},\"u\":{},\"size\":{}}}",
            jstr(&text), b, i, u, size));
    }
    // hyperlink-wrapped runs fallback
    if runs.is_empty() {
        let t = para_text(p_inner);
        if !t.trim().is_empty() { runs.push(format!("{{\"text\":{},\"b\":false,\"i\":false,\"u\":false,\"size\":0}}", jstr(&t))); }
    }
    runs
}
fn has_toggle(rpr: &str, local: &str) -> bool {
    for t in tags(rpr, local) {
        if let Some(v) = attr(t, "val") { if v == "false" || v == "0" || v == "off" { return false; } }
        return true;
    }
    false
}

// ---------- xlsx ----------
pub fn xlsx_json(path: &str) -> String {
    match xlsx_inner(path) { Ok(s) => s, Err(e) => jerr(&e) }
}
fn col_index(cell_ref: &str) -> usize {
    let mut n = 0usize;
    for c in cell_ref.chars() {
        if c.is_ascii_alphabetic() { n = n * 26 + (c.to_ascii_uppercase() as usize - 'A' as usize + 1); } else { break; }
    }
    n.saturating_sub(1)
}
fn xlsx_inner(path: &str) -> Result<String, String> {
    let z = Zip::open(path)?;
    // shared strings
    let mut shared: Vec<String> = Vec::new();
    if z.has("xl/sharedStrings.xml") {
        let ss = z.read_text("xl/sharedStrings.xml")?;
        for (_, si) in elements(&ss, "si") {
            shared.push(elements(&si, "t").iter().map(|(_, t)| strip_tags(t)).collect::<Vec<_>>().join(""));
            if shared.len() > 200_000 { break; }
        }
    }
    let wb = z.read_text("xl/workbook.xml")?;
    let rels = z.read_text("xl/_rels/workbook.xml.rels").unwrap_or_default();
    let mut rel_map: HashMap<String, String> = HashMap::new();
    for t in tags(&rels, "Relationship") {
        if let (Some(id), Some(target)) = (attr(t, "Id"), attr(t, "Target")) {
            rel_map.insert(id, resolve("xl", &target));
        }
    }
    let mut sheets_json = Vec::new();
    for t in tags(&wb, "sheet") {
        let name = attr(t, "name").unwrap_or_else(|| "Sheet".into());
        let rid = attr(t, "id").unwrap_or_default(); // r:id -> attr() boundary check: ':' allowed? before='r' alphanumeric -> skipped; handle below
        let rid = if rid.is_empty() {
            // manual r:id extraction
            t.find("r:id=\"").map(|i| {
                let rest = &t[i + 6..]; rest[..rest.find('"').unwrap_or(0)].to_string()
            }).unwrap_or_default()
        } else { rid };
        let sheet_path = rel_map.get(&rid).cloned()
            .unwrap_or_else(|| format!("xl/worksheets/sheet{}.xml", sheets_json.len() + 1));
        let xml = match z.read_text(&sheet_path) { Ok(x) => x, Err(_) => continue };
        let mut rows_json = Vec::new();
        for (_, row) in elements(&xml, "row") {
            let mut cells: Vec<String> = Vec::new();
            for (ctag, c) in elements(&row, "c") {
                let r = attr(&ctag, "r").unwrap_or_default();
                let idx = col_index(&r).min(63);
                while cells.len() <= idx { cells.push(jstr("")); }
                let ty = attr(&ctag, "t").unwrap_or_default();
                let v = inner_text(&c, "v").unwrap_or_default();
                let val = match ty.as_str() {
                    "s" => v.parse::<usize>().ok().and_then(|i| shared.get(i).cloned()).unwrap_or_default(),
                    "inlineStr" => elements(&c, "t").iter().map(|(_, t)| strip_tags(t)).collect::<Vec<_>>().join(""),
                    "b" => if v == "1" { "TRUE".into() } else { "FALSE".into() },
                    "str" | "e" => v,
                    _ => v,
                };
                cells[idx] = jstr(&val);
            }
            while cells.last().map(|c| c == "\"\"").unwrap_or(false) { cells.pop(); }
            rows_json.push(format!("[{}]", cells.join(",")));
            if rows_json.len() >= 2000 { break; }
        }
        sheets_json.push(format!("{{\"name\":{},\"rows\":[{}]}}", jstr(&name), rows_json.join(",")));
        if sheets_json.len() >= 32 { break; }
    }
    if sheets_json.is_empty() { return Err("no sheets found".into()); }
    Ok(format!("{{\"sheets\":[{}]}}", sheets_json.join(",")))
}

// ---------- pptx ----------
pub fn pptx_json(path: &str) -> String {
    match pptx_inner(path) { Ok(s) => s, Err(e) => jerr(&e) }
}
fn pptx_inner(path: &str) -> Result<String, String> {
    let z = Zip::open(path)?;
    let mut slide_names: Vec<String> = z.entries.iter().map(|e| e.name.clone())
        .filter(|n| n.starts_with("ppt/slides/slide") && n.ends_with(".xml")).collect();
    slide_names.sort_by_key(|n| {
        n.trim_start_matches("ppt/slides/slide").trim_end_matches(".xml").parse::<usize>().unwrap_or(0)
    });
    if slide_names.is_empty() { return Err("no slides found".into()); }
    let mut slides = Vec::new();
    for name in slide_names.iter().take(500) {
        let xml = z.read_text(name)?;
        // paragraphs a:p -> text runs a:t joined
        let mut texts = Vec::new();
        for (_, p) in elements(&xml, "p") {
            let t: String = elements(&p, "t").iter().map(|(_, x)| strip_tags(x)).collect::<Vec<_>>().join("");
            if !t.trim().is_empty() { texts.push(jstr(t.trim())); }
        }
        // images via slide rels
        let rel_name = format!("ppt/slides/_rels/{}.rels", name.rsplit('/').next().unwrap_or(""));
        let mut images = Vec::new();
        if let Ok(rels) = z.read_text(&rel_name) {
            for t in tags(&rels, "Relationship") {
                let ty = attr(t, "Type").unwrap_or_default();
                if ty.ends_with("/image") {
                    if let Some(target) = attr(t, "Target") {
                        images.push(jstr(&resolve("ppt/slides", &target)));
                    }
                }
            }
        }
        slides.push(format!("{{\"texts\":[{}],\"images\":[{}]}}", texts.join(","), images.join(",")));
    }
    Ok(format!("{{\"slides\":[{}]}}", slides.join(",")))
}

// ---------- bookmaker ----------
pub struct Chapter { pub title: String, pub body: String }
fn xesc(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}
fn crc32(data: &[u8]) -> u32 {
    let mut table = [0u32; 256];
    for i in 0..256u32 { let mut c = i; for _ in 0..8 { c = if c & 1 != 0 { 0xEDB88320 ^ (c >> 1) } else { c >> 1 }; } table[i as usize] = c; }
    let mut crc = 0xFFFFFFFFu32;
    for &b in data { crc = table[((crc ^ b as u32) & 0xFF) as usize] ^ (crc >> 8); }
    crc ^ 0xFFFFFFFF
}
fn zip_write(entries: &[(String, Vec<u8>, bool)]) -> Vec<u8> {
    // (name, data, stored?) stored for mimetype, deflate others
    let mut out: Vec<u8> = Vec::new();
    let mut central: Vec<u8> = Vec::new();
    for (name, data, stored) in entries {
        let (method, comp): (u16, Vec<u8>) = if *stored { (0, data.clone()) } else {
            use std::io::Write;
            let mut enc = flate2::write::DeflateEncoder::new(Vec::new(), flate2::Compression::default());
            let _ = enc.write_all(data);
            (8, enc.finish().unwrap_or_default())
        };
        let crc = crc32(data);
        let offset = out.len() as u32;
        let mut lh = Vec::new();
        lh.extend_from_slice(b"PK\x03\x04");
        lh.extend_from_slice(&20u16.to_le_bytes()); lh.extend_from_slice(&0x0800u16.to_le_bytes());
        lh.extend_from_slice(&method.to_le_bytes());
        lh.extend_from_slice(&0u16.to_le_bytes()); lh.extend_from_slice(&0x21u16.to_le_bytes());
        lh.extend_from_slice(&crc.to_le_bytes());
        lh.extend_from_slice(&(comp.len() as u32).to_le_bytes());
        lh.extend_from_slice(&(data.len() as u32).to_le_bytes());
        lh.extend_from_slice(&(name.len() as u16).to_le_bytes());
        lh.extend_from_slice(&0u16.to_le_bytes());
        lh.extend_from_slice(name.as_bytes());
        out.extend_from_slice(&lh); out.extend_from_slice(&comp);
        let mut ch = Vec::new();
        ch.extend_from_slice(b"PK\x01\x02");
        ch.extend_from_slice(&20u16.to_le_bytes()); ch.extend_from_slice(&20u16.to_le_bytes());
        ch.extend_from_slice(&0x0800u16.to_le_bytes());
        ch.extend_from_slice(&method.to_le_bytes());
        ch.extend_from_slice(&0u16.to_le_bytes()); ch.extend_from_slice(&0x21u16.to_le_bytes());
        ch.extend_from_slice(&crc.to_le_bytes());
        ch.extend_from_slice(&(comp.len() as u32).to_le_bytes());
        ch.extend_from_slice(&(data.len() as u32).to_le_bytes());
        ch.extend_from_slice(&(name.len() as u16).to_le_bytes());
        ch.extend_from_slice(&0u16.to_le_bytes()); ch.extend_from_slice(&0u16.to_le_bytes());
        ch.extend_from_slice(&0u16.to_le_bytes()); ch.extend_from_slice(&0u16.to_le_bytes());
        ch.extend_from_slice(&0u32.to_le_bytes());
        ch.extend_from_slice(&offset.to_le_bytes());
        ch.extend_from_slice(name.as_bytes());
        central.extend_from_slice(&ch);
    }
    let cd_off = out.len() as u32;
    out.extend_from_slice(&central);
    let mut eo = Vec::new();
    eo.extend_from_slice(b"PK\x05\x06");
    eo.extend_from_slice(&0u16.to_le_bytes()); eo.extend_from_slice(&0u16.to_le_bytes());
    eo.extend_from_slice(&(entries.len() as u16).to_le_bytes());
    eo.extend_from_slice(&(entries.len() as u16).to_le_bytes());
    eo.extend_from_slice(&(central.len() as u32).to_le_bytes());
    eo.extend_from_slice(&cd_off.to_le_bytes());
    eo.extend_from_slice(&0u16.to_le_bytes());
    out.extend_from_slice(&eo);
    out
}
pub fn make_epub(title: &str, author: &str, chapters: &[Chapter], cover: Option<(Vec<u8>, String)>, out_path: &str) -> Result<(), String> {
    if chapters.is_empty() { return Err("no chapters".into()); }
    let uid = format!("urn:gryshelf:{}:{}", title.len(), chapters.len());
    let mut manifest = String::new(); let mut spine = String::new(); let mut nav_items = String::new();
    let mut files: Vec<(String, Vec<u8>, bool)> = vec![
        ("mimetype".into(), b"application/epub+zip".to_vec(), true),
        ("META-INF/container.xml".into(),
         b"<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>".to_vec(), false),
    ];
    for (i, ch) in chapters.iter().enumerate() {
        let id = format!("ch{}", i + 1);
        manifest.push_str(&format!("<item id=\"{id}\" href=\"{id}.xhtml\" media-type=\"application/xhtml+xml\"/>"));
        spine.push_str(&format!("<itemref idref=\"{id}\"/>"));
        nav_items.push_str(&format!("<li><a href=\"{id}.xhtml\">{}</a></li>", xesc(&ch.title)));
        let paras: String = ch.body.split("\n\n").map(|p| {
            format!("<p>{}</p>", xesc(p.trim()).replace('\n', "<br/>"))
        }).collect();
        let xhtml = format!("<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>{}</title></head><body><h1>{}</h1>{}</body></html>",
            xesc(&ch.title), xesc(&ch.title), paras);
        files.push((format!("OEBPS/{id}.xhtml"), xhtml.into_bytes(), false));
    }
    let cover_meta = if let Some((bytes, ext)) = cover {
        manifest.push_str(&format!("<item id=\"cover\" href=\"cover.{ext}\" media-type=\"image/{}\" properties=\"cover-image\"/>",
            if ext == "jpg" { "jpeg" } else { &ext }));
        files.push((format!("OEBPS/cover.{ext}"), bytes, false));
        "<meta name=\"cover\" content=\"cover\"/>".to_string()
    } else { String::new() };
    manifest.push_str("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>");
    let nav = format!("<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>Contents</title></head><body><nav epub:type=\"toc\"><ol>{nav_items}</ol></nav></body></html>");
    files.push(("OEBPS/nav.xhtml".into(), nav.into_bytes(), false));
    let opf = format!("<?xml version=\"1.0\" encoding=\"utf-8\"?><package xmlns=\"http://www.idpf.org/2007/opf\" unique-identifier=\"uid\" version=\"3.0\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"uid\">{uid}</dc:identifier><dc:title>{}</dc:title><dc:creator>{}</dc:creator><dc:language>en</dc:language>{cover_meta}</metadata><manifest>{manifest}</manifest><spine>{spine}</spine></package>",
        xesc(title), xesc(author));
    files.push(("OEBPS/content.opf".into(), opf.into_bytes(), false));
    let bytes = zip_write(&files);
    std::fs::write(out_path, bytes).map_err(|e| format!("write epub: {e}"))
}

// mini JSON parser for bookmaker spec {title,author,coverPath,chapters:[{title,body}]}
#[derive(Debug, Clone)]
enum J { S(String), A(Vec<J>), O(Vec<(String, J)>), Other }
fn parse_json(s: &str) -> Option<J> {
    let b: Vec<char> = s.chars().collect();
    let mut i = 0usize;
    fn ws(b: &[char], i: &mut usize) { while *i < b.len() && b[*i].is_whitespace() { *i += 1; } }
    fn val(b: &[char], i: &mut usize) -> Option<J> {
        ws(b, i);
        match *b.get(*i)? {
            '"' => {
                *i += 1; let mut out = String::new();
                while *i < b.len() {
                    match b[*i] {
                        '"' => { *i += 1; return Some(J::S(out)); }
                        '\\' => {
                            *i += 1;
                            match *b.get(*i)? {
                                'n' => out.push('\n'), 't' => out.push('\t'), 'r' => out.push('\r'),
                                '"' => out.push('"'), '\\' => out.push('\\'), '/' => out.push('/'),
                                'u' => {
                                    let hex: String = b.get(*i + 1..*i + 5)?.iter().collect();
                                    let cp = u32::from_str_radix(&hex, 16).ok()?;
                                    // surrogate pair
                                    if (0xD800..0xDC00).contains(&cp) {
                                        if b.get(*i + 5) == Some(&'\\') && b.get(*i + 6) == Some(&'u') {
                                            let hex2: String = b.get(*i + 7..*i + 11)?.iter().collect();
                                            let lo = u32::from_str_radix(&hex2, 16).ok()?;
                                            let c = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                                            out.push(char::from_u32(c).unwrap_or('\u{fffd}'));
                                            *i += 10;
                                        } else { out.push('\u{fffd}'); *i += 4; }
                                    } else { out.push(char::from_u32(cp).unwrap_or('\u{fffd}')); *i += 4; }
                                }
                                c => out.push(c),
                            }
                            *i += 1;
                        }
                        c => { out.push(c); *i += 1; }
                    }
                }
                None
            }
            '[' => {
                *i += 1; let mut items = Vec::new();
                loop {
                    ws(b, i);
                    if b.get(*i) == Some(&']') { *i += 1; return Some(J::A(items)); }
                    items.push(val(b, i)?);
                    ws(b, i);
                    if b.get(*i) == Some(&',') { *i += 1; }
                }
            }
            '{' => {
                *i += 1; let mut items = Vec::new();
                loop {
                    ws(b, i);
                    if b.get(*i) == Some(&'}') { *i += 1; return Some(J::O(items)); }
                    let k = match val(b, i)? { J::S(s) => s, _ => return None };
                    ws(b, i);
                    if b.get(*i) != Some(&':') { return None; }
                    *i += 1;
                    let v = val(b, i)?;
                    items.push((k, v));
                    ws(b, i);
                    if b.get(*i) == Some(&',') { *i += 1; }
                }
            }
            _ => {
                while *i < b.len() && !matches!(b[*i], ',' | ']' | '}' | ' ' | '\n') { *i += 1; }
                Some(J::Other)
            }
        }
    }
    val(&b, &mut i)
}
fn jget<'a>(j: &'a J, key: &str) -> Option<&'a J> {
    if let J::O(items) = j { items.iter().find(|(k, _)| k == key).map(|(_, v)| v) } else { None }
}
fn jstr_of(j: Option<&J>) -> String {
    match j { Some(J::S(s)) => s.clone(), _ => String::new() }
}
pub fn make_epub_from_spec(spec: &str, out_path: &str) -> String {
    let Some(root) = parse_json(spec) else { return jerr("bad spec json") };
    let title = jstr_of(jget(&root, "title"));
    let author = jstr_of(jget(&root, "author"));
    let cover_path = jstr_of(jget(&root, "coverPath"));
    let mut chapters = Vec::new();
    if let Some(J::A(items)) = jget(&root, "chapters") {
        for it in items {
            chapters.push(Chapter { title: jstr_of(jget(it, "title")), body: jstr_of(jget(it, "body")) });
        }
    }
    let cover = if cover_path.is_empty() { None } else {
        std::fs::read(&cover_path).ok().map(|bytes| {
            let ext = cover_path.rsplit('.').next().unwrap_or("jpg").to_lowercase();
            let ext = if ["jpg", "jpeg", "png", "webp"].contains(&ext.as_str()) { ext } else { "jpg".into() };
            (bytes, if ext == "jpeg" { "jpg".into() } else { ext })
        })
    };
    match make_epub(&title, &author, &chapters, cover, out_path) {
        Ok(()) => "{\"ok\":true}".into(),
        Err(e) => jerr(&e),
    }
}

// ---------- JNI ----------
#[cfg(target_os = "android")]
mod jni_bridge {
    use super::*;
    use jni::objects::{JClass, JString};
    use jni::sys::{jboolean, jstring};
    use jni::JNIEnv;
    fn get(env: &mut JNIEnv, s: &JString) -> String {
        env.get_string(s).map(|v| v.into()).unwrap_or_default()
    }
    fn ret(env: &mut JNIEnv, s: String) -> jstring {
        env.new_string(s).map(|v| v.into_raw()).unwrap_or(std::ptr::null_mut())
    }
    #[no_mangle] pub extern "system" fn Java_com_grimm_gryshelf_Native_nativeVersion(mut env: JNIEnv, _c: JClass) -> jstring {
        ret(&mut env, format!("gryshelf-core {}", env!("CARGO_PKG_VERSION")))
    }
    #[no_mangle] pub extern "system" fn Java_com_grimm_gryshelf_Native_nativeEpubMeta(mut env: JNIEnv, _c: JClass, p: JString) -> jstring {
        let p = get(&mut env, &p); ret(&mut env, epub_meta(&p))
    }
    #[no_mangle] pub extern "system" fn Java_com_grimm_gryshelf_Native_nativeEpubChapter(mut env: JNIEnv, _c: JClass, p: JString, h: JString) -> jstring {
        let (p, h) = (get(&mut env, &p), get(&mut env, &h)); ret(&mut env, epub_chapter(&p, &h))
    }
    #[no_mangle] pub extern "system" fn Java_com_grimm_gryshelf_Native_nativeExtractEntry(mut env: JNIEnv, _c: JClass, p: JString, e: JString, o: JString) -> jboolean {
        let (p, e, o) = (get(&mut env, &p), get(&mut env, &e), get(&mut env, &o));
        extract_entry(&p, &e, &o) as jboolean
    }
    #[no_mangle] pub extern "system" fn Java_com_grimm_gryshelf_Native_nativeDocx(mut env: JNIEnv, _c: JClass, p: JString) -> jstring {
        let p = get(&mut env, &p); ret(&mut env, docx_json(&p))
    }
    #[no_mangle] pub extern "system" fn Java_com_grimm_gryshelf_Native_nativeXlsx(mut env: JNIEnv, _c: JClass, p: JString) -> jstring {
        let p = get(&mut env, &p); ret(&mut env, xlsx_json(&p))
    }
    #[no_mangle] pub extern "system" fn Java_com_grimm_gryshelf_Native_nativePptx(mut env: JNIEnv, _c: JClass, p: JString) -> jstring {
        let p = get(&mut env, &p); ret(&mut env, pptx_json(&p))
    }
    #[no_mangle] pub extern "system" fn Java_com_grimm_gryshelf_Native_nativeMakeEpub(mut env: JNIEnv, _c: JClass, s: JString, o: JString) -> jstring {
        let (s, o) = (get(&mut env, &s), get(&mut env, &o)); ret(&mut env, make_epub_from_spec(&s, &o))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn entities_and_tags() {
        assert_eq!(decode_entities("a &amp; b &#65; &#x42;"), "a & b A B");
        assert_eq!(strip_tags("<p>hi <b>there</b></p>"), "hi there");
    }
    #[test]
    fn sanitize_kills_script_and_handlers() {
        let h = sanitize_html("<p onclick=\"x()\">hi</p><script>alert(1)</script><a href=\"javascript:evil()\">x</a>");
        assert!(!h.contains("script")); assert!(!h.contains("onclick")); assert!(!h.contains("javascript:"));
        assert!(h.contains("hi"));
    }
    #[test]
    fn bookmaker_roundtrip() {
        let dir = std::env::temp_dir().join("gryshelf_test.epub");
        let ch = vec![Chapter { title: "One".into(), body: "Hello & <world>.\n\nSecond para.".into() },
                      Chapter { title: "Two".into(), body: "End.".into() }];
        make_epub("Test & Title", "Author", &ch, None, dir.to_str().unwrap()).unwrap();
        let meta = epub_meta(dir.to_str().unwrap());
        assert!(meta.contains("Test & Title"), "{meta}");
        assert!(meta.contains("OEBPS/ch1.xhtml"), "{meta}");
        let html = epub_chapter(dir.to_str().unwrap(), "OEBPS/ch1.xhtml");
        assert!(html.contains("Hello &amp; &lt;world&gt;"), "{html}");
    }
    #[test]
    fn zip_bomb_guard() {
        // entry declaring huge uncomp in central dir must be rejected at open
        let mut z = zip_write(&[("a.txt".into(), b"hi".to_vec(), true)]);
        // patch uncomp size in central directory
        let pos = z.windows(4).position(|w| w == b"PK\x01\x02").unwrap();
        z[pos + 24..pos + 28].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(Zip::from_bytes(z).is_err());
    }
    #[test]
    fn traversal_guard() {
        assert!(!extract_entry("/nonexistent", "../etc/passwd", "/tmp/x"));
    }
}
