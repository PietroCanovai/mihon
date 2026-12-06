package eu.kanade.tachiyomi.ui.library.upcoming

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import okhttp3.CacheControl
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

/** One comic issue as listed by Chuck's Comic List. */
internal data class ShippingListEntry(
    val date: LocalDate,
    val publisher: String?,
    val seriesName: String,
    val number: String,
    val subtitle: String?,
    val link: String?,
    val coverArtist: String? = null,
)

/**
 * Reads the weekly comic shipping lists published on ncrl.blogspot.com: the final list for this
 * week and the previews one and two weeks out.
 */
@Inject
@SingleIn(AppScope::class)
class ShippingListSource(
    private val networkHelper: NetworkHelper,
) {

    internal suspend fun fetch(): List<ShippingListEntry> {
        val request = GET(FEED_URL, cache = CacheControl.FORCE_NETWORK)
        val rss = networkHelper.client.newCall(request).awaitSuccess().use { it.body.string() }
        return withContext(Dispatchers.Default) { ShippingListParser.parse(rss) }
    }

    private companion object {
        const val FEED_URL = "https://ncrl.blogspot.com/feeds/posts/default?alt=rss&max-results=25"
    }
}

/**
 * Posts come in two shapes: an HTML list grouped under `<h4>` publisher headings with one issue per
 * `<br>`-separated line, and a CSV dump in a `<pre>` block. Both are read so either can disappear.
 */
internal object ShippingListParser {

    private val months = listOf(
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december",
    )
    private val numericDate = Regex("""(\d{1,2})/(\d{1,2})/(\d{2,4})""")
    private val writtenDate = Regex("""(${months.joinToString("|")})\s*(\d{1,2}),\s*(\d{4})""", RegexOption.IGNORE_CASE)
    private val priceSuffix = Regex(""",\s*(?:\$|AR\b).*$""")
    private val issue = Regex("""^(.+?)\s+#(\d+(?:\.\d+)?[A-Za-z]?)(?![\w.])\s*(.*)$""")
    private val coverLetter = Regex("""\bCover\s+([A-Z]{1,2})\b""")
    private val mainCoverArtist = Regex("""\(Cover A\s+([^)]+)\)""")
    private val reprint = Regex(
        """\b\d+(?:st|nd|rd|th)\s+Printing\b|Facsimile|Reprint|Director'?s Cut""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(rss: String): List<ShippingListEntry> {
        val feed = Jsoup.parse(rss, "", Parser.xmlParser())
        return feed.select("item").flatMap(::parseItem)
    }

    private fun parseItem(item: Element): List<ShippingListEntry> {
        val postTitle = item.selectFirst("title")?.text().orEmpty()
        val html = item.selectFirst("description")?.wholeText() ?: return emptyList()
        val body = Jsoup.parseBodyFragment(html).body()

        val csv = body.selectFirst("pre")
        if (csv != null) return parseCsv(csv.wholeText())

        val postDate = parseDate(postTitle) ?: parseDate(body.text().take(600)) ?: return emptyList()
        return parseHtmlList(body, postDate)
    }

    private fun parseHtmlList(body: Element, date: LocalDate): List<ShippingListEntry> {
        val container = body.selectFirst("h4")?.parent() ?: return emptyList()
        val entries = mutableListOf<ShippingListEntry>()
        var publisher: String? = null
        val line = StringBuilder()
        var link: String? = null

        fun flushLine() {
            parseLine(line.toString(), date, publisher, link)?.let(entries::add)
            line.clear()
            link = null
        }

        for (node in container.childNodes()) {
            when {
                node is TextNode -> line.append(node.text())
                node !is Element -> Unit
                node.tagName() == "h4" -> {
                    flushLine()
                    publisher = node.text().trim().uppercase()
                }
                node.tagName() == "br" || node.tagName() == "p" -> flushLine()
                else -> {
                    if (link ==
                        null
                    ) {
                        link = node.selectFirst("a[href]")?.attr("href") ?: node.attr("href").ifEmpty { null }
                    }
                    line.append(node.text())
                }
            }
        }
        flushLine()
        return entries
    }

    private fun parseCsv(text: String): List<ShippingListEntry> {
        return text.lineSequence()
            .mapNotNull { row ->
                // DATE,PUBLISHER,CODE,TITLE,PRICE where only the title may contain commas
                val fields = row.split(',', limit = 4)
                if (fields.size < 4) return@mapNotNull null
                val date = parseDate(fields[0]) ?: return@mapNotNull null
                val titleAndPrice = fields[3]
                parseLine(titleAndPrice, date, fields[1].trim().uppercase(), link = null)
            }
            .toList()
    }

    private fun parseLine(rawLine: String, date: LocalDate, publisher: String?, link: String?): ShippingListEntry? {
        val title = rawLine.replace(priceSuffix, "").trim()
        val match = issue.find(title) ?: return null
        val (seriesName, number, rest) = match.destructured
        if (!isMainEdition(title, rest)) return null

        return ShippingListEntry(
            date = date,
            publisher = publisher,
            seriesName = seriesName.trim(),
            number = number,
            subtitle = rest.substringBefore('(').trim().ifEmpty { null },
            link = link,
            coverArtist = mainCoverArtist.find(rest)?.groupValues?.get(1)?.trim(),
        )
    }

    /** Keeps the regular cover of an issue: drops lettered variants other than A, and reprints. */
    private fun isMainEdition(title: String, qualifiers: String): Boolean {
        if (reprint.containsMatchIn(title)) return false
        val letter = coverLetter.find(qualifiers)?.groupValues?.get(1)
        return when {
            letter != null -> letter == "A"
            else -> !qualifiers.contains("Variant", ignoreCase = true)
        }
    }

    fun parseDate(text: String): LocalDate? {
        writtenDate.find(text)?.let { match ->
            val (monthName, day, year) = match.destructured
            val month = months.indexOf(monthName.lowercase()) + 1
            return runCatching { LocalDate(year.toInt(), month, day.toInt()) }.getOrNull()
        }
        numericDate.find(text)?.let { match ->
            val (month, day, year) = match.destructured
            val fullYear = year.toInt().let { if (it < 100) 2000 + it else it }
            return runCatching { LocalDate(fullYear, month.toInt(), day.toInt()) }.getOrNull()
        }
        return null
    }
}
