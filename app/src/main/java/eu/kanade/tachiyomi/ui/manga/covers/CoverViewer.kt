package eu.kanade.tachiyomi.ui.manga.covers

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Close
import tachiyomi.presentation.core.components.material.padding

@Immutable
data class ViewerImage(val url: String, val caption: String, val userAgent: String? = null)

/** Loads [url] sending [userAgent], when given, instead of the app's browser user agent. */
fun coverRequest(context: Context, url: String, userAgent: String?): ImageRequest {
    return ImageRequest.Builder(context)
        .data(url)
        .apply { userAgent?.let { httpHeaders(NetworkHeaders.Builder().set("User-Agent", it).build()) } }
        .build()
}

/**
 * Shows [images] full screen, one per page.
 *
 * @param action shown above the caption of the image on screen, given its index
 */
@Composable
fun CoverViewer(
    images: List<ViewerImage>,
    initialIndex: Int,
    onDismissRequest: () -> Unit,
    action: (@Composable (index: Int) -> Unit)? = null,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val pagerState = rememberPagerState(initialPage = initialIndex) { images.size }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f)),
        ) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                AsyncImage(
                    model = coverRequest(LocalContext.current, images[page].url, images[page].userAgent),
                    contentDescription = images[page].caption,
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
                    .statusBarsPadding()
                    .padding(MaterialTheme.padding.medium),
            ) {
                Icon(MaterialSymbols.Rounded.Close, contentDescription = null, tint = Color.White)
            }
            val index = pagerState.currentPage
            val position = "${index + 1} / ${images.size}".takeIf { images.size > 1 }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(MaterialTheme.padding.large),
            ) {
                action?.invoke(index)
                Text(
                    text = listOfNotNull(images[index].caption, position).joinToString(" · "),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.6f), MaterialTheme.shapes.small)
                        .border(1.dp, Color.White.copy(alpha = 0.4f), MaterialTheme.shapes.small)
                        .padding(horizontal = MaterialTheme.padding.small, vertical = 4.dp),
                )
            }
        }
    }
}
