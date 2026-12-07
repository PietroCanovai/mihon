package eu.kanade.tachiyomi.ui.library.upcoming

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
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
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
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
    private val getChaptersByMangaId: GetChaptersByMangaId,
) {

    private val snapshotFile = File(context.filesDir, "upcoming_releases.json")
    private val latestSnapshot = MutableStateFlow<Snapshot?>(null)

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
        latestSnapshot.value?.let { return@withContext it }
        if (!snapshotFile.exists()) return@withContext null
        try {
            json.decodeFromString<Snapshot>(snapshotFile.readText())
                .also { latestSnapshot.compareAndSet(null, it) }
        } catch (e: Exception) {
            // An older format or a torn write; the next refresh replaces it.
            logcat(LogPriority.WARN, e) { "Discarding unreadable upcoming snapshot" }
            null
        }
    }

    /** The last known releases of one entry, updated whenever the Upcoming page refreshes. */
    fun releasesOf(mangaId: Long): Flow<List<Release>> = flow {
        readSnapshot()
        val releases = latestSnapshot.map { snapshot ->
            snapshot?.releases.orEmpty().filter { it.mangaId == mangaId }
        }
        emitAll(releases)
    }

    /**
     * Emits growing results as sources answer: comic issues first, then their solicitations and
     * MangaDex chapters in parallel, and last the expected next chapters of entries with nothing
     * announced. The last emission has [Progress.isFinished] set.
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

        estimatedReleases(library, found.values.toList()).forEach { found[it.key] = it }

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

    /**
     * The next chapter of every entry that releases on a schedule and has nothing announced, due on
     * the day library updates expect it.
     */
    private suspend fun estimatedReleases(library: List<Manga>, announced: List<Release>): List<Release> {
        val zone = TimeZone.currentSystemDefault()
        val today = Clock.System.todayIn(zone)
        val announcedByEntry = announced.groupBy { it.mangaId }
        return library
            .filter { manga ->
                val hasUpcoming = announcedByEntry[manga.id].orEmpty().any { it.date >= today }
                !hasUpcoming && NextChapter.expectedDay(manga, today, zone) != null
            }
            .mapNotNull { manga ->
                val chapters = getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true)
                val estimate = NextChapter.estimate(manga, chapters, today, zone) ?: return@mapNotNull null
                // MangaDex can already have the chapter the source is still missing.
                val isAlreadyOut = announcedByEntry[manga.id].orEmpty().any { release ->
                    val number = NextChapter.lastNumber(release)
                    number != null && number >= estimate.number.toDouble()
                }
                if (isAlreadyOut) return@mapNotNull null
                Release(
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    sourceId = manga.source,
                    thumbnailUrl = manga.thumbnailUrl,
                    coverLastModified = manga.coverLastModified?.toEpochMilliseconds(),
                    kind = if (mangaDex.looksLikeWesternComic(manga)) ReleaseKind.COMIC else ReleaseKind.CHAPTER,
                    number = estimate.number,
                    title = null,
                    date = estimate.date,
                    seriesName = manga.title,
                    description = manga.description,
                    isEstimate = true,
                )
            }
            .also { logcat { "Estimated the next chapter of ${it.size} entries" } }
    }

    private suspend fun writeSnapshot(snapshot: Snapshot) = withContext(Dispatchers.IO) {
        val temporary = File(snapshotFile.path + ".tmp")
        temporary.writeText(json.encodeToString(snapshot))
        temporary.renameTo(snapshotFile)
        latestSnapshot.value = snapshot
    }

    private companion object {
        /** How far back released issues and chapters are still shown. */
        const val RECENT_DAYS = 14
        const val SOLICIT_PARALLELISM = 2
        const val MANGADEX_PARALLELISM = 4

        val releaseOrder = compareBy<Release>({ it.date }, { it.mangaTitle.lowercase() }, { it.number })
    }
}
