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

## Fork-specific code

Everything the fork adds lives in `app/src/main/java/eu/kanade/tachiyomi/ui/library/`:

| File | Role |
| --- | --- |
| `UpcomingTab.kt` | The whole Upcoming UI — day-grouped list, issue detail bottom sheet, cover pager |
| `ComicListRepository.kt` | Parses the ncrl.blogspot.com RSS shipping list into `UpcomingIssue`s and matches them to library manga by title |
| `SolicitRepository.kt` | Scrapes Bleeding Cool monthly solicitation pages for synopses and cover art |
| `MangaDexRepository.kt` | Looks up MangaDex chapter release dates for library manga (fuzzy title match, Levenshtein-scored) |
| `ComicVineModels.kt` | `UpcomingIssue`, `UpcomingDay`, `DatePrecision` (`CoverImage` and `SolicitInfo` live in `SolicitRepository.kt`) |
| `LibraryUpcomingViewModel.kt` | Metro-injected holder that hands `GetLibraryManga` to `UpcomingTab` |

These repositories use raw `HttpURLConnection` and HTML/RSS string parsing rather
than the app's `NetworkHelper`/Jsoup stack. They are deliberately standalone — they
only depend on `Context` and `tachiyomi.domain.manga.model.Manga`, which is why they
survived the upstream refactors untouched.

`LibraryTab.kt` is the only upstream file the fork modifies. It keeps upstream's
`LibraryToolbar`, bottom action menu and dialogs, and wraps the content in a
`PrimaryTabRow` + `HorizontalPager` with two pages: `LIBRARY_PAGE` (upstream's grid,
extracted into a private `LibraryPage` composable) and `UPCOMING_PAGE`.

**Keep this file thin.** Every line added to `LibraryTab.kt` is a line that conflicts
on the next upstream merge. If upstream grows a matching capability, prefer deleting
fork code over keeping a parallel copy.

### Other fork divergences

- `gradle/libs.versions.toml` — **AGP is pinned to 9.1.0**; upstream is on 9.3.2.
  Android Studio 2025.3.3 refuses to sync anything above 9.1.0 (`The project is
  using an incompatible version (AGP 9.3.2) of the Android Gradle plugin`), which
  breaks the IDE while leaving the command-line build working. Renovate bumps this
  line often, so expect it to conflict on merges — keep the pin until the installed
  Studio supports the upstream version, then drop it.
- `app/build.gradle.kts` — `applicationId = "app.my.mihon"`
- `i18n/.../base/strings.xml` — `app_name` is `My Mihon`
- Custom launcher icons in `app/src/main/res/mipmap-*/` and
  `drawable/ic_launcher_background.xml`. Note the fork moved the adaptive icon to
  `mipmap-anydpi-v26/` and added `ic_launcher_round.xml`; upstream keeps its
  version in plain `mipmap/`.

Fork commits are tagged with plain version bumps (`v0.1`…`v0.5`) rather than
upstream's `Release vX.Y.Z` format.

## Updating from upstream

```bash
git fetch upstream --tags
git log --oneline HEAD..upstream/main          # see what's coming
git branch backup/pre-upstream-update-<ver>    # cheap insurance
git merge upstream/main
```

Expect the conflict to be in `LibraryTab.kt` and nowhere else. The reliable
resolution is to **take upstream's version wholesale**, then re-apply the tab row
and pager on top, rather than trying to reconcile hunks:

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
  with `metroViewModel<T>()`. `LibraryUpcomingViewModel.kt` is the fork's example.
- Injekt still exists but only as a shim for extensions
  (`mihon/app/di/injekt/MetroInteropModule.kt`). It holds `Json`, `NetworkHelper`,
  `PreferenceStore` and a few others — **not** domain interactors. Reaching for
  `Injekt.get<SomeInteractor>()` will compile-fail or return nothing useful.
- `Context.appGraph` (`mihon/app/di/AppGraphUtils.kt`) exposes the `AppGraph`
  directly, for the cases where a view model is overkill.
- Voyager `ScreenModel` was replaced by AndroidX `ViewModel`; state is read with
  `collectAsStateWithLifecycle()`.
- Icons come from `mihon.icons.materialsymbols.MaterialSymbols` (generated by
  Valkyrie), not `androidx.compose.material.icons.Icons`.
- `kotlinx-collections-immutable` was dropped — use plain `listOf`, not
  `persistentListOf`.

## Gotchas

- The fork's files were originally written with CRLF endings and failed
  `spotlessCheck`. They have been reformatted; keep them that way by running
  `spotlessApply` before committing.
- `UpcomingTab.kt` still calls the deprecated `rememberModalBottomSheetState`.
  It compiles with a warning. The suggested replacement (`rememberBottomSheetState`)
  is in an alpha Material3 release and upstream has not migrated either, so this is
  intentionally left alone.
- If Android Studio reports a Gradle problem while `./gradlew` works, check
  `%LOCALAPPDATA%\Google\AndroidStudio<version>\log\idea.log` — Studio's sync errors
  are far more specific there than in the IDE's popup, and the two build paths fail
  for different reasons (Studio enforces an AGP ceiling that the CLI does not).
- The scraping repositories depend on the HTML structure of third-party sites. When
  the Upcoming tab shows nothing, check logcat tags `ComicList`, `MangaDex` and
  `Solicit` before assuming the matching logic broke.
