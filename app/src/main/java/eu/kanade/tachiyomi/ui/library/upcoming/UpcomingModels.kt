package eu.kanade.tachiyomi.ui.library.upcoming

import androidx.compose.runtime.Immutable
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

@Serializable
enum class ReleaseKind {
    /** A western comic issue from the shipping list, numbered `#N`. */
    COMIC,

    /** A manga chapter from MangaDex. */
    CHAPTER,
}

/**
 * One release of an entry in the user's library.
 *
 * The library fields ([sourceId], [thumbnailUrl], [coverLastModified]) are kept so the library
 * cover can be loaded through Mihon's cover cache when no release cover is known.
 */
@Immutable
@Serializable
data class Release(
    val mangaId: Long,
    val mangaTitle: String,
    val sourceId: Long,
    val thumbnailUrl: String?,
    val coverLastModified: Long?,
    val kind: ReleaseKind,
    val number: String?,
    val title: String?,
    val date: LocalDate,
    /** Series name as the release feed spells it, which matches solicitation headings better. */
    val seriesName: String,
    val publisher: String? = null,
    /** The regular cover's artist as the release feed names it, for issues without a solicitation. */
    val coverArtist: String? = null,
    val coverUrl: String? = null,
    val description: String? = null,
    val link: String? = null,
    val solicit: SolicitInfo? = null,
    /** Expected from how often the entry's chapters came out, rather than announced. */
    val isEstimate: Boolean = false,
) {
    val key: String get() = "$mangaId|$kind|$number|$date"

    /** The solicitation's cover credits, falling back to the release feed for the main cover. */
    val coverCredits: List<CoverCredit>
        get() {
            val solicited = solicit?.coverCredits.orEmpty()
            if (coverArtist == null || solicited.any { it.isMain }) return solicited
            return listOf(CoverCredit(coverArtist, isMain = true)) + solicited
        }
}

@Immutable
@Serializable
data class SolicitInfo(
    val writer: String? = null,
    val artist: String? = null,
    val coverCredits: List<CoverCredit> = emptyList(),
    val synopsis: String? = null,
    val details: String? = null,
    /** Cover images, the main one first. */
    val covers: List<SolicitCover> = emptyList(),
    val articleUrl: String? = null,
)

/** @property note what sets a variant apart, as the solicitation puts it: `Foil`, `1:25`, ... */
@Immutable
@Serializable
data class CoverCredit(
    val artist: String,
    val isMain: Boolean,
    val note: String? = null,
)

/** @property artist the credited artist, when the image could be matched to a credit */
@Immutable
@Serializable
data class SolicitCover(
    val url: String,
    val isMain: Boolean,
    val artist: String? = null,
)
