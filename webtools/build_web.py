#!/usr/bin/env python3
"""Builds the public web site (GitHub Pages) from the search index.

Input : app/src/main/assets/library.db  (made by tools/build_index.py)
Output: _site/  — the files of web/, windows/web/norm.js, the sql.js-httpvfs
        files (node_modules) and data/:
          info.json, docs.json, pagemap.json, outline.json, list-<kind>.json
          db/config.json + db/library.db.000, .001 ...  (search index in 10 MB pieces,
          read in the browser with HTTP range requests, so only the needed parts load)
"""
import json
import math
import os
import shutil
import sqlite3
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC_DB = os.path.join(ROOT, "app", "src", "main", "assets", "library.db")
OUT = os.path.join(ROOT, "_site")
DATA = os.path.join(OUT, "data")
PAGE_SIZE = 16384          # SQLite page size of the web copy (fewer, larger requests)
CHUNK = 10 * 1024 * 1024   # size of each database piece on the server
VENDOR = os.path.join(ROOT, "node_modules", "sql.js-httpvfs", "dist")


def dump(name, obj):
    with open(os.path.join(DATA, name), "w", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, separators=(",", ":"))


def main():
    src = sys.argv[1] if len(sys.argv) > 1 else SRC_DB
    shutil.rmtree(OUT, ignore_errors=True)
    shutil.copytree(os.path.join(ROOT, "web"), OUT)
    shutil.copy(os.path.join(ROOT, "windows", "web", "norm.js"), OUT)
    icon = os.path.join(ROOT, "app", "src", "main", "res", "mipmap-xxxhdpi", "ic_launcher.png")
    if os.path.exists(icon) and not os.path.exists(os.path.join(OUT, "icon.png")):
        shutil.copy(icon, os.path.join(OUT, "icon.png"))
    os.makedirs(os.path.join(OUT, "vendor"))
    for f in ("index.js", "sqlite.worker.js", "sql-wasm.wasm"):
        shutil.copy(os.path.join(VENDOR, f), os.path.join(OUT, "vendor", f))
    os.makedirs(os.path.join(DATA, "db"))
    open(os.path.join(OUT, ".nojekyll"), "w").close()

    db = sqlite3.connect(src)
    db.row_factory = sqlite3.Row
    q = lambda sql, a=(): [tuple(r) for r in db.execute(sql, a)]

    # ---- documents
    docs = []
    for r in db.execute("SELECT d.id,d.cat,d.title,d.drive_id,d.file,d.size,d.pages,d.year,"
                        "i.toc_page,i.page_offset FROM docs d LEFT JOIN docinfo i ON i.doc=d.id ORDER BY d.id"):
        docs.append({"id": r["id"], "cat": r["cat"], "title": r["title"], "driveId": r["drive_id"],
                     "file": r["file"], "size": r["size"], "pages": r["pages"], "year": r["year"],
                     "tocPage": r["toc_page"], "pageOffset": r["page_offset"]})
    dump("docs.json", docs)

    # ---- page row id -> (document, page): [docId, firstRowId, [[firstPage, count], ...]]
    pagemap, cur = [], None
    for pid, doc, page in q("SELECT id,doc,page FROM pages ORDER BY id"):
        if cur is None or cur[0] != doc or pid != cur[3] + 1:
            cur = [doc, pid, [], pid - 1]
            pagemap.append(cur)
        runs = cur[2]
        if runs and runs[-1][0] + runs[-1][1] == page:
            runs[-1][1] += 1
        else:
            runs.append([page, 1])
        cur[3] = pid
    dump("pagemap.json", [p[:3] for p in pagemap])

    # ---- bookmarks and article lists
    outline = {}
    for doc, level, title, page in q("SELECT doc,level,title,page FROM outline ORDER BY id"):
        outline.setdefault(str(doc), []).append([level, title, page])
    dump("outline.json", outline)
    kinds = [k for (k,) in q("SELECT DISTINCT kind FROM alist")]
    for kind in kinds:
        dump("list-%s.json" % kind, q("SELECT year,month,mpage,title,author,doc,page,found FROM alist "
                                       "WHERE kind=? ORDER BY id", (kind,)))

    meta = dict(q("SELECT k,v FROM meta"))
    counts = {c: n for c, n in q("SELECT cat,count(*) FROM docs GROUP BY cat")}
    db.close()

    # ---- search database: copy with a larger page size, then cut into pieces
    web_db = os.path.join(ROOT, "cache", "web.db")
    os.makedirs(os.path.dirname(web_db), exist_ok=True)
    shutil.copy(src, web_db)
    w = sqlite3.connect(web_db)
    w.execute("PRAGMA journal_mode=DELETE")
    w.execute("DROP TABLE IF EXISTS articles")
    w.execute("DROP TABLE IF EXISTS alist")
    w.execute("PRAGMA page_size=%d" % PAGE_SIZE)
    w.execute("VACUUM")
    w.close()
    size = os.path.getsize(web_db)
    n = math.ceil(size / CHUNK)
    with open(web_db, "rb") as f:
        for i in range(n):
            with open(os.path.join(DATA, "db", "library.db.%03d" % i), "wb") as o:
                o.write(f.read(CHUNK))
    os.remove(web_db)
    version = meta.get("built", "") + "-" + meta.get("pages", "")
    dump("db/config.json", {"serverMode": "chunked", "requestChunkSize": PAGE_SIZE,
                            "databaseLengthBytes": size, "serverChunkSize": CHUNK,
                            "urlPrefix": "library.db.", "suffixLength": 3, "cacheBust": version})
    dump("info.json", {"built": meta.get("built"), "pages": meta.get("pages"), "docs": meta.get("docs"),
                       "counts": counts, "lists": kinds, "version": version})
    print("web site: %d docs, %d page ranges, database %.1f MB in %d pieces"
          % (len(docs), len(pagemap), size / 1048576, n))


if __name__ == "__main__":
    main()
