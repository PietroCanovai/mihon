package eu.kanade.tachiyomi.ui.library.upcoming

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.MangaCover
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.todayIn
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.OpenInNew
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.FastScrollLazyVerticalGrid
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import java.time.format.DateTimeFormatter
import kotlin.math.absoluteValue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import tachiyomi.domain.manga.model.MangaCover as LibraryCover

/** Width from which releases show as a cover grid. */
private val ExpandedLayoutMinWidth = 720.dp

@Composable
fun UpcomingReleasesPage(contentPadding: PaddingValues) {
    val viewModel = metroViewModel<UpcomingReleasesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val navigator = LocalNavigator.current
    val uriHandler = LocalUriHandler.current

    val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
    val sections = remember(state.releases, today) { ReleaseSections.of(state.releases, today) }
    var coverViewer by remember { mutableStateOf<CoverViewerState?>(null) }

    val actions = ReleaseActions(
        onOpenEntry = { navigator.push(MangaRoute(it.mangaId)) },
        onOpenLink = uriHandler::openUri,
        onOpenCovers = { covers, index -> coverViewer = CoverViewerState(covers, index) },
    )

    PullRefresh(
        refreshing = state.isRefreshing,
        enabled = !state.isLoading,
        onRefresh = viewModel::refresh,
        indicatorPadding = PaddingValues(top = MaterialTheme.padding.small),
    ) {
        when {
            state.isLoading || (sections.isEmpty && state.isRefreshing) -> {
                LoadingScreen(Modifier.padding(contentPadding))
            }
            sections.isEmpty -> {
                EmptyScreen(
                    message = if (state.failedSources.isEmpty()) {
                        "No upcoming or recent releases for your library."
                    } else {
                        "Couldn't reach ${state.failedSources.joinToString()}."
                    },
                    modifier = Modifier.padding(contentPadding),
                    actions = listOf(
                        EmptyScreenAction(MR.strings.action_retry, MaterialSymbols.Rounded.Refresh, viewModel::refresh),
                    ),
                )
            }
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                if (maxWidth >= ExpandedLayoutMinWidth) {
                    GridLayout(state, sections, contentPadding, onSelect = viewModel::select)
                } else {
                    ListLayout(state, sections, contentPadding, onSelect = viewModel::select)
                }
            }
        }
    }

    state.selected?.let { release ->
        AdaptiveSheet(onDismissRequest = { viewModel.select(null) }) {
            ReleaseDetails(
                release = release,
                actions = actions,
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = MaterialTheme.padding.medium),
            )
        }
    }

    coverViewer?.let { viewer ->
        CoverViewer(state = viewer, onDismissRequest = { coverViewer = null })
    }
}

private class ReleaseActions(
    val onOpenEntry: (Release) -> Unit,
    val onOpenLink: (String) -> Unit,
    val onOpenCovers: (covers: List<SolicitCover>, index: Int) -> Unit,
)

private data class CoverViewerState(val covers: List<SolicitCover>, val initialIndex: Int)

private data class DaySection(val date: LocalDate, val releases: List<Release>)

private class ReleaseSections(val upcoming: List<DaySection>, val recent: List<DaySection>) {

    val isEmpty: Boolean get() = upcoming.isEmpty() && recent.isEmpty()

    companion object {
        fun of(releases: List<Release>, today: LocalDate): ReleaseSections {
            val days = releases
                .groupBy { it.date }
                .map { (date, sameDay) -> DaySection(date, sameDay) }
            val (upcoming, recent) = days.partition { it.date >= today }
            return ReleaseSections(
                upcoming = upcoming.sortedBy { it.date },
                recent = recent.sortedByDescending { it.date },
            )
        }
    }
}

@Composable
private fun ListLayout(
    state: UpcomingReleasesViewModel.State,
    sections: ReleaseSections,
    contentPadding: PaddingValues,
    onSelect: (Release) -> Unit,
) {
    FastScrollLazyColumn(contentPadding = contentPadding) {
        item(key = "status") { StatusLine(state) }
        listOf("Upcoming" to sections.upcoming, "Recently released" to sections.recent).forEach { (title, days) ->
            if (days.isEmpty()) return@forEach
            item(key = "section-$title") { SectionTitle(title) }
            days.forEach { day ->
                stickyHeader(key = "day-${day.date}") { DayHeader(day) }
                day.releases.forEach { release ->
                    item(key = release.key) {
                        ReleaseRow(release = release, onClick = { onSelect(release) })
                    }
                }
            }
        }
    }
}

@Composable
private fun GridLayout(
    state: UpcomingReleasesViewModel.State,
    sections: ReleaseSections,
    contentPadding: PaddingValues,
    onSelect: (Release) -> Unit,
) {
    val bottomPadding = contentPadding.calculateBottomPadding()
    FastScrollLazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 150.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MaterialTheme.padding.medium,
            end = MaterialTheme.padding.medium,
            bottom = bottomPadding + MaterialTheme.padding.medium,
        ),
        bottomContentPadding = bottomPadding,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        fullWidthItem("status") { StatusLine(state) }
        releaseGrid("Upcoming", sections.upcoming, onSelect)
        releaseGrid("Recently released", sections.recent, onSelect)
    }
}

private fun LazyGridScope.fullWidthItem(key: String, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

private fun LazyGridScope.releaseGrid(
    title: String,
    days: List<DaySection>,
    onSelect: (Release) -> Unit,
) {
    if (days.isEmpty()) return
    fullWidthItem("section-$title") { SectionTitle(title) }
    days.forEach { day ->
        fullWidthItem("day-${day.date}") { DayHeader(day) }
        items(items = day.releases, key = { it.key }) { release ->
            ReleaseCard(release = release, onClick = { onSelect(release) })
        }
    }
}

@Composable
private fun StatusLine(state: UpcomingReleasesViewModel.State) {
    val updatedAt = state.updatedAt
    val text = when {
        state.failedSources.isNotEmpty() -> "Couldn't reach ${state.failedSources.joinToString()}. Pull to try again."
        state.isRefreshing -> "Checking for new releases…"
        updatedAt == null -> return
        Clock.System.now() - updatedAt < 1.minutes -> "Updated just now"
        else -> {
            val ago = DateUtils.getRelativeTimeSpanString(
                updatedAt.toEpochMilliseconds(),
                Clock.System.now().toEpochMilliseconds(),
                DateUtils.MINUTE_IN_MILLIS,
            )
            "Updated $ago"
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (state.failedSources.isNotEmpty()) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
    )
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(
            start = MaterialTheme.padding.medium,
            end = MaterialTheme.padding.medium,
            top = MaterialTheme.padding.medium,
        ),
    )
}

@Composable
private fun DayHeader(day: DaySection) {
    val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
    val isNear = today.daysUntil(day.date).absoluteValue <= 7
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
    ) {
        Text(
            text = fullDate(day.date),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (isNear) {
            Text(
                text = " · ${relativeDateText(day.date)}",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.weight(1f))
        Badge(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Text("${day.releases.size}")
        }
    }
}

@Composable
private fun ReleaseRow(release: Release, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ReleaseCover(release, Modifier.width(56.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = MaterialTheme.padding.medium),
        ) {
            Text(
                text = release.mangaTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(numberLabel(release), release.title).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            release.publisher?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ReleaseCard(release: Release, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = Color.Transparent,
    ) {
        Column(Modifier.padding(6.dp)) {
            ReleaseCover(release, Modifier.fillMaxWidth())
            Text(
                text = release.mangaTitle,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(
                text = numberLabel(release) ?: release.title.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            CardCredit("Writer", release.solicit?.writer)
            CardCredit("Artist", release.solicit?.artist)
        }
    }
}

@Composable
private fun CardCredit(label: String, name: String?) {
    if (name == null) return
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(label) }
            append(" ")
            append(name)
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ReleaseDetails(
    release: Release,
    actions: ReleaseActions,
    modifier: Modifier = Modifier,
) {
    val solicit = release.solicit
    Column(modifier = modifier.padding(horizontal = MaterialTheme.padding.medium)) {
        Row {
            ReleaseCover(
                release = release,
                modifier = Modifier.width(112.dp),
                onClick = solicit?.covers?.takeIf { it.isNotEmpty() }?.let { { actions.onOpenCovers(it, 0) } },
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = MaterialTheme.padding.medium),
            ) {
                Text(
                    text = release.mangaTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                numberLabel(release)?.let {
                    Text(text = it, style = MaterialTheme.typography.titleMedium)
                }
                release.title?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "${fullDate(release.date)} · ${relativeDateText(release.date)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
                )
                release.publisher?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            modifier = Modifier.padding(vertical = MaterialTheme.padding.medium),
        ) {
            FilledTonalButton(onClick = { actions.onOpenEntry(release) }) {
                Icon(MaterialSymbols.Rounded.CollectionsBookmark, contentDescription = null, Modifier.size(18.dp))
                Text("Open entry", Modifier.padding(start = MaterialTheme.padding.small))
            }
            release.link?.let { link ->
                OutlinedButton(onClick = { actions.onOpenLink(link) }) {
                    Icon(MaterialSymbols.AutoMirroredRounded.OpenInNew, contentDescription = null, Modifier.size(18.dp))
                    Text(
                        text = if (release.kind == ReleaseKind.CHAPTER) "Read" else "Buy",
                        modifier = Modifier.padding(start = MaterialTheme.padding.small),
                    )
                }
            }
        }

        val coverCredits = release.coverCredits
        Credit("Writer", solicit?.writer)
        Credit("Artist", solicit?.artist)
        Credit("Main cover", coverCredits.firstOrNull { it.isMain }?.artist)
        Credit("Variants", coverCredits.filterNot { it.isMain }.joinToString { it.description }.ifEmpty { null })
        if (solicit != null) {
            solicit.details?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MaterialTheme.padding.small),
                )
            }
        }

        val synopsis = solicit?.synopsis ?: release.description
        synopsis?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (solicit?.synopsis != null) Int.MAX_VALUE else 8,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = MaterialTheme.padding.medium),
            )
        }

        val covers = solicit?.covers.orEmpty()
        if (covers.size > 1) {
            Text(
                text = "Covers",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = MaterialTheme.padding.medium, bottom = MaterialTheme.padding.small),
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                itemsIndexed(covers) { index, cover ->
                    Column(Modifier.width(104.dp)) {
                        AsyncImage(
                            model = cover.url,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .height(160.dp)
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { actions.onOpenCovers(covers, index) },
                        )
                        Text(
                            text = coverKind(cover),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (cover.isMain) MaterialTheme.colorScheme.primary else Color.Unspecified,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        cover.artist?.let {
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
            }
        }

        solicit?.articleUrl?.let { url ->
            TextButton(
                onClick = { actions.onOpenLink(url) },
                modifier = Modifier.padding(top = MaterialTheme.padding.small),
            ) {
                Text("Solicitation on Bleeding Cool")
            }
        }
    }
}

@Composable
private fun Credit(label: String, value: String?) {
    if (value == null) return
    Row(Modifier.padding(vertical = 2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(88.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ReleaseCover(
    release: Release,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val data = remember(release.coverUrl, release.mangaId) {
        release.coverUrl ?: LibraryCover(
            mangaId = release.mangaId,
            sourceId = release.sourceId,
            isMangaFavorite = true,
            url = release.thumbnailUrl,
            lastModified = release.coverLastModified?.let { Instant.fromEpochMilliseconds(it) },
        )
    }
    MangaCover.Book(
        data = data,
        modifier = modifier,
        contentDescription = release.mangaTitle,
        shape = MaterialTheme.shapes.small,
        onClick = onClick,
    )
}

@Composable
private fun CoverViewer(state: CoverViewerState, onDismissRequest: () -> Unit) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val pagerState = rememberPagerState(initialPage = state.initialIndex) { state.covers.size }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f)),
        ) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                AsyncImage(
                    model = state.covers[page].url,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(MaterialTheme.padding.large),
                )
            }
            IconButton(
                onClick = onDismissRequest,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(MaterialTheme.padding.medium),
            ) {
                Icon(MaterialSymbols.Rounded.Close, contentDescription = null, tint = Color.White)
            }
            val cover = state.covers[pagerState.currentPage]
            val position = "${pagerState.currentPage + 1} / ${state.covers.size}".takeIf { state.covers.size > 1 }
            val caption = listOfNotNull(coverKind(cover), cover.artist, position).joinToString(" · ")
            Text(
                text = caption,
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(MaterialTheme.padding.large)
                    .border(1.dp, Color.White.copy(alpha = 0.4f), MaterialTheme.shapes.small)
                    .padding(horizontal = MaterialTheme.padding.small, vertical = 4.dp),
            )
        }
    }
}

private fun coverKind(cover: SolicitCover): String = if (cover.isMain) "Main cover" else "Variant"

private val CoverCredit.description: String get() = if (note != null) "$artist ($note)" else artist

private fun numberLabel(release: Release): String? {
    val number = release.number ?: return null
    return when (release.kind) {
        ReleaseKind.COMIC -> "#$number"
        ReleaseKind.CHAPTER -> if ('–' in number) "Chapters $number" else "Chapter $number"
    }
}

@Composable
private fun fullDate(date: LocalDate): String {
    val locale = LocalLocale.current.platformLocale
    val formatter = remember(locale) { DateTimeFormatter.ofPattern("EEEE, MMMM d", locale) }
    return formatter.format(date.toJavaLocalDate())
}
