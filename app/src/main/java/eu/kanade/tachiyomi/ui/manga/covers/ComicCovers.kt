package eu.kanade.tachiyomi.ui.manga.covers

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.ui.library.upcoming.SolicitInfo
import eu.kanade.tachiyomi.ui.library.upcoming.SolicitSource
import eu.kanade.tachiyomi.ui.library.upcoming.UpcomingRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.io.File
import kotlin.math.floor

/**
 * Finds the covers of a comic's issues in their Bleeding Cool solicitations: the announced issues
 * from the Upcoming page, then the latest issues of the entry, dated by when its source added them.
 *
 * Solicitations don't change once an issue is out, so every one found is kept on disk.
 */
@Inject
@SingleIn(AppScope::class)
class ComicCovers(
    context: Context,
    private val json: Json,
    private val solicits: SolicitSource,
    private val upcoming: UpcomingRepository,
) {

    private val cacheFile = File(context.filesDir, "cover_gallery_solicits_v$CACHE_VERSION.json")
    private val publishers = context.getSharedPreferences("cover_gallery_publishers", Context.MODE_PRIVATE)
    private val cacheLock = Mutex()
    private var cache: MutableMap<String, SolicitInfo>? = null

    /** Emits the solicitations found so far, by issue number, growing as issues are looked up. */
    fun solicitsOf(manga: Manga, chapters: List<Chapter>): Flow<Map<String, SolicitInfo>> = flow {
        val found = mutableMapOf<String, SolicitInfo>()

        val announced = upcoming.releasesOf(manga.id).first()
        announced.forEach { release ->
            val number = release.number ?: return@forEach
            release.solicit?.let { found[number] = it }
        }
        if (found.isNotEmpty()) emit(found.toMap())

        val seriesName = announced.firstOrNull()?.seriesName ?: manga.title
        val issues = latestIssues(chapters).filter { it.number !in found }
        if (issues.isEmpty()) return@flow

        val publisher = announced.firstNotNullOfOrNull { it.publisher }
            ?: publishers.getString(manga.id.toString(), null)
            ?: guessPublisher(seriesName, issues.first())
                ?.also { publishers.edit { putString(manga.id.toString(), it) } }
            ?: return@flow

        issues.forEach { issue ->
            val info = cached(seriesName, issue.number)
                ?: solicits.find(seriesName, issue.number, publisher, issue.onSale)
                    ?.also { store(seriesName, issue.number, it) }
                ?: return@forEach
            found[issue.number] = info
            emit(found.toMap())
        }
    }

    private data class Issue(val number: String, val onSale: LocalDate)

    /** The newest whole-numbered issues, each dated by its earliest upload. */
    private fun latestIssues(chapters: List<Chapter>): List<Issue> {
        val zone = TimeZone.currentSystemDefault()
        return chapters
            .filter { it.isRecognizedNumber && it.chapterNumber == floor(it.chapterNumber) }
            .mapNotNull { chapter ->
                val uploaded = chapter.dateUpload?.toLocalDateTime(zone)?.date ?: return@mapNotNull null
                // Sources without upload dates leave them at the epoch.
                if (uploaded.year < 2000) return@mapNotNull null
                chapter.chapterNumber.toLong() to uploaded
            }
            .groupBy({ it.first }, { it.second })
            .map { (number, dates) -> Issue("$number", dates.min()) }
            .sortedByDescending { it.number.toLong() }
            .take(MAX_ISSUES)
    }

    private suspend fun guessPublisher(seriesName: String, issue: Issue): String? {
        return LIKELY_PUBLISHERS
            .firstOrNull { solicits.find(seriesName, issue.number, it, issue.onSale) != null }
            .also { logcat { "Publisher of '$seriesName' guessed as $it" } }
    }

    private suspend fun cached(seriesName: String, number: String): SolicitInfo? {
        return loadCache()[key(seriesName, number)]
    }

    private suspend fun store(seriesName: String, number: String, info: SolicitInfo) {
        val entries = loadCache()
        cacheLock.withLock {
            entries[key(seriesName, number)] = info
            withContext(Dispatchers.IO) {
                cacheFile.writeText(json.encodeToString<Map<String, SolicitInfo>>(entries))
            }
        }
    }

    private suspend fun loadCache(): MutableMap<String, SolicitInfo> = cacheLock.withLock {
        cache?.let { return@withLock it }
        val stored = withContext(Dispatchers.IO) { readCacheFile() }
        stored.toMutableMap().also { cache = it }
    }

    private fun readCacheFile(): Map<String, SolicitInfo> {
        if (!cacheFile.exists()) return emptyMap()
        return try {
            json.decodeFromString<Map<String, SolicitInfo>>(cacheFile.readText())
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Discarding unreadable cover cache" }
            emptyMap()
        }
    }

    private fun key(seriesName: String, number: String) = "$seriesName#$number"

    private companion object {
        /** Raised when [eu.kanade.tachiyomi.ui.library.upcoming.SolicitParser] learns to read more. */
        const val CACHE_VERSION = 1

        /** Each issue costs a month of solicitation articles, so older ones aren't looked up. */
        const val MAX_ISSUES = 24

        /** Tried in turn for an entry whose publisher isn't known from the shipping list. */
        val LIKELY_PUBLISHERS = listOf("DC", "Marvel", "Image", "BOOM!", "IDW", "Dark Horse", "Dynamite")
    }
}
