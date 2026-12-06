package eu.kanade.tachiyomi.ui.library.upcoming

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.todayIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Collects the releases of library entries from all sources and keeps the last result on disk, so
 * the Upcoming page opens instantly and only goes to the network when the result is stale.
 */
@Inject
@SingleIn(AppScope::class)
class UpcomingRepository(
    context: Context,
    private val json: Json,
    private val shippingList: ShippingListSource,
    private val solicits: SolicitSource,
    private val mangaDex: MangaDexSource,
) {

    private val snapshotFile = File(context.filesDir, "upcoming_releases.json")

    @Serializable
    data class Snapshot(
        val updatedAtMillis: Long,
        val releases: List<Release>,
    ) {
        val updatedAt: Instant get() = Instant.fromEpochMilliseconds(updatedAtMillis)
    }

    /**
     * @property releases everything found so far, ordered by date
     * @property failedSources names of sources that couldn't be read, for telling the user
     */
    data class Progress(
        val releases: List<Release>,
        val isFinished: Boolean,
        val failedSources: List<String>,
    )

    suspend fun readSnapshot(): Snapshot? = withContext(Dispatchers.IO) {
        if (!snapshotFile.exists()) return@withContext null
        try {
            json.decodeFromString<Snapshot>(snapshotFile.readText())
        } catch (e: Exception) {
            // An older format or a torn write; the next refresh replaces it.
            logcat(LogPriority.WARN, e) { "Discarding unreadable upcoming snapshot" }
            null
        }
    }

    /**
     * Emits growing results as sources answer: comic issues first, then their solicitations and
     * MangaDex chapters in parallel. The last emission has [Progress.isFinished] set.
     */
    fun refresh(library: List<Manga>): Flow<Progress> = channelFlow {
        val since = Clock.System.todayIn(TimeZone.currentSystemDefault()).minus(RECENT_DAYS, DateTimeUnit.DAY)
        val found = ConcurrentHashMap<String, Release>()
        val failedSources = mutableListOf<String>()

        suspend fun publish(isFinished: Boolean = false) {
            send(Progress(found.values.sortedWith(releaseOrder), isFinished, failedSources.toList()))
        }

        val comics = try {
            comicReleases(library, since)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Couldn't read the comic shipping list" }
            failedSources += "Comic shipping list"
            emptyList()
        }
        comics.forEach { found[it.key] = it }
        publish()

        val comicEntryIds = comics.mapTo(HashSet()) { it.mangaId }
        val mangaDexFailures = AtomicInteger()
        coroutineScope {
            val solicitPermits = Semaphore(SOLICIT_PARALLELISM)
            comics.forEach { release ->
                val publisher = release.publisher ?: return@forEach
                val number = release.number ?: return@forEach
                launch {
                    val info = solicitPermits.withPermit {
                        solicits.find(release.seriesName, number, publisher, release.date)
                    } ?: return@launch
                    found[release.key] = release.copy(solicit = info, coverUrl = info.covers.firstOrNull()?.url)
                    publish()
                }
            }

            val mangaDexPermits = Semaphore(MANGADEX_PARALLELISM)
            library
                .filter { it.id !in comicEntryIds && mangaDex.isCandidate(it) }
                .forEach { manga ->
                    launch {
                        val releases = mangaDexPermits.withPermit {
                            try {
                                mangaDex.releasesFor(manga, since)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logcat(LogPriority.WARN, e) { "MangaDex lookup failed for '${manga.title}'" }
                                mangaDexFailures.incrementAndGet()
                                emptyList()
                            }
                        }
                        if (releases.isEmpty()) return@launch
                        releases.forEach { found[it.key] = it }
                        publish()
                    }
                }
        }
        if (mangaDexFailures.get() > 0) failedSources += "MangaDex (${mangaDexFailures.get()} entries)"

        val releases = found.values.sortedWith(releaseOrder)
        // Keep the previous snapshot when nothing could be read at all, e.g. offline.
        if (releases.isNotEmpty() || failedSources.isEmpty()) {
            writeSnapshot(Snapshot(Clock.System.now().toEpochMilliseconds(), releases))
        }
        publish(isFinished = true)
    }

    private suspend fun comicReleases(library: List<Manga>, since: LocalDate): List<Release> {
        val entries = shippingList.fetch()
        val libraryByTitle = library
            .sortedBy { it.id }
            .associateBy { Titles.normalize(it.title) }
        val seenIssues = HashSet<String>()

        // The feed lists newer posts first, so a delayed issue keeps its latest date.
        return entries
            .filter { it.date >= since }
            .mapNotNull { entry ->
                val manga = libraryByTitle[Titles.normalize(entry.seriesName)] ?: return@mapNotNull null
                if (!seenIssues.add("${manga.id}#${entry.number}")) return@mapNotNull null
                Release(
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    sourceId = manga.source,
                    thumbnailUrl = manga.thumbnailUrl,
                    coverLastModified = manga.coverLastModified?.toEpochMilliseconds(),
                    kind = ReleaseKind.COMIC,
                    number = entry.number,
                    title = entry.subtitle,
                    date = entry.date,
                    seriesName = entry.seriesName,
                    publisher = entry.publisher,
                    coverArtist = entry.coverArtist,
                    link = entry.link,
                )
            }
            .also { logcat { "Matched ${it.size} of ${entries.size} shipping list issues to the library" } }
    }

    private suspend fun writeSnapshot(snapshot: Snapshot) = withContext(Dispatchers.IO) {
        val temporary = File(snapshotFile.path + ".tmp")
        temporary.writeText(json.encodeToString(snapshot))
        temporary.renameTo(snapshotFile)
    }

    private companion object {
        /** How far back released issues and chapters are still shown. */
        const val RECENT_DAYS = 14
        const val SOLICIT_PARALLELISM = 2
        const val MANGADEX_PARALLELISM = 4

        val releaseOrder = compareBy<Release>({ it.date }, { it.mangaTitle.lowercase() }, { it.number })
    }
}
