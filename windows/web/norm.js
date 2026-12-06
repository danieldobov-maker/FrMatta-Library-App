// Arabic search normalisation — identical to tools/build_index.py and ArabicNorm.kt
'use strict';
(function () {
const ALLAH = new Set(['الله', 'لله', 'بالله', 'والله', 'فالله', 'تالله']);
const PREFIXES = ['وبال', 'وكال', 'فبال', 'وال', 'فال', 'بال', 'كال', 'لل', 'ال'];

function mapChars(s) {
  s = (s || '').normalize('NFKC');
  let out = '';
  for (const ch of s) {
    const c = ch.codePointAt(0);
    if ((c >= 0x0610 && c <= 0x061A) || (c >= 0x064B && c <= 0x065F) || c === 0x0670 ||
        (c >= 0x06D6 && c <= 0x06ED) || c === 0x0640) continue;
    let m;
    if (c === 0x0623 || c === 0x0625 || c === 0x0622 || c === 0x0671) m = 'ا';
    else if (c === 0x0649 || c === 0x0626 || c === 0x06CC) m = 'ي';
    else if (c === 0x0629) m = 'ه';
    else if (c === 0x0624) m = 'و';
    else if (c === 0x06A9) m = 'ك';
    else if (c >= 0x0660 && c <= 0x0669) m = String.fromCharCode(48 + c - 0x0660);
    else if (c >= 0x06F0 && c <= 0x06F9) m = String.fromCharCode(48 + c - 0x06F0);
    else { const l = ch.toLowerCase(); m = l.length === 1 ? l : ch; }
    const mc = m.codePointAt(0);
    if ((mc >= 0x0621 && mc <= 0x064A) || (m >= 'a' && m <= 'z') || (m >= '0' && m <= '9')) out += m;
    else out += ' ';
  }
  return out;
}

function stem(w) {
  if (ALLAH.has(w)) return 'الله';
  for (const p of PREFIXES) if (w.startsWith(p) && w.length - p.length >= 2) return w.slice(p.length);
  return w;
}

function words(s) { return mapChars(s).split(' ').filter(Boolean).map(stem); }

function buildMatch(query, phrase) {
  const toks = [];
  for (const part of (query || '').trim().split(/\s+/)) {
    if (!part) continue;
    const star = part.endsWith('*');
    const ws = words(part);
    ws.forEach((w, i) => toks.push(star && i === ws.length - 1 ? w + '*' : w));
  }
  if (!toks.length) return null;
  return phrase ? '"' + toks.join(' ') + '"' : toks.join(' ');
}

if (typeof module !== 'undefined' && module.exports) module.exports = { mapChars, stem, words, buildMatch };
else window.Norm = { mapChars, stem, words, buildMatch };
})();
