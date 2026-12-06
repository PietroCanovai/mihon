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
                monthSlug in post.slug && words.any { it.startsWith(token) }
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
    private val credit = Regex("""\((W|A|C|CA|A/C|A/CA)\)\s*([^(]+)""", RegexOption.IGNORE_CASE)
    private val coverCredit = Regex("""^(?:Main\s+)?Cover(?:\s+A)?(?:\s+by|:)\s*(.+)$""", RegexOption.IGNORE_CASE)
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
            if (isHeading(element)) {
                current?.imagesAfter?.addAll(imagesSinceHeading)
                // Headings of collections and other unnumbered books still end the previous issue.
                current = issueHeading(element.text().trim())
                    ?.let { (series, number) -> IssueBlock(series, number, imagesBefore = imagesSinceHeading) }
                    ?.also(blocks::add)
                imagesSinceHeading = mutableListOf()
                continue
            }
            current?.lines?.addAll(textLines(element))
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
                val covers = if (namesIssues) {
                    block.nearbyImages.filter(block::isNamedIn).sortedByDescending { "main" in fileName(it) }
                } else {
                    block.imagesAfter
                }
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
        var coverArtist: String? = null
        var details: String? = null
        val synopsis = mutableListOf<String>()

        for (line in lines) {
            val credits = credit.findAll(line).toList()
            when {
                credits.isNotEmpty() -> credits.forEach { match ->
                    // Marvel follows the cover credit with its variants: `(C) Name | Cover B by …`
                    val name = match.groupValues[2].substringBefore(" | ").trim().trimEnd(',', ';')
                    when (match.groupValues[1].uppercase()) {
                        "W" -> writer = writer ?: name
                        "A" -> artist = artist ?: name
                        "C", "CA" -> coverArtist = coverArtist ?: name
                        else -> {
                            artist = artist ?: name
                            coverArtist = coverArtist ?: name
                        }
                    }
                }
                detailsLine.containsMatchIn(line) -> {
                    // Some publishers end the synopsis with the details instead of a line of their own.
                    val match = detailsLine.find(line)!!
                    details = match.value
                    line.substring(0, match.range.first).trim().takeIf { it.isNotEmpty() }?.let(synopsis::add)
                }
                coverCredit.matches(line) -> coverArtist = coverArtist ?: coverCredit.find(line)!!.groupValues[1].trim()
                coverLine.containsMatchIn(line) || " | " in line -> Unit
                else -> synopsis += line
            }
        }

        return SolicitInfo(
            writer = writer,
            artist = artist,
            coverArtist = coverArtist,
            synopsis = synopsis.joinToString("\n\n").ifBlank { null },
            details = details,
            covers = covers.take(MAX_COVERS),
            articleUrl = articleUrl,
        )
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
