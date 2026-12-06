package eu.kanade.tachiyomi.ui.library.upcoming

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.interactor.GetLibraryManga
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class UpcomingReleasesViewModel(
    private val repository: UpcomingRepository,
    private val getLibraryManga: GetLibraryManga,
) : ViewModel() {

    private val loaded = MutableStateFlow(State())
    private var refreshJob: Job? = null

    private val libraryIds = getLibraryManga.subscribe()
        .map { library -> library.mapTo(HashSet()) { it.manga.id } }

    /** Releases of entries removed from the library since the last refresh are hidden right away. */
    val state: StateFlow<State> = combine(loaded, libraryIds) { state, ids ->
        state.copy(releases = state.releases.filter { it.mangaId in ids })
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), State())

    init {
        viewModelScope.launch {
            val snapshot = repository.readSnapshot()
            loaded.update {
                it.copy(
                    releases = snapshot?.releases.orEmpty(),
                    updatedAt = snapshot?.updatedAt,
                    isLoading = false,
                )
            }
            val isStale = snapshot == null || Clock.System.now() - snapshot.updatedAt > STALE_AFTER
            if (isStale) refresh()
        }
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            loaded.update { it.copy(isRefreshing = true, failedSources = emptyList()) }
            // With releases already on screen, they stay until the new set is complete rather than
            // shrinking and refilling while sources answer.
            val showPartialResults = loaded.value.releases.isEmpty()
            try {
                val library = getLibraryManga.await().map { it.manga }
                repository.refresh(library)
                    .conflate()
                    .collect { progress ->
                        if (!progress.isFinished && !showPartialResults) return@collect
                        // Going offline shouldn't wipe what was found last time.
                        val keepPrevious = progress.isFinished &&
                            progress.releases.isEmpty() &&
                            progress.failedSources.isNotEmpty()
                        loaded.update {
                            it.copy(
                                releases = if (keepPrevious) it.releases else progress.releases,
                                updatedAt = if (progress.isFinished &&
                                    !keepPrevious
                                ) {
                                    Clock.System.now()
                                } else {
                                    it.updatedAt
                                },
                                failedSources = progress.failedSources,
                            )
                        }
                    }
            } finally {
                loaded.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun select(release: Release?) {
        loaded.update { it.copy(selectedKey = release?.key) }
    }

    @Immutable
    data class State(
        val releases: List<Release> = emptyList(),
        val isLoading: Boolean = true,
        val isRefreshing: Boolean = false,
        val updatedAt: Instant? = null,
        val failedSources: List<String> = emptyList(),
        val selectedKey: String? = null,
    ) {
        val selected: Release? get() = releases.find { it.key == selectedKey }
    }

    private companion object {
        val STALE_AFTER = 6.hours
    }
}
