#!/usr/bin/env python3
"""Builds the offline full-text search index (SQLite FTS4) for the app.

Lists the public Google Drive folders, downloads each PDF once (results are
cached in ./cache/text so later builds only fetch new files), extracts the
text page by page with pdftotext and writes app/src/main/assets/library.db.
"""
import gzip
import html
import json
import os
import re
import sqlite3
import subprocess
import sys
import time
import unicodedata
import zlib

import requests

FOLDERS = {
    "books": "1LM4nv23mI0KFFZwcvx7_3c8XTAm3SIfS",   # Fr Matta
    "markos": "1CyPNIy8Xd7incu3QGcb4aXzPHiCsf0ua",  # Markos
    "about": "15PLAaGmRW2M8dkHxmBL3DYT7C79lzneC",   # Fr Matta - About
}
FIHRIS_ID = "1do9kp10x6eZgypG51314ziA2iE8VpTDV"     # fihris.xlsx
ARTICLES_ID = "1uYBhAqKbG9Q-ltSMMnt5rOKmK_aLFMYn"   # frmattaArticales.xlsx

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
CACHE = os.path.join(ROOT, "cache", "text")
TMP = os.path.join(ROOT, "cache", "tmp")
OUT_DIR = os.path.join(ROOT, "app", "src", "main", "assets")
OUT_DB = os.path.join(OUT_DIR, "library.db")

MONTHS = ["يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو",
          "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"]

S = requests.Session()
S.headers["User-Agent"] = "Mozilla/5.0 (X11; Linux x86_64) FrMattaIndexer/1.0"

# ---------------------------------------------------------------- Arabic text
# Must stay identical to ArabicNorm.kt in the app.
ALLAH = {"الله", "لله", "بالله", "والله", "فالله", "تالله"}
PREFIXES = ["وبال", "وكال", "فبال", "وال", "فال", "بال", "كال", "لل", "ال"]


def map_chars(s):
    s = unicodedata.normalize("NFKC", s)
    out = []
    for ch in s:
        c = ord(ch)
        if 0x0610 <= c <= 0x061A or 0x064B <= c <= 0x065F or c == 0x0670 \
                or 0x06D6 <= c <= 0x06ED or c == 0x0640:
            continue
        if c in (0x0623, 0x0625, 0x0622, 0x0671):
            m = "ا"
        elif c in (0x0649, 0x0626, 0x06CC):
            m = "ي"
        elif c == 0x0629:
            m = "ه"
        elif c == 0x0624:
            m = "و"
        elif c == 0x06A9:
            m = "ك"
        elif 0x0660 <= c <= 0x0669:
            m = chr(ord("0") + c - 0x0660)
        elif 0x06F0 <= c <= 0x06F9:
            m = chr(ord("0") + c - 0x06F0)
        else:
            m = ch.lower() if len(ch.lower()) == 1 else ch
        mc = ord(m)
        if 0x0621 <= mc <= 0x064A or "a" <= m <= "z" or "0" <= m <= "9":
            out.append(m)
        else:
            out.append(" ")
    return "".join(out)


def stem(w):
    if w in ALLAH:
        return "الله"
    for p in PREFIXES:
        if w.startswith(p) and len(w) - len(p) >= 2:
            return w[len(p):]
    return w


def norm_words(s, do_stem=True):
    ws = [w for w in map_chars(s).split(" ") if w]
    return [stem(w) for w in ws] if do_stem else ws


FWD = {"في", "من", "علي", "الي", "ان", "الله", "هذا", "التي", "الذي"}
REV = {w[::-1] for w in FWD}


def clean_page(t):
    t = unicodedata.normalize("NFKC", t)
    lines = [re.sub(r"[ \t ]+", " ", l).strip() for l in t.split("\n")]
    lines = [l for l in lines if l]
    words = norm_words(" ".join(lines), do_stem=False)
    fwd = sum(1 for w in words if w in FWD)
    rev = sum(1 for w in words if w in REV)
    if rev > fwd and rev >= 3:  # text came out in visual (reversed) order
        lines = [" ".join(w[::-1] for w in reversed(l.split(" "))) for l in lines]
    return "\n".join(lines)


# ---------------------------------------------------------------- Drive
def list_folder(fid):
    r = S.get("https://drive.google.com/embeddedfolderview", params={"id": fid}, timeout=60)
    r.raise_for_status()
    items = []
    pat = re.compile(r'<div class="flip-entry" id="entry-([^"]+)"(.*?)'
                     r'<div class="flip-entry-title">(.*?)</div>', re.S)
    for m in pat.finditer(r.text):
        item_id, middle, title = m.groups()
        items.append({"id": item_id, "title": html.unescape(title).strip(),
                      "folder": "/folders/" in middle})
    if not items:
        print(r.text[:1500])
        sys.exit("ERROR: could not list Drive folder %s. Make sure the folder is "
                 "shared as 'Anyone with the link - Viewer'." % fid)
    return items


def download(fid, dest):
    url = "https://drive.usercontent.google.com/download"
    params = {"id": fid, "export": "download", "confirm": "t"}
    for attempt in range(6):
        try:
            with S.get(url, params=params, stream=True, timeout=180) as r:
                ct = r.headers.get("content-type", "")
                if r.status_code == 200 and "text/html" not in ct:
                    with open(dest, "wb") as f:
                        for chunk in r.iter_content(1 << 20):
                            f.write(chunk)
                    return os.path.getsize(dest)
                body = r.text[:50000] if "text/html" in ct else ""
                m = re.search(r'name="uuid" value="([^"]+)"', body)
                if m and "uuid" not in params:
                    params["uuid"] = m.group(1)
                    continue
                print("  download problem", fid, r.status_code, ct, body[:200].replace("\n", " "))
        except Exception as e:  # network hiccup
            print("  download error", fid, e)
        time.sleep(15 * (attempt + 1))
    raise RuntimeError("could not download " + fid)


def extract(pdf):
    p = subprocess.run(["pdftotext", "-enc", "UTF-8", pdf, "-"],
                       capture_output=True, timeout=3600)
    out = p.stdout.decode("utf-8", "replace")
    pages = out.split("\f")
    if out.endswith("\f"):
        pages = pages[:-1]
    return [clean_page(x) for x in pages]


def get_text(item):
    """Return {'pages': [...], 'size': n} for a Drive PDF, using the cache."""
    cf = os.path.join(CACHE, item["id"] + ".json.gz")
    if os.path.exists(cf):
        with gzip.open(cf, "rt", encoding="utf-8") as f:
            return json.load(f)
    tmp = os.path.join(TMP, item["id"] + ".pdf")
    t0 = time.time()
    size = download(item["id"], tmp)
    pages = extract(tmp)
    os.remove(tmp)
    data = {"pages": pages, "size": size}
    with gzip.open(cf, "wt", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False)
    print("  %s: %d pages, %.1f MB, %.0fs" % (item["title"], len(pages), size / 1048576, time.time() - t0))
    return data


def read_xlsx(fid):
    import openpyxl
    tmp = os.path.join(TMP, fid + ".xlsx")
    download(fid, tmp)
    wb = openpyxl.load_workbook(tmp, read_only=True, data_only=True)
    rows = [list(r) for r in wb.worksheets[0].iter_rows(values_only=True)]
    os.remove(tmp)
    return rows


def as_int(v):
    try:
        return int(str(v).strip())
    except (TypeError, ValueError):
        return None


# ---------------------------------------------------------------- main
def main():
    os.makedirs(CACHE, exist_ok=True)
    os.makedirs(TMP, exist_ok=True)
    os.makedirs(OUT_DIR, exist_ok=True)

    fihris = {}
    for r in read_xlsx(FIHRIS_ID):
        if len(r) >= 2 and as_int(r[0]) is not None and r[1]:
            fihris[as_int(r[0])] = str(r[1]).strip()
    print("fihris titles:", len(fihris))

    articles = []
    for r in read_xlsx(ARTICLES_ID)[1:]:
        if len(r) >= 4 and as_int(r[0]) and r[3]:
            articles.append((as_int(r[0]), str(r[1] or "").strip(), str(r[2] or "").strip(), str(r[3]).strip()))
    print("markos articles:", len(articles))

    docs = []
    for cat, fid in FOLDERS.items():
        items = [i for i in list_folder(fid) if not i["folder"] and i["title"].lower().endswith(".pdf")]
        print("%s: %d PDF files" % (cat, len(items)))
        for it in items:
            stem_name = it["title"][:-4].strip()
            code = as_int(stem_name)
            if cat == "books":
                title = fihris.get(code, stem_name) if code is not None else stem_name
                sort = code if code is not None else 100000
                year = 0
            elif cat == "markos":
                title = "مجلة مرقس %s" % stem_name
                sort = code if code is not None else 100000
                year = code or 0
            else:
                title, sort, year = stem_name, 0, 0
            docs.append({"cat": cat, "title": title, "drive_id": it["id"], "file": it["title"],
                         "sort": sort, "year": year})

    if os.path.exists(OUT_DB):
        os.remove(OUT_DB)
    db = sqlite3.connect(OUT_DB)
    db.executescript("""
        CREATE TABLE docs(id INTEGER PRIMARY KEY, cat TEXT, title TEXT, drive_id TEXT, file TEXT,
                          size INTEGER, pages INTEGER, sort INTEGER, year INTEGER);
        CREATE TABLE pages(id INTEGER PRIMARY KEY, doc INTEGER, page INTEGER, z BLOB);
        CREATE VIRTUAL TABLE fts USING fts4(content="", body);
        CREATE TABLE articles(id INTEGER PRIMARY KEY, year INTEGER, month TEXT, mpage TEXT,
                              title TEXT, doc INTEGER, page INTEGER, found INTEGER);
        CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT);
    """)

    order = {"books": 0, "markos": 1, "about": 2}
    docs.sort(key=lambda d: (order[d["cat"]], d["sort"], d["title"]))
    bodies_by_year = {}
    total_pages = empty_pages = failed = 0
    for n, d in enumerate(docs, 1):
        print("[%d/%d] %s" % (n, len(docs), d["file"]))
        try:
            data = get_text({"id": d["drive_id"], "title": d["title"]})
        except Exception as e:
            print("  SKIPPED:", e)
            failed += 1
            continue
        cur = db.execute("INSERT INTO docs(cat,title,drive_id,file,size,pages,sort,year) VALUES(?,?,?,?,?,?,?,?)",
                         (d["cat"], d["title"], d["drive_id"], d["file"], data["size"], len(data["pages"]),
                          d["sort"], d["year"]))
        doc_id = cur.lastrowid
        bodies = []
        for i, text in enumerate(data["pages"], 1):
            body = " ".join(norm_words(text))
            bodies.append(body)
            total_pages += 1
            if not body:
                empty_pages += 1
                continue
            pc = db.execute("INSERT INTO pages(doc,page,z) VALUES(?,?,?)",
                            (doc_id, i, zlib.compress(text.encode("utf-8"), 9)))
            db.execute("INSERT INTO fts(docid, body) VALUES(?,?)", (pc.lastrowid, body))
        if d["cat"] == "markos" and d["year"]:
            bodies_by_year[d["year"]] = (doc_id, bodies)
        if n == 1 and data["pages"]:
            sample = next((p for p in data["pages"] if len(p) > 200), "")
            print("  sample text:", sample[:300].replace("\n", " / "))

    # Markos articles by Fr. Matta: find the page in the year volume.
    found = 0
    for (year, month, mpage, title) in articles:
        doc_id, page, ok = None, 0, 0
        if year in bodies_by_year:
            doc_id, bodies = bodies_by_year[year]
            mi = MONTHS.index(month) if month in MONTHS else 0
            expected = int(mi / 12.0 * len(bodies))
            needle = " ".join(norm_words(title)[:4])
            hits = [i for i, b in enumerate(bodies) if needle and needle in b]
            if hits:
                page = min(hits, key=lambda i: abs(i - expected)) + 1
                ok = 1
                found += 1
            else:
                page = expected + 1
        db.execute("INSERT INTO articles(year,month,mpage,title,doc,page,found) VALUES(?,?,?,?,?,?,?)",
                   (year, month, mpage, title, doc_id, page, ok))
    print("articles located in volumes: %d / %d" % (found, len(articles)))

    db.execute("INSERT INTO fts(fts) VALUES('optimize')")
    for k, v in (("built", time.strftime("%Y-%m-%d")), ("docs", str(len(docs) - failed)),
                 ("pages", str(total_pages)), ("empty_pages", str(empty_pages))):
        db.execute("INSERT INTO meta VALUES(?,?)", (k, v))
    db.commit()
    db.execute("VACUUM")
    db.close()
    size = os.path.getsize(OUT_DB)
    with open(os.path.join(OUT_DIR, "library.json"), "w") as f:
        json.dump({"size": size}, f)
    print("DONE: %d docs (%d failed), %d pages (%d without text), index %.1f MB"
          % (len(docs) - failed, failed, total_pages, empty_pages, size / 1048576))
    if failed > len(docs) // 2:
        sys.exit("Too many downloads failed")


if __name__ == "__main__":
    main()
