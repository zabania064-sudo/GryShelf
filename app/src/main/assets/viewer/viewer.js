// GryShelf viewer glue — own code. Engines: pdf.js (Apache-2.0), docx-preview
// (Apache-2.0), SheetJS CE (Apache-2.0), @aiden0z/pptx-renderer (Apache-2.0), JSZip (MIT).
const qs = new URLSearchParams(location.search);
const type = qs.get('type') || 'PDF';
const startPos = parseInt((qs.get('pos') || '0').split('/')[0]) || 0;
const $ = id => document.getElementById(id);
const docEl = $('doc'), msg = $('msg'), bar = $('bar'), panel = $('panel');
let cur = startPos, total = 0, zoom = 1, theme = 0, rotation = 0, snap = false;
function emit(o){ try{ GryShelf.event(JSON.stringify(o)); }catch(e){} }
function setPage(c, t){ cur = c; if (t) total = t;
  $('page').textContent = total ? (cur+1) + ' / ' + total : '–';
  const s = $('scrub'); s.max = Math.max(0, total-1); s.value = cur;
  emit({kind:'position', pos: cur + '/' + total, label: (type==='PPTX'?'Slide ':'Page ') + (cur+1)});
}
function fail(e){ msg.style.display='block'; msg.textContent = 'Could not open this document. ' + (e && e.message ? e.message : e) + ' — try Open in… from the top bar.'; emit({kind:'error', message:String(e&&e.message||e)}); }
// auto-hide chrome: tap toggles (visible buttons remain the primary path, HCI-14)
let hideTimer; function poke(){ bar.classList.remove('hide'); clearTimeout(hideTimer);
  hideTimer = setTimeout(()=>{ if(!panel.classList.contains('open')) bar.classList.add('hide'); }, 3500); }
document.addEventListener('pointerdown', e=>{ if(!bar.contains(e.target) && !panel.contains(e.target)) poke(); });
poke();
$('themeBtn').onclick = ()=>{ theme=(theme+1)%3; document.body.className=['','sepia','black'][theme];
  $('themeBtn').classList.toggle('on', theme>0); poke(); };
$('bright').oninput = e=>{ document.body.style.filter = 'brightness(' + (e.target.value/100) + ')'; };
$('snapBtn').onclick = ()=>{ snap=!snap; $('snapBtn').classList.toggle('on',snap);
  docEl.style.scrollSnapType = snap ? 'y mandatory' : ''; poke(); };
$('searchBtn').onclick = ()=>{ $('searchRow').classList.toggle('open'); if($('searchRow').classList.contains('open')) $('q').focus(); poke(); };
$('outlineBtn').onclick = ()=>{ panel.classList.toggle('open'); poke(); };
let goTo = i=>{}, applyZoom = ()=>{};
$('prev').onclick = ()=>goTo(cur-1); $('next').onclick = ()=>goTo(cur+1);
$('scrub').oninput = e=>goTo(parseInt(e.target.value));
$('zIn').onclick = ()=>{ zoom=Math.min(3,zoom*1.25); applyZoom(); poke(); };
$('zOut').onclick = ()=>{ zoom=Math.max(.4,zoom/1.25); applyZoom(); poke(); };
$('fit').onclick = ()=>{ zoom=1; applyZoom(); poke(); };
$('rotBtn').onclick = ()=>{ rotation=(rotation+90)%360; applyZoom(); poke(); };
// double-tap zoom (visible +/- equivalents above)
let lastTap=0; docEl.addEventListener('pointerup', e=>{ const now=Date.now();
  if(now-lastTap<300){ zoom = zoom>1.2?1:1.8; applyZoom(); } lastTap=now; });
window.GS = { goTo: i=>goTo(i) };

async function bytes(){ const r = await fetch('/doc'); if(!r.ok) throw new Error('file unavailable'); return await r.arrayBuffer(); }

async function pdf(){
  const pdfjs = await import('./pdf.min.mjs');
  pdfjs.GlobalWorkerOptions.workerSrc = './pdf.worker.min.mjs';
  const data = await bytes();
  const task = pdfjs.getDocument({data, isEvalSupported:false, disableAutoFetch:true});
  task.onPassword = (update, reason)=>{
    const pw = prompt(reason===2 ? 'Wrong password. Try again:' : 'This PDF is password-protected. Password:');
    if(pw===null){ fail(new Error('password required')); } else update(pw);
  };
  const pdf = await task.promise;
  total = pdf.numPages; msg.style.display='none';
  const meta = await pdf.getMetadata().catch(()=>null);
  if(meta && meta.info) emit({kind:'info', title:meta.info.Title||'', pages:total});
  // outline
  const outline = await pdf.getOutline().catch(()=>null);
  panel.innerHTML = '<b>Contents</b>' + (outline && outline.length ? '' : '<p style="color:var(--mut)">No contents in this PDF.</p>');
  const addItems = (items, depth)=>{ (items||[]).forEach(it=>{
    const a=document.createElement('a'); a.textContent='  '.repeat(depth)+it.title; a.href='#';
    a.onclick=async ev=>{ ev.preventDefault(); panel.classList.remove('open');
      try{ const dest = typeof it.dest==='string' ? await pdf.getDestination(it.dest) : it.dest;
        if(dest){ const idx = await pdf.getPageIndex(dest[0]); goTo(idx); } }catch(e){} };
    panel.appendChild(a); addItems(it.items, depth+1); }); };
  addItems(outline, 0);
  // pages, lazy render
  const holders=[];
  for(let i=0;i<total;i++){ const d=document.createElement('div'); d.className='pdfpage';
    d.dataset.i=i; if(snap) d.style.scrollSnapAlign='start'; docEl.appendChild(d); holders.push(d); }
  const rendered=new Set();
  async function render(i){
    if(rendered.has(i)) return; rendered.add(i);
    const page = await pdf.getPage(i+1);
    const base = page.getViewport({scale:1, rotation});
    const w = Math.min(docEl.clientWidth-16, 900) * Math.min(zoom,2);
    const scale = w / base.width;
    const vp = page.getViewport({scale, rotation});
    const dpr = Math.min(devicePixelRatio||1, 2);
    const holder = holders[i];
    holder.style.width = vp.width+'px'; holder.style.height = vp.height+'px';
    const canvas=document.createElement('canvas');
    canvas.width=vp.width*dpr; canvas.height=vp.height*dpr;
    holder.appendChild(canvas);
    await page.render({canvasContext:canvas.getContext('2d'), viewport:vp,
      transform: dpr!==1 ? [dpr,0,0,dpr,0,0] : null}).promise;
    try{ const tl=document.createElement('div'); tl.className='textLayer'; holder.appendChild(tl);
      const tc = await page.getTextContent();
      const layer = new pdfjs.TextLayer({textContentSource:tc, container:tl, viewport:vp});
      await layer.render();
    }catch(e){/* text layer optional */}
  }
  const io = new IntersectionObserver(es=>{ es.forEach(en=>{
    const i=parseInt(en.target.dataset.i);
    if(en.isIntersecting){ render(i); if(Math.abs(i-cur)<=1 || en.intersectionRatio>.5) setPage(i,total); }
  }); }, {rootMargin:'600px'});
  holders.forEach(h=>io.observe(h));
  goTo = i=>{ i=Math.max(0,Math.min(total-1,i)); setPage(i,total);
    holders[i].scrollIntoView({behavior:'instant', block:'start'}); render(i); };
  applyZoom = ()=>{ rendered.clear(); holders.forEach(h=>h.innerHTML='');
    holders.forEach((h,i)=>{ const r=h.getBoundingClientRect();
      if(r.bottom>-600 && r.top<innerHeight+600) render(i); }); goTo(cur); };
  // search
  let hits=[], hitIdx=-1;
  async function search(){
    const q=$('q').value.trim().toLowerCase(); hits=[]; hitIdx=-1;
    if(!q){ $('qCount').textContent=''; return; }
    $('qCount').textContent='…';
    for(let i=0;i<total;i++){ const page=await pdf.getPage(i+1);
      const tc=await page.getTextContent();
      const text=tc.items.map(x=>x.str).join(' ').toLowerCase();
      let at=0; while((at=text.indexOf(q,at))>=0){ hits.push(i); at+=q.length; } }
    $('qCount').textContent = hits.length ? hits.length+' matches' : 'no matches';
    if(hits.length){ hitIdx=0; goTo(hits[0]); }
  }
  $('q').addEventListener('change', search);
  $('qNext').onclick=()=>{ if(hits.length){ hitIdx=(hitIdx+1)%hits.length; goTo(hits[hitIdx]); $('qCount').textContent=(hitIdx+1)+' / '+hits.length; } };
  $('qPrev').onclick=()=>{ if(hits.length){ hitIdx=(hitIdx-1+hits.length)%hits.length; goTo(hits[hitIdx]); $('qCount').textContent=(hitIdx+1)+' / '+hits.length; } };
  setPage(Math.min(startPos,total-1), total);
  if(startPos>0) setTimeout(()=>goTo(startPos), 60); else render(0);
}

async function docx(){
  const data = await bytes(); msg.style.display='none';
  await docx.renderAsync(data, docEl, null,
    {breakPages:true, renderHeaders:true, renderFooters:true, ignoreWidth:false, ignoreHeight:false, useBase64URL:true});
  const pages = docEl.querySelectorAll('section.docx');
  total = Math.max(1, pages.length);
  const io=new IntersectionObserver(es=>es.forEach(en=>{ if(en.isIntersecting)
    setPage([...pages].indexOf(en.target), total); }),{threshold:.3});
  pages.forEach(p=>io.observe(p));
  goTo=i=>{ i=Math.max(0,Math.min(total-1,i)); setPage(i,total); pages[i].scrollIntoView(); };
  applyZoom=()=>{ docEl.style.zoom=zoom; };
  panel.innerHTML='<b>Contents</b><p style="color:var(--mut)">Use search, or scroll. Headings keep Word styling.</p>';
  setPage(Math.min(startPos,total-1),total); if(startPos>0) goTo(startPos);
  wireTextSearch();
}

async function xlsx(){
  const data = await bytes(); msg.style.display='none';
  const wb = XLSX.read(data, {type:'array', cellStyles:true});
  total = wb.SheetNames.length;
  const tabs=document.createElement('div'); tabs.className='tabs'; docEl.appendChild(tabs);
  const host=document.createElement('div'); host.style.overflow='auto'; docEl.appendChild(host);
  function show(i){
    [...tabs.children].forEach((b,j)=>b.classList.toggle('on',j===i));
    const ws = wb.Sheets[wb.SheetNames[i]];
    host.innerHTML = XLSX.utils.sheet_to_html(ws, {id:'sheet', editable:false})
      .replace('<table','<table class="sheet"');
    setPage(i,total);
  }
  wb.SheetNames.forEach((n,i)=>{ const b=document.createElement('button'); b.textContent=n;
    b.onclick=()=>show(i); tabs.appendChild(b); });
  goTo=i=>show(Math.max(0,Math.min(total-1,i)));
  applyZoom=()=>{ host.style.zoom=zoom; };
  panel.innerHTML='<b>Sheets</b>'; wb.SheetNames.forEach((n,i)=>{const a=document.createElement('a');a.href='#';a.dataset.i=i;a.textContent=n;panel.appendChild(a);});
  panel.querySelectorAll('a').forEach(a=>a.onclick=e=>{e.preventDefault();panel.classList.remove('open');show(parseInt(a.dataset.i));});
  show(Math.min(startPos,total-1));
  wireTextSearch();
}

async function pptx(){
  const data = await bytes(); msg.style.display='none';
  const {PptxViewer} = await import('./pptx-renderer.browser.es.js');
  const viewer = new PptxViewer(docEl, {fitMode:'contain', lazyMedia:true, lazySlides:true,
    externalMedia:'block', pdfjs:false,
    onSlideChange:i=>setPage(i, viewer.slideCount||total)});
  await viewer.open(data, {renderMode:'list', listOptions:{windowed:true, initialSlides:3, overscanViewport:1}});
  total = viewer.slideCount; setPage(Math.min(startPos,total-1), total);
  goTo=i=>viewer.goToSlide(Math.max(0,Math.min(total-1,i)));
  applyZoom=()=>viewer.setZoom(Math.round(zoom*100));
  panel.innerHTML='<b>Slides</b><p style="color:var(--mut)">'+total+' slides. Scrub below or scroll.</p>';
  if(startPos>0) goTo(startPos);
  $('q').addEventListener('change', ()=>{
    const q=$('q').value.trim(); if(!q) return;
    try{ const r=viewer.searchText(q); $('qCount').textContent=r.length?r.length+' matches':'no matches';
      if(r.length && r[0].slideIndex!=null) goTo(r[0].slideIndex); }catch(e){ $('qCount').textContent=''; }
  });
}

function wireTextSearch(){
  let marks=[], idx=-1;
  $('q').addEventListener('change', ()=>{
    marks.forEach(m=>m.replaceWith(m.textContent)); marks=[]; idx=-1;
    const q=$('q').value.trim(); if(!q){ $('qCount').textContent=''; return; }
    const walker=document.createTreeWalker(docEl, NodeFilter.SHOW_TEXT);
    const nodes=[]; while(walker.nextNode()) nodes.push(walker.currentNode);
    nodes.forEach(n=>{ const at=n.textContent.toLowerCase().indexOf(q.toLowerCase());
      if(at>=0){ const r=document.createRange(); r.setStart(n,at); r.setEnd(n,at+q.length);
        const m=document.createElement('mark'); try{ r.surroundContents(m); marks.push(m);}catch(e){} } });
    $('qCount').textContent = marks.length ? marks.length+' matches' : 'no matches';
    if(marks.length){ idx=0; marks[0].scrollIntoView({block:'center'}); }
  });
  $('qNext').onclick=()=>{ if(marks.length){ idx=(idx+1)%marks.length; marks[idx].scrollIntoView({block:'center'}); } };
  $('qPrev').onclick=()=>{ if(marks.length){ idx=(idx-1+marks.length)%marks.length; marks[idx].scrollIntoView({block:'center'}); } };
}

(async()=>{ try{
  if(type==='PDF') await pdf();
  else if(type==='DOCX') await docx();
  else if(type==='XLSX') await xlsx();
  else if(type==='PPTX') await pptx();
  else fail(new Error('unsupported type '+type));
  emit({kind:'ready', total});
}catch(e){ fail(e); } })();
