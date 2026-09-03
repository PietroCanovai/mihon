package eu.kanade.tachiyomi.ui.library

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.YearMonth
import java.util.zip.GZIPInputStream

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
    private var cacheMonth: YearMonth = YearMonth.now()

    private fun evictIfStale() {
        val now = YearMonth.now()
        if (now != cacheMonth) {
            pageCache.clear()
            solicitCache.clear()
            cacheMonth = now
            android.util.Log.d("Solicit", "Cache evicted for new month: $now")
        }
    }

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
            "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36",
        )
        connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        connection.setRequestProperty("Accept-Language", "en-US,en;q=0.5")
        // Request gzip so we can handle it explicitly
        connection.setRequestProperty("Accept-Encoding", "gzip")
        connection.connectTimeout = 20000
        connection.readTimeout = 20000
        connection.instanceFollowRedirects = true

        return try {
            val responseCode = connection.responseCode
            android.util.Log.d(
                "Solicit",
                "Response: $responseCode, Content-Encoding: ${connection.getHeaderField(
                    "Content-Encoding",
                )}, Content-Length: ${connection.getHeaderField("Content-Length")}",
            )

            if (responseCode != 200) {
                android.util.Log.e("Solicit", "HTTP $responseCode for $url")
                return ""
            }

            val encoding = connection.getHeaderField("Content-Encoding")
            val inputStream = if (encoding?.lowercase() == "gzip") {
                GZIPInputStream(connection.inputStream)
            } else {
                connection.inputStream
            }

            val text = inputStream.bufferedReader(Charsets.UTF_8).readText()
            android.util.Log.d("Solicit", "Fetched ${text.length} chars from $url")
            text
        } finally {
            connection.disconnect()
        }
    }

    // Extract the actual bleedingcool.com image URL from either:
    // - a direct URL: https://bleedingcool.com/wp-content/uploads/...
    // - an Optimole URL: https://mlpnk72yciwc.i.optimole.com/.../https://bleedingcool.com/wp-content/uploads/...
    private fun extractImageUrl(src: String): String? {
        val marker = "https://bleedingcool.com/wp-content/uploads/"
        val idx = src.indexOf(marker)
        return if (idx >= 0) src.substring(idx) else null
    }

    private fun buildUrl(publisherSlug: String, month: Int, year: Int): String {
        val monthName = MONTH_NAMES[month] ?: return ""
        return "https://bleedingcool.com/comics/$publisherSlug-$monthName-$year-solicits-and-solicitations/"
    }

    private fun String.toTitleCase(): String =
        lowercase().split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    private fun splitArtistNames(raw: String): List<String> {
        return raw
            .replace(Regex("""\band\b""", RegexOption.IGNORE_CASE), ",")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() && it.length < 60 }
            .map { it.toTitleCase() }
    }

    private fun isAllCapsNameList(line: String): Boolean {
        val trimmed = line.trim()
        val withoutAnd = trimmed.replace(Regex("""\band\b""", RegexOption.IGNORE_CASE), "").trim()
        return withoutAnd.isNotBlank() &&
            withoutAnd == withoutAnd.uppercase() &&
            (trimmed.contains(",") || trimmed.contains(" and ", ignoreCase = true)) &&
            !trimmed.startsWith("$") &&
            !trimmed.startsWith("On Sale", ignoreCase = true) &&
            trimmed.length < 150 &&
            !trimmed.contains("pages") &&
            !trimmed.contains("$")
    }

    private fun inferPublisherSlug(seriesName: String): String? {
        val upper = seriesName.uppercase()
        if (upper.startsWith("ABSOLUTE ") ||
            upper.contains("BATMAN") || upper.contains("SUPERMAN") ||
            upper.contains("WONDER WOMAN") || upper.contains("AQUAMAN") ||
            upper.contains("GREEN LANTERN") || upper.contains("FLASH") ||
            upper.contains("NIGHTWING") || upper.contains("CATWOMAN") ||
            upper.contains("BATGIRL") || upper.contains("BATWOMAN") ||
            upper.contains("HARLEY QUINN") || upper.contains("POISON IVY") ||
            upper.contains("JUSTICE LEAGUE") || upper.contains("SUPERGIRL") ||
            upper.contains("DETECTIVE COMICS") || upper.contains("ACTION COMICS") ||
            upper.contains("JSA") || upper.contains("LOBO") ||
            upper.contains("MARTIAN MANHUNTER") || upper.contains("TITANS")
        ) {
            return "dc-comics-full"
        }

        if (upper.contains("SPIDER-MAN") || upper.contains("SPIDER MAN") ||
            upper.contains("AVENGERS") || upper.contains("X-MEN") ||
            upper.contains("WOLVERINE") || upper.contains("IRON MAN") ||
            upper.contains("CAPTAIN AMERICA") || upper.contains("THOR") ||
            upper.contains("HULK") || upper.contains("DAREDEVIL") ||
            upper.contains("FANTASTIC FOUR") || upper.contains("VENOM") ||
            upper.contains("DEADPOOL") || upper.contains("CAPTAIN MARVEL") ||
            upper.contains("BLACK PANTHER") || upper.contains("DOCTOR STRANGE")
        ) {
            return "marvel-comics-full"
        }

        return null
    }

    private fun isValidCoverUrl(url: String): Boolean =
        url.contains("/wp-content/uploads/20") &&
            !url.contains("logo") && !url.contains("avatar") &&
            !url.contains("author") && !url.contains("cgc") &&
            !url.contains("bc-logo")

    private fun extractAllImageUrls(html: String): List<Pair<Int, String>> {
        val results = mutableListOf<Pair<Int, String>>()
        val seen = mutableSetOf<String>()

        val hrefPattern = Regex("""<a\s[^>]*href="([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        for (match in hrefPattern.findAll(html)) {
            val href = match.groupValues[1]
            val extracted = extractImageUrl(href) ?: continue
            if (isValidCoverUrl(extracted) && seen.add(extracted)) {
                results.add(match.range.first to extracted)
            }
        }

        val dataOptSrcPattern = Regex("""<img\s[^>]*data-opt-src="([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        for (match in dataOptSrcPattern.findAll(html)) {
            val src = match.groupValues[1]
            val extracted = extractImageUrl(src) ?: continue
            if (isValidCoverUrl(extracted) && seen.add(extracted)) {
                results.add(match.range.first to extracted)
            }
        }

        val srcPattern = Regex("""<img\s[^>]*src="([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        for (match in srcPattern.findAll(html)) {
            val src = match.groupValues[1]
            val extracted = extractImageUrl(src) ?: continue
            if (isValidCoverUrl(extracted) && seen.add(extracted)) {
                results.add(match.range.first to extracted)
            }
        }

        return results.sortedBy { it.first }
    }

    private fun decodeHtmlEntities(text: String): String {
        return text
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&nbsp;", " ").replace("&#8217;", "'").replace("&#8216;", "'")
            .replace("&#8220;", "\"").replace("&#8221;", "\"").replace("&#8230;", "…")
            .replace("&mdash;", "—").replace("&hellip;", "…").replace("&ndash;", "–")
            .replace("&Scaron;", "Š").replace("&#262;", "Ć").replace("&#268;", "Č")
            .replace(Regex("""&[a-zA-Z0-9#]+;"""), "")
    }

    private fun stripAllTags(html: String): String {
        return html
            .replace(Regex("""<script[^>]*>.*?</script>""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""<style[^>]*>.*?</style>""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""</p>|</div>|</li>|</h[1-6]>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), "")
            .let { decodeHtmlEntities(it) }
    }

    private fun tokenize(html: String): List<Token> {
        val tokens = mutableListOf<Token>()

        val articleMatch = Regex(
            """<article[^>]*>(.*?)</article>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)
        val articleHtml = articleMatch?.groupValues?.get(1) ?: html

        android.util.Log.d("Solicit", "Article HTML length: ${articleHtml.length}")

        val imageEntries = extractAllImageUrls(articleHtml)
        android.util.Log.d("Solicit", "Found ${imageEntries.size} images in article")

        data class Span(val start: Int, val end: Int)
        val skipSpans = mutableListOf<Span>()

        val galleryDivPattern = Regex(
            """<(?:div|style)[^>]*(?:id="gallery-\d+"|gallery)[^>]*>.*?</(?:div|style)>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        for (match in galleryDivPattern.findAll(articleHtml)) {
            skipSpans.add(Span(match.range.first, match.range.last + 1))
        }

        val imgLinkPattern = Regex(
            """<a\s[^>]*href="[^"]*(?:optimole|bleedingcool\.com/wp-content)[^"]*"[^>]*>[\s\S]*?</a>""",
            RegexOption.IGNORE_CASE,
        )
        for (match in imgLinkPattern.findAll(articleHtml)) {
            skipSpans.add(Span(match.range.first, match.range.last + 1))
        }

        val sortedSkips = skipSpans.sortedBy { it.start }
        val imageQueue = ArrayDeque(imageEntries)

        var pos = 0
        val textBuffer = StringBuilder()

        fun flushText() {
            if (textBuffer.isNotBlank()) {
                val cleaned = stripAllTags(textBuffer.toString())
                for (line in cleaned.lines()) {
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty() &&
                        !trimmed.startsWith("{") && !trimmed.startsWith(".") &&
                        !trimmed.contains("margin:") && !trimmed.contains("float:") &&
                        !trimmed.contains("gallery") && !trimmed.contains("padding:")
                    ) {
                        tokens.add(Token.Text(trimmed))
                    }
                }
                textBuffer.clear()
            }
        }

        for (skip in sortedSkips) {
            if (skip.start > pos) {
                textBuffer.append(articleHtml.substring(pos, skip.start))
            }
            flushText()
            while (imageQueue.isNotEmpty() && imageQueue.first().first < skip.end) {
                val (_, url) = imageQueue.removeFirst()
                tokens.add(Token.Image(url))
            }
            pos = skip.end
        }
        if (pos < articleHtml.length) {
            textBuffer.append(articleHtml.substring(pos))
        }
        flushText()
        while (imageQueue.isNotEmpty()) {
            val (_, url) = imageQueue.removeFirst()
            tokens.add(Token.Image(url))
        }

        return tokens
    }

    private fun parsePage(html: String): Map<String, SolicitInfo> {
        val results = mutableMapOf<String, SolicitInfo>()
        val issueTitlePattern = Regex("""^([A-Z][A-Z0-9\s/:!&'",.#\-]+#\d+[\w.]*)$""")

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
                        val cb = currentBlock
                        when {
                            isMetaLine(line) -> cb.metaLines.add(line)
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
            val (writer, artist) = parseWriterArtist(block.metaLines)
            val synopsis = block.synopsisLines
                .joinToString(" ").trim()
                .replace(Regex("""\s*\{[^}]*\}"""), "")
                .replace(Regex("""margin[^;]+;"""), "")
                .replace(Regex("""float[^;]+;"""), "")
                .trim()
                .ifEmpty { null }

            val covers = buildCoverList(block.images, block.metaLines)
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

    private fun isMetaLine(line: String): Boolean {
        val lower = line.lowercase()
        val trimmed = line.trim()
        return trimmed.startsWith("Writer") ||
            trimmed.startsWith("Artist") ||
            trimmed.startsWith("Cover Artist") ||
            trimmed.startsWith("On Sale") ||
            lower.startsWith("variant covers by") ||
            lower.startsWith("variant cover by") ||
            lower.startsWith("foil variant") ||
            lower.startsWith("foil cover") ||
            lower.startsWith("blank") ||
            lower.startsWith("next level") ||
            lower.startsWith("incentive") ||
            lower.startsWith("(w)") ||
            lower.startsWith("(a)") ||
            lower.startsWith("(ca)") ||
            lower.startsWith("collects") ||
            trimmed.matches(Regex("""^1:\d+.*""")) ||
            trimmed.matches(Regex("""^\$[\d.]+.*""")) ||
            trimmed.matches(Regex("""^\d+ pages.*""")) ||
            trimmed.matches(Regex(""".*\| \d+ pages.*""")) ||
            trimmed.matches(Regex(""".*pages.*\|.*""")) ||
            trimmed.matches(Regex(""".*ISBN.*""")) ||
            trimmed.matches(Regex(""".*Hardcover.*|.*Softcover.*""")) ||
            isAllCapsNameList(trimmed)
    }

    private fun buildCoverList(images: List<String>, metaLines: List<String>): List<CoverImage> {
        var coverArtist: String? = null
        val variantArtists = mutableListOf<String>()
        var lastWasCoverArtist = false

        for (line in metaLines) {
            val lower = line.lowercase()
            val trimmed = line.trim()
            when {
                lower.startsWith("cover artist") && trimmed.contains(":") -> {
                    val name = trimmed.substringAfter(":").trim()
                    if (name.isNotBlank()) coverArtist = name.toTitleCase()
                    lastWasCoverArtist = true
                }
                lastWasCoverArtist && isAllCapsNameList(trimmed) -> {
                    splitArtistNames(trimmed).forEach { variantArtists.add(it) }
                    lastWasCoverArtist = false
                }
                lower.startsWith("variant covers by") || lower.startsWith("variant cover by") -> {
                    val byPart = trimmed.substringAfter(" by ", "").trim()
                    splitArtistNames(byPart).forEach { variantArtists.add(it) }
                    lastWasCoverArtist = false
                }
                lower.matches(Regex("""^1:\d+.*variant.*cover.*by .+""")) -> {
                    val name = trimmed.substringAfterLast(" by ").trim()
                    if (name.isNotBlank()) variantArtists.add(name.toTitleCase())
                    lastWasCoverArtist = false
                }
                lower.startsWith("foil") && lower.contains(" by ") -> {
                    val name = trimmed.substringAfterLast(" by ").trim()
                    if (name.isNotBlank()) variantArtists.add(name.toTitleCase())
                    lastWasCoverArtist = false
                }
                lower.startsWith("next level") && lower.contains(" by ") -> {
                    val name = trimmed.substringAfterLast(" by ").trim()
                    if (name.isNotBlank()) variantArtists.add(name.toTitleCase())
                    lastWasCoverArtist = false
                }
                lower.startsWith("(w)") || lower.startsWith("(a)") || lower.startsWith("(ca)") -> {
                    val caMatch = Regex("""\(ca\)\s*([^(]+)""", RegexOption.IGNORE_CASE).find(trimmed)
                    if (caMatch != null && coverArtist == null) {
                        coverArtist = caMatch.groupValues[1].trim().toTitleCase()
                    }
                    lastWasCoverArtist = false
                }
                else -> lastWasCoverArtist = false
            }
        }

        if (images.isEmpty()) return emptyList()

        fun isMainCoverImage(url: String): Boolean {
            val filename = url.substringAfterLast("/").lowercase()
            return (
                filename.contains("-main") || filename.contains("_main") ||
                    filename.contains("main-cover") || filename.contains("cover-main")
                ) &&
                !filename.contains("variant") && !filename.contains("-oto-") &&
                !filename.contains("_oto_") && !filename.contains("1-25") &&
                !filename.contains("foil") && !filename.contains("next-level") &&
                !filename.contains("things-to-come") && !filename.contains("april-drool")
        }

        fun imageMatchesArtist(imageUrl: String, artistName: String?): Boolean {
            if (artistName == null) return false
            val filename = imageUrl.substringAfterLast("/").lowercase()
            val nameParts = artistName.lowercase()
                .replace(Regex("""[^a-z\s]"""), " ")
                .split(" ")
                .filter { it.length > 2 }
            return nameParts.any { part -> filename.contains(part) }
        }

        val mainCoverIndex = images.indexOfFirst { isMainCoverImage(it) }
        val result = mutableListOf<CoverImage>()
        val usedImageIndices = mutableSetOf<Int>()

        if (mainCoverIndex >= 0) {
            result.add(CoverImage(url = images[mainCoverIndex], artist = coverArtist))
            usedImageIndices.add(mainCoverIndex)
        }

        for (variantArtist in variantArtists) {
            val matchIdx = images.indices.firstOrNull { idx ->
                idx !in usedImageIndices && imageMatchesArtist(images[idx], variantArtist)
            }
            if (matchIdx != null) {
                result.add(CoverImage(url = images[matchIdx], artist = variantArtist))
                usedImageIndices.add(matchIdx)
            }
        }

        if (mainCoverIndex < 0) {
            val matchIdx = images.indices.firstOrNull { idx ->
                idx !in usedImageIndices && imageMatchesArtist(images[idx], coverArtist)
            }
            if (matchIdx != null) {
                result.add(0, CoverImage(url = images[matchIdx], artist = coverArtist))
                usedImageIndices.add(matchIdx)
            }
        }

        images.indices.filter { it !in usedImageIndices }.forEach { idx ->
            result.add(CoverImage(url = images[idx], artist = null))
        }

        android.util.Log.d("Solicit", "  Covers: ${result.map { "${it.artist}→${it.url.takeLast(30)}" }}")
        return result
    }

    private fun parseWriterArtist(metaLines: List<String>): Pair<String?, String?> {
        var writer: String? = null
        var artist: String? = null

        for (line in metaLines) {
            val lower = line.lowercase()
            val trimmed = line.trim()
            when {
                trimmed.startsWith("Writer:") || trimmed.startsWith("Writer(s):") -> {
                    writer = trimmed.removePrefix("Writer(s):").removePrefix("Writer:").trim().toTitleCase()
                }
                trimmed.startsWith("Artist:") || trimmed.startsWith("Artist(s):") -> {
                    artist = trimmed.removePrefix("Artist(s):").removePrefix("Artist:").trim().toTitleCase()
                }
                lower.startsWith("(w)") -> {
                    val wMatch = Regex("""\(w\)\s*([^(]+)""", RegexOption.IGNORE_CASE).find(trimmed)
                    val aMatch = Regex("""\(a\)\s*([^(]+)""", RegexOption.IGNORE_CASE).find(trimmed)
                    if (wMatch != null && writer == null) writer = wMatch.groupValues[1].trim().toTitleCase()
                    if (aMatch != null && artist == null) artist = aMatch.groupValues[1].trim().toTitleCase()
                }
            }
        }

        return Pair(writer, artist)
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
        val cleanName = seriesName
            .replace(Regex("""\s*\(\d{4}\)\s*"""), "")
            .trim()
        return normalizeKey("${cleanName.uppercase()} #$issueNumber")
    }

    private suspend fun lookupInPages(
        slug: String,
        seriesName: String,
        issueNumber: String,
        releaseDate: LocalDate,
    ): SolicitInfo? {
        val monthsToTry = listOf(
            releaseDate.monthValue to releaseDate.year,
            releaseDate.minusMonths(1).monthValue to releaseDate.minusMonths(1).year,
            releaseDate.plusMonths(1).monthValue to releaseDate.plusMonths(1).year,
        )
        val lookupKey = makeLookupKey(seriesName, issueNumber)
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
            android.util.Log.d("Solicit", "Looking up '$lookupKey' in $pageKey (${parsed.size} entries)")
            val info = parsed[lookupKey]
            if (info != null) return info
        }
        return null
    }

    suspend fun getSolicitInfo(
        seriesName: String,
        issueNumber: String?,
        releaseDate: LocalDate,
        publisher: String?,
    ): SolicitInfo? = withContext(Dispatchers.IO) {
        evictIfStale()
        if (issueNumber == null || publisher == null) return@withContext null

        val cacheKey = "${seriesName.lowercase()}-$issueNumber"
        solicitCache[cacheKey]?.let { return@withContext it }

        val slug = PUBLISHER_SLUGS[publisher.uppercase()] ?: run {
            android.util.Log.d("Solicit", "No publisher slug for: $publisher")
            return@withContext null
        }

        val info = lookupInPages(slug, seriesName, issueNumber, releaseDate)
        if (info != null) solicitCache[cacheKey] = info
        info
    }

    suspend fun getSolicitInfoOnDemand(
        seriesName: String,
        issueNumber: String?,
        releaseDate: LocalDate,
        publisher: String?,
    ): SolicitInfo? = withContext(Dispatchers.IO) {
        evictIfStale()
        if (issueNumber == null) return@withContext null

        val cacheKey = "${seriesName.lowercase()}-$issueNumber"
        solicitCache[cacheKey]?.let { return@withContext it }

        val slugsToTry = mutableListOf<String>()
        if (publisher != null) {
            PUBLISHER_SLUGS[publisher.uppercase()]?.let { slugsToTry.add(it) }
        }
        if (slugsToTry.isEmpty()) {
            inferPublisherSlug(seriesName)?.let { slugsToTry.add(it) }
        }
        if (slugsToTry.isEmpty()) {
            android.util.Log.d("Solicit", "Cannot determine publisher for: $seriesName")
            return@withContext null
        }

        for (slug in slugsToTry) {
            val info = lookupInPages(slug, seriesName, issueNumber, releaseDate)
            if (info != null) {
                solicitCache[cacheKey] = info
                return@withContext info
            }
        }
        null
    }

    fun clearCache() {
        pageCache.clear()
        solicitCache.clear()
        cacheMonth = YearMonth.now()
        android.util.Log.d("Solicit", "Cache manually cleared")
    }
}
