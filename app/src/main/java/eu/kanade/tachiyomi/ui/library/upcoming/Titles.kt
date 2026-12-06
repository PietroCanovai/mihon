package eu.kanade.tachiyomi.ui.library.upcoming

import java.text.Normalizer

internal object Titles {

    private val parenthesized = Regex("""\([^)]*\)|\[[^]]*]""")
    private val diacritics = Regex("""\p{Mn}+""")
    private val nonAlphanumeric = Regex("""[^\p{L}\p{N}]+""")

    /**
     * Reduces a title to lowercase words so that spellings from different sites compare equal:
     * `Star Wars|Marvel: Hope Assembles (2026)` and `Star Wars Marvel Hope Assembles` both become
     * `star wars marvel hope assembles`.
     */
    fun normalize(title: String): String {
        val withoutQualifiers = title.replace(parenthesized, " ")
        val withoutAccents = Normalizer.normalize(withoutQualifiers, Normalizer.Form.NFD).replace(diacritics, "")
        val words = withoutAccents
            .lowercase()
            .replace("&", " and ")
            .replace("'", "")
            .replace("’", "")
            .split(nonAlphanumeric)
            .filter { it.isNotEmpty() }
        return words
            .dropWhile { it == "the" && words.size > 1 }
            .joinToString(" ")
    }

    /** Similarity of two normalized titles from 0 (unrelated) to 1 (equal). */
    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val longest = maxOf(a.length, b.length)
        if (longest == 0) return 1.0
        return 1.0 - levenshtein(a, b).toDouble() / longest
    }

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val substitution = previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, substitution)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}
