package eu.kanade.tachiyomi.ui.library

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

data class MangaChapterRelease(
    val mangaId: Long,
    val mangaTitle: String,
    val chapterNumber: String?,
    val chapterTitle: String?,
    val volume: String?,
    val publishAt: LocalDate,
    val coverUrl: String?,
    val description: String?,
    val author: String?,
    val artist: String?,
    val externalUrl: String?,
)

class MangaDexRepository(context: Context) {

    private val mangaIdCache = mutableMapOf<Long, String?>()
    private val chapterCache = mutableMapOf<String, List<MangaChapterRelease>>()

    companion object {
        private const val BASE_URL = "https://api.mangadex.org"
        private const val COVERS_URL = "https://uploads.mangadex.org/covers"
        private val DATE_FORMATTER = DateTimeFormatter.ISO_OFFSET_DATE_TIME

        private val BLOCKED_SOURCE_IDS = setOf(
            0L,
            4508733312114627536L,
        )
    }

    private fun shouldSkip(manga: tachiyomi.domain.manga.model.Manga): Boolean {
        if (manga.source in BLOCKED_SOURCE_IDS) return true
        if (manga.title.contains(Regex("""#\d+"""))) return true
        return false
    }

    private fun fetch(url: String): JSONObject {
        android.util.Log.d("MangaDex", "Fetching: $url")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "MihonUpcoming/1.0")
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        return try {
            val responseCode = connection.responseCode
            if (responseCode != 200) {
                val error = connection.errorStream?.bufferedReader()?.readText() ?: "no body"
                android.util.Log.e("MangaDex", "HTTP $responseCode for $url: $error")
                throw Exception("HTTP $responseCode")
            }
            val text = connection.inputStream.bufferedReader().readText()
            JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun searchMangaDexId(title: String): Triple<String, String?, String?>? {
        try {
            val encoded = URLEncoder.encode(title, "UTF-8")
            val url = "$BASE_URL/manga?title=$encoded&limit=5" +
                "&includes[]=cover_art&includes[]=author&includes[]=artist" +
                "&originalLanguage[]=ja&order[relevance]=desc"
            val json = fetch(url)
            val data = json.optJSONArray("data") ?: return null

            val titleUpper = title.uppercase().trim()
            var bestId: String? = null
            var bestScore = Int.MAX_VALUE
            var bestCoverUrl: String? = null
            var bestDescription: String? = null

            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val id = item.getString("id")
                val attrs = item.getJSONObject("attributes")

                val titles = attrs.getJSONObject("title")
                val altTitles = attrs.optJSONArray("altTitles")
                var score = Int.MAX_VALUE

                titles.keys().asSequence().toList().forEach { key ->
                    val candidate = titles.getString(key).uppercase().trim()
                    val dist = levenshtein(titleUpper, candidate)
                    if (dist < score) score = dist
                }
                if (altTitles != null) {
                    for (j in 0 until altTitles.length()) {
                        val altObj = altTitles.getJSONObject(j)
                        altObj.keys().asSequence().forEach { key ->
                            val candidate = altObj.getString(key).uppercase().trim()
                            val dist = levenshtein(titleUpper, candidate)
                            if (dist < score) score = dist
                        }
                    }
                }

                if (score < bestScore) {
                    bestScore = score
                    bestId = id

                    val desc = attrs.optJSONObject("description")
                    bestDescription = desc?.optString("en")?.takeIf { it.isNotBlank() }
                        ?: desc?.keys()?.asSequence()?.firstOrNull()?.let { desc.optString(it) }

                    val relationships = item.getJSONArray("relationships")
                    for (k in 0 until relationships.length()) {
                        val rel = relationships.getJSONObject(k)
                        if (rel.getString("type") == "cover_art") {
                            val filename = rel.optJSONObject("attributes")?.optString("fileName")
                            if (filename != null) {
                                bestCoverUrl = "$COVERS_URL/$id/$filename.512.jpg"
                            }
                        }
                    }
                }
            }

            val threshold = (titleUpper.length * 0.4).toInt().coerceAtLeast(5)
            if (bestId != null && bestScore <= threshold) {
                android.util.Log.d("MangaDex", "Matched '$title' → $bestId (score=$bestScore)")
                return Triple(bestId, bestCoverUrl, bestDescription)
            }

            android.util.Log.d("MangaDex", "No match for '$title' (best score=$bestScore)")
            return null
        } catch (e: Exception) {
            android.util.Log.e("MangaDex", "Search failed for '$title': ${e.message}")
            return null
        }
    }

    private fun fetchUpcomingChapters(
        mangadexId: String,
        libraryMangaId: Long,
        mangaTitle: String,
        coverUrl: String?,
        description: String?,
    ): List<MangaChapterRelease> {
        try {
            // Get recent + future chapters ordered newest first
            // This catches both pre-scheduled future chapters and recent releases
            val url = "$BASE_URL/manga/$mangadexId/feed" +
                "?order[publishAt]=desc" +
                "&limit=10" +
                "&originalLanguage[]=ja"

            val json = fetch(url)
            val data = json.optJSONArray("data") ?: return emptyList()
            val today = LocalDate.now()
            val sevenDaysAgo = today.minusDays(7)
            val threeMonthsOut = today.plusMonths(3)
            val results = mutableListOf<MangaChapterRelease>()

            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val attrs = item.getJSONObject("attributes")
                val publishAtStr = attrs.optString("publishAt").takeIf { it.isNotBlank() } ?: continue

                val publishAt = try {
                    OffsetDateTime.parse(publishAtStr, DATE_FORMATTER).toLocalDate()
                } catch (e: Exception) {
                    continue
                }

                // Include chapters from last 7 days and up to 3 months in future
                if (publishAt.isBefore(sevenDaysAgo) || publishAt.isAfter(threeMonthsOut)) continue

                results.add(
                    MangaChapterRelease(
                        mangaId = libraryMangaId,
                        mangaTitle = mangaTitle,
                        chapterNumber = attrs.optString("chapter").takeIf { it.isNotBlank() },
                        chapterTitle = attrs.optString("title").takeIf { it.isNotBlank() },
                        volume = attrs.optString("volume").takeIf { it.isNotBlank() },
                        publishAt = publishAt,
                        coverUrl = coverUrl,
                        description = description,
                        author = null,
                        artist = null,
                        externalUrl = attrs.optString("externalUrl").takeIf { it.isNotBlank() },
                    ),
                )
            }

            android.util.Log.d("MangaDex", "Found ${results.size} chapters for '$mangaTitle'")
            return results
        } catch (e: Exception) {
            android.util.Log.e("MangaDex", "Chapter fetch failed for '$mangaTitle': ${e.message}")
            return emptyList()
        }
    }

    suspend fun getUpcomingForLibrary(
        libraryManga: List<tachiyomi.domain.manga.model.Manga>,
    ): List<UpcomingDay> = withContext(Dispatchers.IO) {
        val allReleases = mutableListOf<MangaChapterRelease>()

        for (manga in libraryManga) {
            if (shouldSkip(manga)) {
                android.util.Log.d("MangaDex", "Skipping '${manga.title}' (source=${manga.source})")
                mangaIdCache[manga.id] = null
                continue
            }

            val mangadexId = if (mangaIdCache.containsKey(manga.id)) {
                mangaIdCache[manga.id]
            } else {
                val result = searchMangaDexId(manga.title)
                if (result != null) {
                    mangaIdCache[manga.id] = result.first
                    val chapters = fetchUpcomingChapters(
                        mangadexId = result.first,
                        libraryMangaId = manga.id,
                        mangaTitle = manga.title,
                        coverUrl = result.second,
                        description = result.third,
                    )
                    if (chapters.isNotEmpty()) {
                        allReleases.addAll(chapters)
                        chapterCache[result.first] = chapters
                    }
                    result.first
                } else {
                    mangaIdCache[manga.id] = null
                    null
                }
            }

            if (mangaIdCache.containsKey(manga.id) && mangadexId != null) {
                chapterCache[mangadexId]?.let { cached ->
                    if (allReleases.none { it.mangaId == manga.id }) {
                        allReleases.addAll(cached)
                    }
                }
            }

            Thread.sleep(100)
        }

        allReleases
            .groupBy { it.publishAt }
            .map { (date, releases) ->
                val issues = releases
                    .groupBy { it.mangaId }
                    .map { (_, mangaReleases) ->
                        val r = mangaReleases.first()
                        UpcomingIssue(
                            mangaId = r.mangaId,
                            mangaTitle = r.mangaTitle,
                            thumbnailUrl = null,
                            issueTitle = r.chapterTitle ?: "",
                            issueNumber = r.chapterNumber,
                            storeDate = r.publishAt,
                            displayDate = formatDate(r.publishAt),
                            datePrecision = DatePrecision.EXACT,
                            coverUrl = r.coverUrl,
                            description = r.description,
                            publisher = r.volume?.let { "Vol. $it" },
                        )
                    }
                    .sortedBy { it.mangaTitle }
                UpcomingDay(
                    date = date,
                    displayDate = formatDate(date),
                    datePrecision = DatePrecision.EXACT,
                    issues = issues,
                )
            }
            .sortedBy { it.date }
    }

    private fun formatDate(date: LocalDate): String {
        val today = LocalDate.now()
        return when {
            date == today -> "Today"
            date == today.plusDays(1) -> "Tomorrow"
            else -> {
                val d = date.dayOfMonth
                val suffix = when {
                    d in 11..13 -> "th"
                    d % 10 == 1 -> "st"
                    d % 10 == 2 -> "nd"
                    d % 10 == 3 -> "rd"
                    else -> "th"
                }
                val formatter = DateTimeFormatter.ofPattern("EEEE, MMMM d", java.util.Locale.getDefault())
                "${date.format(formatter)}$suffix"
            }
        }
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                dp[i][j] = if (a[i - 1] == b[j - 1]) {
                    dp[i - 1][j - 1]
                } else {
                    1 + minOf(dp[i - 1][j], dp[i][j - 1], dp[i - 1][j - 1])
                }
            }
        }
        return dp[a.length][b.length]
    }
}
