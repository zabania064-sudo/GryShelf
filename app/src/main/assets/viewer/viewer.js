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
// Reader chrome (v0.5): auto-hide 1.2s, scroll hides immediately,
// center-tap toggles bottom bar + Kotlin top bar together (bridge event).
// Visible buttons remain the primary path (HCI-14); bar interaction re-arms.
let chromeVisible = true, hideTimer;
function setChrome(v, emitIt = true){
  chromeVisible = v;
  bar.classList.toggle('hide', !v);
  if (emitIt) emit({kind:'chrome', visible:v});
  clearTimeout(hideTimer);
  if (v) hideTimer = setTimeout(()=>{
    if (!panel.classList.contains('open') && !$('searchRow').classList.contains('open'))
      setChrome(false);
  }, 1200);
}
function poke(){ setChrome(true); }
bar.addEventListener('pointerdown', ()=>poke(), {passive:true});
let lastScrollY = 0, scrollTick = false;
window.addEventListener('scroll', ()=>{
  if (scrollTick) return; scrollTick = true;
  requestAnimationFrame(()=>{ scrollTick = false;
    if (Math.abs(window.scrollY - lastScrollY) > 24 && chromeVisible) setChrome(false);
    lastScrollY = window.scrollY; });
}, {passive:true});
poke();
$('themeBtn').onclick = ()=>{ theme=(theme+1)%3; document.body.className=['','sepia','black'][theme];
  $('themeBtn').classList.toggle('on', theme>0); poke(); };
$('bright').oninput = e=>{ document.body.style.filter = 'brightness(' + (e.target.value/100) + ')'; };
$('snapBtn').onclick = ()=>{ snap=!snap; $('snapBtn').classList.toggle('on',snap);
  docEl.style.scrollSnapType = snap ? 'y mandatory' : ''; document.body.classList.toggle('snap', snap); poke(); };
$('searchBtn').onclick = ()=>{ $('searchRow').classList.toggle('open'); if($('searchRow').classList.contains('open')) $('q').focus(); poke(); };
$('outlineBtn').onclick = ()=>{ panel.classList.toggle('open'); poke(); };
let goTo = i=>{}, applyZoom = ()=>{};
$('prev').onclick = ()=>goTo(cur-1); $('next').onclick = ()=>goTo(cur+1);
$('scrub').oninput = e=>goTo(parseInt(e.target.value));
$('zIn').onclick = ()=>{ zoom=Math.min(3,zoom*1.25); applyZoom(); poke(); };
$('zOut').onclick = ()=>{ zoom=Math.max(.4,zoom/1.25); applyZoom(); poke(); };
$('fit').onclick = ()=>{ zoom=1; applyZoom(); poke(); };
$('rotBtn').onclick = ()=>{ rotation=(rotation+90)%360; applyZoom(); poke(); };
// Gestures: pinch = CSS transform preview (<100ms), commit on release with
// debounced visible-only re-render. Double-tap zoom to point-ish (center
// anchored). Single center-tap toggles chrome. Buttons are equivalents.
const pointers = new Map();
let pinchStart = 0, pinchRatio = 1, downAt = 0, downX = 0, downY = 0, moved = false;
function previewTransform(ratio){
  docEl.style.willChange = 'transform';
  docEl.style.transformOrigin = '50% ' + (window.scrollY + innerHeight/2) + 'px';
  docEl.style.transform = 'scale(' + ratio + ')';
}
function clearPreview(){ docEl.style.transform = ''; docEl.style.willChange = ''; }
docEl.addEventListener('pointerdown', e=>{
  pointers.set(e.pointerId, {x:e.clientX, y:e.clientY});
  if (pointers.size === 1){ downAt = Date.now(); downX = e.clientX; downY = e.clientY; moved = false; }
  if (pointers.size === 2){
    const [a,b] = [...pointers.values()];
    pinchStart = Math.hypot(a.x-b.x, a.y-b.y); pinchRatio = 1;
  }
}, {passive:true});
docEl.addEventListener('pointermove', e=>{
  if (!pointers.has(e.pointerId)) return;
  pointers.set(e.pointerId, {x:e.clientX, y:e.clientY});
  if (Math.hypot(e.clientX-downX, e.clientY-downY) > 12) moved = true;
  if (pointers.size === 2 && pinchStart > 0){
    const [a,b] = [...pointers.values()];
    pinchRatio = Math.hypot(a.x-b.x, a.y-b.y) / pinchStart;
    previewTransform(Math.max(.4, Math.min(3, pinchRatio)));
  }
}, {passive:true});
let lastTap = 0;
function endPointer(e){
  const wasPinch = pointers.size === 2;
  pointers.delete(e.pointerId);
  if (wasPinch && pinchStart > 0){
    zoom = Math.max(.4, Math.min(3, zoom * pinchRatio));
    pinchStart = 0; applyZoom(); // clears preview, debounced re-render
    return;
  }
  if (pointers.size > 0 || moved || Date.now() - downAt > 350) return;
  const now = Date.now();
  if (now - lastTap < 300){ // double-tap zoom
    zoom = zoom > 1.2 ? 1 : 1.8; applyZoom(); lastTap = 0; return;
  }
  lastTap = now;
  // single tap: center third toggles chrome (delayed past double-tap window)
  const x = e.clientX;
  if (x > innerWidth/3 && x < innerWidth*2/3){
    setTimeout(()=>{ if (lastTap === now) setChrome(!chromeVisible); }, 310);
  }
}
docEl.addEventListener('pointerup', endPointer, {passive:true});
docEl.addEventListener('pointercancel', e=>{ pointers.delete(e.pointerId); pinchStart = 0; clearPreview(); }, {passive:true});
window.GS = { goTo: i=>goTo(i), setChrome: v=>setChrome(!!v, false) };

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
  // pages, lazy render. Perf (v0.5): canvas cap 5 alive, stale renders
  // cancelled, DPR cap 1.5, rootMargin 300px, text layer only current page
  // deferred to idle, zoom = transform preview + debounced visible-only
  // re-raster (never clear-all). Offscreen >2 pages away are destroyed.
  const holders=[];
  const firstPage = await pdf.getPage(1);
  const firstVp = firstPage.getViewport({scale:1, rotation});
  const pageAspect = firstVp.height / firstVp.width;
  function holderWidth(){ return Math.min(docEl.clientWidth-16, 900) * Math.min(zoom,2); }
  for(let i=0;i<total;i++){ const d=document.createElement('div'); d.className='pdfpage';
    d.dataset.i=i; if(snap) d.style.scrollSnapAlign='start';
    d.style.width = holderWidth()+'px'; d.style.height = (holderWidth()*pageAspect)+'px';
    docEl.appendChild(d); holders.push(d); }
  const rendered = new Map(); // i -> {canvas, task, zoom, rotation, done}
  const canvasPool = [];
  const MAX_CANVASES = 5;
  function destroy(i){
    const r = rendered.get(i); if (!r) return;
    if (r.task) { try { r.task.cancel(); } catch(e){} }
    if (r.canvas){ r.canvas.width = 0; r.canvas.height = 0; r.canvas.remove();
      if (canvasPool.length < MAX_CANVASES) canvasPool.push(r.canvas); }
    holders[i].querySelectorAll('.textLayer').forEach(t=>t.remove());
    rendered.delete(i);
  }
  function evict(keep){
    for (const i of [...rendered.keys()])
      if (i !== keep && Math.abs(i - cur) > 2) destroy(i);
    while (rendered.size >= MAX_CANVASES){
      let far = -1, farDist = -1;
      for (const i of rendered.keys()) if (i !== keep && Math.abs(i-cur) > farDist){ far = i; farDist = Math.abs(i-cur); }
      if (far < 0) break; destroy(far);
    }
  }
  async function render(i){
    const existing = rendered.get(i);
    if (existing && existing.zoom === zoom && existing.rotation === rotation) return;
    if (existing) destroy(i);
    evict(i);
    const entry = {canvas:null, task:null, zoom, rotation, done:false};
    rendered.set(i, entry);
    try {
      const page = await pdf.getPage(i+1);
      if (rendered.get(i) !== entry) return; // superseded while loading
      const base = page.getViewport({scale:1, rotation});
      const scale = holderWidth() / base.width;
      const vp = page.getViewport({scale, rotation});
      const dpr = Math.min(devicePixelRatio||1, 1.5);
      const holder = holders[i];
      holder.style.width = vp.width+'px'; holder.style.height = vp.height+'px';
      const canvas = canvasPool.pop() || document.createElement('canvas');
      canvas.width = Math.floor(vp.width*dpr); canvas.height = Math.floor(vp.height*dpr);
      entry.canvas = canvas; holder.appendChild(canvas);
      entry.task = page.render({canvasContext:canvas.getContext('2d'), viewport:vp,
        transform: dpr!==1 ? [dpr,0,0,dpr,0,0] : null});
      await entry.task.promise;
      entry.done = true;
      // text layer: current page only, deferred to idle
      const idle = window.requestIdleCallback || (cb=>setTimeout(cb, 300));
      idle(async ()=>{
        if (i !== cur || rendered.get(i) !== entry) return;
        try{ const tl=document.createElement('div'); tl.className='textLayer';
          holders[i].appendChild(tl);
          const tc = await page.getTextContent();
          const layer = new pdfjs.TextLayer({textContentSource:tc, container:tl, viewport:vp});
          await layer.render();
        }catch(e){/* text layer optional */}
      });
    } catch(e){
      if (e && e.name === 'RenderingCancelledException') return;
      if (rendered.get(i) === entry) rendered.delete(i);
    }
  }
  const io = new IntersectionObserver(es=>{ es.forEach(en=>{
    const i=parseInt(en.target.dataset.i);
    if(en.isIntersecting){ render(i); if(Math.abs(i-cur)<=1 || en.intersectionRatio>.5) setPage(i,total); }
    else if (Math.abs(i-cur) > 2) destroy(i);
  }); }, {rootMargin:'300px'});
  holders.forEach(h=>io.observe(h));
  goTo = i=>{ i=Math.max(0,Math.min(total-1,i)); setPage(i,total);
    holders[i].scrollIntoView({behavior:'instant', block:'start'}); render(i); };
  let zoomTimer;
  applyZoom = ()=>{
    clearPreview();
    // resize placeholders immediately (layout), re-raster visible only, debounced
    holders.forEach(h=>{ if (!rendered.has(parseInt(h.dataset.i))){
      h.style.width = holderWidth()+'px'; h.style.height = (holderWidth()*pageAspect)+'px'; }});
    clearTimeout(zoomTimer);
    zoomTimer = setTimeout(()=>{
      const visible = [];
      holders.forEach((h,i)=>{ const r=h.getBoundingClientRect();
        if (r.bottom > -300 && r.top < innerHeight + 300) visible.push(i);
        else if (rendered.has(i)) destroy(i); }); // stale zoom offscreen: drop, lazy later
      visible.forEach(i=>render(i));
      if (!visible.includes(cur)) render(cur);
    }, 180);
  };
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
  // Resize watchdog (checker SEV3): WebView viewport changes (chrome
  // show/hide, rotation) can clear canvas backing stores while the entry
  // still reads done/connected at the same zoom+rotation, so render()'s
  // early return would keep the white page. Force destroy+render of every
  // visible holder (destroy removes the entry, bypassing that return).
  let resizeTimer;
  window.addEventListener('resize', ()=>{
    clearTimeout(resizeTimer);
    resizeTimer = setTimeout(()=>{
      const visible = [];
      holders.forEach((h,i)=>{ const r=h.getBoundingClientRect();
        if (r.bottom > -300 && r.top < innerHeight + 300) visible.push(i); });
      if (!visible.includes(cur)) visible.push(cur);
      visible.forEach(i=>{ destroy(i); render(i); });
    }, 180);
  }, {passive:true});
  setPage(Math.min(startPos,total-1), total);
  if(startPos>0) setTimeout(()=>goTo(startPos), 60); else render(0);
  setTimeout(()=>{ render(cur); if (cur+1<total) render(cur+1); }, 600);
}

async function openDocx(){
  const data = await bytes(); msg.style.display='none';
  if (!window.docx || !window.docx.renderAsync) throw new Error('docx engine unavailable');
  await window.docx.renderAsync(data, docEl, null,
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

async function openXlsx(){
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

async function openPptx(){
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
  else if(type==='DOCX') await openDocx();
  else if(type==='XLSX') await openXlsx();
  else if(type==='PPTX') await openPptx();
  else fail(new Error('unsupported type '+type));
  emit({kind:'ready', total});
}catch(e){ fail(e); } })();
