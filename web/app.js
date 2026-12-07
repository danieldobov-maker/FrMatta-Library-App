'use strict';
/* كتابات الأب متى المسكين ومجلة مرقس — public web site (GitHub Pages).
   Everything is static: lists come from data/*.json, full-text search reads the
   SQLite FTS4 index (data/db) in pieces with HTTP range requests (sql.js-httpvfs),
   and the books are shown with Google Drive's viewer. */

const $ = id => document.getElementById(id);
const abs = p => new URL(p, location.href).href;

const CAT_NAME = { books: 'كتب الأب متى', markos: 'مجلة مرقس', about: 'كتب عن الأب متى' };
const MAX_ROWS = 2000;
const BATCH = 50;

const state = {
  tab: 'search', info: null, docs: [], byId: new Map(), lists: {}, outline: {}, filters: {},
  current: null, markosYear: 0, page: 1, view: 'book', hl: '',
  query: '', hits: null, shown: 0, perDoc: null, lastDoc: -1, ms: 0, searchError: ''
};
let rowDoc = null, rowPage = null;   // page row id -> document id / page number
const docRows = new Map();             // document id -> Map(page -> row id)

function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text != null) e.textContent = text;
  return e;
}
const fmt = n => Number(n || 0).toLocaleString('ar-EG');
function mb(b) { return (b / 1048576).toFixed(1) + ' ميجابايت'; }
function normKey(s) { return Norm.mapChars(s || '').replace(/ +/g, ' ').trim(); }
function setStatus(t) { $('status').textContent = t; }

async function getJson(name) {
  const r = await fetch('data/' + name + '?v=' + encodeURIComponent(state.info ? state.info.version : Date.now()));
  if (!r.ok) throw new Error(name + ': ' + r.status);
  return r.json();
}

// ------------------------------------------------------------------ search database
let dbPromise = null;
function getDb() {
  if (!dbPromise) {
    dbPromise = createDbWorker(
      [{ from: 'jsonconfig', configUrl: abs('data/db/config.json?v=' + encodeURIComponent(state.info.version)) }],
      abs('vendor/sqlite.worker.js'), abs('vendor/sql-wasm.wasm')
    ).then(w => w.db);
    dbPromise.catch(() => { dbPromise = null; });
  }
  return dbPromise;
}

async function inflate(bytes) {
  const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('deflate'));
  return new Response(stream).text();
}

async function pageTexts(ids) {
  if (!ids.length) return new Map();
  const db = await getDb();
  const rows = await db.query('SELECT id, z FROM pages WHERE id IN (' + ids.map(() => '?').join(',') + ')', ids);
  const out = new Map();
  await Promise.all(rows.map(async r => out.set(r.id, await inflate(r.z))));
  return out;
}

// ------------------------------------------------------------------ startup
async function init() {
  const r = await fetch('data/info.json', { cache: 'no-cache' });
  state.info = await r.json();
  const [docs, pagemap, outline] = await Promise.all([getJson('docs.json'), getJson('pagemap.json'), getJson('outline.json')]);
  state.docs = docs;
  for (const d of docs) state.byId.set(d.id, d);
  state.outline = outline;
  buildPageMap(pagemap);

  const i = state.info;
  $('subtitle').textContent = `${fmt(i.pages)} صفحة مفهرسة — تاريخ الفهرس ${i.built || ''}`;
  $('welcomeInfo').textContent = `${i.counts.books || 0} كتابًا للأب متى • ${i.counts.markos || 0} مجلدًا لمجلة مرقس • ${i.counts.about || 0} كتب عنه — ${fmt(i.pages)} صفحة يمكن البحث فيها`;
  wire();
  showTab('search');
  fromHash();
  setTimeout(() => getDb().catch(() => {}), 300);   // get the search engine ready
}

function buildPageMap(pagemap) {
  let max = 0;
  for (const [, first, runs] of pagemap) max = Math.max(max, first + runs.reduce((a, r) => a + r[1], 0));
  rowDoc = new Int32Array(max + 1);
  rowPage = new Int32Array(max + 1);
  for (const [doc, first, runs] of pagemap) {
    let id = first;
    let m = docRows.get(doc);
    if (!m) docRows.set(doc, m = new Map());
    for (const [p0, n] of runs) {
      for (let k = 0; k < n; k++, id++) {
        rowDoc[id] = doc;
        rowPage[id] = p0 + k;
        m.set(p0 + k, id);
      }
    }
  }
}

// ------------------------------------------------------------------ wiring
function wire() {
  for (const b of document.querySelectorAll('#tabs button')) b.onclick = () => showTab(b.dataset.tab);
  $('btnSearch').onclick = runSearch;
  $('q').onkeydown = e => { if (e.key === 'Enter') runSearch(); };
  $('phrase').onchange = () => state.query && runSearch();
  $('scope').onchange = () => state.query && runSearch();
  let t = null;
  $('filter').oninput = () => { clearTimeout(t); t = setTimeout(() => { state.filters[state.tab] = $('filter').value; renderTab(); }, 150); };
  $('btnBook').onclick = () => setView('book');
  $('btnText').onclick = () => setView('text');
  $('btnPrev').onclick = () => gotoPage(state.page - 1);
  $('btnNext').onclick = () => gotoPage(state.page + 1);
  $('pageInput').onkeydown = e => { if (e.key === 'Enter') gotoPage(parseInt($('pageInput').value, 10)); };
  $('pageInput').onchange = () => gotoPage(parseInt($('pageInput').value, 10));
  $('btnToc').onclick = () => state.current && state.current.tocPage && gotoPage(state.current.tocPage);
  $('toc').onchange = () => { const p = parseInt($('toc').value, 10); if (p) gotoPage(p); $('toc').value = ''; };
  $('btnBack').onclick = closeReader;
  $('btnHelp').onclick = () => $('help').classList.remove('hidden');
  $('btnHelpClose').onclick = () => $('help').classList.add('hidden');
  $('help').onclick = e => { if (e.target === $('help')) $('help').classList.add('hidden'); };
  window.addEventListener('hashchange', () => { if (location.hash !== lastHash) fromHash(); });
}

// ------------------------------------------------------------------ tabs and lists
function showTab(tab) {
  state.tab = tab;
  for (const b of document.querySelectorAll('#tabs button')) b.classList.toggle('active', b.dataset.tab === tab);
  const isSearch = tab === 'search';
  $('searchBar').classList.toggle('hidden', !isSearch);
  $('searchOpts').classList.toggle('hidden', !isSearch);
  $('filterBar').classList.toggle('hidden', isSearch);
  $('filter').value = state.filters[tab] || '';
  $('filter').placeholder = {
    books: 'تصفية الكتب بالعنوان', about: 'تصفية بالعنوان', markos: 'بحث في عناوين مقالات الأب متى'
  }[tab] || '';
  renderTab();
}

async function loadList(kind) {
  if (!state.lists[kind]) {
    const rows = await getJson('list-' + kind + '.json');
    state.lists[kind] = rows.map(([year, month, mpage, title, author, doc, page, found]) =>
      ({ year, month, mpage, title, author, doc, page, found, k: normKey(title + ' ' + (author || '')) }));
  }
  return state.lists[kind];
}

async function renderTab() {
  const tab = state.tab;
  if (tab === 'search') return renderSearch();
  const f = normKey(state.filters[tab] || '');
  if (tab === 'books' || tab === 'about') {
    const docs = state.docs.filter(d => d.cat === tab && (!f || normKey(d.title).includes(f) || String(d.file).startsWith(f)));
    setStatus(`${docs.length} ${tab === 'books' ? 'كتاب' : 'ملف'}`);
    renderRows(docs.map(d => ({
      title: d.title, sub: `${d.pages} صفحة` + (d.size ? '  •  ' + mb(d.size) : ''),
      click: () => openDoc(d.id, 1, { view: 'book' })
    })));
    return;
  }
  // مجلة مرقس — like the app: years, then Fr. Matta's articles of the chosen year
  setStatus('جارٍ التحميل…');
  let arts;
  try { arts = await loadList('frmatta'); } catch (e) { return setStatus('تعذّر تحميل القائمة'); }
  if (state.tab !== tab) return;
  const vols = state.docs.filter(d => d.cat === 'markos');
  const artRow = a => ({
    title: a.title,
    sub: `${a.month} ${a.year}` + (a.mpage && a.mpage !== '0' ? ` — ص ${a.mpage}` : '') + (a.doc ? '' : '  (المجلد غير متاح)'),
    disabled: !a.doc, click: a.doc ? () => openDoc(a.doc, a.page || 1, { view: 'book' }) : null
  });
  if (f) {
    const rows = arts.filter(a => a.k.includes(f));
    setStatus(`${fmt(rows.length)} مقال للأب متى`);
    return renderRows(rows.slice(0, MAX_ROWS).map(artRow));
  }
  if (state.markosYear) {
    const y = state.markosYear, vol = vols.find(v => v.year === y);
    const rows = [{ title: '→ رجوع لقائمة السنوات', header: true, click: () => { state.markosYear = 0; renderTab(); } }];
    if (vol) rows.push({ title: `📖 فتح مجلد سنة ${y} كاملًا`, sub: `${vol.pages} صفحة`, header: true,
      click: () => openDoc(vol.id, 1, { view: 'book' }) });
    rows.push(...arts.filter(a => a.year === y).map(artRow));
    setStatus(`مجلة مرقس ${y} — مقالات الأب متى`);
    return renderRows(rows);
  }
  const counts = {};
  for (const a of arts) counts[a.year] = (counts[a.year] || 0) + 1;
  setStatus(`${vols.length} مجلد — اختر سنة لعرض مقالات الأب متى`);
  renderRows(vols.map(v => ({ title: 'مجلة مرقس ' + v.year, sub: `${counts[v.year] || 0} مقال للأب متى  •  ${v.pages} صفحة`,
    click: () => { state.markosYear = v.year; renderTab(); } })));
}

function rowElement(r) {
  const div = el('div', 'row-item' + (r.header ? ' header' : '') + (r.disabled ? ' disabled' : ''));
  div.appendChild(el('div', 't', r.title));
  if (r.sub) div.appendChild(el('div', 's', r.sub));
  if (r.snip) {
    const s = el('div', 's');
    s.appendChild(document.createTextNode(r.snip.pre));
    if (r.snip.hit) s.appendChild(el('mark', null, r.snip.hit));
    s.appendChild(document.createTextNode(r.snip.post));
    div.appendChild(s);
  }
  if (r.click) div.onclick = () => {
    for (const x of $('list').querySelectorAll('.selected')) x.classList.remove('selected');
    div.classList.add('selected');
    r.click();
  };
  return div;
}

function renderRows(rows) {
  const list = $('list');
  list.innerHTML = '';
  const frag = document.createDocumentFragment();
  for (const r of rows) frag.appendChild(rowElement(r));
  list.appendChild(frag);
  list.scrollTop = 0;
}

// ------------------------------------------------------------------ search
function snippet(text, query) {
  const targets = Norm.words(query.replace(/\*/g, ' '));
  const prefix = query.includes('*');
  const flat = text.replace(/\n/g, ' ');
  if (!targets.length || !flat) return { pre: flat.slice(0, 220), hit: '', post: '' };
  const first = targets[0];
  const re = /\S+/g;
  let m;
  while ((m = re.exec(flat))) {
    const ws = Norm.words(m[0]);
    if (ws.some(w => w === first || (prefix && w.startsWith(first)))) {
      const s = Math.max(0, m.index - 110), e = Math.min(flat.length, m.index + m[0].length + 110);
      return { pre: (s > 0 ? '…' : '') + flat.slice(s, m.index), hit: m[0],
        post: flat.slice(m.index + m[0].length, e) + (e < flat.length ? '…' : '') };
    }
  }
  return { pre: flat.slice(0, 220), hit: '', post: '' };
}

let searchSeq = 0;
async function runSearch() {
  const q = $('q').value.trim();
  const seq = ++searchSeq;
  state.query = q;
  state.searchError = '';
  if (!q) { state.hits = null; return renderSearch(); }
  const match = Norm.buildMatch(q, $('phrase').checked);
  if (!match) { state.hits = []; state.searchError = 'اكتب كلمة صحيحة للبحث'; return renderSearch(); }
  $('list').innerHTML = '';
  setStatus(dbPromise ? 'جارٍ البحث…' : 'جارٍ تجهيز البحث…');
  const t0 = performance.now();
  let rows;
  try {
    const db = await getDb();
    if (seq !== searchSeq) return;
    setStatus('جارٍ البحث…');
    rows = await db.query('SELECT docid AS id FROM fts WHERE fts MATCH ?', [match]);
  } catch (e) {
    console.error(e);
    if (seq !== searchSeq) return;
    state.hits = [];
    state.searchError = String(e).includes('fetch') || String(e).includes('network')
      ? 'تعذّر الاتصال، تأكد من الإنترنت ثم أعد المحاولة' : 'خطأ في عبارة البحث';
    return renderSearch();
  }
  if (seq !== searchSeq) return;
  const scope = $('scope').value;
  let ids = rows.map(r => r.id).filter(id => id < rowDoc.length && rowDoc[id]);
  if (scope) ids = ids.filter(id => (state.byId.get(rowDoc[id]) || {}).cat === scope);
  ids.sort((a, b) => a - b);
  state.hits = ids;
  state.ms = Math.round(performance.now() - t0);
  state.perDoc = new Map();
  for (const id of ids) state.perDoc.set(rowDoc[id], (state.perDoc.get(rowDoc[id]) || 0) + 1);
  state.shown = 0;
  state.lastDoc = -1;
  renderSearch();
  setHash();
}

function searchStatus() {
  if (state.searchError) return state.searchError;
  const n = state.hits.length;
  return n === 0 ? `لا توجد نتائج لـ «${state.query}»`
    : `${fmt(n)} صفحة في ${fmt(state.perDoc.size)} ملف (${(state.ms / 1000).toFixed(1)} ث)`;
}

function renderSearch() {
  const list = $('list');
  if (!state.hits) {
    list.innerHTML = '';
    setStatus(`ابحث في ${fmt(state.info.pages)} صفحة — تاريخ الفهرس ${state.info.built || ''}`);
    return;
  }
  setStatus(searchStatus());
  list.innerHTML = '';
  state.shown = 0;
  state.lastDoc = -1;
  if (state.hits.length) showMore();
}

let moreBusy = false;
async function showMore() {
  if (moreBusy) return;
  moreBusy = true;
  const list = $('list'), seq = searchSeq, query = state.query;
  const old = list.querySelector('.more');
  if (old) { old.disabled = true; old.textContent = 'جارٍ التحميل…'; }
  const ids = state.hits.slice(state.shown, state.shown + BATCH);
  let texts = new Map();
  try { texts = await pageTexts(ids); } catch (e) { console.error(e); }
  moreBusy = false;
  if (seq !== searchSeq || state.tab !== 'search') return;
  if (old) old.remove();
  const frag = document.createDocumentFragment();
  for (const id of ids) {
    const docId = rowDoc[id], page = rowPage[id], d = state.byId.get(docId);
    if (docId !== state.lastDoc) {
      state.lastDoc = docId;
      frag.appendChild(rowElement({ title: d ? d.title : '؟', header: true,
        sub: `${CAT_NAME[d && d.cat] || ''} — ${fmt(state.perDoc.get(docId))} صفحة`,
        click: () => openDoc(docId, page, { view: 'text', hl: query }) }));
    }
    const t = texts.get(id);
    frag.appendChild(rowElement({ title: 'صفحة ' + page, snip: t != null ? snippet(t, query) : null,
      click: () => openDoc(docId, page, { view: 'text', hl: query }) }));
  }
  state.shown += ids.length;
  if (state.shown < state.hits.length) {
    const b = el('button', 'more', `عرض المزيد (${fmt(state.hits.length - state.shown)} نتيجة أخرى)`);
    b.onclick = showMore;
    frag.appendChild(b);
  }
  list.appendChild(frag);
}

// ------------------------------------------------------------------ reader
function driveUrl(d, kind) {
  return kind === 'download' ? 'https://drive.usercontent.google.com/download?id=' + d.driveId + '&export=download'
    : 'https://drive.google.com/file/d/' + d.driveId + '/' + kind;
}

function openDoc(docId, page, opts = {}) {
  const d = state.byId.get(docId);
  if (!d) return;
  const same = state.current && state.current.id === docId;
  state.current = d;
  if (opts.hl != null) state.hl = opts.hl;
  else if (!same) state.hl = '';
  $('docTitle').textContent = d.title;
  $('docTitle').title = d.title;
  $('pageCount').textContent = d.pages ? 'من ' + d.pages : '';
  $('lnkDrive').href = driveUrl(d, 'view');
  $('lnkDownload').href = driveUrl(d, 'download');
  $('btnToc').classList.toggle('hidden', !d.tocPage);
  if (!same) {
    $('pdf').src = driveUrl(d, 'preview');
    loadToc(d);
  }
  for (const id of ['viewerBar', 'pageBar']) $(id).classList.remove('hidden');
  $('welcome').classList.add('hidden');
  if (!document.body.classList.contains('reading') && window.innerWidth <= 820) {
    history.pushState({ reader: 1 }, '', location.href);   // phone back button closes the book
    pushedReader = true;
  }
  document.body.classList.add('reading');
  state.view = opts.view || state.view;
  setView(state.view, true);
  gotoPage(page || 1);
}

let pushedReader = false;
function closeReader() {
  if (pushedReader) { pushedReader = false; history.back(); return; }
  document.body.classList.remove('reading');
}
window.addEventListener('popstate', () => { pushedReader = false; document.body.classList.remove('reading'); });

function loadToc(d) {
  const toc = $('toc');
  const items = state.outline[d.id] || [];
  toc.innerHTML = '<option value="">العلامات</option>';
  for (const [level, title, page] of items.slice(0, 3000)) {
    const opt = el('option', null, '  '.repeat(Math.min(level, 4)) + title + ' — ' + page);
    opt.value = page;
    toc.appendChild(opt);
  }
  toc.classList.toggle('hidden', items.length === 0);
}

function setView(view, quiet) {
  state.view = view;
  $('btnBook').classList.toggle('active', view === 'book');
  $('btnText').classList.toggle('active', view === 'text');
  $('pdf').classList.toggle('hidden', view !== 'book');
  $('textView').classList.toggle('hidden', view !== 'text');
  if (!quiet) { showPage(); setHash(); }
}

function gotoPage(p) {
  const d = state.current;
  if (!d || !p || isNaN(p)) return;
  if (d.pages) p = Math.min(Math.max(1, p), d.pages);
  state.page = p;
  showPage();
  setHash();
}

function showPage() {
  const d = state.current, p = state.page;
  if (!d) return;
  $('pageInput').value = p;
  $('btnPrev').disabled = p <= 1;
  $('btnNext').disabled = !!d.pages && p >= d.pages;
  const printed = d.pageOffset != null && p - d.pageOffset > 0 ? p - d.pageOffset : null;
  $('printed').textContent = printed ? `(صفحة الكتاب المطبوعة ${printed})` : '';
  const hint = $('hint');
  if (state.view === 'book' && p > 1) {
    hint.innerHTML = '';
    hint.append('عارض جوجل درايف يبدأ من أول الكتاب — مرِّر إلى صفحة ', el('b', null, String(p)),
      printed ? ` (صفحة الكتاب ${printed})` : '', ' أو اضغط «📄 نص الصفحة» لقراءة نصها هنا.');
    hint.classList.remove('hidden');
  } else hint.classList.add('hidden');
  if (state.view === 'text') loadText();
}

let textSeq = 0;
async function loadText() {
  const d = state.current, p = state.page, seq = ++textSeq;
  const box = $('pageText'), note = $('textNote');
  const rows = docRows.get(d.id);
  const id = rows && rows.get(p);
  note.textContent = `${d.title} — صفحة ${p}` + (d.pages ? ` من ${d.pages}` : '') + ' • نص مستخرج آليًا من ملف PDF، وقد يختلف قليلًا عن الكتاب.';
  if (!id) { box.textContent = 'لا يوجد نص لهذه الصفحة (صفحة صور أو فارغة). اضغط «📖 الكتاب» لرؤيتها.'; return; }
  box.textContent = 'جارٍ التحميل…';
  let text;
  try { text = (await pageTexts([id])).get(id); } catch (e) { console.error(e); }
  if (seq !== textSeq) return;
  if (text == null) { box.textContent = 'تعذّر تحميل نص الصفحة. تأكد من الاتصال بالإنترنت.'; return; }
  renderHighlighted(box, text, state.hl);
  $('textView').scrollTop = 0;
  const first = box.querySelector('mark');
  if (first) first.scrollIntoView({ block: 'center' });
}

function renderHighlighted(box, text, query) {
  box.innerHTML = '';
  const targets = query ? Norm.words(query.replace(/\*/g, ' ')) : [];
  if (!targets.length) { box.textContent = text; return; }
  const prefix = query.includes('*');
  const last = targets[targets.length - 1];
  const isHit = tok => Norm.words(tok).some(w => targets.includes(w) || (prefix && w.startsWith(last)));
  const frag = document.createDocumentFragment();
  let pos = 0;
  const re = /\S+/g;
  let m;
  while ((m = re.exec(text))) {
    if (!isHit(m[0])) continue;
    frag.appendChild(document.createTextNode(text.slice(pos, m.index)));
    frag.appendChild(el('mark', null, m[0]));
    pos = m.index + m[0].length;
  }
  frag.appendChild(document.createTextNode(text.slice(pos)));
  box.appendChild(frag);
}

// ------------------------------------------------------------------ links (#d=doc&p=page&v=text&q=search)
let lastHash = '';
function setHash() {
  const h = new URLSearchParams();
  if (state.query) h.set('q', state.query);
  if (state.current && document.body.classList.contains('reading') || state.current && window.innerWidth > 820) {
    h.set('d', state.current.id);
    h.set('p', state.page);
    if (state.view === 'text') h.set('v', 'text');
  }
  const s = h.toString();
  lastHash = s ? '#' + s : '';
  history.replaceState(null, '', s ? '#' + s : location.pathname + location.search);
}

function fromHash() {
  const h = new URLSearchParams(location.hash.slice(1));
  const q = h.get('q');
  if (q && q !== state.query) { showTab('search'); $('q').value = q; runSearch(); }
  const d = parseInt(h.get('d'), 10);
  if (d && state.byId.has(d)) openDoc(d, parseInt(h.get('p'), 10) || 1, { view: h.get('v') === 'text' ? 'text' : 'book', hl: q || '' });
}

init().catch(e => { setStatus('خطأ في تحميل الموقع: ' + e); console.error(e); });
