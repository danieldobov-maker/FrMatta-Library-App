"""Arabic normalisation (same as tools/build_index.py)."""
import unicodedata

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


def month_index(s):
    w = map_chars(s or "")
    for i, al in enumerate(MONTH_ALIASES):
        if any(a in w for a in al):
            return i
    return -1


def stem(w):
    if w in ALLAH:
        return "الله"
    for p in PREFIXES:
        if w.startswith(p) and len(w) - len(p) >= 2:
            return w[len(p):]
    return w


def words(s, do_stem=True):
    ws = [w for w in map_chars(s).split(" ") if w]
    return [stem(w) for w in ws] if do_stem else ws
