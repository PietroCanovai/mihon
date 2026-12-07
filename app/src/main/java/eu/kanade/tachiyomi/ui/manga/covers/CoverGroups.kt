package eu.kanade.tachiyomi.ui.manga.covers

import androidx.compose.runtime.Immutable
import eu.kanade.tachiyomi.ui.library.upcoming.MangaDexSource
import eu.kanade.tachiyomi.ui.library.upcoming.SolicitInfo
import eu.kanade.tachiyomi.ui.library.upcoming.Titles
import java.util.Locale

/** @property note what sets the cover apart: its edition, printing or ratio */
@Immutable
data class GalleryCover(
    val url: String,
    val thumbnailUrl: String,
    val isMain: Boolean,
    val artist: String?,
    val note: String?,
    /** For hosts that send browsers to a bot check. */
    val userAgent: String? = null,
)

/** The covers of one volume or issue. */
@Immutable
data class CoverGroup(
    val label: String,
    val sortKey: Double,
    val main: GalleryCover?,
    val variants: List<GalleryCover>,
)

internal object CoverGroups {

    private const val MANGADEX_COVERS_URL = "https://uploads.mangadex.org/covers"

    /**
     * One group per volume. The edition in the entry's original language is the main cover and other
     * languages' editions are its variants. MangaDex doesn't credit covers, so the entry's artists are.
     */
    fun fromMangaDex(covers: MangaDexSource.Covers): List<CoverGroup> {
        val artist = covers.artists.map(String::trim).distinct().joinToString().ifEmpty { null }
        return covers.files
            .groupBy { it.volume }
            .map { (volume, files) ->
                val main = files.firstOrNull { it.locale == covers.originalLanguage } ?: files.first()
                fun toCover(file: MangaDexSource.CoverFile): GalleryCover {
                    val url = "$MANGADEX_COVERS_URL/${covers.mangaDexId}/${file.fileName}"
                    return GalleryCover(
                        url = url,
                        thumbnailUrl = "$url.256.jpg",
                        isMain = file == main,
                        artist = artist,
                        userAgent = MangaDexSource.USER_AGENT,
                        note = listOfNotNull(file.locale?.let(::editionName), file.description).joinToString(" · ")
                            .ifEmpty { null },
                    )
                }
                CoverGroup(
                    label = volume?.let { "Vol. $it" } ?: "No volume",
                    sortKey = volume?.toDoubleOrNull() ?: Double.MAX_VALUE,
                    main = toCover(main),
                    variants = (files - main).map(::toCover),
                )
            }
            .sortedBy { it.sortKey }
    }

    /**
     * One group per issue number, from the covers and credits of its solicitation. Only images named
     * after the series count: some articles show catalog pages of several issues instead of covers.
     */
    fun fromSolicits(seriesName: String, solicits: Map<String, SolicitInfo>): List<CoverGroup> {
        val seriesInFileName = Titles.normalize(seriesName).filter { it.isLetterOrDigit() }
        fun isCoverOfSeries(url: String): Boolean {
            val fileName = url.substringAfterLast('/').lowercase().filter { it.isLetterOrDigit() }
            return seriesInFileName in fileName
        }
        return solicits
            .mapNotNull { (number, info) ->
                val mainArtist = info.coverCredits.firstOrNull { it.isMain }?.artist
                val covers = info.covers.filter { isCoverOfSeries(it.url) }.map { cover ->
                    val credit = info.coverCredits.firstOrNull {
                        it.artist == cover.artist && it.isMain == cover.isMain
                    }
                    GalleryCover(
                        url = cover.url,
                        thumbnailUrl = cover.url,
                        isMain = cover.isMain,
                        artist = cover.artist ?: mainArtist.takeIf { cover.isMain },
                        note = credit?.note,
                    )
                }
                if (covers.isEmpty()) return@mapNotNull null
                CoverGroup(
                    label = "#$number",
                    sortKey = number.toDoubleOrNull() ?: Double.MAX_VALUE,
                    main = covers.firstOrNull { it.isMain },
                    variants = covers.filterNot { it.isMain },
                )
            }
            .sortedBy { it.sortKey }
    }

    /** `ja` → `Japanese edition`. */
    private fun editionName(languageTag: String): String? {
        val language = Locale.forLanguageTag(languageTag).getDisplayLanguage(Locale.ENGLISH)
        return language.takeIf { it.isNotBlank() }?.let { "$it edition" }
    }
}
