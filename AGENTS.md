# AGENTS.md — samaroh-android

Instructions for AI agents (and humans) working in this repo. Read fully before editing.

## Project overview

Samaroh is an offline-first, multilingual (en + hi + hi-Latn "Hinglish", ADR-110) Material You Android app for small
venue businesses: calendar-first **Booking**, party-ledger **Expenses**, photo-per-item
**Inventory**, **Notes**, Drive-indexed **Files** (ADR-085) as the bottom-bar tabs, and a
**Menu** (Settings/Reports/Members/About) behind the title-bar kebab, right of the sync
icon (ADR-087). Room is the source of
truth; Supabase is the sync target (never read directly by UI); Google is used for
Sign-In, Drive backups and Calendar sync.

## Module map (module = agent ownership boundary)

| Module | Contents | Status |
|---|---|---|
| `app` | MainActivity, nav host, bottom bar (modules only) + business-name app bar (the name opens the business switcher sheet — ADR-116; tappable sync cloud icon, Menu kebab — ADR-087), DI wiring, locale config, offline banner, e2e suite (`src/androidTest`, en+hi, hi-Latn for language-facing flows) | done |
| `shared/` | git submodule → `samaroh-shared` (string catalogs, codegen, schema, brand) | external |
| `core:designsystem` | theme (dynamic color + #6750A4 fallback), typography ≥16sp body, `SamarohCard`, `AmountText`, `EmptyState`, `OfflineBanner`, `PermissionGate`, `ExplainableIcon`, `TypeAheadField`, `ChipRow` (scrollable single-line filter pills), `FitButtonRow` (side-by-side buttons whose labels shrink together to one line, ADR-114), `SamarohFab`, `WideDialog` (full-width list dialogs, ADR-090), `ScrollableSheetScaffold` (the ONLY way to render a modal bottom sheet — scrolling body + pinned header/footer, ADR-107), `CalendarDayCrossfade`, `cropper/` (interactive square photo crop, ADR-025), motion spec | done |
| `core:i18n` | `generateStrings` codegen task, `LocaleManager` (3 locales, exact tag match), `FormatLocale` (Hinglish → en-IN formatting, ADR-110), `AmountFormatter`, catalog parity + usage-audit + resource-resolution tests | done |
| `core:model` | enums, domain models, permission types — **FROZEN CONTRACT** | done |
| `core:database` | Room entities/DAOs/converters, `outbox`, sync cursors/conflict log, exported schemas — **FROZEN CONTRACT** | done |
| `core:data` | repository interfaces (**FROZEN**, additive extensions via ADRs) + Room-backed impls, `OutboxWriter`/`SyncScheduler`/`SyncStatusProvider` contracts, settings DataStore, session providers | done |
| `core:sync` | full sync engine (keyset pull, LWW, post-sync hooks), `SyncWorker`, `SyncRunState` (drives `SyncStatus.isSyncing`, ADR-029), human-readable sync entries (ADR-022), WorkManager scheduler | done |
| `core:auth` | Supabase auth (`SessionHolder`), `PermissionGuard`, `SyncAuthGate` (ADR-089: sync never runs as `anon`; lost-session banner), debug `SamarohAuthz` request-role log (ADR-088) | done |
| `core:google` | Google linking, Drive backups/attachments, Calendar sync | done |
| `core:help` | the single-source user guide (`shared/help/guide.json` + `routes.json` copied into assets by `generateHelpAssets`, ADR-108): parsed models, `GrantedPermissions` (guide `permission` gates), `AssistContextBuilder`/`AssistContextProvider` (`onProvideAssistContent` payload) | done |
| `core:invoice` | PDF renderer + invoice numbering (layout per `shared/invoice/layout-spec.md`) | done |
| `core:testing` | `MainDispatcherRule`, `inMemoryDatabase`, `Fixtures` builders | done |
| `feature:booking` | month calendar (crossfade cells; one day colour, most severe wins — ADR-102), **events-view agenda** (windowed loading, ADR-029), booking card sheet (incl. **Record expense** + **Expenses history**, ADR-101/ADR-106), add/edit form, reminders/follow-ups (incl. the pre-event start-time reminder with exact-alarm fallback, ADR-111), invoicing (display number `INV-0088`, ADR-100) | done |
| `feature:files` | Drive-indexed file storage (ADR-085): folder tree + breadcrumbs, global search, grid/list, upload staging via system picker (`FileUploadIntake`), owner access editor, `FilesSession` perm gate; share-chooser "Save to Files" landing (ADR-086); rename/move + lazy `FolderPickerDialog`, non-image open via `FilesFileProvider` `ACTION_VIEW` (ADR-090) | done |
| `feature:expenses` | party ledger, business/personal party flag (ADR-027), party edit/cascade delete (ADR-028), attachments, `ExpensesSession` perm gate, **expense against an event** (ADR-101/ADR-106: `expenses.booking_id` + `parties.booking_id` ← shared migrations 012/014 / Room v15, the English **event party** `EventPartyName`, `entry_for_booking` route, ledger **Show event** → booking card) | done |
| `feature:inventory` | stock + masterlist, FIFO (ADR-012), item detail w/ txn history, `ui/MasterItemDialogs.kt` (shared add/edit/delete dialogs), `InventorySession` perm gate | done |
| `feature:menu` | settings (language/theme/reminders/icon-crossfade slider/form fields), sync-status screen (`SyncEntryDisplay`), members, business profile, about (version, source link, UPI donate), **Help** (`ui/help/`: the guide in the app language, search, Show me — ADR-108; the only Help entry, opening at the screen the kebab was tapped on — ADR-115) | done |
| `feature:onboarding` | sign-in/sign-up, first-sign-in business picker, pending invitations (after-sign-in step + the shared invitation rows, ADR-117), create/join business (also the switcher's Create new business page, ADR-116), Google link, offline continue; the business rows shared with the app's switcher sheet | done |
| `feature:reports` | ten reports, Compose charts, totals rows, personal-expenses report, CSV/PDF export | done |

Feature modules depend ONLY on `core:*`, never on each other. `app` wires the graphs.

## File-ownership map for parallel agents (spec §11 — historical; all waves shipped)

One agent per module directory; no two concurrent agents edit the same module.

- `W1-A`: `feature/booking` (+ `booking.*` string keys)
- `W1-B`: `feature/expenses` (+ `expenses.*` keys)
- `W1-C`: `feature/inventory` (+ `inventory.*` keys; FIFO calculator impl in `core:data`)
- `W1-D`: `feature/onboarding` + `core/auth` (+ `onboarding.*`, `auth.*` keys)
- `W1-E`: `core/sync` + `core/invoice` (+ `sync.*`, `invoice.*` keys)
- `W1-F`: `core/google` + `feature/menu` (+ `menu.*`, `settings.*` keys)
- `W2-A`: `feature/reports` (+ `reports.*` keys)

The shared string catalog is the one file with per-agent NAMESPACING instead of exclusive
ownership; the integrator resolves (additive JSON) merge conflicts.

## Build / test / lint commands

```bash
git submodule update --init --recursive   # once per checkout

./gradlew generateStrings                 # catalog → generated res (git-ignored)
./gradlew :core:help:generateHelpAssets   # shared/help/{guide,routes}.json → core:help assets
                                          # (also runs on every build via preBuild)
./gradlew ktlintCheck                     # style (ktlint_official, run ktlintFormat to fix)
./gradlew lintDebug                       # Android lint — HardcodedText/SetTextI18n are ERRORS
./gradlew testDebugUnitTest               # unit tests (Robolectric DAO tests included)
./gradlew assembleDebug                   # app/build/outputs/apk/debug/Samaroh-debug.apk
./gradlew :app:compileDebugAndroidTestKotlin :app:hiltJavaCompileDebugAndroidTest
                                          # compile (not run) the e2e suite — validates the
                                          # androidTest Hilt graph; cheap, no test APK

# the full local quality gate (same as CI):
./gradlew generateStrings ktlintCheck lintDebug testDebugUnitTest assembleDebug \
  :app:compileDebugAndroidTestKotlin :app:hiltJavaCompileDebugAndroidTest

bash scripts/legal-check.sh               # legal-hygiene denylist scan
```

Run ktlint + unit tests before EVERY commit. **Any new `@Binds`/`@Provides`/
`@BindsOptionalOf` in `AuthModule` or `SyncModule` MUST be mirrored in the e2e
replacement modules** (`app/src/androidTest/.../e2e/TestAuthModule.kt`,
`TestSyncModule.kt` — `@TestInstallIn(replaces = …)` swaps the WHOLE module, so an
unmirrored binding is a `[Dagger/MissingBinding]` that only the instrumented build
sees). The `hiltJavaCompileDebugAndroidTest` task in the gate catches this on every push.

## Hard rules

1. **Contract freeze**: changes to `core:model`, `core:database`, repository interfaces in
   `core:data`, the canonical schema, or the string-key namespace require a
   `docs/decisions.md` ADR entry (see ADR-001). New keys within your own feature namespace
   are fine.
2. **i18n — NEVER hardcode a user-visible string.** Not in Kotlin, not in Compose, not in
   placeholders, not in notifications. Add a key to
   `shared/strings/catalog.en.json` + `catalog.hi.json` + `catalog.hi-Latn.json` (all three,
   always — key parity is tested; Hinglish values are Latin-script, `shared/docs/hinglish.md`),
   commit in the shared repo, bump the submodule, run `./gradlew generateStrings`,
   and reference the generated resource (`com.itsluminous.samaroh.core.i18n.R.string.*`).
   Android lint `HardcodedText`/`SetTextI18n` are error-severity and CI-blocking.
   **Dates/numbers**: resolve the formatter locale through `FormatLocale.of(appLocale)` /
   `FormatLocale.default()` (never `LocalConfiguration.current.locales[0]` or
   `Locale.getDefault()` directly) — Hinglish formats as `en-IN` (ADR-110).
3. **Legal hygiene — NEVER mention third-party reference products** in code, comments,
   strings, docs or commit messages. Permitted names: Google, Supabase, WhatsApp (as a
   share target), OSS library attributions. `scripts/legal-check.sh` runs in CI (denylist
   is base64-embedded) and fails the build on violations.
4. **Money** is `Long` paise everywhere (ADR-002); render only via
   `AmountFormatter`/`AmountText`. Never `String.format` on money.
5. **Offline-first**: reads from Room only; writes to Room + outbox via repositories.
   UI never blocks on network.
6. Every icon-only control uses `ExplainableIcon` (long-press → localized toast).
7. **Guide and UI ship together (ADR-108).** `shared/help/guide.json` is the single source
   of every how-to (in-app Help, assistant context, public help site). **Any UI change to a
   flow the guide describes — a renamed/moved button, a new or removed step, a new sheet or
   screen — MUST update `guide.json` in the same CR** (shared repo first, then bump the
   submodule here). Enforced in part: `core:i18n HelpGuideCatalogKeysTest` fails when a
   step cites a catalog key this build no longer generates; `core:help
   HelpGuideContractTest` + `app HelpDeepLinkResolverTest` fail when the guide's screen ids
   / `routes.json` ids drift from `HelpScreenIds` / `HelpDeepLinkIds` / the shell resolver.
   Wording drift (a step that no longer matches what the screen does) is NOT machine-checked —
   re-read the affected screen's tasks when you touch its UI. Every feature host reports its
   destination to `CurrentScreenTracker`; a new screen needs a `HelpScreenIds` entry (or a
   mapping onto an existing one) so Menu → Help (it opens at the screen the kebab was
   tapped on, ADR-115) and Gemini land on the right page.

## Commit convention

Conventional Commits, imperative mood, subject ≤ 50 chars
(`feat(booking): add month calendar grid`). Commit after every completed task.
**Never force-push. Never push directly to main once branch protection exists** — work on
`feat/<module>` branches; the integrator merges in dependency order.

## Submodule procedure

- `shared/` is a git submodule pointing at the GitHub remote
  (`https://github.com/itsluminous/samaroh-shared.git`).
- To consume new shared changes: commit **and push** in `samaroh-shared` first
  (`git pull --ff-only` there before pushing — the web track bumps it too), then
  `git -C shared pull origin main` here and commit the submodule pointer bump
  (`chore(shared): bump …`). Never point the submodule at a local path or an
  unpushed commit — CI and other clones can't resolve it.
- CI checks out with `submodules: recursive` and verifies codegen is in sync.

## Release process

- Releases are cut by tagging `main` with `vX.Y.Z` and pushing the tag. The Release
  workflow (`.github/workflows/release.yml`) re-runs the full CI gate, builds a signed
  release APK and creates the GitHub Release. **Keystore and Supabase signing/config
  secrets are already configured** in the repo (forks fall back to a debug-signed APK).
- **Release notes are REQUIRED on the GitHub Release**: write a curated summary of the
  changes since the last tag (user-facing wording, grouped by area) — never a raw
  `git log` dump.
- **About screen is FULLY AUTOMATIC — a release needs NO About-screen edits.** The
  version text comes from the package's `versionName` (`BuildConfig.VERSION_NAME`),
  which derives from the tag at release build time (`v0.1.0` → `-PappVersionName=0.1.0`;
  local/debug builds show the default set in `app/build.gradle.kts`). Tapping the
  version row opens this build's release notes at
  `<source repo URL>/releases/tag/v<versionName>` — the URL is derived at runtime
  (`ReleaseNotesUrl.kt`), so the tag → About text → release-notes link chain has zero
  manual steps. The only per-release edit in this repo is bumping the DEFAULT
  `versionName` in `app/build.gradle.kts` so debug builds stay in step.
  **Verify Menu → About reflects the new version as part of every release.**

## Working conventions (learned)

- **Fragments per namespace**: new string keys go in the shared repo's
  `strings/fragments/<namespace>.{en,hi}.json` for your feature — never another
  feature's fragment or the base catalog. Keeps parallel tracks merge-conflict-free.
- **ADR process**: any contract-adjacent change (additive repository method, new
  `core:database` query, sync semantics, cross-feature component) gets a numbered entry
  in `docs/decisions.md` in the same change. Additive-only; state
  what and why.
- **Anti-stall rule for emulator evidence**: every adb/emulator command in an agent run
  must be wrapped in a timeout, and UI verification is done via screenshots
  (`adb exec-out screencap`) captured non-interactively — never block on an interactive
  command or an emulator window.
- **Phone read-only rule**: if a physical phone is attached over adb, it is READ-ONLY —
  never install, uninstall, clear data, or push files to it. All install/verify work
  happens on the emulator (see below).
- **Error/confirmation surfacing**: prefer **snackbars** (the scaffolds already host
  them) over toasts for transient errors and confirmations in NEW code; `ExplainableIcon`'s
  long-press toast is the spec'd exception. Existing feature toast sites converge
  opportunistically when their screens are next touched — never as standalone churn.
- **Shared-push coordination**: pushes to `samaroh-shared` come from multiple tracks;
  always `git pull --ff-only` in the shared repo before pushing, and bump the submodule
  here only to commits that exist on the shared remote.

## Image pipeline (final state — ADR-065)

**ALL images live in Google Drive except the business logo.** There are NO migration
passes and NO Supabase Storage calls for item photos or bills — do not reintroduce any.

- **Item photos**: saved device-local (`inventory-images/{itemId}.webp`, ≤320px WebP),
  uploaded directly to Drive by `DriveItemImageMirror` after the row push (never blocks
  it), shared anyone-with-link inline. `master_items.drive_image_id` is the cross-device
  source of truth; `image_path` is DEVICE-ONLY (`@Transient`, no server column —
  `LocalApplier` preserves it across pulls). Display uses the
  `LocalFirstItemImageResolver` ladder: local file → `{itemId}.webp` original →
  `drive-{id}.webp` cache → Drive download (own token → public link) → placeholder;
  `ItemImagePrefetcher` warms the cache after every pull so inventory renders offline.
- **Bills (expense attachments)**: Drive-only (`drive_file_id`), uploaded before their
  row op, shared anyone-with-link; resolver ladder + `local_cache_path` cache (ADR-052/059).
- **Business logo**: the ONLY Supabase Storage object (`logos` bucket; web reads it for
  invoices — Android keeps a local file and embeds the bytes in Drive backups).
- **Invoice PDFs**: generated on demand and shared via the system sheet; never persisted.
- **Permission repair pass** (`AttachmentPermissionRepair`): retries the inline
  anyone-with-link call when it failed (transient-failure resilience, 10 rows/set/run).

## Supabase env setup

`local.properties` (git-ignored) carries `sdk.dir` plus `SUPABASE_URL`,
`SUPABASE_ANON_KEY`, `GOOGLE_WEB_CLIENT_ID` (the **Web application** OAuth client's ID —
never an Android client's; wrong type fails linking with developer-console error
`[28444]`, see `docs/google-setup.md`) — empty values are safe defaults; the app
builds and runs fully offline without them. Create a Supabase project, `supabase link`,
`supabase db push` from `shared/supabase/migrations/`, then fill in the values.

## Emulator testing (macOS — spec §12)

Android Studio, JDK 17+, SDK 35 and an AVD ALREADY exist on this machine.
**Do NOT create a new AVD or reinstall SDK components.**

```bash
$HOME/Library/Android/sdk/emulator/emulator -list-avds
$HOME/Library/Android/sdk/emulator/emulator -avd <existing-avd-name> &
adb wait-for-device

./gradlew installDebug
adb shell am start -n com.itsluminous.samaroh/.MainActivity

./gradlew connectedDebugAndroidTest   # instrumented tests on the running emulator
```

Test in ALL THREE languages (English, हिन्दी, Hinglish): switch via system per-app language
settings (Android 13+) or the in-app switcher (Menu → Settings → Language).

## End-to-end suite & catalog audit (W2-B)

- `app/src/androidTest` hosts the e2e suite: Compose UI tests with `HiltAndroidRule`
  and the custom `SamarohTestRunner`. Every acceptance flow runs TWICE via `En`/`Hi`
  subclass pairs of `LocalizedE2eTest`, and the language-facing flows (Onboarding,
  LanguageSwitch, HelpScreen) a third time as `HiLatn` (ADR-110 — do NOT triple every class)
  — assertions resolve expected strings from the app's own resources under the run's locale,
  so tests catch localization regressions without hardcoding any language. **Exception — seeded event-type presets:** their
  labels are stored in ENGLISH (ADR-032 §3) and rendered verbatim, so assert on them with
  `seededPresetLabel(R.string.…)`, never `string(…)` (the `hi` run otherwise looks for
  "लगन" where the row says "Lagan" — the Oct 2026 nightly break).
- Tests are hermetic: `TestSyncModule` pins the sync remote to "unconfigured" (nothing
  is pushed to a live backend even when `local.properties` has real credentials), and
  the DataStore test modules keep one process-wide instance per preferences file
  (Hilt builds a fresh component per test class, and DataStore crashes if two
  instances open the same file).
- **Never race the system (ADR-109).** The CI emulator renders ~2 frames/s under load, so
  anything the OS does asynchronously lands hundreds of milliseconds after the call that
  requested it. Interact only through the `LocalizedE2eTest` helpers that wait for it:
  `node.tap()` instead of `performClick()` (injects the touch only once the node's window
  bounds are unchanged across a rendered frame — a pinned Save row moves by the keyboard
  height when the IME arrives), `node.typeText(…)` instead of `performTextInput(…)` (waits
  for the soft keyboard the focus requested to be laid out), `awaitNotification(tag, id)`
  instead of reading `activeNotifications` right after `notify()` (the notification manager
  posts on its own thread), and `waitFor*` instead of bare `onNode…assert`. A bare
  `performClick()`/`performTextInput()` in `app/src/androidTest` is a review blocker.
- `core:i18n` unit tests audit the catalog: `CatalogKeyParityTest` walks the base
  catalog PLUS every `fragments/*.json`, and `CatalogUsageAuditTest` FAILS the build
  when Kotlin code references a string resource with no catalog key; unused keys are
  only warned (they may be web-only). Keys resolved dynamically (no compile-time
  `R.string` token) must be added to that test's allowlist to keep the unused-key
  report meaningful.
