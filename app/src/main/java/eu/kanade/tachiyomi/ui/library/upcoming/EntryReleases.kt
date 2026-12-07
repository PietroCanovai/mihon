package eu.kanade.tachiyomi.ui.library.upcoming

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.relativeDateText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CloudOff
import mihon.icons.materialsymbols.rounded.Schedule
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.model.Manga
import tachiyomi.presentation.core.components.material.padding
import kotlin.time.Clock

/**
 * Releases of an entry its source doesn't have yet, shown above its chapters: chapters still to come
 * and ones already out elsewhere, such as on MangaDex.
 */
fun LazyListScope.upcomingChapterItems(manga: Manga) {
    item(key = "upcoming-releases", contentType = "upcoming-releases") {
        EntryReleases(manga.id)
    }
}

@Composable
private fun EntryReleases(mangaId: Long) {
    val viewModel = metroViewModel<EntryReleasesViewModel>()
    val releases by remember(mangaId) { viewModel.missingReleases(mangaId) }
        .collectAsStateWithLifecycle(emptyList())
    var selected by remember { mutableStateOf<Release?>(null) }

    val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
    Column {
        releases.forEach { release ->
            EntryReleaseRow(release, today, onClick = { selected = release })
        }
    }

    selected?.let { release ->
        ReleaseSheet(release = release, onOpenEntry = null, onDismissRequest = { selected = null })
    }
}

@Composable
private fun EntryReleaseRow(release: Release, today: LocalDate, onClick: () -> Unit) {
    val isOut = release.date <= today && !release.isEstimate
    // The relative date reads `In 2 days`, `Today` or a plain date depending on the user's settings.
    val dates = listOf(relativeDateText(release.date), fullDate(release.date)).distinct()
    val status = when {
        release.isEstimate -> listOf("Expected") + dates
        release.date > today -> listOf("Coming") + dates
        else -> listOf("Out") + dates + "not on this source yet"
    }.joinToString(" · ")
    val accent = if (isOut) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = listOfNotNull(numberLabel(release) ?: "Next release", release.title).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alpha(0.6f),
            )
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(
            imageVector = if (isOut) MaterialSymbols.Rounded.CloudOff else MaterialSymbols.Rounded.Schedule,
            contentDescription = null,
            tint = accent,
            modifier = Modifier
                .padding(start = MaterialTheme.padding.medium)
                .size(20.dp),
        )
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class EntryReleasesViewModel(
    private val repository: UpcomingRepository,
    private val getMangaWithChapters: GetMangaWithChapters,
) : ViewModel() {

    /** The entry's known releases that aren't among its chapters, latest first. */
    fun missingReleases(mangaId: Long): Flow<List<Release>> {
        val chapters = flow { emitAll(getMangaWithChapters.subscribe(mangaId)) }.map { (_, chapters) -> chapters }
        return combine(repository.releasesOf(mangaId), chapters) { releases, sourceChapters ->
            releases
                .filterNot { NextChapter.isInSource(it, sourceChapters) }
                .sortedByDescending { it.date }
        }
    }
}
