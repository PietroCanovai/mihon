package eu.kanade.tachiyomi.ui.library.upcoming

import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import kotlin.math.abs
import kotlin.math.floor

/**
 * Works out which chapter an entry releases next and when, from the release schedule Mihon keeps for
 * library updates ([Manga.fetchInterval] and [Manga.nextUpdate]).
 */
internal object NextChapter {

    data class Estimate(val number: String, val date: LocalDate)

    /** Past this many missed releases the schedule is a guess rather than an expectation. */
    private const val MISSED_RELEASES = 3
    private const val MAX_INTERVAL = 28

    private val endedStatuses = setOf(
        SManga.COMPLETED,
        SManga.PUBLISHING_FINISHED,
        SManga.CANCELLED,
        SManga.ON_HIATUS,
    ).map { it.toLong() }

    /** The day the entry's next chapter is due, when it releases on a schedule at all. */
    fun expectedDay(manga: Manga, today: LocalDate, zone: TimeZone): LocalDate? {
        if (manga.status in endedStatuses) return null
        // A negative interval is one the user set.
        val interval = abs(manga.fetchInterval)
        if (interval !in 1..MAX_INTERVAL) return null
        val scheduled = manga.nextUpdate?.toLocalDateTime(zone)?.date ?: return null
        if (scheduled >= today) return scheduled
        // Updates that skip the entry, such as for its unread chapters, leave its expected day behind.
        val missedReleases = (scheduled.daysUntil(today) + interval - 1) / interval
        return scheduled.plus(missedReleases * interval, DateTimeUnit.DAY)
    }

    fun estimate(manga: Manga, chapters: List<Chapter>, today: LocalDate, zone: TimeZone): Estimate? {
        val expected = expectedDay(manga, today, zone) ?: return null
        val interval = abs(manga.fetchInterval)
        val lastRelease = chapters
            .map { it.dateUpload ?: it.dateFetch }
            .maxOrNull()
            ?.toLocalDateTime(zone)
            ?.date
            ?: return null
        if (lastRelease.daysUntil(today) > interval * MISSED_RELEASES) return null

        val latest = chapters.filter { it.isRecognizedNumber }.maxOfOrNull { it.chapterNumber } ?: return null
        return Estimate(number = "${floor(latest).toLong() + 1}", date = expected)
    }

    /**
     * Whether the source already has the release's chapter, so it's no longer worth showing as coming.
     * A range like `12–14` counts once its last chapter is there.
     */
    fun isInSource(release: Release, chapters: List<Chapter>): Boolean {
        val wanted = lastNumber(release) ?: return false
        return chapters.any { it.isRecognizedNumber && abs(it.chapterNumber - wanted) < 0.001 }
    }

    /** The release's chapter number, or the last one of a range like `12–14`. */
    fun lastNumber(release: Release): Double? {
        return release.number?.substringAfterLast('–')?.trim()?.toDoubleOrNull()
    }
}
