package eu.kanade.tachiyomi.ui.library.upcoming

import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class NextChapterTest {

    private val zone = TimeZone.UTC
    private val today = LocalDate(2026, 12, 7)

    private fun weekly(nextUpdate: LocalDate?, status: Int = SManga.ONGOING) = Manga.create().copy(
        id = 1,
        title = "Weekly Series",
        status = status.toLong(),
        fetchInterval = 7,
        nextUpdate = nextUpdate?.atStartOfDayIn(zone),
    )

    private fun chapter(number: Double, uploaded: LocalDate) = Chapter.create().copy(
        chapterNumber = number,
        dateUpload = uploaded.atStartOfDayIn(zone),
    )

    private val recentChapters = listOf(
        chapter(120.0, LocalDate(2026, 11, 16)),
        chapter(121.0, LocalDate(2026, 11, 23)),
        chapter(121.5, LocalDate(2026, 11, 28)),
        chapter(122.0, LocalDate(2026, 11, 30)),
    )

    @Test
    fun `expects the chapter after the latest on the day library updates expect it`() {
        val estimate = NextChapter.estimate(weekly(LocalDate(2026, 12, 7)), recentChapters, today, zone)

        estimate shouldBe NextChapter.Estimate(number = "123", date = LocalDate(2026, 12, 7))
    }

    @Test
    fun `expects nothing from finished or paused entries`() {
        listOf(SManga.COMPLETED, SManga.PUBLISHING_FINISHED, SManga.CANCELLED, SManga.ON_HIATUS).forEach { status ->
            NextChapter.estimate(weekly(LocalDate(2026, 12, 7), status), recentChapters, today, zone) shouldBe null
        }
    }

    @Test
    fun `follows the schedule past an expected day that updates skipped`() {
        val estimate = NextChapter.estimate(weekly(LocalDate(2026, 11, 30)), recentChapters, today, zone)

        estimate?.date shouldBe LocalDate(2026, 12, 7)
        NextChapter.estimate(weekly(LocalDate(2026, 12, 1)), recentChapters, today, zone)?.date shouldBe
            LocalDate(2026, 12, 8)
        NextChapter.estimate(weekly(null), recentChapters, today, zone) shouldBe null
    }

    @Test
    fun `expects nothing after several missed releases`() {
        val stale = listOf(chapter(10.0, LocalDate(2026, 10, 1)))

        NextChapter.estimate(weekly(LocalDate(2026, 12, 7)), stale, today, zone) shouldBe null
    }

    private fun release(number: String?) = Release(
        mangaId = 1,
        mangaTitle = "Weekly Series",
        sourceId = 0,
        thumbnailUrl = null,
        coverLastModified = null,
        kind = ReleaseKind.CHAPTER,
        number = number,
        title = null,
        date = today,
        seriesName = "Weekly Series",
    )

    @Test
    fun `counts a release as in the source once its last chapter is`() {
        NextChapter.isInSource(release("122"), recentChapters) shouldBe true
        NextChapter.isInSource(release("121.5"), recentChapters) shouldBe true
        NextChapter.isInSource(release("121–122"), recentChapters) shouldBe true
        NextChapter.isInSource(release("122–124"), recentChapters) shouldBe false
        NextChapter.isInSource(release("123"), recentChapters) shouldBe false
        NextChapter.isInSource(release(null), recentChapters) shouldBe false
    }
}
