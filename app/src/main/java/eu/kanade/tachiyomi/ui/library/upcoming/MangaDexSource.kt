package eu.kanade.tachiyomi.ui.library.upcoming

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.interceptor.rateLimit
import eu.kanade.tachiyomi.network.parseAs
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.CacheControl
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Finds recent and scheduled English chapters on MangaDex for library entries.
 *
 * Entries read through the MangaDex extension already carry their MangaDex ID in their URL. Others
 * are looked up by title once, and the result, a match or a miss, is kept on disk so later
 * refreshes cost a single request per entry.
 */
@Inject
@SingleIn(AppScope::class)
class MangaDexSource(
    context: Context,
    networkHelper: NetworkHelper,
    private val json: Json,
    private val sourceManager: SourceManager,
) {

    // MangaDex allows about 5 requests a second per client and sends browsers to a bot check, so
    // requests are throttled and identify the app instead of borrowing a browser user agent.
    private val client = networkHelper.client.newBuilder()
        .rateLimit(permits = 4, period = 1.seconds)
        .build()
    private val headers = headersOf("User-Agent", USER_AGENT)
    private val ids = context.getSharedPreferences("upcoming_mangadex_ids", Context.MODE_PRIVATE)

    /** Whether [manga] can have chapters on MangaDex worth asking for. */
    suspend fun isCandidate(manga: Manga): Boolean {
        return !manga.isLocal() &&
            manga.status != SManga.COMPLETED.toLong() &&
            manga.status != SManga.CANCELLED.toLong() &&
            // The shipping list covers these instead.
            !looksLikeWesternComic(manga)
    }

    suspend fun looksLikeWesternComic(manga: Manga): Boolean {
        return isComicSource(manga.source) ||
            manga.title.contains(issueNumber) ||
            manga.title == manga.title.uppercase()
    }

    /**
     * Komga serves this library's comics, which MangaDex can't have. The extension names its
     * instances `Komga`, `Komga (2)`… and gives each its own ID, so they're told by name.
     */
    private suspend fun isComicSource(sourceId: Long): Boolean {
        return sourceManager.getOrStub(sourceId).name.startsWith(KOMGA)
    }

    /** Every cover MangaDex has for [manga], in all languages, or null when it isn't on MangaDex. */
    suspend fun coversOf(manga: Manga): Covers? {
        val mangaDexId = resolveId(manga) ?: return null

        val detailsUrl = "$API_URL/manga/$mangaDexId".toHttpUrl().newBuilder()
            .addQueryParameter("includes[]", "artist")
            .build()
        val details = with(json) {
            client.newCall(GET(detailsUrl, headers)).awaitSuccess().parseAs<Entity<MangaDexManga>>()
        }.data

        val files = mutableListOf<CoverFile>()
        for (page in 0..<MAX_COVER_PAGES) {
            val url = "$API_URL/cover".toHttpUrl().newBuilder()
                .addQueryParameter("manga[]", mangaDexId)
                .addQueryParameter("order[volume]", "asc")
                .addQueryParameter("limit", "$COVER_PAGE_SIZE")
                .addQueryParameter("offset", "${page * COVER_PAGE_SIZE}")
                .build()
            val result = with(json) {
                client.newCall(GET(url, headers)).awaitSuccess().parseAs<Page<CoverArt>>()
            }
            files += result.data.map { cover ->
                CoverFile(
                    volume = cover.attributes.volume?.takeIf { it.isNotBlank() },
                    fileName = cover.attributes.fileName,
                    locale = cover.attributes.locale,
                    description = cover.attributes.description?.takeIf { it.isNotBlank() },
                )
            }
            if (files.size >= result.total) break
        }

        return Covers(
            mangaDexId = mangaDexId,
            originalLanguage = details.attributes.originalLanguage,
            artists = details.relationships.filter { it.type == "artist" }.mapNotNull { it.attributes?.name },
            files = files,
        )
    }

    /** @property artists the entry's credited artists, who MangaDex doesn't name per cover */
    data class Covers(
        val mangaDexId: String,
        val originalLanguage: String?,
        val artists: List<String>,
        val files: List<CoverFile>,
    )

    data class CoverFile(
        val volume: String?,
        val fileName: String,
        val locale: String?,
        val description: String?,
    )

    suspend fun releasesFor(manga: Manga, since: LocalDate): List<Release> {
        val mangaDexId = resolveId(manga) ?: return emptyList()

        val url = "$API_URL/manga/$mangaDexId/feed".toHttpUrl().newBuilder()
            .addQueryParameter("translatedLanguage[]", LANGUAGE)
            .addQueryParameter("publishAtSince", "${since}T00:00:00")
            .addQueryParameter("order[publishAt]", "asc")
            .addQueryParameter("limit", "100")
            .addQueryParameter("includeFutureUpdates", "1")
            .addContentRatings()
            .build()
        val chapters = with(json) {
            client.newCall(GET(url, headers, CacheControl.FORCE_NETWORK)).awaitSuccess().parseAs<Page<Chapter>>()
        }.data

        val timeZone = TimeZone.currentSystemDefault()
        return chapters
            .groupBy { Instant.parse(it.attributes.publishAt).toLocalDateTime(timeZone).date }
            .map { (date, sameDay) ->
                val numbers = sameDay.mapNotNull { it.attributes.chapter }.distinct()
                    .sortedBy { it.toDoubleOrNull() ?: Double.MAX_VALUE }
                val first = sameDay.first()
                Release(
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    sourceId = manga.source,
                    thumbnailUrl = manga.thumbnailUrl,
                    coverLastModified = manga.coverLastModified?.toEpochMilliseconds(),
                    kind = ReleaseKind.CHAPTER,
                    number = when (numbers.size) {
                        0 -> null
                        1 -> numbers.single()
                        else -> "${numbers.first()}–${numbers.last()}"
                    },
                    title = first.attributes.title?.takeIf { numbers.size <= 1 && it.isNotBlank() },
                    date = date,
                    seriesName = manga.title,
                    publisher = first.attributes.volume?.let { "Vol. $it" },
                    description = manga.description,
                    link = first.attributes.externalUrl ?: "https://mangadex.org/chapter/${first.id}",
                )
            }
    }

    private suspend fun resolveId(manga: Manga): String? {
        if (sourceManager.getOrStub(manga.source).name == "MangaDex") {
            uuid.find(manga.url)?.let { return it.value }
        }

        val stored = ids.getString(manga.id.toString(), null)?.split('|')
        if (stored != null && stored.size == 2) {
            val (id, checkedAt) = stored
            if (id.isNotEmpty()) return id
            val missIsFresh = Clock.System.now() - Instant.fromEpochMilliseconds(checkedAt.toLong()) < RETRY_MISS_AFTER
            if (missIsFresh) return null
        }

        val found = search(manga.title)
        ids.edit { putString(manga.id.toString(), "${found.orEmpty()}|${Clock.System.now().toEpochMilliseconds()}") }
        return found
    }

    private suspend fun search(title: String): String? {
        val url = "$API_URL/manga".toHttpUrl().newBuilder()
            .addQueryParameter("title", title)
            .addQueryParameter("limit", "10")
            .addQueryParameter("order[relevance]", "desc")
            .addContentRatings()
            .build()
        val results = with(json) {
            client.newCall(GET(url, headers)).awaitSuccess().parseAs<Page<MangaDexManga>>()
        }.data

        val wanted = Titles.normalize(title)
        val best = results
            .map { manga ->
                val names = manga.attributes.title.values + manga.attributes.altTitles.flatMap { it.values }
                manga to names.maxOf { Titles.similarity(wanted, Titles.normalize(it)) }
            }
            .maxByOrNull { (_, score) -> score }

        if (best == null || best.second < MIN_SIMILARITY) {
            logcat { "No MangaDex match for '$title' (best ${best?.second})" }
            return null
        }
        logcat(LogPriority.DEBUG) { "Matched '$title' to MangaDex ${best.first.id} (${best.second})" }
        return best.first.id
    }

    private fun HttpUrl.Builder.addContentRatings() = apply {
        // The entry is already in the library, so its rating has been accepted.
        listOf("safe", "suggestive", "erotica", "pornographic").forEach {
            addQueryParameter("contentRating[]", it)
        }
    }

    @Serializable
    private data class Page<T>(val data: List<T> = emptyList(), val total: Int = 0)

    @Serializable
    private data class Entity<T>(val data: T)

    @Serializable
    private data class MangaDexManga(
        val id: String,
        val attributes: MangaAttributes,
        val relationships: List<Relationship> = emptyList(),
    )

    @Serializable
    private data class MangaAttributes(
        val title: Map<String, String> = emptyMap(),
        val altTitles: List<Map<String, String>> = emptyList(),
        val originalLanguage: String? = null,
    )

    @Serializable
    private data class Relationship(val type: String, val attributes: RelationshipAttributes? = null)

    @Serializable
    private data class RelationshipAttributes(val name: String? = null)

    @Serializable
    private data class CoverArt(val attributes: CoverAttributes)

    @Serializable
    private data class CoverAttributes(
        val volume: String? = null,
        val fileName: String,
        val locale: String? = null,
        val description: String? = null,
    )

    @Serializable
    private data class Chapter(val id: String, val attributes: ChapterAttributes)

    @Serializable
    private data class ChapterAttributes(
        val chapter: String? = null,
        val title: String? = null,
        val volume: String? = null,
        val externalUrl: String? = null,
        val publishAt: String,
    )

    companion object {
        /** Sent with every request to MangaDex, its cover images included. */
        const val USER_AGENT = "MyMihon-Upcoming/1.0"

        private const val API_URL = "https://api.mangadex.org"
        private const val LANGUAGE = "en"
        private const val MIN_SIMILARITY = 0.85
        private const val COVER_PAGE_SIZE = 100
        private const val MAX_COVER_PAGES = 5
        private val RETRY_MISS_AFTER = 30.days
        val issueNumber = Regex("""#\d""")
        val uuid = Regex("""[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""")

        private const val KOMGA = "Komga"
    }
}
