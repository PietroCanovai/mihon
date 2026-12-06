package eu.kanade.tachiyomi.data.updater

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release

/** Fork: tells whether official Mihon has released past the version this build is based on. */
@Inject
@SingleIn(AppScope::class)
class UpstreamReleaseChecker(
    context: Context,
    private val getApplicationRelease: GetApplicationRelease,
) {

    private val preferences = context.getSharedPreferences("upstream_release", Context.MODE_PRIVATE)

    /** The newer official release to tell the user about, until they dismiss it. */
    val pending: StateFlow<Release?>
        field = MutableStateFlow<Release?>(null)

    /** A dismissed release is shown again only when the user checks by hand. */
    suspend fun check(forceCheck: Boolean) {
        val result = try {
            getApplicationRelease.await(
                GetApplicationRelease.Arguments(
                    isFoss = false,
                    isNightly = false,
                    commitCount = 0,
                    versionName = BuildConfig.VERSION_NAME,
                    repository = UPSTREAM_REPO,
                    forceCheck = forceCheck,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The fork's own check already succeeded, so this mustn't turn it into an error.
            logcat(LogPriority.WARN, e) { "Couldn't check $UPSTREAM_REPO for releases" }
            return
        }
        if (result !is GetApplicationRelease.Result.NewUpdate) return

        val release = result.release
        if (!forceCheck && release.version == preferences.getString(KEY_DISMISSED, null)) return
        pending.value = release
    }

    fun dismiss() {
        val release = pending.value ?: return
        preferences.edit { putString(KEY_DISMISSED, release.version) }
        pending.value = null
    }

    private companion object {
        const val UPSTREAM_REPO = "mihonapp/mihon"
        const val KEY_DISMISSED = "dismissed_version"
    }
}
