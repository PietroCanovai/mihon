package eu.kanade.tachiyomi.ui.library.upcoming

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import eu.kanade.tachiyomi.ui.library.UpcomingTab
import kotlinx.coroutines.launch
import mihon.presentation.core.util.isTabletUi
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.TabText
import tachiyomi.presentation.core.i18n.stringResource

private const val LIBRARY_PAGE = 0
private const val UPCOMING_PAGE = 1
private const val PAGE_COUNT = 2

/**
 * Puts the fork's Upcoming page next to upstream's library behind a tab row.
 *
 * Only the top and horizontal insets of [scaffoldPadding] are consumed here; each page gets the
 * bottom inset so its content can scroll behind the bottom bar.
 */
@Composable
fun LibraryUpcomingPager(
    scaffoldPadding: PaddingValues,
    userScrollEnabled: Boolean,
    libraryPage: @Composable (contentPadding: PaddingValues) -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    val pagerState = rememberPagerState { PAGE_COUNT }
    val pagePadding = PaddingValues(bottom = scaffoldPadding.calculateBottomPadding())

    Column(
        modifier = Modifier.padding(
            top = scaffoldPadding.calculateTopPadding(),
            start = scaffoldPadding.calculateStartPadding(layoutDirection),
            end = scaffoldPadding.calculateEndPadding(layoutDirection),
        ),
    ) {
        PageTabs(pagerState = pagerState, modifier = Modifier.zIndex(1f))

        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.Top,
            userScrollEnabled = userScrollEnabled,
        ) { page ->
            when (page) {
                LIBRARY_PAGE -> libraryPage(pagePadding)
                UPCOMING_PAGE -> UpcomingTab()
            }
        }
    }
}

@Composable
private fun PageTabs(
    pagerState: PagerState,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val titles = listOf(
        stringResource(MR.strings.label_library),
        stringResource(MR.strings.label_upcoming),
    )
    val tabs = @Composable {
        titles.forEachIndexed { index, title ->
            Tab(
                selected = pagerState.currentPage == index,
                onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                text = { TabText(text = title) },
                unselectedContentColor = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    // Two fixed tabs stretched across a tablet's width are hard to hit and read; keep them packed
    // at the start like the library's category tabs.
    if (isTabletUi()) {
        PrimaryScrollableTabRow(
            selectedTabIndex = pagerState.currentPage,
            modifier = modifier,
            edgePadding = 0.dp,
            minTabWidth = 160.dp,
            tabs = tabs,
        )
    } else {
        PrimaryTabRow(
            selectedTabIndex = pagerState.currentPage,
            modifier = modifier,
            tabs = tabs,
        )
    }
}
