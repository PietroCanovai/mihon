package eu.kanade.tachiyomi.ui.library

import androidx.lifecycle.ViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga

/**
 * Dependency holder for the fork's [UpcomingTab], which pulls release dates from external
 * solicitation feeds (ComicList, PreviewsWorld, MangaDex) and matches them against the library.
 *
 * Exists only so the tab can reach [GetLibraryManga] through Metro; the tab keeps its own
 * composition-local state.
 */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class LibraryUpcomingViewModel(
    private val getLibraryManga: GetLibraryManga,
) : ViewModel() {

    suspend fun awaitLibraryManga(): List<LibraryManga> = getLibraryManga.await()
}
