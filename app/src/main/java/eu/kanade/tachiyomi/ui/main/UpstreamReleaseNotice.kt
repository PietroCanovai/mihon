package eu.kanade.tachiyomi.ui.main

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.tachiyomi.BuildConfig
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Fork: says when official Mihon has a release this fork hasn't been updated to yet. */
@Composable
fun UpstreamReleaseNotice() {
    val context = LocalContext.current
    val checker = remember { context.appGraph.updateChecker.upstream }
    val release by checker.pending.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current

    val pendingRelease = release ?: return
    val version = pendingRelease.version.removePrefix("v")
    AlertDialog(
        onDismissRequest = checker::dismiss,
        title = { Text("Mihon $version is out") },
        text = {
            Text(
                "My Mihon is based on Mihon ${BuildConfig.VERSION_NAME}. " +
                    "The new version's changes come to My Mihon once it's updated to match.",
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    uriHandler.openUri(pendingRelease.releaseLink)
                    checker.dismiss()
                },
            ) {
                Text(stringResource(MR.strings.whats_new))
            }
        },
        dismissButton = {
            TextButton(onClick = checker::dismiss) {
                Text(stringResource(MR.strings.action_ok))
            }
        },
    )
}
