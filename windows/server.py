"""FrMattaBooksLibrary — local web app (كتابات الأب متى المسكين ومجلة مرقس).

Runs a small web server on 127.0.0.1 and opens the library in an Edge app
window (or the default browser). Search uses the bundled SQLite FTS4 index.
Books come from a local LibraryData folder (offline mode) or are downloaded
from Google Drive on first use (online mode).
"""
import json
import mimetypes
import os
import re
import shutil
import socket
import sqlite3
import subprocess
import sys
import threading
import time
import urllib.request
import webbrowser
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

import norm

APP_NAME = "FrMattaBooksLibrary"
VERSION = "3.0"
PORT = 47321
CAT_FOLDER = {"books": "Fr Matta", "markos": "Markos", "about": "Fr Matta - About"}
MONTH_ALIASES = [["يناير"], ["فبراير"], ["مارس"], ["ابريل"], ["مايو"], ["يونيو", "يونيه"],
                 ["يوليو", "يوليه"], ["اغسطس"], ["سبتمبر"], ["اكتوبر"], ["نوفمبر"], ["ديسمبر"]]

if getattr(sys, "frozen", False):
    BASE = os.path.dirname(sys.executable)
    RES = getattr(sys, "_MEIPASS", BASE)
else:
    BASE = os.path.dirname(os.path.abspath(__file__))
    RES = BASE
WEB = os.path.join(RES, "web")
DATA = os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), APP_NAME)
CACHE = os.path.join(DATA, "pdfs")
os.makedirs(CACHE, exist_ok=True)


def find_db():
    for p in (os.path.join(BASE, "library.db"), os.path.join(BASE, "data", "library.db"),
              os.path.join(RES, "library.db")):
        if os.path.exists(p):
            return p
    raise FileNotFoundError("library.db")


# ------------------------------------------------------------------ settings
def read_json(path):
    try:
        with open(path, "r", encoding="utf-8-sig") as f:
            return json.load(f)
    except Exception:
        return None


def is_library_data(d):
    return bool(d) and os.path.isdir(os.path.join(d, CAT_FOLDER["books"]))


def settings():
    """User choice (settings screen) or installer choice — whichever was made last."""
    uf, inf = os.path.join(DATA, "settings.json"), os.path.join(BASE, "config.json")
    found = []
    for f in (uf, inf):
        d = read_json(f)
        if d and d.get("mode"):
            found.append((os.path.getmtime(f), d))
    if found:
        return max(found, key=lambda x: x[0])[1]
    for c in (os.path.join(BASE, "LibraryData"), os.path.join(BASE, "..", "LibraryData")):
        if is_library_data(c):
            return {"mode": "offline", "libraryData": os.path.abspath(c)}
    return {"mode": "online", "libraryData": ""}


def save_settings(s):
    with open(os.path.join(DATA, "settings.json"), "w", encoding="utf-8") as f:
        json.dump(s, f, ensure_ascii=False, indent=2)


# ------------------------------------------------------------------ database
DB = sqlite3.connect(find_db(), check_same_thread=False)
DB_LOCK = threading.Lock()


def q(sql, args=()):
    with DB_LOCK:
        cur = DB.execute(sql, args)
        cols = [c[0] for c in cur.description]
        return [dict(zip(cols, r)) for r in cur.fetchall()]


def has_table(name):
    return bool(q("SELECT name FROM sqlite_master WHERE type='table' AND name=?", (name,)))


if has_table("docinfo"):
    DOCS = {d["id"]: d for d in q("SELECT d.id,d.cat,d.title,d.drive_id AS driveId,d.file,d.size,d.pages,d.year,"
                                    "i.toc_page AS tocPage,i.page_offset AS pageOffset "
                                    "FROM docs d LEFT JOIN docinfo i ON i.doc=d.id ORDER BY d.id")}
else:
    DOCS = {d["id"]: d for d in q("SELECT id,cat,title,drive_id AS driveId,file,size,pages,year FROM docs ORDER BY id")}
META = {r["k"]: r["v"] for r in q("SELECT k,v FROM meta")}
HAS_ALIST = has_table("alist")
HAS_OUTLINE = has_table("outline")


def month_index(s):
    w = norm.map_chars(s or "")
    for i, al in enumerate(MONTH_ALIASES):
        if any(a in w for a in al):
            return i
    return -1


def build_match(query, phrase):
    toks = []
    for part in (query or "").split():
        star = part.endswith("*")
        ws = norm.words(part)
        for i, w in enumerate(ws):
            toks.append(w + "*" if star and i == len(ws) - 1 else w)
    if not toks:
        return None
    return '"' + " ".join(toks) + '"' if phrase else " ".join(toks)


def page_text(page_id):
    r = q("SELECT z FROM pages WHERE id=?", (page_id,))
    return zlib.decompress(r[0]["z"]).decode("utf-8") if r else ""


def snippet(text, query):
    targets = norm.words(query.replace("*", " "))
    prefix = "*" in query
    if not targets or not text:
        return {"pre": text[:220], "hit": "", "post": ""}
    first = targets[0]
    for m in re.finditer(r"\S+", text):
        ws = norm.words(m.group(0))
        if any(w == first or (prefix and w.startswith(first)) for w in ws):
            s = max(0, m.start() - 110)
            e = min(len(text), m.end() + 110)
            return {"pre": ("…" if s > 0 else "") + text[s:m.start()].replace("\n", " "),
                    "hit": m.group(0),
                    "post": text[m.end():e].replace("\n", " ") + ("…" if e < len(text) else "")}
    return {"pre": text[:220].replace("\n", " "), "hit": "", "post": ""}


# ------------------------------------------------------------------ files / downloads
def local_path(doc):
    s = settings()
    if s.get("mode") != "offline" or not s.get("libraryData"):
        return None
    p = os.path.join(s["libraryData"], CAT_FOLDER.get(doc["cat"], ""), doc["file"])
    return p if os.path.exists(p) else None


def cached_path(doc):
    p = os.path.join(CACHE, doc["driveId"] + ".pdf")
    return p if os.path.exists(p) and os.path.getsize(p) > 1024 else None


def doc_path(doc):
    return local_path(doc) or cached_path(doc)


PROGRESS = {}
PROGRESS_LOCK = threading.Lock()


def _download(doc):
    dest = os.path.join(CACHE, doc["driveId"] + ".pdf")
    tmp = dest + ".part"
    url = "https://drive.usercontent.google.com/download?id=%s&export=download&confirm=t" % doc["driveId"]
    st = PROGRESS[doc["id"]]
    try:
        for _ in range(3):
            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 " + APP_NAME})
            with urllib.request.urlopen(req, timeout=60) as r:
                ctype = r.headers.get("Content-Type", "")
                if ctype.startswith("text/html"):
                    body = r.read(200000).decode("utf-8", "replace")
                    m = re.search(r'name="uuid" value="([^"]+)"', body)
                    if m and "uuid=" not in url:
                        url += "&uuid=" + m.group(1)
                        continue
                    raise RuntimeError("Google Drive refused the download")
                st["total"] = int(r.headers.get("Content-Length") or 0) or doc.get("size") or 0
                with open(tmp, "wb") as f:
                    while True:
                        chunk = r.read(1 << 16)
                        if not chunk:
                            break
                        f.write(chunk)
                        st["got"] += len(chunk)
                if os.path.getsize(tmp) < 1024:
                    raise RuntimeError("empty file")
                os.replace(tmp, dest)
                st["done"] = True
                return
        raise RuntimeError("download failed")
    except Exception as e:
        st["error"] = str(e)
        try:
            os.remove(tmp)
        except OSError:
            pass


def start_download(doc):
    with PROGRESS_LOCK:
        st = PROGRESS.get(doc["id"])
        if st and not st.get("error") and not st.get("done"):
            return st
        st = {"got": 0, "total": doc.get("size") or 0, "done": False, "error": None}
        PROGRESS[doc["id"]] = st
    threading.Thread(target=_download, args=(doc,), daemon=True).start()
    return st


def pick_folder():
    try:
        import tkinter
        from tkinter import filedialog
        root = tkinter.Tk()
        root.withdraw()
        root.attributes("-topmost", True)
        d = filedialog.askdirectory(title="اختر مجلد LibraryData")
        root.destroy()
        return os.path.normpath(d) if d else None
    except Exception:
        return None


# ------------------------------------------------------------------ HTTP
SERVER = None


def api(path, p):
    g = lambda k, d="": (p.get(k) or [d])[0]
    if path == "ping":
        return {"app": APP_NAME}
    if path == "info":
        s = settings()
        counts = {c: sum(1 for d in DOCS.values() if d["cat"] == c) for c in CAT_FOLDER}
        return {"settings": s, "libraryOk": s.get("mode") != "offline" or is_library_data(s.get("libraryData")),
                "version": VERSION, "built": META.get("built"), "pages": META.get("pages"),
                "docs": META.get("docs"), "counts": counts}
    if path == "docs":
        cat = g("cat")
        saved = set(os.listdir(CACHE))
        return [dict(d, available=bool(local_path(d)) or (d["driveId"] + ".pdf") in saved)
                for d in DOCS.values() if d["cat"] == cat]
    if path == "alist":
        if not HAS_ALIST:
            return []
        return q("SELECT year,month,mpage,title,author,doc,page,found FROM alist WHERE kind=? ORDER BY id", (g("kind"),))
    if path == "outline":
        if not HAS_OUTLINE:
            return []
        return q("SELECT level,title,page FROM outline WHERE doc=? ORDER BY id", (int(g("doc", "0")),))
    if path == "search":
        query, scope = g("q"), g("scope")
        match = build_match(query, g("phrase") == "1")
        if not match:
            return {"hits": [], "error": "empty"}
        t0 = time.time()
        limit = 3000
        sql = ("SELECT p.id AS pageId, p.doc AS docId, p.page AS page FROM fts JOIN pages p ON p.id = fts.docid "
               "JOIN docs d ON d.id = p.doc WHERE fts MATCH ?" + (" AND d.cat = ?" if scope else "") +
               " ORDER BY p.id LIMIT %d" % limit)
        try:
            rows = q(sql, (match, scope) if scope else (match,))
        except sqlite3.Error as e:
            return {"hits": [], "error": str(e)}
        for r in rows:
            r["snip"] = snippet(page_text(r["pageId"]), query)
        return {"hits": rows, "limited": len(rows) >= limit, "ms": int((time.time() - t0) * 1000)}
    if path == "issue":
        year = int(g("year", "0") or 0)
        vol = next((d for d in DOCS.values() if d["cat"] == "markos" and d["year"] == year), None)
        if not vol:
            return None
        mi = int(g("month", "0") or 0)
        start = None
        if HAS_OUTLINE:
            for o in q("SELECT title,page FROM outline WHERE doc=? ORDER BY id", (vol["id"],)):
                if month_index(o["title"]) == mi:
                    start = o["page"]
                    break
        pg = max(1, int(g("page", "1") or 1))
        target = start + pg - 1 if start else round(mi * (vol["pages"] or 0) / 12.0) + pg
        return {"docId": vol["id"], "page": max(1, min(target, vol["pages"] or target)), "exact": bool(start)}
    if path == "resolve":
        doc = DOCS.get(int(g("doc", "0")))
        if not doc:
            return {"error": "unknown"}
        if doc_path(doc):
            return {"ready": True, "title": doc["title"], "pages": doc["pages"],
                    "tocPage": doc.get("tocPage"), "pageOffset": doc.get("pageOffset")}
        st = start_download(doc)
        note = "الملف غير موجود في مجلد LibraryData، يتم تنزيله من جوجل درايف." if settings().get("mode") == "offline" else None
        return {"ready": False, "note": note, "title": doc["title"], "pages": doc["pages"],
                "tocPage": doc.get("tocPage"), "pageOffset": doc.get("pageOffset"), **st}
    if path == "progress":
        doc = DOCS.get(int(g("doc", "0")))
        st = PROGRESS.get(doc["id"]) if doc else None
        return st or {"error": "none"}
    if path == "open-external":
        doc = DOCS.get(int(g("doc", "0")))
        pth = doc and doc_path(doc)
        if pth:
            os.startfile(pth)  # noqa: only on Windows
        return {"ok": bool(pth)}
    if path == "pick-folder":
        d = pick_folder()
        return {"path": d, "ok": is_library_data(d)} if d else None
    if path == "set-settings":
        save_settings({"mode": g("mode", "online"), "libraryData": g("libraryData")})
        return settings()
    if path == "cache-info":
        files = [f for f in os.listdir(CACHE) if f.endswith(".pdf")]
        return {"count": len(files), "size": sum(os.path.getsize(os.path.join(CACHE, f)) for f in files)}
    if path == "cache-clear":
        for f in os.listdir(CACHE):
            try:
                os.remove(os.path.join(CACHE, f))
            except OSError:
                pass
        return True
    if path == "quit":
        threading.Timer(0.3, lambda: SERVER.shutdown()).start()
        return True
    raise KeyError(path)


class Handler(BaseHTTPRequestHandler):
    server_version = APP_NAME
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def send_bytes(self, data, ctype, code=200, extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        u = urlparse(self.path)
        path = u.path
        try:
            if path.startswith("/api/"):
                res = api(path[5:], parse_qs(u.query))
                return self.send_bytes(json.dumps(res, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")
            if path.startswith("/pdf/"):
                return self.send_pdf(path[5:])
            name = "index.html" if path in ("/", "") else path.lstrip("/")
            f = os.path.normpath(os.path.join(WEB, name))
            if not f.startswith(os.path.normpath(WEB)) or not os.path.isfile(f):
                return self.send_bytes(b"not found", "text/plain", 404)
            ctype = mimetypes.guess_type(f)[0] or "application/octet-stream"
            if ctype.startswith("text/") or ctype.endswith("javascript"):
                ctype += "; charset=utf-8"
            with open(f, "rb") as fh:
                return self.send_bytes(fh.read(), ctype)
        except KeyError:
            return self.send_bytes(b"not found", "text/plain", 404)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass
        except Exception as e:
            try:
                self.send_bytes(json.dumps({"error": str(e)}).encode(), "application/json", 500)
            except Exception:
                pass

    def send_pdf(self, rest):
        m = re.match(r"(\d+)", rest)
        doc = DOCS.get(int(m.group(1))) if m else None
        pth = doc and doc_path(doc)
        if not pth:
            return self.send_bytes(b"not available", "text/plain", 404)
        size = os.path.getsize(pth)
        start, end = 0, size - 1
        rng = self.headers.get("Range")
        code = 200
        if rng:
            mm = re.match(r"bytes=(\d*)-(\d*)", rng)
            if mm:
                if mm.group(1):
                    start = int(mm.group(1))
                    if mm.group(2):
                        end = min(int(mm.group(2)), size - 1)
                elif mm.group(2):
                    start = max(0, size - int(mm.group(2)))
                code = 206
        length = end - start + 1
        self.send_response(code)
        self.send_header("Content-Type", "application/pdf")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(length))
        self.send_header("Content-Disposition", "inline")
        if code == 206:
            self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
        self.end_headers()
        if self.command == "HEAD":
            return
        with open(pth, "rb") as f:
            f.seek(start)
            left = length
            while left > 0:
                chunk = f.read(min(1 << 20, left))
                if not chunk:
                    break
                self.wfile.write(chunk)
                left -= len(chunk)


# ------------------------------------------------------------------ start
def already_running():
    try:
        with urllib.request.urlopen("http://127.0.0.1:%d/api/ping" % PORT, timeout=1.5) as r:
            return APP_NAME in r.read().decode("utf-8", "replace")
    except Exception:
        return False


def open_ui(url):
    edge_paths = [os.path.join(os.environ.get(v, ""), r"Microsoft\Edge\Application\msedge.exe")
                  for v in ("ProgramFiles(x86)", "ProgramFiles", "LOCALAPPDATA")]
    for e in edge_paths:
        if os.path.isfile(e):
            try:
                t0 = time.time()
                proc = subprocess.Popen([e, "--app=" + url, "--start-maximized", "--no-first-run",
                                         "--user-data-dir=" + os.path.join(DATA, "edge")])

                def watch():
                    proc.wait()
                    # Window closed: stop the server (only if Edge really ran this window).
                    if SERVER is not None and time.time() - t0 > 8:
                        SERVER.shutdown()
                threading.Thread(target=watch, daemon=True).start()
                return
            except Exception:
                pass
    webbrowser.open(url)


def main():
    url = "http://127.0.0.1:%d/" % PORT
    if already_running():
        open_ui(url)
        return
    global SERVER
    try:
        SERVER = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    except OSError:
        s = socket.socket()
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
        s.close()
        SERVER = ThreadingHTTPServer(("127.0.0.1", port), Handler)
        url = "http://127.0.0.1:%d/" % port
    SERVER.daemon_threads = True
    if "--no-browser" not in sys.argv:
        threading.Timer(0.2, open_ui, args=(url,)).start()
    SERVER.serve_forever()


if __name__ == "__main__":
    main()
