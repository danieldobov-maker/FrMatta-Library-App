'use strict';
/* FrMattaBooksLibrary — web UI */

const $ = id => document.getElementById(id);
const get = (path, params = {}) => {
  const qs = new URLSearchParams(params).toString();
  return fetch('api/' + path + (qs ? '?' + qs : '')).then(r => r.json());
};

const MONTHS = ['يناير', 'فبراير', 'مارس', 'أبريل', 'مايو', 'يونيو', 'يوليو', 'أغسطس', 'سبتمبر', 'أكتوبر', 'نوفمبر', 'ديسمبر'];
const CAT_NAME = { books: 'كتب الأب متى', markos: 'مجلة مرقس', about: 'كتب عن الأب متى' };
const MAX_ROWS = 2000;

const state = {
  tab: 'search', info: null, docs: {}, lists: {}, current: null, page: 1,
  searchText: '', searchHits: null, searchStatus: '', filters: {}
};

function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text != null) e.textContent = text;
  return e;
}
function mb(b) { return (b / 1048576).toFixed(1) + ' ميجابايت'; }
function normKey(s) { return Norm.mapChars(s || '').replace(/ +/g, ' ').trim(); }

// ------------------------------------------------------------------ startup
async function init() {
  state.info = await get('info');
  updateBadge();
  const i = state.info;
  $('welcomeInfo').textContent = `${i.counts.books} كتابًا للأب متى • ${i.counts.markos} مجلدًا لمجلة مرقس • ${i.counts.about} كتب عنه — ${Number(i.pages || 0).toLocaleString('ar-EG')} صفحة مفهرسة`;
  const years = (await loadDocs('markos')).map(d => d.year).filter(Boolean);
  $('issueYear').innerHTML = years.map(y => `<option>${y}</option>`).join('');
  $('issueMonth').innerHTML = MONTHS.map((m, i) => `<option value="${i}">${m}</option>`).join('');
  applyEdition();
  if (!i.libraryOk && !i.server) openSettings();
  wire();
  // desktop mode: tell the program a tab is still open (it stops itself when all are closed)
  if (!i.server) setInterval(() => get('ping').catch(() => {}), 30000);
  showTab('search');
}

function applyEdition() {
  const i = state.info, offline = i.edition === 'offline';
  // web site under IIS: no settings, no closing the program, no opening files on the server
  for (const id of ['btnQuit', 'btnExternal', 'btnSettings']) $(id).classList.toggle('hidden', !!i.server);
  // each edition has one source of books, so the mode choice is hidden
  for (const r of document.querySelectorAll('input[name=mode]')) r.classList.add('hidden');
  $('optOffline').classList.toggle('hidden', !offline);
  $('rowLib').classList.toggle('hidden', !offline);
  $('optOnline').classList.toggle('hidden', offline);
}

function updateBadge() {
  const s = state.info.settings;
  $('modeBadge').textContent = (s.mode === 'offline'
    ? 'نسخة بدون إنترنت — ' + (state.info.libraryOk ? (state.info.server ? 'مجلد LibraryData' : s.libraryData)
      : 'لم يُعثر على مجلد LibraryData!')
    : 'نسخة أونلاين — الكتب تُنزَّل من جوجل درايف عند فتحها') + (state.info.server ? ' • موقع ويب محلي' : '');
}

async function loadDocs(cat) {
  if (!state.docs[cat]) state.docs[cat] = await get('docs', { cat });
  return state.docs[cat];
}
async function loadList(kind) {
  if (!state.lists[kind]) {
    const rows = await get('alist', { kind });
    for (const r of rows) r.k = normKey(r.title + ' ' + (r.author || ''));
    state.lists[kind] = rows;
  }
  return state.lists[kind];
}
function docById(id) {
  for (const cat of Object.keys(state.docs)) {
    const d = state.docs[cat].find(x => x.id === id);
    if (d) return d;
  }
  return null;
}

// ------------------------------------------------------------------ wiring
function wire() {
  for (const b of document.querySelectorAll('#tabs button')) b.onclick = () => showTab(b.dataset.tab);
  $('btnSearch').onclick = runSearch;
  $('q').onkeydown = e => { if (e.key === 'Enter') runSearch(); };
  $('phrase').onchange = () => state.searchText && runSearch();
  $('scope').onchange = () => state.searchText && runSearch();
  let t = null;
  $('filter').oninput = () => { clearTimeout(t); t = setTimeout(() => { state.filters[state.tab] = $('filter').value; renderTab(); }, 120); };
  $('btnIssue').onclick = async () => {
    const r = await get('issue', { year: $('issueYear').value, month: $('issueMonth').value, page: $('issuePage').value || 1 });
    if (r) openDoc(r.docId, r.page);
  };
  $('btnGo').onclick = () => gotoTyped(parseInt($('pageInput').value, 10));
  $('pageInput').onkeydown = e => { if (e.key === 'Enter') gotoTyped(parseInt($('pageInput').value, 10)); };
  $('pageMode').onchange = showPageNumber;
  $('btnToc').onclick = () => state.current && state.current.tocPage && gotoPage(state.current.tocPage);
  $('toc').onchange = () => { const p = parseInt($('toc').value, 10); if (p) gotoPage(p); };
  $('btnWindow').onclick = () => state.current && window.open('pdf/' + state.current.id + '#page=' + state.page, '_blank');
  $('btnExternal').onclick = () => state.current && get('open-external', { doc: state.current.id });
  $('btnSettings').onclick = openSettings;
  $('btnHelp').onclick = () => $('help').classList.remove('hidden');
  $('btnHelpClose').onclick = () => $('help').classList.add('hidden');
  $('btnQuit').onclick = async () => {
    if (!confirm('إغلاق البرنامج؟')) return;
    try { await get('quit'); } catch (e) { /* server stopped */ }
    document.body.innerHTML = '<div class="welcome"><h2>تم إغلاق البرنامج</h2><p>يمكنك إغلاق هذه النافذة.</p></div>';
    setTimeout(() => window.close(), 300);
  };
  wireSettings();
}

// ------------------------------------------------------------------ tabs
function showTab(tab) {
  state.tab = tab;
  for (const b of document.querySelectorAll('#tabs button')) b.classList.toggle('active', b.dataset.tab === tab);
  const isSearch = tab === 'search';
  $('searchBar').classList.toggle('hidden', !isSearch);
  $('searchOpts').classList.toggle('hidden', !isSearch);
  $('filterBar').classList.toggle('hidden', isSearch);
  $('issueBar').classList.toggle('hidden', tab !== 'markos');
  $('filter').value = state.filters[tab] || '';
  $('filter').placeholder = {
    books: 'تصفية الكتب بالعنوان', about: 'تصفية بالعنوان', frmatta: 'تصفية المقالات بالعنوان',
    frmatta_en: 'Filter by title', markos: 'تصفية بعنوان المقال أو اسم الكاتب', fathers: 'تصفية بالعنوان أو اسم الأب'
  }[tab] || '';
  renderTab();
  (isSearch ? $('q') : $('filter')).focus();
}

async function renderTab() {
  const tab = state.tab;
  if (tab === 'search') return renderSearch();
  const f = normKey(state.filters[tab] || '');
  if (tab === 'books' || tab === 'about') {
    const docs = (await loadDocs(tab)).filter(d => !f || normKey(d.title).includes(f) || String(d.file).startsWith(f));
    setStatus(`${docs.length} ${tab === 'books' ? 'كتاب' : 'ملف'}`);
    renderRows(docs.map(d => ({
      title: d.title,
      sub: `${d.pages} صفحة` + (d.available ? '  •  ✓ متاح على الجهاز' : (d.size ? '  •  يُنزَّل عند الفتح (' + mb(d.size) + ')' : '')),
      click: () => openDoc(d.id, 1), id: 'd' + d.id
    })));
    return;
  }
  await loadDocs('markos');
  const rows = (await loadList(tab)).filter(r => !f || r.k.includes(f));
  const shown = rows.slice(0, MAX_ROWS);
  setStatus(`${rows.length.toLocaleString('ar-EG')} مقال` + (rows.length > MAX_ROWS ? ` — يُعرض أول ${MAX_ROWS}، اكتب للتصفية` : ''));
  renderRows(shown.map(r => ({
    title: r.title,
    sub: `${r.month} ${r.year}` + (r.mpage && r.mpage !== '0' ? ` — ص ${r.mpage}` : '') + (r.author ? `  •  ${r.author}` : '') +
      (r.doc ? '' : '  (المجلد غير متاح)'),
    disabled: !r.doc,
    click: r.doc ? () => openDoc(r.doc, r.page || 1) : null
  })));
}

function setStatus(t) { $('status').textContent = t; }

function renderRows(rows) {
  const list = $('list');
  list.innerHTML = '';
  const frag = document.createDocumentFragment();
  for (const r of rows) {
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
      for (const x of list.querySelectorAll('.selected')) x.classList.remove('selected');
      div.classList.add('selected');
      r.click();
    };
    frag.appendChild(div);
  }
  list.appendChild(frag);
  list.scrollTop = 0;
}

// ------------------------------------------------------------------ search
async function runSearch() {
  const q = $('q').value.trim();
  state.searchText = q;
  if (!q) { state.searchHits = null; return renderSearch(); }
  setStatus('جارٍ البحث…');
  await Promise.all(['books', 'markos', 'about'].map(loadDocs));
  const res = await get('search', { q, phrase: $('phrase').checked ? 1 : 0, scope: $('scope').value });
  if (q !== state.searchText) return;
  if (res.error === 'empty') { state.searchHits = []; state.searchStatus = 'اكتب كلمة صحيحة للبحث'; return renderSearch(); }
  if (res.error) { state.searchHits = []; state.searchStatus = 'خطأ في عبارة البحث'; return renderSearch(); }
  state.searchHits = res.hits;
  const docCount = new Set(res.hits.map(h => h.docId)).size;
  state.searchStatus = res.hits.length === 0 ? `لا توجد نتائج لـ «${q}»`
    : `${res.hits.length.toLocaleString('ar-EG')}${res.limited ? '+' : ''} صفحة في ${docCount} ملف  (${res.ms} مللي ثانية)`;
  renderSearch();
}

function renderSearch() {
  if (!state.searchHits) {
    setStatus(`ابحث في ${Number(state.info.pages || 0).toLocaleString('ar-EG')} صفحة — تاريخ الفهرس ${state.info.built || ''}`);
    $('list').innerHTML = '';
    return;
  }
  setStatus(state.searchStatus);
  const rows = [];
  let last = -1;
  const per = {};
  for (const h of state.searchHits) per[h.docId] = (per[h.docId] || 0) + 1;
  for (const h of state.searchHits) {
    const d = docById(h.docId);
    if (h.docId !== last) {
      last = h.docId;
      rows.push({ title: d ? d.title : '؟', sub: `${CAT_NAME[d && d.cat] || ''} — ${per[h.docId]} صفحة`, header: true,
        click: () => openDoc(h.docId, h.page) });
    }
    rows.push({ title: 'صفحة ' + h.page, snip: h.snip, click: () => openDoc(h.docId, h.page) });
  }
  renderRows(rows);
}

// ------------------------------------------------------------------ viewer
let navNonce = 0;

async function openDoc(docId, page) {
  let d = docById(docId);
  if (!d) { await Promise.all(['books', 'markos', 'about'].map(loadDocs)); d = docById(docId); }
  const r = await get('resolve', { doc: docId });
  if (r.error) return alert('تعذّر فتح الملف');
  if (!r.ready) {
    const ok = await waitDownload(docId, r.title, r.note);
    if (!ok) return;
    if (d) d.available = true;
  }
  const same = state.current && state.current.id === docId;
  state.current = { id: docId, title: r.title, pages: r.pages, tocPage: r.tocPage, offset: r.pageOffset };
  $('btnToc').classList.toggle('hidden', !r.tocPage);
  $('pageMode').classList.toggle('hidden', r.pageOffset == null);
  $('pageMode').value = r.pageOffset == null ? 'file' : 'printed';
  $('docTitle').textContent = r.title;
  $('pageCount').textContent = r.pages ? 'من ' + r.pages : '';
  $('viewerBar').classList.remove('hidden');
  $('welcome').classList.add('hidden');
  $('pdf').classList.remove('hidden');
  if (!same) loadToc(docId);
  gotoPage(page || 1);
}

function printedMode() { return state.current && state.current.offset != null && $('pageMode').value === 'printed'; }
function showPageNumber() {
  $('pageInput').value = printedMode() ? state.page - state.current.offset : state.page;
}
function gotoTyped(n) {
  if (!state.current || !n) return;
  gotoPage(printedMode() ? n + state.current.offset : n);
}

function gotoPage(p) {
  if (!state.current || !p) return;
  if (state.current.pages) p = Math.min(Math.max(1, p), state.current.pages);
  state.page = p;
  showPageNumber();
  // a changing query string forces the PDF viewer to jump even inside the same file
  $('pdf').src = 'pdf/' + state.current.id + '?n=' + (++navNonce) + '#page=' + p;
}

async function loadToc(docId) {
  const toc = $('toc');
  const items = await get('outline', { doc: docId });
  toc.innerHTML = '<option value="">العلامات</option>';
  for (const o of items.slice(0, 3000)) {
    const opt = el('option', null, '  '.repeat(Math.min(o.level, 4)) + o.title + ' — ' + o.page);
    opt.value = o.page;
    toc.appendChild(opt);
  }
  toc.classList.toggle('hidden', items.length === 0);
}

function waitDownload(docId, title, note) {
  $('ovTitle').textContent = 'تنزيل: ' + title;
  $('ovText').textContent = note || 'جارٍ التنزيل من جوجل درايف…';
  $('ovBar').style.width = '0';
  $('overlay').classList.remove('hidden');
  return new Promise(resolve => {
    const tick = async () => {
      let st;
      try { st = await get('progress', { doc: docId }); } catch (e) { st = { error: String(e) }; }
      if (st.error) {
        $('overlay').classList.add('hidden');
        alert('تعذّر تنزيل الملف. تأكد من الاتصال بالإنترنت.\n' + st.error);
        return resolve(false);
      }
      if (st.total) {
        $('ovBar').style.width = Math.min(100, st.got * 100 / st.total).toFixed(1) + '%';
        $('ovText').textContent = (note ? note + ' — ' : '') + mb(st.got) + ' من ' + mb(st.total);
      } else $('ovText').textContent = mb(st.got);
      if (st.done) { $('overlay').classList.add('hidden'); return resolve(true); }
      setTimeout(tick, 300);
    };
    tick();
  });
}

// ------------------------------------------------------------------ settings
function wireSettings() {
  $('btnPick').onclick = async () => {
    const r = await get('pick-folder');
    if (!r) return;
    $('libPath').value = r.path;
    $('libWarn').classList.toggle('hidden', r.ok);
  };
  $('btnCancel').onclick = () => $('settings').classList.add('hidden');
  $('btnSave').onclick = async () => {
    const mode = state.info.edition === 'offline' ? 'offline' : 'online';
    if (mode === 'offline' && !$('libPath').value) return alert('اختر مجلد LibraryData أولًا');
    await get('set-settings', { mode, libraryData: $('libPath').value });
    state.info = await get('info');
    state.docs = {};
    updateBadge();
    $('settings').classList.add('hidden');
    await Promise.all(['books', 'markos', 'about'].map(loadDocs));
    renderTab();
  };
  $('btnClearCache').onclick = async () => {
    if (!confirm('حذف كل الكتب التي تم تنزيلها من جوجل درايف؟')) return;
    await get('cache-clear');
    state.docs = {};
    showCacheInfo();
  };
}

async function openSettings() {
  const s = state.info.settings;
  $('libPath').value = s.libraryData || '';
  $('libWarn').classList.toggle('hidden', s.mode !== 'offline' || state.info.libraryOk);
  showCacheInfo();
  $('settings').classList.remove('hidden');
}

async function showCacheInfo() {
  const c = await get('cache-info');
  $('cacheInfo').textContent = `الكتب المحفوظة من جوجل درايف: ${c.count} ملف (${mb(c.size)})`;
}

init().catch(e => { setStatus('خطأ: ' + e); console.error(e); });
