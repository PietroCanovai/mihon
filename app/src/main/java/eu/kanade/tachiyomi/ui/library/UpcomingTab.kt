package eu.kanade.tachiyomi.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private sealed interface UpcomingState {
    data object Loading : UpcomingState
    data object Empty : UpcomingState
    data class Error(val message: String) : UpcomingState
    data class Success(val days: List<UpcomingDay>) : UpcomingState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpcomingTab() {
    val context = LocalContext.current
    val navigator = LocalNavigator.currentOrThrow
    val repo = remember { ComicListRepository(context) }
    val solicitRepo = remember { SolicitRepository(context) }
    val mangaDexRepo = remember { MangaDexRepository(context) }
    val viewModel = metroViewModel<LibraryUpcomingViewModel>()
    val scope = rememberCoroutineScope()

    var state by remember { mutableStateOf<UpcomingState>(UpcomingState.Loading) }
    var isRefreshing by remember { mutableStateOf(false) }
    var selectedIssue by remember { mutableStateOf<UpcomingIssue?>(null) }

    suspend fun load() {
        state = UpcomingState.Loading
        solicitRepo.clearCache()
        try {
            val libraryManga = viewModel.awaitLibraryManga().map { it.manga }
            if (libraryManga.isEmpty()) {
                state = UpcomingState.Empty
                return
            }

            // Run comics first
            val comicDays = repo.getUpcomingForLibrary(libraryManga, solicitRepo)
            val matchedComicIds = comicDays.flatMap { it.issues }.map { it.mangaId }.toSet()

            // Only pass to MangaDex manga that:
            // 1. Had no comic match
            // 2. Don't look like Western comics (no "#123" in title, not all-caps)
            val unmatchedManga = libraryManga.filter { manga ->
                manga.id !in matchedComicIds &&
                    manga.source != 0L &&
                    !manga.title.contains(Regex("""#\d+""")) &&
                    manga.title != manga.title.uppercase()
            }

            val mangaDays = if (unmatchedManga.isNotEmpty()) {
                mangaDexRepo.getUpcomingForLibrary(unmatchedManga)
            } else {
                emptyList()
            }

            // Merge all issues, group by date, sort
            val allDays = (comicDays + mangaDays)
                .flatMap { it.issues }
                .groupBy { it.storeDate }
                .map { (date, issues) ->
                    val first = issues.first()
                    UpcomingDay(
                        date = date,
                        displayDate = first.displayDate,
                        datePrecision = DatePrecision.EXACT,
                        issues = issues.sortedBy { it.mangaTitle },
                    )
                }
                .sortedBy { it.date }

            state = if (allDays.isEmpty()) UpcomingState.Empty else UpcomingState.Success(allDays)
        } catch (e: Exception) {
            state = UpcomingState.Error(e.message ?: "Unknown error")
        }
    }

    LaunchedEffect(Unit) { load() }

    selectedIssue?.let { issue ->
        IssueDetailSheet(
            issue = issue,
            solicitRepo = solicitRepo,
            onDismiss = { selectedIssue = null },
            onGoToManga = {
                selectedIssue = null
                navigator.push(MangaScreen(issue.mangaId))
            },
        )
    }

    when (val s = state) {
        is UpcomingState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        is UpcomingState.Empty -> PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                scope.launch {
                    isRefreshing = true
                    load()
                    isRefreshing = false
                }
            },
        ) {
            CenteredMessage("No upcoming releases found for your library.\nPull to refresh.")
        }
        is UpcomingState.Error -> PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                scope.launch {
                    isRefreshing = true
                    load()
                    isRefreshing = false
                }
            },
        ) {
            CenteredMessage("Error: ${s.message}\nPull to refresh.")
        }
        is UpcomingState.Success -> PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                scope.launch {
                    isRefreshing = true
                    load()
                    isRefreshing = false
                }
            },
        ) {
            UpcomingList(
                days = s.days,
                onIssueClick = { selectedIssue = it },
            )
        }
    }
}

@Composable
private fun UpcomingList(
    days: List<UpcomingDay>,
    onIssueClick: (UpcomingIssue) -> Unit,
) {
    val today = LocalDate.now()
    val futureDays = days.filter { !it.date.isBefore(today) }.sortedBy { it.date }
    val recentDays = days.filter { it.date.isBefore(today) }.sortedByDescending { it.date }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        if (futureDays.isNotEmpty()) {
            item(key = "upcoming-header") {
                Column {
                    Text(
                        text = "Upcoming Releases",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }

        futureDays.forEach { day ->
            item(key = "future-${day.date}") { DateHeader(day = day) }
            items(
                items = day.issues,
                key = { "future-${it.mangaId}-${it.storeDate}-${it.issueNumber}" },
            ) { issue ->
                IssueRow(issue = issue, onClick = { onIssueClick(issue) })
            }
        }

        if (recentDays.isNotEmpty()) {
            item(key = "recent-header") {
                Column {
                    Text(
                        text = "Recent Releases",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 4.dp),
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
            recentDays.forEach { day ->
                item(key = "recent-${day.date}") { DateHeader(day = day) }
                items(
                    items = day.issues,
                    key = { "recent-${it.mangaId}-${it.storeDate}-${it.issueNumber}" },
                ) { issue ->
                    IssueRow(issue = issue, onClick = { onIssueClick(issue) })
                }
            }
        }
    }
}

@Composable
private fun DateHeader(day: UpcomingDay) {
    val today = LocalDate.now()
    val label = when {
        day.date == today -> "Today"
        day.date == today.plusDays(1) -> "Tomorrow"
        else -> {
            val d = day.date.dayOfMonth
            val suffix = when {
                d in 11..13 -> "th"
                d % 10 == 1 -> "st"
                d % 10 == 2 -> "nd"
                d % 10 == 3 -> "rd"
                else -> "th"
            }
            val formatter = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.getDefault())
            "${day.date.format(formatter)}$suffix"
        }
    }
    Text(
        text = label,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun IssueRow(issue: UpcomingIssue, onClick: () -> Unit) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(issue.coverUrl ?: issue.thumbnailUrl)
                .crossfade(true)
                .build(),
            contentDescription = issue.mangaTitle,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(width = 80.dp, height = 110.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = issue.mangaTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!issue.issueNumber.isNullOrBlank()) {
                Text(
                    text = "Chapter ${issue.issueNumber}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!issue.issueTitle.isNullOrBlank()) {
                Text(
                    text = issue.issueTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = issue.displayDate,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IssueDetailSheet(
    issue: UpcomingIssue,
    solicitRepo: SolicitRepository,
    onDismiss: () -> Unit,
    onGoToManga: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var solicitInfo by remember(issue) { mutableStateOf<SolicitInfo?>(null) }
    var solicitLoading by remember(issue) { mutableStateOf(true) }
    var fullScreenCover by remember(issue) { mutableStateOf<CoverImage?>(null) }

    LaunchedEffect(issue) {
        solicitLoading = true
        solicitInfo = solicitRepo.getSolicitInfoOnDemand(
            seriesName = issue.mangaTitle,
            issueNumber = issue.issueNumber,
            releaseDate = issue.storeDate,
            publisher = issue.publisher,
        )
        solicitLoading = false
    }

    // Full screen cover pager
    fullScreenCover?.let { initialCover ->
        val allCovers = solicitInfo?.covers?.takeIf { it.isNotEmpty() }
            ?: listOf(initialCover)
        val initialIndex = allCovers.indexOf(initialCover).coerceAtLeast(0)
        val pagerState = rememberPagerState(
            initialPage = initialIndex,
            pageCount = { allCovers.size },
        )
        ModalBottomSheet(
            onDismissRequest = { fullScreenCover = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxWidth(),
                ) { page ->
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(allCovers[page].url)
                            .crossfade(true)
                            .build(),
                        contentDescription = allCovers[page].artist,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                    )
                }
                Text(
                    text = allCovers.getOrNull(pagerState.currentPage)?.artist
                        ?.let { "Cover by $it" } ?: "Cover by TBA",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Text(
                    text = if (allCovers.size > 1) "${pagerState.currentPage + 1} / ${allCovers.size}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp),
        ) {
            val covers = solicitInfo?.covers
            if (!covers.isNullOrEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                ) {
                    items(covers) { cover ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(cover.url)
                                    .crossfade(true)
                                    .build(),
                                contentDescription = cover.artist,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .height(185.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { fullScreenCover = cover },
                            )
                            cover.artist?.let { artist ->
                                Text(
                                    text = artist,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            } else {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(issue.coverUrl ?: issue.thumbnailUrl)
                        .crossfade(true)
                        .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }

            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    text = issue.mangaTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                if (!issue.issueNumber.isNullOrBlank()) {
                    Text(
                        text = "Chapter ${issue.issueNumber}" +
                            if (!issue.issueTitle.isNullOrBlank()) " — ${issue.issueTitle}" else "",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = issue.displayDate,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            if (solicitLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            } else {
                solicitInfo?.let { info ->
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        info.writer?.let { writer ->
                            Row(modifier = Modifier.padding(vertical = 2.dp)) {
                                Text(
                                    text = "Writer  ",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = writer,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        info.artist?.let { a ->
                            Row(modifier = Modifier.padding(vertical = 2.dp)) {
                                Text(
                                    text = "Artist  ",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = a,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    info.synopsis?.let { synopsis ->
                        Text(
                            text = synopsis,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            TextButton(
                onClick = onGoToManga,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text("Open in Library")
            }
        }
    }
}

@Composable
private fun CenteredMessage(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(32.dp),
        )
    }
}
