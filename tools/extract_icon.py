#!/usr/bin/env python3
"""Takes the icon of the existing FrMattaBooksLib program (setup exe on Google Drive)
and writes windows/build/icon.ico (16-256 px) and windows/web/icon.png."""
import glob
import os
import shutil
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_index as bi  # noqa: E402
from PIL import Image  # noqa: E402

SETUP_ID = "1cj8GBH-uNOdaVNCvQL86kEEHmyeCM5Uc"   # FrMattaBooksLibSetupVer.2.0.exe
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORK = os.path.join(ROOT, "cache", "icon")
OUT_ICO = os.path.join(ROOT, "windows", "build", "icon.ico")
OUT_PNG = os.path.join(ROOT, "windows", "web", "icon.png")


def icons_from(exe):
    d = os.path.join(WORK, "res_" + os.path.basename(exe))
    os.makedirs(d, exist_ok=True)
    subprocess.run(["wrestool", "-x", "-t", "14", "-o", d, exe], capture_output=True)
    return sorted(glob.glob(os.path.join(d, "*.ico")), key=os.path.getsize, reverse=True)


def best_image(ico):
    im = Image.open(ico)
    sizes = sorted(im.ico.sizes(), key=lambda s: s[0] * s[1], reverse=True)
    return im.ico.getimage(sizes[0]).convert("RGBA")


def main():
    shutil.rmtree(WORK, ignore_errors=True)
    os.makedirs(WORK)
    os.makedirs(os.path.dirname(OUT_ICO), exist_ok=True)
    setup = os.path.join(WORK, "setup.exe")
    bi.download(SETUP_ID, setup)
    print("setup exe:", os.path.getsize(setup), "bytes")
    candidates = []
    ext = os.path.join(WORK, "x")
    r = subprocess.run(["innoextract", "-s", "-d", ext, setup], capture_output=True, text=True)
    print("innoextract:", r.returncode, (r.stderr or "")[-300:])
    exes = [p for p in glob.glob(os.path.join(ext, "**", "*.exe"), recursive=True)
            if not os.path.basename(p).lower().startswith("unins")]
    exes.sort(key=os.path.getsize, reverse=True)
    print("program exes:", [os.path.relpath(p, ext) for p in exes[:5]])
    for exe in exes[:3]:
        candidates += icons_from(exe)
    candidates += icons_from(setup)
    img = None
    for ico in candidates:
        try:
            img = best_image(ico)
            print("using icon", os.path.basename(ico), img.size)
            break
        except Exception as e:
            print("bad icon", ico, e)
    if img is None:
        print("WARNING: no icon found, using the Android app icon")
        img = Image.open(os.path.join(ROOT, "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png")).convert("RGBA")
    big = img.resize((256, 256), Image.LANCZOS) if img.size[0] < 256 else img
    big.save(OUT_ICO, sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
    big.save(OUT_PNG)
    print("wrote", OUT_ICO, OUT_PNG)


if __name__ == "__main__":
    main()
