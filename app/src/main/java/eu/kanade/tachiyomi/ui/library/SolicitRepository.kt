package eu.kanade.tachiyomi.ui.library

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

data class CoverImage(
    val url: String,
    val artist: String?,
)

data class SolicitInfo(
    val writer: String?,
    val artist: String?,
    val synopsis: String?,
    val covers: List<CoverImage>,
)

private sealed class Token {
    data class Image(val url: String) : Token()
    data class Text(val line: String) : Token()
}

private data class IssueBlock(
    val title: String,
    val images: MutableList<String> = mutableListOf(),
    val metaLines: MutableList<String> = mutableListOf(),
    val synopsisLines: MutableList<String> = mutableListOf(),
)

class SolicitRepository(context: Context) {

    private val pageCache = mutableMapOf<String, String>()
    private val solicitCache = mutableMapOf<String, SolicitInfo>()

    companion object {
        private val PUBLISHER_SLUGS = mapOf(
            "DC COMICS" to "dc-comics-full",
            "MARVEL COMICS" to "marvel-comics-full",
            "IMAGE COMICS" to "image-comics-full",
            "BOOM! STUDIOS" to "boom-studios-full",
            "IDW PUBLISHING" to "idw-publishing-full",
            "DARK HORSE COMICS" to "dark-horse-comics-full",
            "DYNAMITE ENTERTAINMENT" to "dynamite-entertainment-full",
        )

        private val MONTH_NAMES = mapOf(
            1 to "january", 2 to "february", 3 to "march", 4 to "april",
            5 to "may", 6 to "june", 7 to "july", 8 to "august",
            9 to "september", 10 to "october", 11 to "november", 12 to "december",
        )
    }

    private fun fetch(url: String): String {
        android.util.Log.d("Solicit", "Fetching: $url")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36",
        )
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        return try {
            connection.inputStream.bufferedReader().readText()
        } finally {
            connection.disconnect()
        }
    }

    private fun extractImageUrl(src: String): String? {
        val marker = "https://bleedingcool.com/wp-content/uploads/"
        val idx = src.indexOf(marker)
        return if (idx >= 0) src.substring(idx) else null
    }

    private fun buildUrl(publisherSlug: String, month: Int, year: Int): String {
        val monthName = MONTH_NAMES[month] ?: return ""
        return "https://bleedingcool.com/comics/$publisherSlug-$monthName-$year-solicits-and-solicitations/"
    }

    private fun parseVariantArtists(metaLines: List<String>): List<String> {
        val artists = mutableListOf<String>()
        for (line in metaLines) {
            val lower = line.lowercase()
            when {
                lower.startsWith("cover artist") -> {
                    val name = line.substringAfter(":").trim()
                    if (name.isNotBlank()) artists.add(0, name)
                }
                lower.contains("variant cover") && lower.contains(" by ") -> {
                    val byPart = line.substringAfter(" by ", "").trim()
                    if (byPart.isNotBlank()) {
                        byPart.replace(" and ", ", ").split(",")
                            .map { it.trim() }
                            .filter { it.isNotBlank() && !it.startsWith("more") }
                            .forEach { artists.add(it) }
                    }
                }
                lower.startsWith("foil variant") && lower.contains(" by ") -> {
                    val name = line.substringAfter(" by ").trim()
                    if (name.isNotBlank()) artists.add(name)
                }
                lower.startsWith("next level") && lower.contains(" by ") -> {
                    val name = line.substringAfter(" by ").trim()
                    if (name.isNotBlank()) artists.add(name)
                }
            }
        }
        return artists
    }

    private fun tokenize(html: String): List<Token> {
        val tokens = mutableListOf<Token>()
        val seenUrls = mutableSetOf<String>()

        // We walk through the HTML character by character effectively,
        // extracting <a href=...><img...></a> blocks for images (full res via href)
        // and text content between tags for text tokens.

        // Step 1: extract article content
        val articleHtml = Regex(
            """<article[^>]*>(.*?)</article>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)?.groupValues?.get(1) ?: html

        // Step 2: find all <a href="...optimole..."><img...></a> and record their positions + URLs
        // Use the href (full res) not the img src (thumbnail)
        val aImgPattern = Regex(
            """<a\s[^>]*href="([^"]*(?:optimole|bleedingcool\.com/wp-content)[^"]*)"[^>]*>\s*(?:<img[^>]*>\s*)+</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        // Step 3: find standalone <img> tags not inside <a> (fallback)
        val imgPattern = Regex("""<img\s[^>]*src="([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)

        // Build a list of (startIndex, endIndex, imageUrl) for all image elements
        data class ImgSpan(val start: Int, val end: Int, val url: String)
        val imgSpans = mutableListOf<ImgSpan>()

        for (match in aImgPattern.findAll(articleHtml)) {
            val href = match.groupValues[1]
            val extracted = extractImageUrl(href) ?: continue
            if (extracted.contains("/wp-content/uploads/20") &&
                !extracted.contains("logo") && !extracted.contains("avatar") &&
                !extracted.contains("author")
            ) {
                imgSpans.add(ImgSpan(match.range.first, match.range.last + 1, extracted))
            }
        }

        // Find standalone imgs not already covered by an <a> span
        for (match in imgPattern.findAll(articleHtml)) {
            val alreadyCovered = imgSpans.any { it.start <= match.range.first && match.range.last < it.end }
            if (alreadyCovered) continue
            val src = match.groupValues[1]
            val extracted = extractImageUrl(src) ?: continue
            if (extracted.contains("/wp-content/uploads/20") &&
                !extracted.contains("logo") && !extracted.contains("avatar") &&
                !extracted.contains("author")
            ) {
                imgSpans.add(ImgSpan(match.range.first, match.range.last + 1, extracted))
            }
        }

        imgSpans.sortBy { it.start }

        // Step 4: walk the article HTML, emitting tokens in order
        var pos = 0
        val textBuffer = StringBuilder()

        fun flushText() {
            if (textBuffer.isNotBlank()) {
                val decoded = textBuffer.toString()
                    .replace(Regex("<[^>]+>"), " ")
                    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&nbsp;", " ").replace("&#8217;", "'").replace("&#8216;", "'")
                    .replace("&#8220;", "\"").replace("&#8221;", "\"").replace("&#8230;", "…")
                    .replace(Regex("""<br\s*/?>"""), "\n")

                for (line in decoded.lines()) {
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) tokens.add(Token.Text(trimmed))
                }
                textBuffer.clear()
            }
        }

        for (span in imgSpans) {
            if (span.start > pos) {
                textBuffer.append(articleHtml.substring(pos, span.start))
            }
            flushText()
            if (seenUrls.add(span.url)) {
                tokens.add(Token.Image(span.url))
            }
            pos = span.end
        }

        if (pos < articleHtml.length) {
            textBuffer.append(articleHtml.substring(pos))
        }
        flushText()

        return tokens
    }

    private fun parsePage(html: String): Map<String, SolicitInfo> {
        val results = mutableMapOf<String, SolicitInfo>()
        val issueTitlePattern = Regex("""^([A-Z][A-Z0-9\s/:!&'",.\-]+#\d+[\w.]*)$""")

        val tokens = tokenize(html)

        val blocks = mutableListOf<IssueBlock>()
        var pendingImages = mutableListOf<String>()
        var currentBlock: IssueBlock? = null
        var inSynopsis = false

        for (token in tokens) {
            when (token) {
                is Token.Image -> pendingImages.add(token.url)
                is Token.Text -> {
                    val line = token.line
                    if (issueTitlePattern.matchEntire(line) != null && line.length < 120) {
                        currentBlock?.let { blocks.add(it) }
                        currentBlock = IssueBlock(title = line, images = pendingImages)
                        pendingImages = mutableListOf()
                        inSynopsis = false
                    } else if (currentBlock != null) {
                        val cb = currentBlock!!
                        when {
                            line.startsWith("Writer") || line.startsWith("Artist") ||
                                line.startsWith("Cover Artist") || line.startsWith("On Sale") ||
                                line.startsWith("Variant") || line.startsWith("Foil") ||
                                line.startsWith("Blank") || line.startsWith("1:") ||
                                line.startsWith("Next Level") || line.startsWith("Incentive") ||
                                line.matches(Regex("""^\$[\d.]+.*""")) ||
                                line.matches(Regex("""^\d+ pages.*""")) ||
                                line.matches(Regex(""".*\| \d+ pages.*""")) -> {
                                cb.metaLines.add(line)
                                inSynopsis = false
                            }
                            line.length > 50 && !line.all { it.isUpperCase() || !it.isLetter() } -> {
                                inSynopsis = true
                                cb.synopsisLines.add(line)
                            }
                            inSynopsis -> cb.synopsisLines.add(line)
                            else -> cb.metaLines.add(line)
                        }
                    } else {
                        pendingImages.clear()
                    }
                }
            }
        }
        currentBlock?.let { blocks.add(it) }

        android.util.Log.d("Solicit", "Found ${blocks.size} issue blocks in page")

        for (block in blocks) {
            var writer: String? = null
            var artist: String? = null

            for (line in block.metaLines) {
                when {
                    line.startsWith("Writer:") || line.startsWith("Writer(s):") ->
                        writer = line.removePrefix("Writer(s):").removePrefix("Writer:").trim()
                    line.startsWith("Artist:") || line.startsWith("Artist(s):") ->
                        artist = line.removePrefix("Artist(s):").removePrefix("Artist:").trim()
                }
            }

            val synopsis = block.synopsisLines.joinToString(" ").trim().ifEmpty { null }
            val artistNames = parseVariantArtists(block.metaLines)
            val covers = block.images.mapIndexed { idx, url ->
                CoverImage(
                    url = url,
                    artist = artistNames.getOrNull(idx)?.let { name ->
                        name.lowercase().split(" ")
                            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                    },
                )
            }

            val info = SolicitInfo(writer = writer, artist = artist, synopsis = synopsis, covers = covers)
            val key = normalizeKey(block.title)
            results[key] = info
            android.util.Log.d(
                "Solicit",
                "  Parsed: '$key' writer=$writer covers=${covers.size} synopsis=${synopsis?.take(40)}",
            )
        }

        return results
    }

    private fun normalizeKey(title: String): String {
        return title
            .uppercase()
            .replace(Regex("""#(\d+).*"""), " $1")
            .replace(Regex("""[^A-Z0-9 ]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun makeLookupKey(seriesName: String, issueNumber: String): String {
        return normalizeKey("${seriesName.uppercase()} #$issueNumber")
    }

    suspend fun getSolicitInfo(
        seriesName: String,
        issueNumber: String?,
        releaseDate: LocalDate,
        publisher: String?,
    ): SolicitInfo? = withContext(Dispatchers.IO) {
        if (issueNumber == null) return@withContext null

        val cacheKey = "${seriesName.lowercase()}-$issueNumber"
        solicitCache[cacheKey]?.let { return@withContext it }

        val slug = publisher?.let { PUBLISHER_SLUGS[it.uppercase()] } ?: run {
            android.util.Log.d("Solicit", "No publisher slug for: $publisher")
            return@withContext null
        }

        val monthsToTry = listOf(
            releaseDate.monthValue to releaseDate.year,
            releaseDate.minusMonths(1).monthValue to releaseDate.minusMonths(1).year,
            releaseDate.plusMonths(1).monthValue to releaseDate.plusMonths(1).year,
        )

        for ((month, year) in monthsToTry) {
            val pageKey = "$slug-$month-$year"
            val pageHtml = pageCache.getOrPut(pageKey) {
                try {
                    fetch(buildUrl(slug, month, year))
                } catch (e: Exception) {
                    android.util.Log.w("Solicit", "Failed to fetch $pageKey: ${e.message}")
                    ""
                }
            }
            if (pageHtml.isEmpty()) continue

            val parsed = parsePage(pageHtml)
            val lookupKey = makeLookupKey(seriesName, issueNumber)
            android.util.Log.d("Solicit", "Looking up '$lookupKey' in $pageKey (${parsed.size} entries)")

            val info = parsed[lookupKey]
            if (info != null) {
                solicitCache[cacheKey] = info
                return@withContext info
            }
        }

        android.util.Log.d("Solicit", "No solicit found for $seriesName #$issueNumber")
        null
    }
}
