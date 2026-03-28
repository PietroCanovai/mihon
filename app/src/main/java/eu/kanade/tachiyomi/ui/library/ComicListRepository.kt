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
    }

    data class FeedPost(val releaseDate: LocalDate, val titles: List<Pair<String, String?>>)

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

    fun resolveAmazonAsin(shortUrl: String): String? {
        return try {
            val connection = URL(shortUrl).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", "Mihon/1.0")
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.connect()
            val location = connection.getHeaderField("Location")
            android.util.Log.d("ComicList", "Redirect for $shortUrl → $location")
            val asin = Regex("""/(?:dp|gp/product)/([A-Z0-9]{10})""")
                .find(location ?: "")?.groupValues?.get(1)
            android.util.Log.d("ComicList", "ASIN: $asin")
            asin
        } catch (e: Exception) {
            android.util.Log.e("ComicList", "ASIN resolve failed for $shortUrl", e)
            null
        }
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
                                    android.util.Log.d("ComicList", "Item title: '$currentTitle' → date: $date")
                                    if (date != null) {
                                        val titlePattern = Regex("""<a\s+href="(https?://[^"]+)"[^>]*>([^<]+)</a>""")
                                        val plainLines = currentContent.split("<br")
                                        val titleList = mutableListOf<Pair<String, String?>>()

                                        for (line in plainLines) {
                                            val match = titlePattern.find(line)
                                            if (match != null) {
                                                val href = match.groupValues[1]
                                                val linkText = match.groupValues[2].trim()
                                                if (linkText.contains('#')) {
                                                    val amazonUrl = if (href.contains("amzn.to")) href else null
                                                    val cleanTitle = linkText
                                                        .replace(Regex(""",\s*\$[\d.]+.*$"""), "")
                                                        .replace(Regex(""",\s*AR.*$"""), "")
                                                        .trim()
                                                    titleList.add(Pair(cleanTitle, amazonUrl))
                                                }
                                            } else {
                                                val plain = line.replace(Regex("<[^>]*>"), "").trim()
                                                    .replace(Regex(""",\s*\$[\d.]+.*$"""), "")
                                                    .replace(Regex(""",\s*AR.*$"""), "")
                                                    .trim()
                                                if (plain.contains('#')) {
                                                    titleList.add(Pair(plain, null))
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

    suspend fun getUpcomingForLibrary(libraryManga: List<Manga>): List<UpcomingDay> {
        return withContext(Dispatchers.IO) {
            val posts = mutableListOf<FeedPost>()

            try {
                val xml = fetch(FEED_URL)
                android.util.Log.d("ComicList", "Fetched ${xml.length} chars from feed")
                posts.addAll(parseFeed(xml))
                android.util.Log.d(
                    "ComicList",
                    "Parsed ${posts.size} posts with ${posts.sumOf { it.titles.size }} total titles"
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
                android.util.Log.d("ComicList", "Processing ${post.titles.size} titles for ${post.releaseDate}")
                for ((rawTitle, amazonUrl) in post.titles) {
                    val seriesName = extractSeriesName(rawTitle) ?: continue
                    val matchedManga = libraryManga.firstOrNull { matchesManga(seriesName, it) }
                        ?: continue

                    val issueNumber = Regex("""#(\d+[\w.]*)""").find(rawTitle)
                        ?.groupValues?.get(1)

                    val issueTitle = Regex("""#[\d\w.]+\s+(.+?)(?:\s*\(|$)""")
                        .find(rawTitle)?.groupValues?.get(1)?.trim() ?: ""

                    // Resolve Amazon cover image for matched issues only
                    val coverUrl = if (amazonUrl != null) {
                        val asin = resolveAmazonAsin(amazonUrl)
                        if (asin != null) {
                            "https://images-na.ssl-images-amazon.com/images/P/$asin.jpg"
                        } else null
                    } else null

                    android.util.Log.d("ComicList", "  Match: '${matchedManga.title}' ← '$rawTitle' cover=$coverUrl")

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
                            coverUrl = coverUrl,
                            description = null,
                            amazonUrl = amazonUrl,
                        ),
                    )
                }
            }

            android.util.Log.d("ComicList", "Total matches: ${allIssues.size}")

            allIssues
                .distinctBy { "${it.mangaId}-${it.storeDate}-${it.issueNumber}" }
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
                .sortedByDescending { it.date }
        }
    }
}
