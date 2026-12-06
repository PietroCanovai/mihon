package eu.kanade.tachiyomi.data.updater

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.system.isFossBuildType
import eu.kanade.tachiyomi.util.system.isNightlyBuildType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.release.interactor.GetApplicationRelease

@Inject
class AppUpdateChecker(
    private val getApplicationRelease: GetApplicationRelease,
    val upstream: UpstreamReleaseChecker,
) {

    suspend fun checkForUpdate(forceCheck: Boolean = false): GetApplicationRelease.Result {
        // Disable app update checks for older Android versions that we're going to drop support for
        // if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        //     return GetApplicationRelease.Result.OsTooOld
        // }

        return withContext(Dispatchers.IO) {
            val result = getApplicationRelease.await(
                GetApplicationRelease.Arguments(
                    isFossBuildType,
                    isNightlyBuildType,
                    BuildConfig.COMMIT_COUNT.toInt(),
                    BuildConfig.FORK_VERSION,
                    GITHUB_REPO,
                    forceCheck,
                ),
            )
            // Fork: with no update of its own to offer, say whether official Mihon has a newer release.
            if (result is GetApplicationRelease.Result.NoNewUpdate) upstream.check(forceCheck)

            result
        }
    }
}

// Fork: updates come from the fork's own releases, tagged with its version (v0.7, ...).
const val GITHUB_REPO = "PietroCanovai/mihon"

val RELEASE_TAG = "v${BuildConfig.FORK_VERSION}"

val RELEASE_URL = "https://github.com/$GITHUB_REPO/releases/tag/$RELEASE_TAG"
