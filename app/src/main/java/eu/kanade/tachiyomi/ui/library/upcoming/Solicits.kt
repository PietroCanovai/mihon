package eu.kanade.tachiyomi.ui.library.upcoming

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.minus
import kotlinx.datetime.minusMonth
import kotlinx.datetime.yearMonth
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the solicitation (synopsis, credits and covers) of a comic issue in Bleeding Cool's monthly
 * "full solicits" articles.
 *
 * Article slugs differ from month to month and the site's search ranks by date, so every post
 * mentioning solicits from the months a release month is solicited in is listed once and matched
 * by slug. Listings and parsed articles are kept for the app session.
 */
@Inject
@SingleIn(AppScope::class)
class SolicitSource(
    private val networkHelper: NetworkHelper,
    private val json: Json,
) {

    private val listings = ConcurrentHashMap<YearMonth, List<WpPost>>()
    private val articles = ConcurrentHashMap<String, Map<String, SolicitInfo>>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun find(seriesName: String, number: String, publisher: String, onSale: LocalDate): SolicitInfo? {
        val key = SolicitParser.issueKey(seriesName, number)
        // Issues are solicited for their planned month and sometimes ship a month late.
        val months = listOf(onSale.yearMonth, onSale.yearMonth.minusMonth())
        return try {
            months.firstNotNullOfOrNull { month -> issuesFor(publisher, month)[key] }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Couldn't look up the solicit of $seriesName #$number" }
            null
        }
    }

    private suspend fun issuesFor(publisher: String, month: YearMonth): Map<String, SolicitInfo> {
        val cacheKey = "${publisherToken(publisher)}|$month"
        return cached(articles, cacheKey, lockKey = cacheKey) { readPublisherMonth(publisher, month) }
    }

    private suspend fun readPublisherMonth(publisher: String, month: YearMonth): Map<String, SolicitInfo> {
        val token = publisherToken(publisher)
        val monthSlug = "${month.month.name.lowercase()}-${month.year}"
        val candidates = cached(listings, month, lockKey = "listing|$month") { listSolicitPosts(month) }
            .filter { post ->
                val words = post.slug.split('-')
                // The daily "Lying In The Gutters" roundup names the month's most-read solicits.
                monthSlug in post.slug && words.any { it.startsWith(token) } && "litg" !in words
            }
            .sortedByDescending { "full" in it.slug.split('-') }

        // A partial "first look" article is merged with the next match in case it's the full one.
        val isFull = candidates.firstOrNull()?.slug?.split('-')?.contains("full") == true
        val toRead = candidates.take(if (isFull) 1 else 2)
        if (toRead.isEmpty()) logcat { "No $publisher solicits article found for $month" }

        return toRead
            .map { readArticle(it.slug) }
            .fold(emptyMap()) { merged, issues -> issues + merged }
    }

    /** Solicits for a month are published about three months ahead. */
    private suspend fun listSolicitPosts(month: YearMonth): List<WpPost> {
        val publishedAfter = month.minus(4, DateTimeUnit.MONTH).firstDay
        val publishedBefore = month.minusMonth().firstDay
        val posts = mutableListOf<WpPost>()
        for (page in 1..MAX_LISTING_PAGES) {
            val url = API_URL.toHttpUrl().newBuilder()
                .addQueryParameter("search", "solicits")
                .addQueryParameter("after", "${publishedAfter}T00:00:00")
                .addQueryParameter("before", "${publishedBefore}T00:00:00")
                .addQueryParameter("per_page", "$PAGE_SIZE")
                .addQueryParameter("page", "$page")
                .addQueryParameter("_fields", "slug")
                .build()
            val pagePosts = with(json) {
                networkHelper.client.newCall(GET(url)).awaitSuccess().parseAs<List<WpPost>>()
            }
            posts += pagePosts
            if (pagePosts.size < PAGE_SIZE) break
        }
        return posts
    }

    private suspend fun readArticle(slug: String): Map<String, SolicitInfo> {
        val url = API_URL.toHttpUrl().newBuilder()
            .addQueryParameter("slug", slug)
            .addQueryParameter("_fields", "link,content")
            .build()
        val post = with(json) {
            networkHelper.client.newCall(GET(url)).awaitSuccess().parseAs<List<WpPost>>()
        }.firstOrNull() ?: return emptyMap()
        val html = post.content?.rendered ?: return emptyMap()
        return withContext(Dispatchers.Default) {
            SolicitParser.parse(html, articleUrl = post.link)
        }.also { logcat { "Read ${it.size} solicits from $slug" } }
    }

    /**
     * Loads a value once even when several releases ask for it at the same time. Failures aren't
     * cached, so the next refresh tries again.
     */
    private suspend fun <K : Any, V> cached(
        cache: ConcurrentHashMap<K, V>,
        key: K,
        lockKey: String,
        load: suspend () -> V,
    ): V where V : Any {
        cache[key]?.let { return it }
        return locks.getOrPut(lockKey) { Mutex() }.withLock {
            cache[key] ?: load().also { cache[key] = it }
        }
    }

    /** `DC COMICS/BLACK LABEL` → `dc`, `BOOM! STUDIOS` → `boom`: the word slugs reliably start with. */
    private fun publisherToken(publisher: String): String {
        return publisher.substringBefore('/').trim().lowercase().split(' ').first().filter { it.isLetterOrDigit() }
    }

    @Serializable
    private data class WpPost(
        val slug: String = "",
        val link: String? = null,
        val content: Rendered? = null,
    )

    @Serializable
    private data class Rendered(val rendered: String)

    private companion object {
        const val API_URL = "https://bleedingcool.com/wp-json/wp/v2/posts/"
        const val PAGE_SIZE = 100
        const val MAX_LISTING_PAGES = 5
    }
}

/**
 * Each issue in an article is a heading (`<h2>Batman #160</h2>`, or a bold paragraph in older
 * articles) followed by paragraphs holding the credits, cover lines, synopsis and a
 * `32 pages • $4.99 • On Sale …` line, then its cover images.
 */
internal object SolicitParser {

    private val issue = Regex("""^(.+?)\s+#(\d+(?:\.\d+)?)""")

    /** `(W) Name`, `(A/C) Name`, `(W/A/CA) Name`: who wrote, drew and made the cover. */
    private val credit = Regex("""\(((?:W|A|CA|C)(?:/(?:W|A|CA|C))*)\)\s*([^(]+)""", RegexOption.IGNORE_CASE)
    private val coverList = Regex("""^Covers?\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val mainCover = Regex("""^(?:Main\s+)?Cover(?:\s+A)?\s+by\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val letteredCover = Regex("""^Cover\s+[B-Z]{1,2}\s+by\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val variantCover =
        Regex("""^(.*?)\s*Variant(?:\s+Covers?)?\s+by\s+(.+)$""", RegexOption.IGNORE_CASE)

    /** `Writer(s): NAME`, `Cover Artist: NAME`: how older DC articles credit an issue. */
    private val labeledCredit =
        Regex("""^(Writer|Artist|Cover Artist)(?:\(s\))?\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)

    /** `Written by NAME`, `Art and cover by NAME`: bylines of other DC articles. */
    private val bylineCredit = Regex(
        """^((?:Written|Story|Script|Art|Pencils|Cover)(?:\s+and\s+(?:art|cover|pencils))*)\s+by\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    /** `Symbol variant cover`: a variant without an artist to credit. */
    private val unnamedVariant = Regex("""^.{0,60}\bvariant(?:\s+covers?)?$""", RegexOption.IGNORE_CASE)
    private val onSaleLine = Regex("""^On Sale\b""", RegexOption.IGNORE_CASE)
    private val notedCover = Regex("""^(.+?)\s+by\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val coverKind =
        Regex("""cover|variant|foil|virgin|incentive|glow|sketch|blank|\d+:\d+""", RegexOption.IGNORE_CASE)
    private val labeledArtist = Regex("""^(.+?)\s*\(([^)]*)\)$""")
    private val letteredFile = Regex("""^(?:cov|cvr)([a-z])$|^([a-z])cov$""")
    private val coverLine = Regex(
        """^(?:Variant|Covers?\b|Foil|Incentive|Blank|Glow|Next Level|1:\d+|Note:)""",
        RegexOption.IGNORE_CASE,
    )
    private val detailsLine = Regex("""\b\d+\s+(?:pages|pgs)\b.*(?:\$|On Sale).*$""", RegexOption.IGNORE_CASE)
    private val uploads = Regex("""https://bleedingcool\.com/wp-content/uploads/[^\s"']+\.(?:jpe?g|png|webp)""")
    private const val MAX_COVERS = 12

    fun issueKey(seriesName: String, number: String): String {
        return "${Titles.normalize(seriesName)}#${number.trimStart('0').ifEmpty { "0" }}"
    }

    fun parse(html: String, articleUrl: String?): Map<String, SolicitInfo> {
        val body = Jsoup.parseBodyFragment(html).body()
        body.select("style, script, noscript").remove()

        val blocks = mutableListOf<IssueBlock>()
        var current: IssueBlock? = null
        var imagesSinceHeading = mutableListOf<String>()

        for (element in body.children()) {
            val paragraphLines = textLines(element)
            val paragraphHeading = paragraphLines.firstOrNull()
                ?.takeIf { paragraphLines.any { labeledCredit.containsMatchIn(it) || bylineCredit.matches(it) } }
                ?.let(::issueHeading)
            if (paragraphHeading != null) {
                // Older articles open each issue's paragraph with its title.
                current?.imagesAfter?.addAll(imagesSinceHeading)
                val (series, number) = paragraphHeading
                current = IssueBlock(series, number, imagesBefore = imagesSinceHeading).also(blocks::add)
                current.lines.addAll(paragraphLines.drop(1))
                imagesSinceHeading = imageUrls(element).toMutableList()
                continue
            }
            if (isHeading(element)) {
                current?.imagesAfter?.addAll(imagesSinceHeading)
                // Headings of collections and other unnumbered books still end the previous issue.
                current = issueHeading(element.text().trim())
                    ?.let { (series, number) -> IssueBlock(series, number, imagesBefore = imagesSinceHeading) }
                    ?.also(blocks::add)
                imagesSinceHeading = mutableListOf()
                continue
            }
            current?.lines?.addAll(paragraphLines)
            imagesSinceHeading.addAll(imageUrls(element))
        }
        current?.imagesAfter?.addAll(imagesSinceHeading)

        // Articles built from per-issue cover uploads name the issue in each file, but place them
        // before or after its heading depending on the publisher. Catalog-page articles name no
        // issue; there a heading's pages follow it.
        val namesIssues = blocks.any { block -> block.nearbyImages.any(block::isNamedIn) }
        return blocks
            .reversed()
            .associate { block ->
                val covers = if (namesIssues) block.nearbyImages.filter(block::isNamedIn) else block.imagesAfter
                issueKey(block.series, block.number) to buildInfo(block.lines, covers.distinct(), articleUrl)
            }
    }

    private class IssueBlock(
        val series: String,
        val number: String,
        val imagesBefore: List<String>,
    ) {
        val lines = mutableListOf<String>()
        val imagesAfter = mutableListOf<String>()
        val nearbyImages: List<String> get() = imagesBefore + imagesAfter

        /**
         * Matches `Batgirl-26-Main-Talaski.jpg` for Batgirl #26 and `MIDNIGHTFF2026005.jpg` for
         * Midnight FF #5, but not `Batman-160` for Batman #1.
         */
        private val fileNamePattern = Regex(
            Regex.escape(Titles.normalize(series).replace(" ", "")) +
                """\d*?0*""" +
                Regex.escape(number.filter { it.isDigit() }.trimStart('0')) +
                """(?!\d)""",
        )

        fun isNamedIn(url: String): Boolean = fileNamePattern.containsMatchIn(fileName(url))
    }

    private fun fileName(url: String): String {
        return url.substringAfterLast('/').lowercase().filter { it.isLetterOrDigit() }
    }

    private fun isHeading(element: Element): Boolean {
        if (element.tagName() in setOf("h2", "h3", "h4")) return true
        // Older articles set issue titles as a bold paragraph instead.
        val onlyChild = element.children().singleOrNull() ?: return false
        return element.tagName() == "p" &&
            onlyChild.tagName() in setOf("strong", "b") &&
            onlyChild.text() == element.text() &&
            issue.containsMatchIn(element.text())
    }

    private fun issueHeading(heading: String): Pair<String, String>? {
        if (heading.length > 120) return null
        val match = issue.find(heading) ?: return null
        return match.groupValues[1] to match.groupValues[2]
    }

    private fun buildInfo(lines: List<String>, covers: List<String>, articleUrl: String?): SolicitInfo {
        var writer: String? = null
        var artist: String? = null
        var details: String? = null
        val coverCredits = mutableListOf<CoverCredit>()
        val synopsis = mutableListOf<String>()

        for (line in lines) {
            val labeled = labeledCredit.find(line)
            if (labeled != null) {
                val names = labeled.groupValues[2]
                when (labeled.groupValues[1].lowercase()) {
                    "writer" -> writer = writer ?: readableName(names)
                    "artist" -> artist = artist ?: readableName(names)
                    else -> coverCredits += artists(names, firstIsMain = true, note = null)
                }
                continue
            }
            val byline = bylineCredit.find(line)
            if (byline != null) {
                val roles = byline.groupValues[1].lowercase()
                val names = byline.groupValues[2]
                val isWriting = listOf("written", "story", "script").any { it in roles }
                if (isWriting) writer = writer ?: readableName(names)
                if ("art" in roles || "pencils" in roles) artist = artist ?: readableName(names)
                if ("cover" in roles) coverCredits += artists(names, firstIsMain = true, note = null)
                continue
            }
            if (line.startsWith("$") || onSaleLine.containsMatchIn(line)) {
                details = listOfNotNull(details, line).joinToString(" • ")
                continue
            }
            if (unnamedVariant.matches(line)) continue

            // Marvel and DC list variants after the main credits: `(C) Name | Cover B by …`
            val segments = line.split(" | ")
            val credits = credit.findAll(segments.first()).toList()
            val detailsMatch = detailsLine.find(line)
            when {
                credits.isNotEmpty() -> {
                    credits.forEach { match ->
                        val name = match.groupValues[2].trim().trimEnd(',', ';')
                        val roles = match.groupValues[1].uppercase().split('/')
                        if ("W" in roles) writer = writer ?: name
                        if ("A" in roles) artist = artist ?: name
                        if ("C" in roles || "CA" in roles) coverCredits += CoverCredit(name, isMain = true)
                    }
                    segments.drop(1).forEach { coverCredits += readCoverCredits(it, isListed = true).orEmpty() }
                }
                detailsMatch != null -> {
                    // Some publishers end the synopsis with the details instead of a line of their own.
                    details = detailsMatch.value
                    line.substring(0, detailsMatch.range.first).trim().takeIf { it.isNotEmpty() }?.let(synopsis::add)
                }
                else -> {
                    val lineCovers = segments.map { readCoverCredits(it, isListed = segments.size > 1) }
                    when {
                        lineCovers.any { it != null } -> lineCovers.forEach { coverCredits += it.orEmpty() }
                        coverLine.containsMatchIn(line) || segments.size > 1 -> Unit
                        else -> synopsis += line
                    }
                }
            }
        }

        val credited = onlyFirstMain(coverCredits.distinctBy { it.artist.lowercase() to it.note })
        return SolicitInfo(
            writer = writer,
            artist = artist,
            coverCredits = credited,
            synopsis = synopsis.joinToString("\n\n").ifBlank { null },
            details = details,
            covers = labelCovers(covers, credited).take(MAX_COVERS),
            articleUrl = articleUrl,
        )
    }

    /**
     * Reads the cover credits of a line, or of one part of a `|`-separated list of covers
     * ([isListed]), where `Foil by <artist>` names a variant too. Null when the text credits no cover.
     */
    private fun readCoverCredits(text: String, isListed: Boolean): List<CoverCredit>? {
        coverList.find(text)?.let { return artists(it.groupValues[1], firstIsMain = true, note = null) }
        mainCover.find(text)?.let { return artists(it.groupValues[1], firstIsMain = true, note = null) }
        letteredCover.find(text)?.let { return artists(it.groupValues[1], firstIsMain = false, note = null) }
        variantCover.find(text)?.let {
            return artists(it.groupValues[2], firstIsMain = false, note = it.groupValues[1].ifBlank { null })
        }
        val noted = notedCover.find(text)?.takeIf { isListed && coverKind.containsMatchIn(it.groupValues[1]) }
        return noted?.let { artists(it.groupValues[2], firstIsMain = false, note = it.groupValues[1]) }
    }

    /**
     * `Rebeca Puebla (Main), Jenny Frison (Glow in the Dark Variant), N/A (Blank Sketch Variant)`:
     * a label of `Main` overrides [firstIsMain], other labels become the variant's note.
     */
    private fun artists(text: String, firstIsMain: Boolean, note: String?): List<CoverCredit> {
        val labeled = splitOutsideParentheses(text).map { item ->
            val match = labeledArtist.find(item)
            val name = match?.groupValues?.get(1) ?: item
            val label = match?.groupValues?.get(2)?.trim()?.removeSuffix("Variant")?.trim()?.ifEmpty { null }
            readableName(name.trim().removePrefix("and ").trim()) to label
        }
        val hasMainLabel = labeled.any { (_, label) -> label.equals("Main", ignoreCase = true) }
        return labeled.mapIndexedNotNull { index, (name, label) ->
            // `N/A` credits blank sketch covers; IDW lists some variants by kind alone (`Photo Variant`).
            val isArtist = name.isNotEmpty() && !name.equals("N/A", ignoreCase = true) &&
                !name.endsWith("Variant", ignoreCase = true)
            if (!isArtist) return@mapIndexedNotNull null
            val isMain = if (hasMainLabel) label.equals("Main", ignoreCase = true) else firstIsMain && index == 0
            val notes = listOfNotNull(note, label.takeUnless { it.equals("Main", ignoreCase = true) })
            CoverCredit(name, isMain, notes.joinToString(", ").ifEmpty { null })
        }
    }

    /** `W. SCOTT FORBES` → `W. Scott Forbes`; mixed case names and placeholders like `TBA` are kept. */
    private fun readableName(name: String): String {
        val words = name.split(' ')
        val nameWords = words.filter { word -> word.any(Char::isLetter) && word != "and" }
        if (nameWords.any { it != it.uppercase() } || name.length <= 3) return name
        return words.joinToString(" ") { word ->
            if (word == "and") word else word.lowercase().replaceFirstChar { it.titlecase() }
        }
    }

    private fun splitOutsideParentheses(text: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        text.forEachIndexed { index, char ->
            when (char) {
                '(' -> depth++
                ')' -> depth = (depth - 1).coerceAtLeast(0)
                ',' -> if (depth == 0) {
                    parts += text.substring(start, index)
                    start = index + 1
                }
            }
        }
        parts += text.substring(start)
        return parts.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** A solicit can credit the main cover twice (`(C) Name` and `Cover A by Name`); only the first counts. */
    private fun onlyFirstMain(credits: List<CoverCredit>): List<CoverCredit> {
        val main = credits.indexOfFirst { it.isMain }
        return credits.mapIndexed { index, credit ->
            if (index == main) credit else credit.copy(isMain = false)
        }
    }

    /**
     * Tells main covers from variants by their file names (`Batgirl-26-Main-Talaski`,
     * `AVEN2026002-JonasScharfVar`, `SMINCUR2026001-CVR-B`) or by the credited artist they name.
     * When nothing marks a main cover, the first image is taken to be it.
     */
    private fun labelCovers(urls: List<String>, credits: List<CoverCredit>): List<SolicitCover> {
        val mainCredit = credits.firstOrNull { it.isMain }
        val guesses = urls.map { url ->
            val tokens = url.substringAfterLast('/').substringBeforeLast('.').lowercase().split(nonAlphanumeric)
            val namedCredit = credits.firstOrNull { credit ->
                surnames(credit.artist).any { isNamed(it, tokens) } ||
                    givenNames(credit.artist).any { it in tokens } ||
                    isNoteNamed(credit.note, tokens)
            }
            val letter = coverLetter(tokens)
            val isMain = when {
                tokens.any(::isVariantToken) || (letter != null && letter != 'a') -> false
                tokens.any { it.startsWith("main") } || letter == 'a' -> true
                namedCredit != null -> namedCredit.isMain
                tokens.any { it in coverWords } -> true
                else -> null
            }
            CoverGuess(url, isMain, artist = namedCredit?.artist ?: mainCredit?.artist?.takeIf { isMain == true })
        }
        val main = guesses.indexOfFirst { it.isMain == true }
            .takeIf { it >= 0 }
            ?: guesses.indexOfFirst { it.isMain == null }
        return guesses
            .mapIndexed { index, guess ->
                val isMain = index == main
                val artist = guess.artist ?: mainCredit?.artist?.takeIf { isMain }
                SolicitCover(guess.url, isMain = isMain, artist = artist)
            }
            .sortedByDescending { it.isMain }
    }

    /** @property isMain null when nothing tells */
    private class CoverGuess(val url: String, val isMain: Boolean?, val artist: String?)

    private val nonAlphanumeric = Regex("[^a-z0-9]+")
    private val coverWords = setOf("cov", "cover", "cvr")

    private fun isVariantToken(token: String): Boolean {
        return token.endsWith("var") || "variant" in token || token in setOf("oto", "incentive", "virgin", "foil")
    }

    /** `cvr-b`, `covA` and `Acov` letter a cover; A is the main one. */
    private fun coverLetter(tokens: List<String>): Char? {
        tokens.forEachIndexed { index, token ->
            val next = tokens.getOrNull(index + 1)
            if (token in coverWords && next != null && next.length == 1 && next[0].isLetter()) return next[0]
            val match = letteredFile.find(token) ?: return@forEachIndexed
            return match.groupValues.drop(1).first { it.isNotEmpty() }.single()
        }
        return null
    }

    /** Short names must be a whole word of the file name, so that `Boo` doesn't match `BOOM`. */
    private fun isNamed(surname: String, tokens: List<String>): Boolean {
        return tokens.any { token -> token == surname || (surname.length >= 5 && surname in token) }
    }

    /** `Women's History Month` names `Batgirl-17-womens-history-month`: some files name the variant, not its artist. */
    private fun isNoteNamed(note: String?, tokens: List<String>): Boolean {
        val words = note?.let(Titles::normalize)?.split(' ')?.filter { it.length >= 4 && it.all(Char::isLetter) }
        return !words.isNullOrEmpty() && words.all { it in tokens }
    }

    /** `Kyuyong Eom` → `kyuyong`: names some files use instead, matched only as a whole word. */
    private fun givenNames(artist: String): List<String> {
        return artist.split('&', ',')
            .flatMap { name -> Titles.normalize(name).split(' ').dropLast(1) }
            .filter { it.length >= 5 }
    }

    /** `Terry Dodson & Rachel Dodson` → `dodson`: the words a cover's file name tends to use. */
    private fun surnames(artist: String): List<String> {
        return artist.split('&', ',')
            .mapNotNull { name -> Titles.normalize(name).substringAfterLast(' ').takeIf { it.length >= 3 } }
            .filterNot { it == "tba" }
    }

    /** Text of a block split at `<br>`, which the articles use between the parts of a solicit. */
    private fun textLines(element: Element): List<String> {
        if (element.tagName() !in setOf("p", "div", "blockquote")) return emptyList()
        val lines = mutableListOf<String>()
        val current = StringBuilder()
        for (node in element.childNodes()) {
            when {
                node is Element && node.tagName() == "br" -> {
                    lines += current.toString()
                    current.clear()
                }
                node is Element -> current.append(node.text())
                node is TextNode -> current.append(node.text())
            }
        }
        lines += current.toString()
        return lines.map { it.replace(' ', ' ').trim() }.filter { it.isNotEmpty() }
    }

    /**
     * Images are served through an Optimole proxy whose URL embeds the original upload; the
     * original is used so the proxy's lazy-loading placeholders never end up as covers.
     */
    private fun imageUrls(element: Element): List<String> {
        return element.select("a[href], img")
            .flatMap { listOf(it.attr("href"), it.attr("data-opt-src"), it.attr("src")) }
            .mapNotNull { uploads.find(it)?.value }
            .distinct()
    }
}
