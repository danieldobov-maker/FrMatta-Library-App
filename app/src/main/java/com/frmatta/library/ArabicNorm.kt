package com.frmatta.library

import java.text.Normalizer

/** Arabic search normalisation. Must stay identical to tools/build_index.py. */
object ArabicNorm {
    private val ALLAH = setOf("الله", "لله", "بالله", "والله", "فالله", "تالله")
    private val PREFIXES = arrayOf("وبال", "وكال", "فبال", "وال", "فال", "بال", "كال", "لل", "ال")

    fun mapChars(s: String): String {
        val n = Normalizer.normalize(s, Normalizer.Form.NFKC)
        val sb = StringBuilder(n.length)
        for (ch in n) {
            val c = ch.code
            if ((c in 0x0610..0x061A) || (c in 0x064B..0x065F) || c == 0x0670 ||
                (c in 0x06D6..0x06ED) || c == 0x0640
            ) continue
            val m: Char = when (c) {
                0x0623, 0x0625, 0x0622, 0x0671 -> 'ا'
                0x0649, 0x0626, 0x06CC -> 'ي'
                0x0629 -> 'ه'
                0x0624 -> 'و'
                0x06A9 -> 'ك'
                in 0x0660..0x0669 -> '0' + (c - 0x0660)
                in 0x06F0..0x06F9 -> '0' + (c - 0x06F0)
                else -> ch.lowercaseChar()
            }
            val mc = m.code
            if ((mc in 0x0621..0x064A) || m in 'a'..'z' || m in '0'..'9') sb.append(m) else sb.append(' ')
        }
        return sb.toString()
    }

    fun stem(w: String): String {
        if (w in ALLAH) return "الله"
        for (p in PREFIXES) {
            if (w.startsWith(p) && w.length - p.length >= 2) return w.substring(p.length)
        }
        return w
    }

    fun words(s: String): List<String> =
        mapChars(s).split(' ').filter { it.isNotEmpty() }.map { stem(it) }

    /** Builds an FTS4 MATCH expression, or null if nothing searchable was typed. */
    fun buildMatch(query: String, phrase: Boolean): String? {
        val toks = ArrayList<String>()
        for (part in query.trim().split(Regex("\\s+"))) {
            if (part.isEmpty()) continue
            val star = part.endsWith("*")
            val ws = words(part)
            ws.forEachIndexed { i, w -> toks.add(if (star && i == ws.lastIndex) "$w*" else w) }
        }
        if (toks.isEmpty()) return null
        return if (phrase) "\"" + toks.joinToString(" ") + "\"" else toks.joinToString(" ")
    }
}
