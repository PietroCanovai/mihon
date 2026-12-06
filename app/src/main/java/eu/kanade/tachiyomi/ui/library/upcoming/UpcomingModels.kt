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
    val coverUrl: String? = null,
    val description: String? = null,
    val link: String? = null,
    val solicit: SolicitInfo? = null,
) {
    val key: String get() = "$mangaId|$kind|$number|$date"
}

@Immutable
@Serializable
data class SolicitInfo(
    val writer: String? = null,
    val artist: String? = null,
    val coverArtist: String? = null,
    val synopsis: String? = null,
    val details: String? = null,
    val covers: List<String> = emptyList(),
    val articleUrl: String? = null,
)
