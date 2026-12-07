package eu.kanade.tachiyomi.ui.manga.covers

import eu.kanade.tachiyomi.ui.library.upcoming.CoverCredit
import eu.kanade.tachiyomi.ui.library.upcoming.MangaDexSource
import eu.kanade.tachiyomi.ui.library.upcoming.SolicitCover
import eu.kanade.tachiyomi.ui.library.upcoming.SolicitInfo
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CoverGroupsTest {

    @Test
    fun `groups MangaDex covers by volume with the original language edition as the main cover`() {
        val covers = MangaDexSource.Covers(
            mangaDexId = "abc",
            originalLanguage = "ja",
            artists = listOf("Eiichiro Oda", "Eiichiro Oda "),
            files = listOf(
                MangaDexSource.CoverFile(volume = "2", fileName = "v2-en.jpg", locale = "en", description = null),
                MangaDexSource.CoverFile(volume = "2", fileName = "v2-ja.jpg", locale = "ja", description = null),
                MangaDexSource.CoverFile(volume = "10", fileName = "v10.jpg", locale = "ja", description = "Reprint"),
                MangaDexSource.CoverFile(volume = null, fileName = "other.jpg", locale = "ja", description = null),
            ),
        )

        val groups = CoverGroups.fromMangaDex(covers)

        groups.map { it.label } shouldContainExactly listOf("Vol. 2", "Vol. 10", "No volume")
        val volume2 = groups.first()
        volume2.main?.url shouldBe "https://uploads.mangadex.org/covers/abc/v2-ja.jpg"
        volume2.main?.thumbnailUrl shouldBe "https://uploads.mangadex.org/covers/abc/v2-ja.jpg.256.jpg"
        volume2.main?.artist shouldBe "Eiichiro Oda"
        volume2.variants.map { it.note } shouldContainExactly listOf("English edition")
        groups[1].main?.note shouldBe "Japanese edition · Reprint"
    }

    @Test
    fun `credits solicitation covers and notes what sets variants apart`() {
        val info = SolicitInfo(
            coverCredits = listOf(
                CoverCredit("Takeshi Miyazawa", isMain = true),
                CoverCredit("Jorge Jimenez", isMain = false, note = "1:25"),
            ),
            covers = listOf(
                SolicitCover("https://example.com/Batgirl-26-Main.jpg", isMain = true),
                SolicitCover("https://example.com/Batgirl-26-Jimenez.jpg", isMain = false, artist = "Jorge Jimenez"),
            ),
        )
        val catalogPage = SolicitInfo(covers = listOf(SolicitCover("https://example.com/dc_connect_63-22.jpg", true)))

        val groups = CoverGroups.fromSolicits(
            seriesName = "Batgirl (2025)",
            solicits = mapOf("26" to info, "3" to info, "27" to SolicitInfo(), "12" to catalogPage),
        )

        groups.map { it.label } shouldContainExactly listOf("#3", "#26")
        val issue = groups.last()
        issue.main?.artist shouldBe "Takeshi Miyazawa"
        issue.variants.single().artist shouldBe "Jorge Jimenez"
        issue.variants.single().note shouldBe "1:25"
    }
}
