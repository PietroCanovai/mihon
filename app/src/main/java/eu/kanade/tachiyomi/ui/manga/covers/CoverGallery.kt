package eu.kanade.tachiyomi.ui.manga.covers

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.ui.library.upcoming.MangaDexSource
import eu.kanade.tachiyomi.util.editCover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Image
import okhttp3.Headers
import okhttp3.Headers.Companion.headersOf
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.isLocal

/** Variants per issue from which each issue gets its own row rather than sharing one. */
private const val VARIANTS_PER_ROW = 3

/**
 * Every known cover of [manga]: one main cover per volume or issue, then their variants, each with its
 * artist. Tapping one shows it full screen, where it can be made the entry's cover.
 *
 * @param onOpenCurrentCover shows the entry's current cover with Mihon's own share, save and edit actions
 */
@Composable
fun CoverGallery(
    manga: Manga,
    onOpenCurrentCover: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val viewModel = metroViewModel<CoverGalleryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var viewer by remember { mutableStateOf<ViewerState?>(null) }

    LaunchedEffect(manga.id) { viewModel.load(manga.id) }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Scaffold(
            topBar = {
                AppBar(
                    title = "Covers",
                    subtitle = manga.title,
                    navigateUp = onDismissRequest,
                    navigationIcon = MaterialSymbols.Rounded.Close,
                )
            },
            snackbarHost = { SnackbarHost(viewModel.snackbarHostState) },
        ) { contentPadding ->
            CoverGrid(
                manga = manga,
                state = state,
                contentPadding = contentPadding,
                onOpenCurrentCover = onOpenCurrentCover,
                onOpenCover = { covers, index -> viewer = ViewerState(covers, index) },
            )
        }
    }

    viewer?.let { current ->
        CoverViewer(
            images = current.covers.map { (label, cover) ->
                ViewerImage(cover.url, caption(label, cover), cover.userAgent)
            },
            initialIndex = current.initialIndex,
            onDismissRequest = { viewer = null },
            action = { index ->
                FilledTonalButton(
                    onClick = {
                        viewModel.setCover(context, manga, current.covers[index].second)
                        viewer = null
                    },
                ) {
                    Icon(MaterialSymbols.Rounded.Image, contentDescription = null, Modifier.size(18.dp))
                    Text("Set as cover", Modifier.padding(start = MaterialTheme.padding.small))
                }
            },
        )
    }
}

/** Covers paired with the label of their volume or issue. */
private data class ViewerState(val covers: List<Pair<String, GalleryCover>>, val initialIndex: Int)

@Composable
private fun CoverGrid(
    manga: Manga,
    state: CoverGalleryViewModel.State,
    contentPadding: PaddingValues,
    onOpenCurrentCover: () -> Unit,
    onOpenCover: (covers: List<Pair<String, GalleryCover>>, index: Int) -> Unit,
) {
    val mainCovers = state.groups.mapNotNull { group -> group.main?.let { group.label to it } }
    val variantGroups = state.groups.filter { it.variants.isNotEmpty() }
    val variantCount = variantGroups.sumOf { it.variants.size }
    val rowPerGroup = variantGroups.size > 1 && variantCount >= variantGroups.size * VARIANTS_PER_ROW

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 96.dp),
        contentPadding = PaddingValues(
            start = MaterialTheme.padding.medium,
            end = MaterialTheme.padding.medium,
            top = contentPadding.calculateTopPadding() + MaterialTheme.padding.small,
            bottom = contentPadding.calculateBottomPadding() + MaterialTheme.padding.large,
        ),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        modifier = Modifier.fillMaxSize(),
    ) {
        fullWidthItem("current") { CurrentCover(manga, onOpenCurrentCover) }

        if (mainCovers.isNotEmpty()) {
            fullWidthItem("main-title") { SectionTitle("Main covers", mainCovers.size) }
            itemsIndexed(mainCovers, key = { _, (_, cover) -> "main-${cover.url}" }) { index, (label, cover) ->
                CoverThumbnail(
                    label = label,
                    cover = cover,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onOpenCover(mainCovers, index) },
                )
            }
        }

        if (variantGroups.isNotEmpty()) {
            fullWidthItem("variants-title") { SectionTitle("Variant covers", variantCount) }
            if (rowPerGroup) {
                variantGroups.forEach { group ->
                    val covers = group.variants.map { group.label to it }
                    fullWidthItem("variants-${group.label}") {
                        Column {
                            Text(
                                text = group.label,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(vertical = MaterialTheme.padding.extraSmall),
                            )
                            CoverRow(covers, onOpenCover)
                        }
                    }
                }
            } else {
                val covers = variantGroups.flatMap { group -> group.variants.map { group.label to it } }
                fullWidthItem("variants") { CoverRow(covers, onOpenCover) }
            }
        }

        fullWidthItem("status") { StatusFooter(state, hasCovers = state.groups.isNotEmpty()) }
    }
}

private fun LazyGridScope.fullWidthItem(key: String, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
private fun CurrentCover(manga: Manga, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(bottom = MaterialTheme.padding.small),
    ) {
        MangaCover.Book(
            data = ImageRequest.Builder(LocalContext.current)
                .data(manga)
                .crossfade(true)
                .build(),
            modifier = Modifier.width(72.dp),
            shape = MaterialTheme.shapes.small,
            onClick = onClick,
        )
        Column(Modifier.padding(start = MaterialTheme.padding.medium)) {
            Text("Current cover", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "Tap it to share, save or pick your own image. Tap any cover below to see it " +
                    "full screen and make it the cover.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String, count: Int) {
    Text(
        text = "$title ($count)",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = MaterialTheme.padding.medium),
    )
}

@Composable
private fun CoverRow(
    covers: List<Pair<String, GalleryCover>>,
    onOpenCover: (covers: List<Pair<String, GalleryCover>>, index: Int) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
        // Unkeyed, so the row stays at its start while issues found later are put before others.
        itemsIndexed(covers) { index, (label, cover) ->
            CoverThumbnail(
                label = label,
                cover = cover,
                modifier = Modifier.width(96.dp),
                onClick = { onOpenCover(covers, index) },
            )
        }
    }
}

@Composable
private fun CoverThumbnail(
    label: String,
    cover: GalleryCover,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(modifier) {
        MangaCover.Book(
            data = coverRequest(LocalContext.current, cover.thumbnailUrl, cover.userAgent),
            modifier = Modifier.fillMaxWidth(),
            contentDescription = label,
            shape = MaterialTheme.shapes.small,
            onClick = onClick,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        listOfNotNull(cover.artist, cover.note).forEach {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusFooter(state: CoverGalleryViewModel.State, hasCovers: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MaterialTheme.padding.large),
    ) {
        if (state.isLoading) {
            CircularProgressIndicator(Modifier.size(32.dp))
            Text(
                text = when (state.origin) {
                    CoverGalleryViewModel.Origin.Solicitations -> "Looking through solicitations for each issue…"
                    else -> "Looking for covers…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = MaterialTheme.padding.small),
            )
            return@Column
        }
        val text = when {
            state.failed -> "Couldn't load covers. Check your connection and open this again."
            !hasCovers && state.origin == CoverGalleryViewModel.Origin.MangaDex ->
                "No covers found: this entry couldn't be matched on MangaDex."
            !hasCovers -> "No covers found in Bleeding Cool's solicitations for this series."
            state.origin == CoverGalleryViewModel.Origin.MangaDex ->
                "Covers from MangaDex. MangaDex doesn't credit covers one by one, so the series' artists are shown."
            else -> "Covers and credits from Bleeding Cool's solicitations."
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun caption(label: String, cover: GalleryCover): String {
    val kind = if (cover.isMain) "Main cover" else "Variant"
    return listOfNotNull(label, kind, cover.artist, cover.note).joinToString(" · ")
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CoverGalleryViewModel(
    private val getMangaWithChapters: GetMangaWithChapters,
    private val mangaDex: MangaDexSource,
    private val comicCovers: ComicCovers,
    private val networkHelper: NetworkHelper,
    private val coverManager: LocalCoverManager,
    private val updateManga: UpdateManga,
    private val coverCache: CoverCache,
) : ViewModel() {

    enum class Origin { MangaDex, Solicitations }

    @Immutable
    data class State(
        val groups: List<CoverGroup> = emptyList(),
        val origin: Origin? = null,
        val isLoading: Boolean = true,
        val failed: Boolean = false,
    )

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()
    val snackbarHostState = SnackbarHostState()
    private var loadedMangaId: Long? = null

    /** Looks the covers up once per entry; reopening the gallery shows what was found. */
    fun load(mangaId: Long) {
        if (loadedMangaId == mangaId) return
        loadedMangaId = mangaId
        viewModelScope.launch {
            val (manga, chapters) = getMangaWithChapters.subscribe(mangaId).first()
            val isComic = mangaDex.looksLikeWesternComic(manga)
            mutableState.update { it.copy(origin = if (isComic) Origin.Solicitations else Origin.MangaDex) }
            try {
                if (isComic) {
                    comicCovers.solicitsOf(manga, chapters).collect { found ->
                        mutableState.update { it.copy(groups = CoverGroups.fromSolicits(manga.title, found)) }
                    }
                } else {
                    val groups = mangaDex.coversOf(manga)?.let(CoverGroups::fromMangaDex).orEmpty()
                    mutableState.update { it.copy(groups = groups) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Couldn't load the covers of '${manga.title}'" }
                mutableState.update { it.copy(failed = true) }
            } finally {
                mutableState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun setCover(context: Context, manga: Manga, cover: GalleryCover) {
        viewModelScope.launch {
            if (!manga.favorite && !manga.isLocal()) {
                showMessage(context.stringResource(MR.strings.notification_first_add_to_library))
                return@launch
            }
            val message = try {
                withContext(Dispatchers.IO) {
                    val headers = cover.userAgent?.let { headersOf("User-Agent", it) } ?: Headers.headersOf()
                    networkHelper.client.newCall(GET(cover.url, headers)).awaitSuccess().use { response ->
                        manga.editCover(coverManager, response.body.byteStream(), updateManga, coverCache)
                    }
                }
                context.stringResource(MR.strings.cover_updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Couldn't set ${cover.url} as the cover" }
                context.stringResource(MR.strings.notification_cover_update_failed)
            }
            showMessage(message)
        }
    }

    private suspend fun showMessage(message: String) {
        snackbarHostState.showSnackbar(message, withDismissAction = true)
    }
}
