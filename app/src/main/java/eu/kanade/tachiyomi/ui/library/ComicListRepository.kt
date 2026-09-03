package eu.kanade.tachiyomi.ui.library

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import tachiyomi.domain.manga.model.Manga
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

class ComicListRepository(context: Context) {

    companion object {
        private const val FEED_URL = "https://ncrl.blogspot.com/feeds/posts/default?alt=rss"

        // Only process posts from this year or last year, ignore old extended forecasts
        private val MIN_YEAR = LocalDate.now().year - 1
    }

    // title, amazonUrl, publisher
    data class FeedPost(val releaseDate: LocalDate, val titles: List<Triple<String, String?, String?>>)

    private fun fetch(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "Mihon/1.0")
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        return try {
            connection.inputStream.bufferedReader().readText()
        } finally {
            connection.disconnect()
        }
    }

    private fun parseDateFromTitle(title: String): LocalDate? {
        val regex = Regex("""(\d{2}/\d{2}/\d{4})""")
        val match = regex.find(title) ?: return null
        return try {
            LocalDate.parse(match.value, DateTimeFormatter.ofPattern("MM/dd/yyyy"))
        } catch (e: Exception) {
            null
        }
    }

    private fun extractSeriesName(entry: String): String? {
        val hashIndex = entry.indexOf('#')
        if (hashIndex < 0) return null
        return entry.substring(0, hashIndex).trim()
    }

    // Returns true if this is a Cover A entry (the main cover, not a variant)
    private fun isCoverA(title: String): Boolean {
        // If it contains no "(Cover" at all it's a plain entry — keep it
        if (!title.contains("(Cover")) return true
        // Keep only Cover A entries
        return title.contains("(Cover A ") || title.contains("(Cover A)")
    }

    private fun parseFeed(xml: String): List<FeedPost> {
        val posts = mutableListOf<FeedPost>()
        try {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = true
            val parser = factory.newPullParser()
            parser.setInput(xml.reader())

            var inItem = false
            var currentTitle = ""
            var currentContent = ""
            var inTitle = false
            var inContent = false

            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        val tagName = parser.name ?: ""
                        when {
                            tagName == "item" -> {
                                inItem = true
                                currentTitle = ""
                                currentContent = ""
                            }

                            tagName == "title" -> inTitle = true
                            inItem && (tagName == "encoded" || tagName == "description") -> inContent = true
                        }
                    }

                    XmlPullParser.TEXT -> {
                        if (inTitle) currentTitle += parser.text
                        if (inContent) currentContent += parser.text
                    }

                    XmlPullParser.END_TAG -> {
                        val tagName = parser.name ?: ""
                        when {
                            tagName == "title" -> inTitle = false
                            tagName == "encoded" || tagName == "description" -> inContent = false
                            tagName == "item" && inItem -> {
                                try {
                                    val date = parseDateFromTitle(currentTitle)
                                    if (date != null && date.year >= MIN_YEAR) {
                                        android.util.Log.d("ComicList", "Item: '$currentTitle' → $date")
                                        val titleList = mutableListOf<Triple<String, String?, String?>>()
                                        val titlePattern = Regex("""<a\s+href="(https?://[^"]+)"[^>]*>([^<]+)</a>""")
                                        val h4Pattern =
                                            Regex("""<h4[^>]*>\s*([A-Z][^<]{2,50}?)\s*</h4>""", RegexOption.IGNORE_CASE)
                                        val publisherSections = currentContent.split(Regex("""(?=<h4)"""))

                                        for (section in publisherSections) {
                                            val publisherMatch = h4Pattern.find(section)
                                            val publisher = publisherMatch?.groupValues?.get(1)
                                                ?.replace(Regex("<[^>]*>"), "")
                                                ?.replace("&amp;", "&")
                                                ?.trim()
                                                ?.uppercase()

                                            val lines = section.split("<br")
                                            for (line in lines) {
                                                val match = titlePattern.find(line)
                                                if (match != null) {
                                                    val href = match.groupValues[1]
                                                    val linkText = match.groupValues[2].trim()
                                                    if (linkText.contains('#') &&
                                                        isCoverA(linkText) &&
                                                        !isReprint(linkText)
                                                    ) {
                                                        val amazonUrl = if (href.contains("amzn.to")) href else null
                                                        val cleanTitle = linkText
                                                            .replace(Regex(""",\s*\$[\d.]+.*$"""), "")
                                                            .replace(Regex(""",\s*AR.*$"""), "")
                                                            .trim()
                                                        titleList.add(Triple(cleanTitle, amazonUrl, publisher))
                                                    }
                                                } else {
                                                    val plain = line.replace(Regex("<[^>]*>"), "").trim()
                                                        .replace(Regex(""",\s*\$[\d.]+.*$"""), "")
                                                        .replace(Regex(""",\s*AR.*$"""), "")
                                                        .trim()
                                                    if (plain.contains('#') &&
                                                        isCoverA(plain) &&
                                                        !isReprint(plain)
                                                    ) {
                                                        titleList.add(Triple(plain, null, publisher))
                                                    }
                                                }
                                            }
                                        }

                                        android.util.Log.d("ComicList", "  → ${titleList.size} issue titles")
                                        posts.add(FeedPost(date, titleList))
                                    }
                                } catch (e: Exception) {
                                    android.util.Log.e("ComicList", "Error processing item", e)
                                }
                                inItem = false
                            }
                        }
                    }
                }
                parser.next()
            }
        } catch (e: Exception) {
            android.util.Log.e("ComicList", "Feed parse error", e)
        }
        return posts
    }

    private fun matchesManga(seriesName: String, manga: Manga): Boolean {
        val mangaTitle = manga.title
            .replace(Regex("""\s*\(\d{4}\)\s*"""), "")
            .trim()
        return seriesName.equals(mangaTitle, ignoreCase = true)
    }

    private fun formatDate(date: LocalDate): String {
        val day = date.dayOfMonth
        val suffix = when {
            day in 11..13 -> "th"
            day % 10 == 1 -> "st"
            day % 10 == 2 -> "nd"
            day % 10 == 3 -> "rd"
            else -> "th"
        }
        val month = date.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
        return "$month $day$suffix, ${date.year}"
    }

    suspend fun getUpcomingForLibrary(
        libraryManga: List<Manga>,
        solicitRepo: SolicitRepository,
    ): List<UpcomingDay> {
        return withContext(Dispatchers.IO) {
            val posts = mutableListOf<FeedPost>()

            try {
                val xml = fetch(FEED_URL)
                android.util.Log.d("ComicList", "Fetched ${xml.length} chars from feed")
                posts.addAll(parseFeed(xml))
                android.util.Log.d(
                    "ComicList",
                    "Parsed ${posts.size} posts with ${posts.sumOf { it.titles.size }} total titles",
                )
            } catch (e: Exception) {
                android.util.Log.e("ComicList", "Feed fetch failed", e)
                return@withContext emptyList()
            }

            if (posts.isEmpty()) {
                android.util.Log.w("ComicList", "No posts parsed from feed")
                return@withContext emptyList()
            }

            val allIssues = mutableListOf<UpcomingIssue>()

            for (post in posts) {
                for ((rawTitle, amazonUrl, publisher) in post.titles) {
                    val seriesName = extractSeriesName(rawTitle) ?: continue
                    if (seriesName.contains("Absolute Batman", ignoreCase = true) ||
                        seriesName.contains("Absolute Flash", ignoreCase = true) ||
                        seriesName.contains("Absolute Green", ignoreCase = true)
                    ) {
                        android.util.Log.d(
                            "ComicList",
                            "Trying '$seriesName' against: ${libraryManga.filter {
                                it.title.contains("Absolute", ignoreCase = true)
                            }.map { it.title }}",
                        )
                    }
                    val matchedManga = libraryManga.firstOrNull { matchesManga(seriesName, it) }
                        ?: continue

                    val issueNumber = Regex("""#(\d+[\w.]*)""").find(rawTitle)
                        ?.groupValues?.get(1)

                    val issueTitle = Regex("""#[\d\w.]+\s+(.+?)(?:\s*\(|$)""")
                        .find(rawTitle)?.groupValues?.get(1)?.trim() ?: ""

                    android.util.Log.d("ComicList", "Match: '${matchedManga.title}' #$issueNumber publisher=$publisher")

                    allIssues.add(
                        UpcomingIssue(
                            mangaId = matchedManga.id,
                            mangaTitle = matchedManga.title,
                            thumbnailUrl = matchedManga.thumbnailUrl,
                            issueTitle = issueTitle,
                            issueNumber = issueNumber,
                            storeDate = post.releaseDate,
                            displayDate = formatDate(post.releaseDate),
                            datePrecision = DatePrecision.EXACT,
                            coverUrl = null,
                            description = null,
                            amazonUrl = amazonUrl,
                            publisher = publisher,
                        ),
                    )
                }
            }

            android.util.Log.d("ComicList", "Total matches: ${allIssues.size}")

            // Deduplicate — prefer entries with known publisher over null
            val deduped = allIssues
                .groupBy { "${it.mangaId}-${it.storeDate}-${it.issueNumber}" }
                .map { (_, dupes) -> dupes.firstOrNull { it.publisher != null } ?: dupes.first() }

            // Eagerly fetch cover URLs for all matched issues
            val issuesWithCovers = deduped.map { issue ->
                if (issue.publisher == null) return@map issue
                val info = solicitRepo.getSolicitInfo(
                    seriesName = issue.mangaTitle,
                    issueNumber = issue.issueNumber,
                    releaseDate = issue.storeDate,
                    publisher = issue.publisher,
                )
                val mainCoverUrl = info?.covers?.firstOrNull()?.url
                if (mainCoverUrl != null) issue.copy(coverUrl = mainCoverUrl) else issue
            }

            issuesWithCovers
                .groupBy { it.storeDate }
                .map { (date, issues) ->
                    val first = issues.first()
                    UpcomingDay(
                        date = date,
                        displayDate = first.displayDate,
                        datePrecision = DatePrecision.EXACT,
                        issues = issues.sortedBy { it.mangaTitle },
                    )
                }
                .sortedBy { it.date }
        }
    }
}

private fun isReprint(title: String): Boolean {
    val lower = title.lowercase()
    return Regex("""\d+(?:st|nd|rd|th) printing""").containsMatchIn(lower) ||
        lower.contains("facsimile") ||
        lower.contains("reprint") ||
        lower.contains("director's cut")
}
