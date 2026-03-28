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

    private val mangaIdCache = mutableMapOf<Long, String?>() // libraryMangaId → mangadexId
    private val chapterCache = mutableMapOf<String, List<MangaChapterRelease>>() // mangadexId → releases

    companion object {
        private const val BASE_URL = "https://api.mangadex.org"
        private const val COVERS_URL = "https://uploads.mangadex.org/covers"
        private val DATE_FORMATTER = DateTimeFormatter.ISO_OFFSET_DATE_TIME
    }

    private fun fetch(url: String): JSONObject {
        android.util.Log.d("MangaDex", "Fetching: $url")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "MihonUpcoming/1.0")
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        return try {
            val text = connection.inputStream.bufferedReader().readText()
            JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun searchMangaDexId(title: String): Triple<String, String?, String?>? {
        // Returns Triple(mangadexId, coverUrl, description)
        try {
            val encoded = URLEncoder.encode(title, "UTF-8")
            val url = "$BASE_URL/manga?title=$encoded&limit=5" +
                "&includes[]=cover_art&includes[]=author&includes[]=artist" +
                "&originalLanguage[]=ja&order[relevance]=desc"
            val json = fetch(url)
            val data = json.optJSONArray("data") ?: return null

            // Find best title match
            val titleUpper = title.uppercase().trim()
            var bestId: String? = null
            var bestScore = Int.MAX_VALUE
            var bestCoverUrl: String? = null
            var bestDescription: String? = null
            var bestAuthor: String? = null
            var bestArtist: String? = null

            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val id = item.getString("id")
                val attrs = item.getJSONObject("attributes")

                // Score by title similarity
                val titles = attrs.getJSONObject("title")
                val altTitles = attrs.optJSONArray("altTitles")
                var score = Int.MAX_VALUE

                val allTitleKeys = titles.keys().asSequence().toList()
                for (key in allTitleKeys) {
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

                    // Description
                    val desc = attrs.optJSONObject("description")
                    bestDescription = desc?.optString("en")?.takeIf { it.isNotBlank() }
                        ?: desc?.keys()?.asSequence()?.firstOrNull()?.let { desc.optString(it) }

                    // Cover
                    val relationships = item.getJSONArray("relationships")
                    for (k in 0 until relationships.length()) {
                        val rel = relationships.getJSONObject(k)
                        when (rel.getString("type")) {
                            "cover_art" -> {
                                val filename = rel.optJSONObject("attributes")?.optString("fileName")
                                if (filename != null) {
                                    bestCoverUrl = "$COVERS_URL/$id/$filename.512.jpg"
                                }
                            }
                            "author" -> {
                                if (bestAuthor == null) {
                                    bestAuthor = rel.optJSONObject("attributes")?.optString("name")
                                }
                            }
                            "artist" -> {
                                if (bestArtist == null) {
                                    bestArtist = rel.optJSONObject("attributes")?.optString("name")
                                }
                            }
                        }
                    }
                }
            }

            // Only accept if score is reasonable (less than 30% of title length different)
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
        author: String?,
        artist: String?,
    ): List<MangaChapterRelease> {
        try {
            val now = OffsetDateTime.now()
            val cutoff = now.plusMonths(3).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
            val nowStr = now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

            // Get future Japanese chapters + English simulpubs
            val url = "$BASE_URL/manga/$mangadexId/feed" +
                "?includeFuturePublishAt=1" +
                "&includeEmptyPages=0" +
                "&order[publishAt]=asc" +
                "&limit=50" +
                "&originalLanguage[]=ja" +
                "&publishAtSince=${URLEncoder.encode(nowStr, "UTF-8")}"

            val json = fetch(url)
            val data = json.optJSONArray("data") ?: return emptyList()
            val today = LocalDate.now()
            val threeMonthsOut = today.plusMonths(3)
            val results = mutableListOf<MangaChapterRelease>()

            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val attrs = item.getJSONObject("attributes")
                val publishAtStr = attrs.optString("publishAt").takeIf { it.isNotBlank() }
                    ?: continue

                val publishAt = try {
                    OffsetDateTime.parse(publishAtStr, DATE_FORMATTER).toLocalDate()
                } catch (e: Exception) { continue }

                // Only include future or very recent (today) chapters within 3 months
                if (publishAt.isBefore(today) || publishAt.isAfter(threeMonthsOut)) continue

                val chapterNumber = attrs.optString("chapter").takeIf { it.isNotBlank() }
                val chapterTitle = attrs.optString("title").takeIf { it.isNotBlank() }
                val volume = attrs.optString("volume").takeIf { it.isNotBlank() }
                val externalUrl = attrs.optString("externalUrl").takeIf { it.isNotBlank() }

                results.add(
                    MangaChapterRelease(
                        mangaId = libraryMangaId,
                        mangaTitle = mangaTitle,
                        chapterNumber = chapterNumber,
                        chapterTitle = chapterTitle,
                        volume = volume,
                        publishAt = publishAt,
                        coverUrl = coverUrl,
                        description = description,
                        author = author,
                        artist = artist,
                        externalUrl = externalUrl,
                    ),
                )
            }

            android.util.Log.d("MangaDex", "Found ${results.size} upcoming chapters for '$mangaTitle'")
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
            // Skip non-Japanese source manga (crude heuristic: skip if title looks Western)
            // We'll try all manga and let the MangaDex search score filter misses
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
                        author = null,
                        artist = null,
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

            // If already cached, use cache
            if (mangaIdCache.containsKey(manga.id) && mangadexId != null) {
                chapterCache[mangadexId]?.let { cached ->
                    if (allReleases.none { it.mangaId == manga.id }) {
                        allReleases.addAll(cached)
                    }
                }
            }
        }

        // Group by date into UpcomingDay, one entry per manga per date (deduplicate multiple chapters same day)
        allReleases
            .groupBy { it.publishAt }
            .map { (date, releases) ->
                val issues = releases
                    .groupBy { it.mangaId }
                    .map { (_, mangaReleases) ->
                        // If multiple chapters same day for same manga, take the first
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
