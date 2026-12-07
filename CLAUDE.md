@AGENTS.md

# CLAUDE.md

## What this repo is

A personal fork of [Mihon](https://github.com/mihonapp/mihon) (Android manga reader,
Kotlin + Jetpack Compose). It tracks upstream and adds one feature: an **Upcoming**
tab on the Library screen that scrapes comic/manga solicitation feeds and matches
releases against the user's library.

Upstream is `git remote upstream` → `mihonapp/mihon`; `origin` is the fork.

## Build

The system `java` on PATH is JDK 8 and will not build this project. Use the JDK
bundled with Android Studio:

```bash
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"   # Bash tool
./gradlew :app:compileDebugKotlin      # fastest signal on a code change
./gradlew :app:assembleDebug           # APKs land in app/build/outputs/apk/debug/
./gradlew spotlessApply                # required before committing; CI runs spotlessCheck
./gradlew testDebugUnitTest
```

There are **no product flavors** — only build types (`debug`, `release`, `foss`,
`nightly`, `benchmark`). Task names like `compileStandardDebugKotlin` are from older
versions and no longer exist.

`assembleDebug` produces per-ABI splits plus `app-universal-debug.apk`.

**The APK for the user's devices comes from `build-apk.cmd`** (double-click; the work is
in `build-apk.ps1`). It runs `:app:assembleRelease` and copies the universal APK to
`MyMihon.apk` in the repo root (gitignored), after checking it's signed with this
machine's `~/.android/debug.keystore` (certificate SHA-256 `48849a4c…`). Since v0.6 that
is the release key: the installed apps have it, so builds from any other machine or key
fail with "package conflicts with an existing package". (v0.3 and older were signed with
the user's own key, certificate `a1095508…`; devices moved off it by backup, reinstall,
restore.) Never hand over a debug APK: `app.my.mihon.dev` installs as a separate empty
app.

## Fork-specific code

Most of what the fork adds lives in `app/src/main/java/eu/kanade/tachiyomi/ui/library/upcoming/`:

| File | Role |
| --- | --- |
| `LibraryUpcomingPager.kt` | Tab row + pager that puts the Upcoming page beside upstream's library |
| `UpcomingReleasesPage.kt` | The UI: day-grouped list on phones, cover grid with writer and artist from 720dp wide; details open in `ReleaseSheet` on tap |
| `EntryReleases.kt` | Rows above an entry's chapters for its releases the source doesn't have yet (coming, expected, or out elsewhere), opening `ReleaseSheet` |
| `UpcomingReleasesViewModel.kt` | Shows the on-disk snapshot at once, refreshes when it's older than 6h or on pull, hides entries no longer in the library |
| `UpcomingRepository.kt` | Runs the sources (comics first, then solicits and MangaDex in parallel, then estimates), streams partial results, writes `files/upcoming_releases.json`; `releasesOf(mangaId)` feeds the entry page |
| `NextChapter.kt` | Estimates the next chapter of entries with nothing announced from upstream's release schedule (`fetchInterval`, `nextUpdate`), rolled forward past days updates skipped; marked `isEstimate` |
| `ShippingList.kt` | Chuck's Comic List RSS (ncrl.blogspot.com): HTML posts (`<h4>` publisher + `<br>` lines) and CSV posts, main covers only |
| `Solicits.kt` | Bleeding Cool "full solicits" articles via the WordPress REST API: credits, synopsis, details and covers per issue, each cover credit and image marked main or variant |
| `MangaDexSource.kt` | Recent/scheduled English chapters and every cover of an entry; IDs from the MangaDex extension's URLs or a title search cached in SharedPreferences |
| `Titles.kt` | Title normalization and similarity shared by all matching |
| `UpcomingModels.kt` | `Release`, `ReleaseKind`, `SolicitInfo`, `CoverCredit`, `SolicitCover` (all `@Serializable` for the snapshot; changing them discards the old snapshot once) |

Parsers are pure objects (`ShippingListParser`, `SolicitParser`) with unit tests in
`app/src/test/java/eu/kanade/tachiyomi/ui/library/upcoming/` built from real feed
snippets. When a site changes its markup, add the new shape to those tests first.

The cover gallery, opened by tapping an entry's cover, lives in
`app/src/main/java/eu/kanade/tachiyomi/ui/manga/covers/`: `CoverGallery.kt` (screen and
view model; "Set as cover" goes through upstream's `editCover`), `CoverViewer.kt` (full
screen pager, also used by the Upcoming details), `CoverGroups.kt` (main cover and
variants per volume or issue) and `ComicCovers.kt` (solicits of the latest 24 issues,
cached in `files/cover_gallery_solicits_v<N>.json`; raise `CACHE_VERSION` when
`SolicitParser` learns to read more). Manga covers come from MangaDex, comic covers
from Bleeding Cool; only images whose file name holds the series name count, which
keeps catalog pages out.

Networking goes through upstream's `NetworkHelper` client (cache, DoH, Cloudflare);
the sources are Metro `@SingleIn(AppScope::class)` classes so their caches outlive the
page. Things learned about the sites, all checked against live data in December 2026:

- ncrl post titles use `December 16, 2026` (sometimes `forDecember`), CSV posts use
  `12/02/2026`; the same issue appears in several posts and the newest post wins.
- Bleeding Cool article slugs are unpredictable and its search ranks by date, so the
  source lists every post matching "solicits" published 1–4 months before the release
  month and matches slugs locally. Cover images sit before *or* after an issue's
  heading depending on the publisher, so covers are picked by file name
  (`Batgirl-26-Main-…`); only catalog-page articles fall back to position.
- Older DC articles (2025) put each issue in one `<p>`: a first line `BATGIRL #17`
  followed by `Writer:`/`Writer(s):` labels, or a bold title followed by `Written by` /
  `Art and cover by` bylines. Their covers are numbered uploads (`21.jpg`) or DC Connect
  catalog pages (`dc_connect_63-22.jpg`). Slugs containing `litg` are the daily Lying
  In The Gutters roundup and are skipped. Some months (Jan, Feb, May 2025) still parse
  to nothing.
- MangaDex sends browser user agents to a bot check, and `latestUploadedChapter`
  ignores official/external chapters, so it can't be used to batch the lookups.
  `uploads.mangadex.org` does the same, so cover images are requested with
  `MangaDexSource.USER_AGENT`.
- Tried and dropped for manga chapter dates or covers: MANGA Plus and League of Comic
  Geeks answer 403, GCD's API works but its images are 403, and VIZ's calendar lists
  volumes only.

Upstream source files the fork modifies for these features:

- `LibraryTab.kt`: the Scaffold's content is wrapped in
  `LibraryUpcomingPager(scaffoldPadding, userScrollEnabled) { contentPadding -> … }` with
  upstream's body unchanged apart from indentation (7 lines of diff ignoring whitespace).
- `eu/kanade/presentation/manga/MangaScreen.kt`: `upcomingChapterItems(manga)` as the
  first line of `sharedChapterItems` (2 lines).
- `eu/kanade/tachiyomi/ui/manga/MangaScreen.kt`: `onCoverClicked` opens `CoverGallery`,
  which opens upstream's cover dialog from its current cover (about 10 lines).

**Keep these thin.** Every line added to them is a line that conflicts
on the next upstream merge. If upstream grows a matching capability, prefer deleting
fork code over keeping a parallel copy.

### Other fork divergences

- `gradle/libs.versions.toml` — **AGP is pinned to 9.1.0**; upstream is on 9.5.3.
  Android Studio 2025.3.3 refuses to sync anything above 9.1.0 (`The project is
  using an incompatible version (AGP …) of the Android Gradle plugin`), which
  breaks the IDE while leaving the command-line build working. Renovate bumps this
  line often, so expect it to conflict on merges — keep the pin until the installed
  Studio supports the upstream version, then drop it. With upstream on Kotlin 2.5,
  the older D8 prints `Unexpected error during rewriting of Kotlin metadata`
  warnings for many classes; they are harmless.
- Extensions are kept independent of official Mihon, which shares installed extension
  APKs with this app (both marked `Fork:` in the code):
  - `TrustExtension.isTrusted` — a manually trusted extension stays trusted across
    versions from the same signer, instead of being untrusted whenever official Mihon
    updates the shared APK.
  - `ExtensionLoader.selectExtensionPackage` — a private copy (installer set to
    "Private") always wins over the shared one, even when the shared one is newer, so
    official Mihon moving a shared extension to an extensions-lib this build doesn't
    support can't break it here.
- The in-app updater checks the fork's releases (`GITHUB_REPO` in `AppUpdateChecker.kt`)
  and compares their `vX.Y` tags with `BuildConfig.FORK_VERSION`. When the fork has
  nothing new, `UpstreamReleaseChecker` compares `mihonapp/mihon`'s latest release with
  `versionName` (the upstream version the fork is based on) and `UpstreamReleaseNotice`
  (composed in `MainActivity`) shows a dialog until it's dismissed. The updater only
  exists in builds made with `-Penable-updater`, which `build-apk.ps1` passes.
- `app/build.gradle.kts` — `applicationId = "app.my.mihon"` and `FORK_VERSION`
- `i18n/.../base/strings.xml` — `app_name` is `My Mihon`
- Custom launcher icons in `app/src/main/res/mipmap-*/` and
  `drawable/ic_launcher_background.xml`. Note the fork moved the adaptive icon to
  `mipmap-anydpi-v26/` and added `ic_launcher_round.xml`; upstream keeps its
  version in plain `mipmap/`.

Fork releases are tagged with plain version bumps (`v0.1`…`v0.7`) rather than
upstream's `Release vX.Y.Z` format. They are published by hand on the fork, because
upstream's release workflow only runs on `mihonapp/mihon`:

1. Set `FORK_VERSION` in `app/build.gradle.kts` to the new version and commit. The
   updater offers a release only when its tag is newer than the installed
   `FORK_VERSION`, so a release built without the bump keeps offering itself.
2. Build with `build-apk.cmd`, push `main`, tag `vX.Y` and push the tag.
3. `gh release create vX.Y` with `MyMihon.apk` attached as `MyMihon-vX.Y.apk` and short
   plain-language notes. The in-app update screen shows the notes, so don't write them
   as download instructions.

## Updating from upstream

```bash
git fetch upstream --tags
git log --oneline HEAD..upstream/main          # see what's coming
git branch backup/pre-upstream-update-<ver>    # cheap insurance
git merge upstream/main
```

Expect conflicts in `LibraryTab.kt`, the two `MangaScreen.kt` files,
`gradle/libs.versions.toml` (the AGP pin) and `CLAUDE.md` (upstream's is just
`@AGENTS.md`; keep the fork's). The `MangaScreen.kt` hooks are small enough to re-add
by hand on upstream's version. For `LibraryTab.kt`
**take upstream's version wholesale**, then re-wrap the Scaffold content in
`LibraryUpcomingPager`, rather than trying to reconcile hunks:

```bash
git show upstream/main:app/src/main/java/eu/kanade/tachiyomi/ui/library/LibraryTab.kt \
  > app/src/main/java/eu/kanade/tachiyomi/ui/library/LibraryTab.kt
```

Then check whether the fork's files still compile against upstream's APIs, run
`spotlessApply`, and build.

## Upstream conventions worth knowing

These changed recently and old patterns are still findable in stale branches and
blog posts:

- **DI is [Metro](https://github.com/ZacSweers/metro)**, not Injekt. A screen's
  view model is `@Inject @ViewModelKey @ContributesIntoMap(AppScope::class, binding =
  binding<ViewModel>())` on an `androidx.lifecycle.ViewModel`, retrieved in Compose
  with `metroViewModel<T>()`. `UpcomingReleasesViewModel.kt` is the fork's example.
- Injekt still exists but only as a shim for extensions
  (`mihon/app/di/injekt/MetroInteropModule.kt`). It holds `Json`, `NetworkHelper`,
  `PreferenceStore` and a few others — **not** domain interactors. Reaching for
  `Injekt.get<SomeInteractor>()` will compile-fail or return nothing useful.
- `Context.appGraph` (`mihon/app/di/AppGraphUtils.kt`) exposes the `AppGraph`
  directly, for the cases where a view model is overkill.
- Voyager is gone: `ScreenModel` became AndroidX `ViewModel` (state read with
  `collectAsStateWithLifecycle()`), and navigation is Navigation3 —
  `mihon.core.navigation.LocalNavigator.current.push(MangaRoute(id))`.
- Dates are `kotlinx.datetime` / `kotlin.time`, not `java.time`;
  `relativeDateText(localDate)` gives the user's relative date format.
- Icons come from `mihon.icons.materialsymbols.MaterialSymbols` (generated by
  Valkyrie), not `androidx.compose.material.icons.Icons`.
- `kotlinx-collections-immutable` was dropped — use plain `listOf`, not
  `persistentListOf`.

## Gotchas

- The fork's files were originally written with CRLF endings and failed
  `spotlessCheck`. They have been reformatted; keep them that way by running
  `spotlessApply` before committing.
- The Upcoming UI strings are hard-coded English rather than `MR.strings` entries,
  so the fork doesn't touch upstream's `strings.xml` beyond `app_name`.
- If Android Studio reports a Gradle problem while `./gradlew` works, check
  `%LOCALAPPDATA%\Google\AndroidStudio<version>\log\idea.log` — Studio's sync errors
  are far more specific there than in the IDE's popup, and the two build paths fail
  for different reasons (Studio enforces an AGP ceiling that the CLI does not).
- The scraping repositories depend on the HTML structure of third-party sites. When
  the Upcoming tab shows nothing, check logcat tags `UpcomingRepository`,
  `ShippingListSource`, `SolicitSource` and `MangaDexSource` before assuming the
  matching logic broke. Pull to refresh to bypass the 6h snapshot.
