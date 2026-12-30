# Repository Guidelines

## Project Structure & Module Organization

Two application shells over four libraries, plus three modules that exist only to exercise the others:

| Module | What it is | Kotlin targets |
| --- | --- | --- |
| `:app` | The Android shell: `MainActivity`, the dependency graph (`DefaultAppContainer`), WorkManager workers, notifications, image pickers, Coil setup — the parts that name a platform rather than a screen | Android |
| `:iosapp` | The iOS shell — what `:app` is for Android, on the other platform: entry point, `IosAppContainer`, `BGTaskScheduler`, plus the Xcode project that links it | iOS |
| `:ui` | Every screen, ViewModel and the navigation graph (`io.github.nodyssey.ui`, plus `Navigation.kt` and the entry files beside it), and the screen strings as Compose resources | Android, JVM, iOS |
| `:shared` | The business core below the screens: domain model, site parsers, network layer, Room schema, repositories — see below | Android, JVM, iOS, macOS |
| `:designsys` | The Compose theme and components that carry no NodeSeek knowledge (`io.github.plaza.designsys`) | Android, JVM, iOS |
| `:richtext` | The `RichNode` tree, the Markdown reader that produces one, and the ANSI decoder — four files with no dependency beyond kotlinx-serialization, split out so `:designsys` can render posts without resolving SQLite and Paging | Android, JVM, iOS, macOS |
| `:gallery` | `:designsys` in a desktop window (`./gradlew :gallery:run`); CI composes it headlessly via `jvmTest` | JVM |
| `:smoke` | A `com.android.test` module that installs `:app`'s R8-minified build on the CI emulator and checks it starts — the only place the optimized build is ever executed | Android |
| `:benchmark` | Baseline profile generation and cold-start benchmarks. See [benchmark/README.md](benchmark/README.md). | Android |

The dependency arrows run one way only: the shells depend on `:ui`, `:ui` on `:designsys` and `:shared` (both `api`), `:designsys` and `:shared` each on `:richtext` — and `:designsys` can see neither `:shared` nor any shell, which is what keeps site-specific types out of it by compilation rather than by review. `:designsys` and `:richtext` hold what is not specific to any one forum; anything site-specific belongs in the module that knows the site:

- `:designsys` (`designsys/src/commonMain/kotlin/io/github/plaza/designsys/`)

  It holds the Compose theme (`PlazaTheme`, `MaterialExpressiveTheme` underneath), the shared components, the Markdown editor, the emoji panel and `richtext/` — the post *renderer*, drawing the tree the `:richtext` module defines. Components take their copy and their colours as parameters: `StatusView` is told what the state says, `TonalTag` and `BadgeChip` are told which tone to wear, `EmojiPanel` is handed its groups and a slot that fetches a sticker, and `RichContent` is handed slots for the two nodes it cannot draw alone — a live poll, and whatever a particular forum does with a code block. In this app that wrapper is `PostRichContent`, and every screen goes through it.
- `:ui` (`ui/src/commonMain/kotlin/io/github/nodyssey/`) — the screens, one package per area under `ui/`, each pairing a `*Route`/`*Screen` with its ViewModel; the navigation keys, `MainNavigation` and the per-region entry files (`TabEntries.kt`, `SettingsEntries.kt`, `AccountEntries.kt`, `SpaceEntries.kt`, `ToolsEntries.kt`, `ThreadEntries.kt`, `SessionEntries.kt`, sharing one `StackEntryScope` per tab stack); and `NodysseyRoot`, the whole of what a platform shell calls. A screen talks to a repository interface off `AppContainer` and never to the storage or transport underneath it — `:shared` cannot help exposing those on its api face, so the rule is machine-checked by `UiImportBoundaryTest` in this module's `androidHostTest` (as is the "no new hard-coded Chinese literals" ratchet, `HardcodedChineseLiteralTest`).
- `:shared` (`shared/src/`) — domain models, Ksoup parsers, Room, repositories, image-host protocols and platform adapters. **The `@SerialName` on every `RichNode` is stored inside cached rows; moving those types between packages is safe, renaming a discriminator is not** (`PostDetailCacheTest.every node discriminator still decodes` is the guard). Everything a particular site knows about itself reaches it as a `SiteConfig` value, never as an import; `NodeSeekSite.CONFIG` is the one this app passes.

  **Nothing in `commonMain` may know it is on Android.** The network layer is the shape that rule forces: `HttpTransport` — one call, one answer, no platform types — is `commonMain` along with `SiteHtmlClient` and `NodeSeekJsonClient` written against it, `OkHttpTransport` is `androidMain`, and `NSUrlSessionTransport` is `appleMain`. Four source sets carry the platform halves: `androidMain` (OkHttp, `CookieManager`, `WebSettings`, `PackageManager`), `jvmCommonMain` (what Android and the desktop JVM answer identically — `java.time`, `System.currentTimeMillis`, `Dispatchers.IO`), `appleMain` (`NSURLSession`, `NSHTTPCookieStorage`, and the Application Support paths the database and the settings files are opened at) and `jvmMain`. The Room processor runs for every target — see the `dependencies` block at the end of `shared/build.gradle.kts`, which has to come *after* `kotlin { }` because that is when those configuration names exist. It builds for Android, the desktop JVM, `iosArm64`, `iosSimulatorArm64` and `macosArm64`; the Apple targets only build on a Mac, so `./gradlew :shared:macosArm64Test` is a local gate that CI's Linux jobs cannot run — the release workflow's macOS job runs it once per tag.

  Keep platform file and image cache implementations in the shells. Image-host clients share
  `HttpTransport` with upload progress support. Use a separate client without forum cookies for uploads.

Shared Android configuration lives in `build-logic/` as five convention plugins (`plaza.android.application`, `plaza.android.library`, `plaza.android.compose`, `plaza.kmp.library`, `plaza.dependency-locking`); a module's own build file should carry only what genuinely differs. **Which targets a KMP module declares is not one of those things** — it is a decision about that module, so `iosArm64()` / `macosArm64()` are in `shared/build.gradle.kts` and `jvm()` is in `designsys/build.gradle.kts`. The KMP modules that share Android and desktop code (`:shared`, `:designsys`, `:ui`) declare their own `jvmCommon` source set the same way, through `applyDefaultHierarchyTemplate`'s custom-hierarchy overload — never `dependsOn` by hand, which switches the default template off for the whole module and takes `androidHostTest`, `jvmTest` and `appleMain` with it. Android `res/` resources exist only in `:app` now; the KMP modules keep their strings and drawables as Compose resources in `commonMain/composeResources`. JVM and Robolectric tests mirror production packages under `src/test/java`; the KMP modules use `src/commonTest/kotlin` instead, plus `src/androidHostTest/kotlin` for the tests that need a JVM class or an Android manifest on purpose. Captured HTML lives in `shared/src/commonTest/resources/fixtures` — read as generated Kotlin constants by the common tests, and as ordinary resources by the `:app` tests, which take that directory as a resource root. Instrumented tests belong in `app/src/androidTest` (debug variant); the R8 smoke against the minified variant lives in `:smoke`, whose `src/main` *is* its tests, the way a Macrobenchmark module's is. Room schemas are versioned in each module's `schemas/` — only `:shared` has one, alongside the `@Database` class. `:app` still runs `NodeSeekDatabaseMigrationTest`, and its debug assets point at that directory rather than holding a copy; architecture and design context lives in `docs/`.

## Languages and Resources

The app ships three languages — 简体中文, 繁體中文 and English — and the Simplified strings are the
originals. They live in the unqualified directory of each module, which makes them the fallback for
every language there is no bundle for, and they are the only copy carrying comments: a translation
file says what a string *is* in that language and nothing about why it exists.

Three resource systems are involved and each keeps its own copy of the same three languages:
`ui/src/commonMain/composeResources/values{,-en,-zh-rTW}` (screens),
`designsys/src/commonMain/composeResources/values{,-en,-zh-rTW}` (shared components) and
`app/src/main/res/values{,-en,-zh-rTW}` (the launcher label, the launcher shortcuts and what
the notification worker posts). A key present only in the unqualified file is not a gap — it falls back, which is right for a
format string that is only punctuation and for a proper noun.

**Traditional Chinese is keyed by region — `values-zh-rTW` — and not by the script that names it.**
Compose Resources prefers a `zh` item carrying no region over the unqualified default for *every*
Chinese environment, so a `values-b+zh+Hant` bundle would be handed to Simplified readers on any
platform that reports no script. That failure is the wrong language rather than a fallback; keyed by
region, the same gap resolves to the default, which is Simplified. The other half of that trade is
`isTraditionalChineseTag` in `:shared`, which is what turns a `zh-Hant-HK` device into the `zh-TW`
this bundle answers to. Both halves go the day Compose Resources can alias one bundle to several
qualifiers.

设置 › 外观 › 语言 stores an `AppLanguage` in the settings SSOT, and `NodysseyRoot` puts it into
force through two calls that answer two different questions. `ProvideAppLanguage` is the screen:
Compose Resources resolves a bundle through `LocalComposeEnvironment`, which is `internal`, so the
Android actual reaches it sideways by providing a `Configuration` carrying the new locale — that
invalidates the default environment, which has to read the configuration to report a theme
qualifier, and it re-reads the process locale on the way back. The result is a recomposition rather
than an `Activity.recreate()`: no black frame, and the scroll position and back stack survive.
`AppLanguageRecompositionTest` is what pins that, because it rests on somebody else's implementation
detail and a compile error would never catch its going away. iOS and the desktop JVM have no such
lever, take effect at the next launch, and say so on the settings screen through
`appLanguageAppliesOnRestart`.

`ApplyAppLanguage` is the other half and covers only what the platform draws on the app's behalf:
the notification channel names and bodies `:app` posts out of `res/values-…`, what a WebView
reports, `Accept-Language`, number formats. It is hand-rolled over `LocaleList.setDefault` and a
`SharedPreferences` mirror rather than `LocaleManager`, and `AndroidAppLanguage` states at length
why — API 33, an AppCompat backport this app cannot use, and `SYSTEM` needing to be narrowed to a
bundle the app actually ships. Note that `LocaleManager` would buy nothing on screen even after a
`minSdk` bump: the platform applies a per-app language by handing the activity a configuration
change, and it is `ProvideAppLanguage` that turns one of those into new strings.

Every Robolectric suite that reads a string pins the process locale to Simplified Chinese, because
Compose Resources resolves against `Locale.current` — the *process* default, which Robolectric never
sets — so without the pin the language of a test run would be the language of the machine running it.
That is `RobolectricApp.beforeTest` in `:ui` and `:app`, and `DesignsysTestApp` in `:designsys`.

## Build, Test, and Development Commands

The project requires JDK 21 and Android SDK 37. Use the checked-in Gradle wrapper:

- `./gradlew :app:assembleDebug` builds the debug APK.
- `./gradlew testDebugUnitTest testAndroidHostTest jvmTest` runs JVM, Robolectric, Room, Paging, and Compose tests. Unqualified on purpose — `:app:testDebugUnitTest` compiles the library modules but runs none of their tests. The second name is the KMP modules': they have no build types, so `testDebugUnitTest` does not exist there and their tests would be silently skipped. The third is a different platform rather than another name for the same one — it runs the common tests again on the desktop JVM, and it is what executes `:gallery`.
- `./gradlew :gallery:run` opens the design system in a desktop window. Not a gate; it is how a change to `:designsys` gets looked at without an emulator.
- `./gradlew :ui:testAndroidHostTest -PrenderUi --tests '*XxxScreenRenderTest'` renders a screen to `ui/build/outputs/renders/*.png` for a pull request to carry. Off by default — the render classes skip themselves — and nothing is committed; see `ui/src/androidHostTest/kotlin/io/github/nodyssey/render/ScreenRender.kt`.
- `./gradlew :shared:macosArm64Test` runs the same common tests on Kotlin/Native. Mac only — the everyday CI jobs run on Linux and never execute it, so it stays a local gate; the release workflow's macOS job runs it once per tag as a backstop. It is what catches common code that only the JVM accepts. It needs a full Xcode rather than the Command Line Tools: if `xcode-select -p` answers `/Library/Developer/CommandLineTools`, the link step fails inside `CurrentXcode.xcrun`, and the fix is to prefix the command with `DEVELOPER_DIR=` pointing at whichever Xcode is installed — not to change `xcode-select` globally. Do not hardcode `/Applications/Xcode.app`: a `DEVELOPER_DIR` naming a path that does not exist overrides a working default and produces the same failure it was meant to avoid.
- `./gradlew :app:lintDebug` runs Android lint with warnings treated as errors. `checkDependencies` is on, so this one invocation also covers the libraries the app depends on.
- `./gradlew spotlessCheck` verifies formatting; `./gradlew spotlessApply` fixes it.
- `./gradlew resolveAndLockAll --write-locks` refreshes every module's `gradle.lockfile` after dependency changes. Commit all of them.

Before submitting, run the same gates as `.github/workflows/ci.yml`. After builds, run `./gradlew --stop` so Gradle daemons do not remain in memory.

## Dependencies & Official APIs

Use `gradle/libs.versions.toml` for library versions and the `build-logic` convention plugins for SDK and JDK levels. Never inline a version in a build
file, and run `./gradlew resolveAndLockAll --write-locks` after any dependency change.

Use `org.jetbrains.compose` coordinates in all modules, including `:app`. On Android they resolve
to AndroidX artifacts. Check the constraints in `app/build.gradle.kts` before updating Material 3,
adaptive libraries or icons. Keep the AndroidX Compose BOM for `ui-test-junit4`,
`ui-test-manifest` and `ui-tooling`.

Before writing code against any of these libraries, find out what the **pinned** version actually
offers — read its release notes or the resolved sources, do not code from memory of an older
release. Recalled API shapes go stale faster than this catalog does. Prefer the newest supported
API the pinned version provides over the older one that still compiles, and delete the workarounds a
version bump makes obsolete instead of leaving them beside the new API.

Implement each feature with the method the official component already provides; do not route around
it with a hand-rolled equivalent. In practice:

- Theming and motion come from `MaterialExpressiveTheme` with `MotionScheme.expressive()` inside
  `:designsys`'s `theme/Theme.kt` (`PlazaTheme` is the entry). Take animation specs from
  `MaterialTheme.motionScheme`; do not hand-write `tween`/`spring` at call sites.
- Use Material 3 components and their slot/parameter APIs rather than re-implementing a component
  out of `Box`/`Row`. Same rule for Navigation 3 back stacks, Paging 3 sources and mediators, Room
  queries and migrations, DataStore, WorkManager, and Coil loaders.
- Only hand-roll when the official API genuinely cannot express the requirement. When that happens,
  say so in a comment at the site: which API was tried, what it could not do, and the condition
  under which the workaround should be removed.

Material 3 stays on a 1.5 alpha because that is where these APIs are public, and Compose
Multiplatform is on an alpha with it — the `composeMultiplatform` comment in the catalog says why.
Treat every bump of those as behavioural: run the full UI, lint, and release gates before trusting it.

## Coding Style & Naming Conventions

Use four-space indentation, LF endings, UTF-8, and trailing commas in multiline Kotlin. Spotless with ktlint is authoritative; rule overrides are in the root `build.gradle.kts`. Name classes and Composables in `PascalCase`, functions and properties in `camelCase`, and tests as readable backtick sentences. Preserve the repository’s UDF flow: Repository → ViewModel → immutable `UiState` → Compose. Keep CSS selectors centralized in `:shared`'s `core/html/Selectors.kt`, inject dispatchers and clocks, and never swallow coroutine cancellation.

## Code Review Guidelines

Review for engineering quality, simplicity and overengineering. The goal is to reduce maintenance burden.

- **Fix only clear defects.** Identify the concrete conditions that trigger the problem and what goes wrong. A hypothetical risk alone does not justify a change.
- **Refactor only when the result is clearly simpler.** Leave working code alone when the only benefit is architectural uniformity. Keep unrelated cleanup out of scope.
- **Let the findings determine the work.** Do not aim for a certain number of issues or plan cleanup batches in advance. If nothing warrants a change, say so and leave the code as it is.

## Testing Guidelines

Name test files `*Test.kt` and place them beside the corresponding package. Parser tests must use committed fixtures, never the live NodeSeek site. Add a regression test for a logic bug fix and update committed Room schemas whenever entities or migrations change. No numeric coverage target exists; changed behavior should have focused tests.

A test earns its place by failing on a realistic logic bug. Before writing one, name the bug in the production code it would catch; if the only change that can turn it red is a design change, it does not belong in this repository.

- **Do not test how something looks or reads**: dp sizes, bounds, colours, type, spacing, "stays whole at 2× text", screenshot goldens, the wording of a string, or that a label is displayed.
- **Do not test a pass-through**: a state field drawn behind a bare `if`, a click handed to a callback unchanged, a fake answering what it was told, a constant equal to itself, a setting written and read back through a store that does nothing to it.
- **Do test what breaks for a user**: parsers against fixtures; algorithms (paging, merging, version comparison, URL building, signing); state machines (optimistic update and rollback, error classification and the recovery it offers); scroll and page restoration; persistence and migrations; sign-out cleanup; and UI branches with a consequence — a signed-out reader sent to sign in, a confirmation before spending.
- **An assertion must be able to fail.** Check that the fixture does not make the branch under test come out the same either way, and that the assertion is narrower than "not empty" or "some error".
- **Tests written to drive an implementation are scaffolding.** Delete them before the change is delivered unless they also clear the bar above.
- **"Covered elsewhere" is a claim to check.** Before deleting a test because another one covers it, confirm that the other test still exists and exercises the same branch.

## Commit & Pull Request Guidelines

Follow the history’s short, imperative summaries, in Chinese or English, such as `修复正文图片排版` or `Add offline cache`. Keep commits focused. Pull requests should explain the problem and solution, link relevant issues, list verification commands, and include before/after screenshots for UI changes. Call out schema, dependency-lock, session, or scraping-selector changes explicitly.

## Security & Configuration

Never commit cookies, credentials, local SDK paths, or captured authenticated data. Keep requests conservative, share session state only through the existing WebView/OkHttp cookie bridge, and treat changes to allowed WebView domains as security-sensitive.
