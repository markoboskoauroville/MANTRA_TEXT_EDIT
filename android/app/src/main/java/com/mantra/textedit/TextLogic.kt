package com.mantra.textedit

/** The parts that need no Android: what a copy keeps, where the lines start, what a search finds. */
object TextLogic {
    /** A copy never carries the spaces after the last word: every line loses its trailing blanks, and so does the end. */
    fun trimCopy(s: CharSequence): String = s.toString().split('\n').joinToString("\n") { it.trimEnd() }.trimEnd()

    fun lineStarts(s: CharSequence): IntArray {
        var n = 1
        for (i in 0 until s.length) if (s[i] == '\n') n++
        val a = IntArray(n); var k = 1
        for (i in 0 until s.length) if (s[i] == '\n') a[k++] = i + 1
        return a
    }

    /** Index of the line that holds offset [off]. */
    fun lineOf(starts: IntArray, off: Int): Int {
        var lo = 0; var hi = starts.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) ushr 1; if (starts[mid] <= off) lo = mid else hi = mid - 1 }
        return lo
    }

    fun pattern(q: String, case: Boolean, word: Boolean, regex: Boolean): Regex? {
        if (q.isEmpty()) return null
        return try {
            var p = if (regex) q else Regex.escape(q)
            if (word) p = "\\b(?:$p)\\b"
            Regex(p, if (case) setOf(RegexOption.MULTILINE) else setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
        } catch (e: Exception) { null }
    }

    fun find(text: String, r: Regex?, max: Int = 5000): List<IntRange> =
        if (r == null) emptyList() else r.findAll(text).map { it.range }.filter { !it.isEmpty() }.take(max).toList()
}
