# Architecture Decision Records

Every change to a frozen contract (`core:model`, `core:database`, repository interfaces in
`core:data`, the canonical Supabase schema, the string-catalog key namespace) MUST be
recorded here before it merges.

---

## ADR-001 — Wave 0 contract freeze (2026-08-25)

**Status:** accepted.

The following are FROZEN as of Wave 0 completion. Wave 1+ agents change them only through
the integrator plus a new ADR here:

- `core:model`: enums (`BookingStatus`, `PaymentMethod`, `ReminderStatus`, `TxnType`,
  `ExpenseDirection`, `BookingSource`, `MemberStatus`), permission types matching
  `shared/permissions/permissions-schema.json`, and the domain model data classes.
- `core:database`: Room entities for every canonical schema table + the local-only
  `outbox` table, DAO signatures, `SamarohDatabase` (version 1, `exportSchema = true`,
  committed schema JSON under `core/database/schemas/`).
- `core:data`: repository interfaces (`BookingRepository`, `ExpensesRepository`,
  `InventoryRepository`, `BusinessRepository`, `MemberRepository`) and the sync contracts
  (`OutboxWriter`, `SyncScheduler`, `OutboxOperation`) — defined in Wave 0 so features
  never block on the sync engine implementation.
- String-catalog key namespaces (owned per feature agent; keys live ONLY in
  `samaroh-shared`, generated at build time by `generateStrings`).

New string keys within a feature's own namespace may be added freely in `samaroh-shared`.

## ADR-002 — Money as Long minor units (paise) (2026-08-25)

**Status:** accepted.

Postgres stores money as `numeric(12,2)` rupees. On Android, all money is represented as
`Long` **paise** (fields suffixed `Paise`), in both `core:model` and Room columns:

- SQLite has no decimal type; `INTEGER` paise makes `SUM()` aggregation exact
  (payments totals, party net balances) with no floating-point drift.
- `AmountFormatter` is the single paise → display-string conversion (Indian grouping).
- The sync engine (W1-E) owns the wire conversion paise ⇄ decimal rupees. Outbox
  `payload_json` written in Wave 0 carries paise values under the Postgres column names;
  W1-E must divide/multiply by 100 at the Postgrest boundary.

Inventory quantities (`numeric(10,3)`) remain `Double` — 3 decimal places is well within
double precision, and quantities are not summed for accounting purposes.

## ADR-003 — `google_accounts` synced without the token column (2026-08-25)

**Status:** accepted.

The canonical `google_accounts` table includes `refresh_token_cipher`. The Room mirror
(`GoogleAccountLinkEntity`) deliberately omits it: refresh tokens must never leave
server-side storage (spec §6 security). The client only needs email/scopes/folder/calendar
ids to render Settings and drive uploads. Sync pulls for this table must select the
non-secret columns only.

## ADR-004 — No SQLite foreign-key constraints (2026-08-25)

**Status:** accepted.

Room entities declare indices but no `@ForeignKey` constraints. The sync engine applies
pulled rows per table in arbitrary order (a child row can arrive before its parent within
a pull window), so local FK enforcement would break sync. Referential integrity is owned
by Postgres; repositories enforce app-level invariants (e.g. positive amounts).

## ADR-005 — Outbox uses an autoincrement PK (2026-08-25)

**Status:** accepted.

The `outbox` table is local-only (never synced), so the client-UUID rule does not apply.
An `INTEGER PRIMARY KEY AUTOINCREMENT` id gives collision-free, monotonic FIFO ordering:
`ORDER BY id` IS the queue order, immune to same-millisecond `created_at` ties.

## ADR-006 — Invoice contract in `core:data` (2026-08-25)

**Status:** accepted.

`InvoiceGenerator` and `InvoiceNumberAllocator` (package
`core.data.invoice`) join the Wave 0 frozen contracts so `feature:booking` (W1-A) can wire
the invoice/share actions without depending on the renderer, which `core:invoice` (W1-E)
implements (spec §4.1, §11 critical-path note — same pattern as `OutboxWriter`).

- `generateInvoicePdf(bookingId): Result<String>` — absolute path of the rendered PDF.
- `buildInvoiceText(bookingId): String` — localized plain-text receipt (share-as-text).
- Invoice numbers `{prefix}-{YYYY}-{counter:04d}` are assigned once per booking and are
  immutable afterwards (`bookings.invoice_number`); allocation is idempotent.
- All amounts are Long paise (ADR-002), rendered via `AmountFormatter` only.

## ADR-007 — Additive sync bookkeeping in `core:database` (2026-08-25, W1-E)

**Status:** accepted.

The sync engine needs local-only bookkeeping beyond the Wave-0 `outbox` table. Added as
ADDITIVE changes (no existing column/signature touched; database still version 1 —
pre-release, no installed base, exported schema regenerated):

- New tables `sync_cursors` (per-business × per-table incremental pull cursor,
  `updated_at > last_pulled_at`; business-agnostic tables use the `*` scope) and
  `sync_conflicts` (persisted LWW conflict log: entity, title, overridden fields,
  resolution `rebased`/`dropped`, acknowledged flag driving the in-app banner). Neither
  table syncs.
- New DAOs `SyncCursorDao`, `SyncConflictDao`; new `SamarohDatabase`/`DatabaseModule`
  accessors.
- Additive `OutboxDao` methods: `pendingForEntity` (LWW lookup), `rewritePayload`
  (rebase), `erroredEntries` (Settings → Sync status per-item errors).
- Additive `ExpenseAttachmentDao.byId` so pulled attachment rows preserve the Room-only
  `local_cache_path`.

Pull-cursor edge case: the incremental filter is strict (`updated_at > cursor`), so two
rows sharing the exact same `updated_at` across a 200-row page boundary could skip one
row until its next update; accepted for v1 (server bumps `updated_at` per write).

## ADR-008 — Additive sync contracts in `core:data` (2026-08-25, W1-E)

**Status:** accepted.

Two additive interfaces join the Wave-0 sync contracts in `core.data.sync`:

- `SyncStatus` (+ `SyncItemError`, `SyncConflictEntry`, `ConflictResolution`): pending
  count, per-item errors, conflict log, last sync time, banner state, `syncNow()`,
  `acknowledgeConflict()`. Implemented by `core:sync` (`RoomSyncStatus`), consumed by the
  Menu tab (Settings → Sync status) and the app-bar cloud icon (§4.4/§4.5).
- `AttachmentUploader`: the §8 attachment queue contract — the sync engine uploads an
  `expense_attachments` file to Drive BEFORE pushing its metadata row. Declared as an
  OPTIONAL Hilt binding (`@BindsOptionalOf` in `core:sync`); `core:google` (W1-F)
  provides the real Drive implementation. While unbound/unlinked, attachment ops stay
  queued with the machine-readable per-item error code
  `attachment-pending-storage-link`.

LWW semantics implemented by W1-E (§8 "rebased or dropped", never silent): a pulled row
older than the newest pending op ⇒ local wins (remote row skipped; push will carry the
local edit up). A pulled row newer ⇒ pending DELETE (or a remote tombstone) drops the
local op; a pending UPSERT is REBASED — the local field values that differ from the
remote row (audit columns excluded) are re-applied on top of it, the consolidated op is
requeued with a fresh `updated_at`, and Room gets the merged row. Both paths persist a
`sync_conflicts` entry, fire a localized notification and set the banner state. A pending
edit whose fields all match the newer remote row is simply cleared (no conflict).

Versions-catalog additions (additive): `supabase-postgrest` (supabase-kt 3.0.3) +
`ktor-client-okhttp` (Ktor 3.0.3) for the Postgrest wire, `androidx-lifecycle-process` +
`androidx-startup-runtime` for the app-foreground sync trigger (registered from the
`core:sync` manifest — no `:app` change).
## ADR-009 — W1-D additive edits: auth dependencies + invite-lookup DAO query (2026-08-25)

**Status:** accepted.

W1-D (`feature:onboarding` + `core:auth`) makes two additive-only edits outside its
exclusively-owned modules:

1. **Versions catalog** (`gradle/libs.versions.toml`): adds `io.github.jan-tennert.supabase`
   `auth-kt`/`postgrest-kt` 3.0.3, `io.ktor:ktor-client-okhttp` 3.0.3 (the supabase-kt 3.0.x
   line pairs with Ktor 3.0.x), `androidx.credentials` 1.3.0 (+ `credentials-play-services-auth`)
   and `com.google.android.libraries.identity.googleid:googleid` 1.1.1 — the §1.1 stack for
   Supabase auth/Postgrest and Sign-in with Google via Credential Manager. No existing
   entries changed.
2. **`core:database` `BusinessMemberDao`**: adds one query method
   `membershipsForEmail(email): Flow<List<BusinessMemberEntity>>` (case-insensitive
   `invited_email` match, tombstones excluded). Purely additive — no entity, schema or
   existing-signature change (DB version stays 1). Needed for pending-invite auto-detection
   in onboarding (§4.0 step 4) and reusable by the Menu Members screen.

Also note: `core:auth` gains its own `BuildConfig` fields (`SUPABASE_URL`,
`SUPABASE_ANON_KEY`, `GOOGLE_WEB_CLIENT_ID`) read from `local.properties` with safe empty
defaults, mirroring `:app` — feature/core modules must not depend on `:app`, and empty
values degrade gracefully (auth reports "not configured"; the Google button shows a
localized disabled state).
## ADR-010 — Additive booking-domain contract extensions for the reminder engine (2026-08-25)

**Status:** accepted. **Author:** W1-A (`feature:booking`).

The Wave 0 frozen contract had no persistence path for `payment_reminders` and no
one-shot queries suitable for the daily reminder worker (§4.1). Purely **additive**
extensions (no existing signature changed, no schema/version change):

- `core:database` `BookingDao`: `bookingsEndedBefore(businessId, date)` (payment-reminder
  candidate set) and `bookingsStartingOn(businessId, date)` (upcoming-event reminders).
- `core:database` `BookingPaymentDao`: `paymentsForBookings(bookingIds)` — reactive input
  for the month summary card ("Received ₹X · Pending ₹Y").
- `core:database` `PaymentReminderDao`: `remindersForBooking(bookingId)`,
  `duePendingRemindersOnce(businessId, onOrBefore)`, `byId(id)`.
- `core:data` `BookingRepository` (+ `RoomBookingRepository`, `Mappers`): mirrors of the
  above plus `saveReminder`/`reminder` — reminder writes go through Room + outbox exactly
  like every other synced table (`payment_reminders` payloads carry Long paise, ADR-002).

Rationale: reminders are synced rows (§2), so the feature layer must not talk to DAOs
directly; the repository stays the single Room+outbox write path.
## ADR-011 — Additive expenses ledger-support contracts (2026-08-25, W1-B)

**Status:** accepted.

`feature:expenses` needs queries and seams that the frozen Wave-0 contracts do not carry.
All changes are strictly ADDITIVE — no existing signature, entity, or schema changed (Room
stays at version 1; only new `@Query` methods, no entity/column changes):

- `core:database` `ExpenseDao` (new methods): `byId(id)`; `totalPaiseFlow(businessId,
  direction)` (live "You gave"/"You got" header totals); `lastEntryPerParty(businessId)`
  returning the new `PartyLastEntryRow` projection ("last entry" relative time on the
  party list).
- `core:database` `ExpenseAttachmentDao` (new method): `attachmentsForParty(partyId)` —
  one query for all ledger-row thumbnails of a party.
- `core:data` new `ExpensesLedgerRepository` (+ `RoomExpensesLedgerRepository`,
  `ExpenseTotals`, `AttachmentWithLocalState`): totals, last-entry map, single-row
  lookups, and attachment-metadata persistence (metadata row + outbox upsert/tombstone;
  the file bytes never sync — Google Drive is authoritative per §2/§4.2). The Room-only
  `local_cache_path` is exposed via `AttachmentWithLocalState`, NOT by widening the frozen
  `ExpenseAttachment` model.
- `core:data` new `AttachmentUploadQueue` contract (`enqueue(localPath, expenseId)`), same
  Wave-0 seam pattern as `OutboxWriter`/`InvoiceGenerator`: features enqueue Drive uploads
  without depending on `core:google`. Pending state = the metadata row with
  `drive_file_id IS NULL` (drives the visible pending badge). A `LocalOnlyAttachmentUploadQueue`
  placeholder is bound in the new `ExpensesLedgerModule` (own file; `DataModule` untouched);
  `core:google` (W1-F) supersedes that binding with the real Drive uploader at integration.
## ADR-012 — FIFO inventory calculator and overview queries (W1-C) (2026-08-25)

**Status:** accepted.

Additive, inventory-domain-only extensions to the Wave 0 contracts (spec §4.3):

- `core:database` `InventoryTransactionDao` gains two read-only queries (no entity or
  schema change, Room version stays 1):
  - `currentInventory(businessId)` — per-item aggregate rows (`CurrentInventoryRow`):
    stock = Σ(add) − Σ(remove); value = Σ(remaining_quantity × unit_price) over open
    `add` lots, rounded to whole paise. Mirrors the canonical Postgres helper the web
    app uses, so both clients compute identical numbers.
  - `transactionCountForItem(masterItemId)` — counts ALL transaction rows including
    tombstoned ones. Tombstoned rows still exist server-side, so they keep blocking
    master-item deletion (the can-delete rule).
- `core:data` gains a new file with `CurrentInventoryLine`, the read-side interface
  `InventoryOverviewRepository` (current-inventory flow + `canDeleteMasterItem`), and
  `FifoInventoryRepository` — a decorator over `RoomInventoryRepository` that implements
  the FIFO lot logic anticipated by the Wave 0 `InventoryRepository.recordTransaction`
  contract note:
  - `add` → `remaining_quantity` is forced to the added quantity (a new open lot);
  - `remove` → rejected when quantity exceeds open stock; otherwise consumes open `add`
    lots oldest-first, decrementing each lot's `remaining_quantity` (each touched lot is
    re-enqueued to the outbox so lot state syncs), and the remove row is stored with the
    FIFO **weighted-average unit cost** in paise and `remaining_quantity = 0`.
  - Quantities are rounded to 3 decimals (numeric(10,3) parity); per-lot costs round to
    whole paise (ADR-002).
- `DataModule` now binds `InventoryRepository` to `FifoInventoryRepository` (and adds a
  binding for `InventoryOverviewRepository`). The frozen `InventoryRepository` interface
  itself is unchanged; `RoomRepositories.kt` is untouched.
## ADR-013 — Additive `SyncStatusProvider` contract in `core:data` (2026-08-25, W1-F)

**Status:** superseded at Wave-1 integration — W1-E's richer `SyncStatus` API (ADR-008
addendum below) won the seam. The `SyncStatusProvider` contract and the `feature:menu`
fallback (`OutboxSyncStatusProvider`) were DELETED; the menu Sync-status screen consumes
`core:data`'s `SyncStatus` interface implemented by `core:sync` (`RoomSyncStatus`).

The §4.4 "Sync status" screen needs pending count / per-item errors / last-sync time, but
Wave 0 defined no read-side sync contract. W1-F adds **additive** types to
`core:data/sync/SyncStatus.kt` (`SyncStatus`, `SyncItemError`, `SyncStatusProvider`) next
to the frozen `SyncScheduler`/`OutboxWriter`. Nothing existing changed.

- `feature:menu` ships a FALLBACK implementation (`OutboxSyncStatusProvider`) that reads
  the outbox directly: pending count and errors are real, `lastSyncAt` stays null.
- **INTEGRATOR:** the real provider is a W1-E (`core:sync`) deliverable. When it lands,
  remove the `@Binds` for `OutboxSyncStatusProvider` in `feature:menu`'s `MenuModule` —
  it is the only wiring point.

## ADR-014 — `DriveUploader` contract lives in `core:google` (2026-08-25, W1-F)

**Status:** accepted.

No `AttachmentUploadQueue` contract existed in `core:data` when W1-F implemented the
Drive REST v3 uploader, so the additive `DriveUploader` interface (+ `DriveTarget`,
`DriveFileRef`, `DriveLayout` §9.1 path mapping) is defined in `core:google` itself.

- Root folder id is cached in `google_accounts.drive_root_folder_id` per §9.1.
- **INTEGRATOR:** if W1-B lands an `AttachmentUploadQueue` contract in `core:data`, its
  implementation should delegate to `DriveUploader` (queue semantics on top of this
  transport) rather than duplicating the folder/upload logic.

## ADR-015 — Calendar sync targets the primary calendar (2026-08-25, W1-F)

**Status:** superseded by ADR-046 (dedicated per-business calendar replaced the
primary-calendar push).

The task-mandated incremental scopes are `drive.file` + `calendar.events` (least
privilege). `calendar.events` can create/update/delete events but **cannot create
calendars** (that would need the full `calendar` scope). The one-way push (§4.1)
therefore writes to the linked account's **primary** calendar; `google_accounts.
calendar_id` stores `"primary"` (schema slot kept so a dedicated calendar can be adopted
later without migration). Per-device change detection (bookingId → eventId +
content fingerprint) lives in a local DataStore (`gcal_sync_state`); the synced
`bookings.gcal_event_id` column still records event ids for other devices, written
through `BookingRepository.saveBooking` (Room + outbox).

## Wave 1-F additive-change log (2026-08-25)

Non-ADR changes W1-F made outside its owned modules, all additive:

- `gradle/libs.versions.toml`: added `androidx-credentials` (+ play-services-auth
  variant) 1.3.0, `googleid` 1.1.1, `play-services-auth` 21.3.0,
  `kotlinx-coroutines-play-services`, `androidx-hilt-work`, `androidx-work-testing`.
  No existing versions changed.
- `core:google/build.gradle.kts` now mirrors :app's `local.properties` →
  `BuildConfig.GOOGLE_WEB_CLIENT_ID` pattern (a library module cannot read :app's
  BuildConfig). Empty value = localized "not configured" degradation
  (docs/google-setup.md).
- `google_accounts` link writes also enqueue an outbox upsert of the non-secret columns
  (consistent with offline-first writes; ADR-003 respected — no token column exists
  client-side).
- Device settings DataStore file **"settings"** is provided by `feature:menu`'s
  `MenuModule` (`@SettingsDataStore DataStore<Preferences>`). Contract keys (consumed by
  `feature:booking`'s reminder engine): `booking_reminder_lead_days: Set<String>`,
  `booking_reminder_style: String (notification|fullscreen)`,
  `booking_reminder_sound_uri: String`. **INTEGRATOR:** if W1-A also needs the store,
  inject this binding rather than opening the file twice (DataStore forbids two
  instances on one file).
- Theme preferences (`theme_mode`, `dynamic_color`) are written by `feature:menu`;
  **INTEGRATOR:** the app shell should read `SettingsPreferencesDataSource.settings` and
  feed `SamarohTheme(darkTheme, dynamicColor)` — W1-F must not touch `:app`.
- `feature:menu`'s Members screen embeds a clearly-marked `PermissionMatrixEditorSlot`
  placeholder; swap for `core:auth`'s `PermissionMatrixEditor` (W1-D) at merge.
- `menuGraph()` gained an optional `onOpenReports: () -> Unit = {}` parameter — the :app
  call site compiles unchanged; wire it to the reports graph when W2-A lands.
- Workers in `core:google` are plain `CoroutineWorker`s resolved via Hilt entry points,
  so no `Configuration.Provider` change in `:app` is required.

## ADR-016 — Single shared settings DataStore in `core:data` (2026-08-25, integration)

**Status:** accepted.

`feature:booking` (reminder prefs delegate) and `feature:menu`
(`SettingsPreferencesDataSource`) both opened the preferences file `"settings"` with their
own DataStore instances. Two DataStore instances on one file throw
`IllegalStateException` at runtime, so the instance itself is now a contract:
`core:data`'s `SettingsDataStoreModule` provides the ONE Hilt singleton
(`@SettingsDataStore DataStore<Preferences>`) and every consumer injects it. The key
namespace already agreed across features (`theme_mode`, `dynamic_color`,
`booking_reminder_*`); the `:app` shell adds `onboarding_complete` for first-launch
routing.

## ADR-017 — `ActiveBusinessProvider` / `CurrentUserProvider` session contract (2026-08-25, integration)

**Status:** accepted; the "first live local business" rule is superseded by ADR-113.

Every Wave-1 feature carried its own "which business / which user" assumption (booking's
owner-mode actor provider, expenses' fixture-id defaults, inventory's and menu's
first-live-business lookups). Integration unifies them behind a small ADDITIVE contract
in `core:data/session/SessionContracts.kt`:

- `ActiveBusinessProvider.activeBusiness: Flow<Business?>` — v1 single-business: the
  first live local business.
- `CurrentUserProvider.currentUserId: Flow<String?>` — null while signed out.

Implementations live in `core:auth` (`SessionActiveBusinessProvider`,
`SessionCurrentUserProvider` on top of `SessionHolder`). Signed-out/offline default is
unchanged: owner-mode on the first local business, so the app stays fully usable before
sign-in. Consumers: booking's `SessionBookingActorProvider`, expenses' `ExpensesSession`
(also the `expenses.edit` gate), all three inventory view models, and menu's
`CurrentBusinessProvider` façade.

## ADR-018 — One Drive pipeline for expense attachments (2026-08-25, integration)

**Status:** accepted.

W1-B's `AttachmentUploadQueue` (`core:data.attachments`, ADR-011) and W1-E's optional
`AttachmentUploader` (`core:data.sync`, ADR-008) genuinely overlap: both mean "upload this
expense attachment to Drive and stamp `drive_file_id`". They are unified in `core:google`:

- `DriveAttachmentUploader` implements `AttachmentUploader` using `DriveUploader`
  (§9.1 `invoices/expenses/{party}/` layout); the sync engine invokes it while draining
  the outbox (upload-before-row-push, §8) and patches `drive_file_id` into the payload
  and the local row.
- `DriveBackedAttachmentUploadQueue` implements `AttachmentUploadQueue`: callers persist
  the metadata row + outbox upsert first (contract KDoc), so `enqueue` resolves the row
  via `local_cache_path` scoped to the expense and nudges `SyncScheduler` — cheap,
  idempotent, offline-safe.
- `LocalOnlyAttachmentUploadQueue` is deprecated and unbound; both bindings live in
  `GoogleModule`.

## ADR-019 — Additive read-side reports contract (2026-08-25, W2-A)

**Status:** accepted.

The §4.4 report set needs two cross-entity range queries the Wave-0 contracts do not
carry. All changes are strictly ADDITIVE — no existing signature, entity or schema
changed (Room stays at version 1; only new `@Query` methods):

- `core:database` `BookingPaymentDao.paymentsBetween(businessId, from, to)` — live
  payments by `paid_on` in a window, independent of the paid booking's own dates.
  Cash-basis income input for the profit report (a late payment for last season's event
  counts in the month it was received).
- `core:database` `ExpenseDao.expensesBetween(businessId, from, to)` — live entries of
  every party in a window (the per-party `entriesForParty` would need one live query per
  party for the expense-summary/profit reports).
- `core:data` new `ReportsRepository` interface + `RoomReportsRepository`
  (`repository/ReportsSupport.kt`) exposing the two queries as domain-model flows, bound
  in the new `ReportsSupportModule` — same pattern as ADR-011's
  `ExpensesLedgerRepository`: a NEW interface in its own file, so no frozen contract and
  no other module's test fakes change; `DataModule` stays untouched.

Everything else `feature:reports` consumes comes from existing contracts:
`BookingRepository.bookingsBetween`/`paymentsForBookings` (revenue, dues aging,
occupancy, breakdowns, collection efficiency), `ExpensesRepository.partiesWithBalance`
(party names), and `InventoryOverviewRepository.currentInventory` (FIFO valuation).

## ADR-020 — UX-feedback wave: reminder kinds, display icon, manual invoice numbers, form-field prefs (2026-08-25)

**Status:** accepted.

Additive contract changes for the owner's UX-feedback round:

1. **`core:model` `ReminderKind`** (`payment` | `follow_up`) and
   `PaymentReminder.kind: ReminderKind = PAYMENT` marked `@Transient`: tentative-booking
   follow-up reminders reuse the `payment_reminders` row shape, discriminated by a
   LOCAL-ONLY kind. The canonical Postgres table has no such column, so the kind never
   enters outbox/sync payloads; sync pulls preserve the local value via
   `PaymentReminderDao.byId` in `LocalApplier` (exact `local_cache_path` precedent from
   ADR-007/ADR-008). Trade-off: on another device the same reminder row appears as a
   plain payment reminder — acceptable for v1 (follow-ups are dismissed engine-side when
   the booking is no longer tentative).
2. **`core:database` v2** (first real migration — pre-release installs exist now):
   `ALTER TABLE payment_reminders ADD COLUMN kind TEXT NOT NULL DEFAULT 'payment'`
   (`SamarohDatabase.MIGRATION_1_2`, wired in `DatabaseModule`; exported schema 2.json).
3. **`core:model` `Booking.displayIcon`** (+ `TENTATIVE_ICON` 👤): presentation helper —
   tentative bookings render 👤 everywhere (calendar cells/pills, agenda, card title,
   calendar-sync event title) regardless of event type; confirming reverts to the stored
   `event_icon`, which is untouched.
4. **Manual invoice numbers**: `BookingDao.countInvoiceNumberUses` +
   `BookingRepository.invoiceNumberExists(businessId, invoiceNumber, excludingBookingId)`
   — the booking form's optional manual invoice-number field validates per-business
   uniqueness before persisting. The number stays editable ONLY while
   `bookings.invoice_number` is null; once set (manually or by the allocator) it is
   frozen, and `RoomInvoiceNumberAllocator` keeps returning it without consuming a
   counter value (existing idempotence covers manual numbers).
5. **Settings DataStore keys** (device-local, shared `"settings"` file — contract like
   the `booking_reminder_*` keys): booking-form field visibility booleans
   `booking_form_show_security_deposit` (default **false**),
   `booking_form_show_source` (default true), `booking_form_show_times` (default true).
   Written by `feature:menu` (Settings → Booking form fields), read by
   `feature:booking`'s form.

## ADR-021 — Additive `recordTransactionForValue` on `InventoryOverviewRepository` (2026-08-27, inventory parity)

**Status:** accepted.

The transaction success feedback (snackbar) must surface the FIFO cost of a remove —
a value `FifoInventoryRepository.removeFifo` already computes but discarded. The frozen
`InventoryRepository.recordTransaction` contract returns `Unit`, so instead of changing
it, the W1-C-owned `InventoryOverviewRepository` (ADR-007) gains one additive method:

```kotlin
suspend fun recordTransactionForValue(txn: InventoryTransaction): Long
```

It records exactly like `recordTransaction` (which now delegates to it) and returns the
transaction's total value in **Long paise** (ADR-002): quantity × unit price for adds,
the consumed-lot FIFO cost for removes. No schema, sync, or frozen-interface change;
existing callers of `recordTransaction` are unaffected.

## ADR-022 — Human-readable Sync status entries (2026-08-27, sync-list UX)

**Status:** accepted.

Owner feedback: the pending-sync list showed raw entity/technical data. The Sync status
screen must render each outbox row as a localized human line — operation verb + entity
noun + human identifier, e.g. "Add booking — Sharma", "Update inventory item — Spoon",
"Delete booking — 28 Jan 2027" — with the technical detail (table · op · id) available
on tap/expand. Error rows get the same headline and keep their sanitized message.

Additive changes to frozen contracts:

1. `core:database` — `OutboxDao.pendingEntries(): Flow<List<OutboxEntity>>` (full queue,
   push order) and a new read-only `SyncDisplayDao` with scalar per-id lookups
   (booking customer name/start date, party/item/business/member names, attachment file
   name, expense→party id, payment→booking id/amount, reminder→booking id, date-block
   start date, txn→item id). The lookups deliberately skip the `deleted_at` filter: a
   queued delete's row is already tombstoned locally, but its name is still the best
   display identifier. No schema change — DAO only, DB version stays 2.
2. `core:data` — `SyncStatus` gains `pendingItems: Flow<List<SyncPendingItem>>` (new
   data class: outboxId, entityType, entityId, operation, payloadJson, queuedAt), and
   `SyncItemError` gains `payloadJson: String = ""` (defaulted — existing constructions
   unaffected). `RoomSyncStatus` is the only implementation.
3. Mapping lives in `feature:menu` (`SyncEntryDisplayResolver`): payload JSON is parsed
   generically (`ignoreUnknownKeys`), identifier resolution is payload-first → local Room
   row → 8-char short id. Add vs Update for upserts is derived from the payload
   timestamps: every repository creates rows with `created_at == updated_at` (single
   shared `now`) and bumps only `updated_at` on edit, so equality ⇒ Add. Payloads without
   `created_at` (business_settings, google_accounts) render as Update. Verb/noun words
   are catalog keys composed via `settings.sync.op_phrase` ("{verb} {noun}" en,
   "{noun} {verb}" hi — Hindi uses gender-neutral infinitives: "बुकिंग जोड़ना").

## ADR-023 — Item photos: dual-form `image_path` + Storage mirroring on sync (2026-08-27, web/Android parity)

**Status:** superseded by ADR-065 — the dual-form `image_path` + Storage-mirroring
scheme is retired; item photos are Drive-only, `image_path` is device-local.

**Problem.** Imported and web-added `master_items` carry `image_path` = Supabase Storage
object paths in the private `inventory-images` bucket (`{business_id}/{item_id}/{file}`);
web renders them via signed URLs. Android treated EVERY `image_path` as a local file
(`AsyncImage(model = File(path))`), so remote-only photos never rendered. Conversely,
Android-added photos stored only a device-local absolute path — pushed as-is, they were
meaningless to the web (the Wave-1 "photos stored locally, mirroring deferred" gap).

**Decision.**
1. `image_path` officially carries TWO forms, classified by prefix
   (`core:data/image/ItemImageSource.kt`): absolute local paths (`/…`, `file:`,
   `content:`) = a photo on this device not mirrored yet; anything else = a Storage
   object path.
2. **Display** (new `ItemImageResolver` interface in `core:data`, bound in `core:auth` to
   `StorageItemImageResolver`): local paths load as files; storage paths load via the
   bucket's stable AUTHENTICATED object URL (`…/object/authenticated/…`) with the current
   access token as a header. Authenticated URLs — not signed URLs — because a signed
   URL's token changes on every creation and would defeat Coil's cache keys (and creating
   one is itself a network call, so offline could not even build the request). Coil
   requests pin `memoryCacheKey`/`diskCacheKey` to the raw object path, and the app-wide
   `ImageLoader` sets `respectCacheHeaders(false)`, so once fetched a photo renders
   offline indefinitely, even signed out.
3. **Mirroring** (`ItemImageMirror` in `core:sync`, mirroring the attachment queue
   contract): before a `master_items` upsert pushes, a local `image_path` is uploaded to
   `inventory-images` at `{business_id}/{item_id}/{millis}.webp` and the payload is
   patched to the object path in the outbox AND Room. Timestamped names mean a replaced
   photo gets a NEW path — no stale caches on any platform. Transient upload failures
   keep the op queued (pending state); a vanished local file pushes `image_path = null`
   rather than blocking the entity forever. A device-local path can no longer reach the
   server.

**Contract note.** `core:data` gains the additive `image/ItemImageSource.kt` (constant,
prefix classifier, `ItemImageResolver` interface). No frozen repository interface, Room
schema or wire format changed. Known small leak: replacing/removing a photo orphans the
previous ~15 KB Storage object; acceptable for now.

## ADR-024 — Keyset sync pull, reminder cleanup pass + post-sync hooks (2026-08-27, the "so many reminders" bug)

**Status:** accepted; revised by ADR-060 (id-tiebreaker pull cursor) and ADR-064
(reminder auto-dismissal rules).

**Problem.** The pull cursor was timestamp-only (`updated_at > cursor`, one 200-row page
per step, stop when the newest timestamp equals the cursor). The 2026-08-26 booking
import stamped ALL 805 bookings and 632 payments with ONE transaction `now()` — so every
device pulled exactly 200 rows per table and could NEVER see the rest (strict `>`
excludes ties forever). The 259 in-SQL settlement payments were among the lost rows, so
the reminder engine computed `due > 0` for dozens of long-settled bookings and created
pending reminders with past `remind_on` — the "so many reminders" card. Worse, each
device created its OWN reminder row and pushed it (2 duplicates per booking, 124 rows on
the server). Two more gaps: the daily reminder worker was only scheduled on Booking-tab
entry (a fresh install that never opens the tab gets NO notifications), and reminders
pulled/settled via sync waited for the next daily 09:00 pass to be acted on.

**Decision.**
1. **Keyset pagination** (`core:sync` + `core:database`): the pull cursor is now the pair
   `(last_pulled_at, last_pulled_id)` (Room v3, additive `sync_cursors.last_pulled_id`).
   The remote query fetches rows strictly after that position in `(cursorColumn, id)`
   ascending order (`or=(ts.gt.X,and(ts.eq.X,id.gt.Y))` — verified against live
   PostgREST). A null id (legacy/pre-migration cursor, or fresh EPOCH) pulls `>=` the
   timestamp, so upgraded installs automatically re-fetch the ties they lost —
   idempotent LWW applies make that safe.
2. **Reminder cleanup pass** (`feature:booking`): `PaymentReminderPlanner.plan` keeps
   exactly ONE pending reminder per booking (earliest wins; duplicates from concurrent
   devices are dismissed), and the old "orphan" pass became `staleDismissals`, judged per
   booking: a due pending reminder is dismissed when its booking is missing, cancelled,
   soft-deleted, or has `due <= 0` — which also covers "total unknown (0)": such bookings
   never remind. It runs over ALL due pending reminders (not just locally-ended
   bookings), so reminders synced from another device clean up too.
3. **Post-sync hooks** (`core:data` additive `PostSyncHook` contract, Hilt `@IntoSet`):
   after a sync run whose pull applied rows, the engine invokes contributed hooks
   (failures swallowed). `feature:booking` contributes `ReminderPostSyncHook`: re-ensure
   the daily worker + run a full engine pass, so a fresh install's FIRST pull immediately
   registers notifications/alarms and dismisses stale reminders.
4. **Startup registration** (`feature:booking`): `BookingReminderStartupInitializer`
   (androidx.startup + ProcessLifecycleOwner, same pattern as `SyncStartupInitializer`)
   re-ensures the daily worker on every process ON_START. Notifications now also set
   `setOnlyAlertOnce(true)` so post-sync re-posting updates silently.

**Contract note.** Frozen-contract touches, all additive: `sync_cursors` column +
migration 2→3, `SyncCursorDao.cursor()` now returns the entity, `PostSyncHook` in
`core:data`. Server rows already polluted by the bug are dismissed by
`Planning/cleanup-stale-reminders.sql` (owner-run); devices also self-heal via 1+2.

## ADR-025 — Interactive square photo cropper in `core:designsystem` (2026-08-27, upload-crop parity with web)

**Status:** accepted.

**Problem.** The web app lets the user choose the crop when uploading a photo; Android
silently center-square-cropped (inventory item photos, onboarding logo) or stored the raw
picked file with no processing at all (settings business-profile logo). The owner
requires user-controlled cropping on upload for item photos and the business logo —
expense attachments are exempt (they are documents and must stay readable/uncropped).

**Decision.**
1. **Hand-rolled Compose cropper** in `core:designsystem`
   (`component/cropper/SquareImageCropper.kt`): a full-screen dialog with a fixed square
   viewport; the image is pinch-zoomed (about the gesture centroid) and panned via
   `pointerInput { detectTransformGestures }` and drawn on a `Canvas`
   (translate → scale → drawImage), with a border + rule-of-thirds grid. No third-party
   crop library: the geometry is ~100 lines of pure Kotlin (`SquareCropMath`), fully
   unit-tested, and avoids an unmaintained/heavyweight dependency.
2. **Pure geometry** (`SquareCropMath`): zoom ∈ [1, 8] over a "fill" base scale, pan
   clamped so the viewport never leaves the image, and `cropRegion` maps the viewport
   back to source pixels (always in-bounds, side ≥ 1) — so the confirmed crop is exactly
   what was on screen.
3. **Source loading** (`loadCropSourceBitmap`): bounded two-pass decode (≤~1600px longest
   side) plus EXIF upright rotation via the new `androidx.exifinterface:exifinterface`
   dependency (AndroidX, Apache-2.0, pinned 1.4.1) — an interactive cropper cannot show a
   sideways image, unlike the old blind center crop.
4. **Wiring** (picker/camera → cropper → existing WebP ≤320px pipelines):
   `feature:inventory` `ItemImageStore.compressItemImage` now takes the cropped `Bitmap`
   (was `Uri`); onboarding's camera/gallery both feed the cropper before
   `LogoProcessor.process(Bitmap)` (the `Uri` overload was removed); the settings
   business-profile logo switches to the system photo picker and now ALSO compresses to
   WebP ≤320px (it previously copied raw bytes — a fidelity fix folded into this change).
5. **Strings**: new `common.cropper.*` keys live in the shared fragment
   `strings/fragments/designsystem.{en,hi}.json` (designsystem is integrator-owned, so
   the `common.*` namespace is correct).

**Consequences.** Any future square-crop need (member avatars, event photos) reuses the
same dialog. Expense attachments intentionally keep their existing uncropped
`AttachmentCompressor` path. The stored-file formats and the sync/Storage mirroring
contracts (ADR-023) are unchanged — the cropper only decides WHICH square goes into the
existing ≤320px WebP files.

## ADR-026 — Inventory purchases count as spend in the money reports (2026-08-27, web parity)

**Status:** accepted.

**Context.** Stock bought through the Inventory tab (`add` transactions) is real money
out, but it never creates an expense ledger row, so the Expense summary and Profit
reports under-reported spend. samaroh-web shipped the fix (8dbdc17) with the shared
string key `reports.expense.inventory_purchases_label` (shared 40970d1); Android must
match.

**Decision.** Inventory `add` transactions are valued at quantity × unit price and
counted as spend in the money reports, bucketed by the month of `transaction_date` — NO
expense ledger rows are created:

1. `core:database` (additive `@Query`, Room stays at version 1):
   `InventoryTransactionDao.addTransactionsBetween(businessId, fromInclusive,
   toExclusive)` — live `add` rows of every item in a half-open Instant window
   (mirrors web's `gte`/`lt next-day` bounds).
2. `core:data` (additive method on the ADR-019 `ReportsRepository`, no other contract
   or fake changes): `inventoryPurchasesBetween(businessId, fromInclusive, toExclusive)`
   returning domain `InventoryTransaction`s; `RoomReportsRepository` gains the DAO.
3. `feature:reports` calculators (pure, unit-tested): shared
   `inventoryPurchasesByMonth(purchases, range, zone)` rounds quantity × unit-price to
   whole paise PER TRANSACTION, then sums per month. New
   `ExpenseSummaryCalculator.byMonth` returns per-month ledger ('paid' entries only,
   web-parity with `expenseSummaryByMonth`) + inventory + total; `ProfitCalculator`
   adds the month's purchases to its (net paid − received) expenses.
4. Presentation: the Expense summary chart/table become monthly (Month | Expenses |
   Inventory purchases | Total, stacked bars) and the spend-by-party breakdown moves to
   a secondary on-screen table excluded from CSV/PDF — exactly the web layout. Profit
   is unchanged visually; its expense column simply includes purchases.

**Timezone.** `transaction_date` is an Instant; months are bucketed in the device zone
(`Clock.zone` — the same zone the inventory UI uses to display transaction dates), and
the query window is [range.start 00:00, range.end+1day 00:00) in that zone. Web buckets
by the UTC date of the ISO timestamp; the two can differ around local midnight — accepted,
since each client is consistent with its own displayed dates.

**Consequences.** Expense summary totals and Profit nets now include stock purchases,
matching web. The ledger column intentionally counts 'paid' entries only (web parity)
while the per-party breakdown keeps netting paid − received, same as before.

## ADR-027 — Personal parties: `parties.business_related`, report exclusion + Personal-expenses report, total rows, machine-readable CSV (2026-08-27)

**Status:** accepted.

**Context.** Owners record spend on people unrelated to the business (family, personal
loans) in the same party ledger; those entries polluted the Expense summary and Profit
reports. Shared migration `004_party_business_flag.sql` adds
`parties.business_related boolean not null default true` server-side.

**Decision.**
1. **Contract changes (frozen, hence this ADR):**
   - `core:model` `Party` gains `@SerialName("business_related") businessRelated:
     Boolean = true` — defaulted so rows pulled from a pre-migration server decode as
     business-related, and appended last so positional constructions stay valid.
   - `core:database` v4 (`MIGRATION_3_4`): `ALTER TABLE parties ADD COLUMN
     business_related INTEGER NOT NULL DEFAULT 1`; exported schema 4.json; no DAO
     signature change (entities carry the flag through existing queries).
   - Sync wire: `business_related` rides the existing generic pipeline — outbox party
     payloads are the serialized model (`encodeDefaults = true`), so every upsert now
     carries the flag; `WireConverter` passes booleans through untouched; pulls select
     `*` and `LocalApplier` decodes via the defaulted model field.
2. **⚠️ ORDERING REQUIREMENT — server migration FIRST.** Because `encodeDefaults = true`
   puts `business_related` in EVERY party upsert payload, PostgREST rejects party pushes
   (unknown column, PGRST204) until the owner applies shared migration 004. That failure
   is non-fatal by design: the §8 push loop records a per-item error, holds only that
   party's ops (other entities keep syncing) and retries next run — self-healing once the
   migration lands. Pulls never break (select `*`). The field is deliberately NOT gated
   client-side: a gate would silently drop the personal flag on the server and let the
   two sides diverge.
3. **UX:** "Add person" is now "Add party" (shared key value change). The add-party
   screen and an edit-party dialog on the ledger get a yes/no pill "Associated with
   {business}?" (default YES); personal parties show a subtle localized "Personal" tag
   on party rows and the ledger header.
4. **Reports:** personal parties' entries are EXCLUDED from the Expense-summary and
   Profit calculators (exclusion sets computed from the live party list) and listed
   exclusively by the NEW Personal-expenses report (`ReportType.PERSONAL_EXPENSES`):
   net spend per personal party per month, date-range filter, CSV/PDF export. The two
   sides are exact complements — no entry is dropped from both.
5. **Total rows:** every tabular money report (revenue, dues aging, event types,
   sources, expense summary + its party sub-table, profit, inventory valuation, personal
   expenses) renders a final localized TOTAL row on screen, in the PDF (bold, ruled
   off) and in the CSV. Profit totals income / expense / net. Pure sums live in
   `ReportTotals` (unit-tested). Occupancy and collection are not money tables and keep
   no total row.
6. **Machine-readable CSV:** `ReportTable` gains `totalRow` plus CSV-only `csvRows` /
   `csvTotalRow`; the CSV export writes plain unformatted amounts (decimal rupees, two
   decimals, no ₹, no grouping — `CsvValues.rupees`) and ISO dates/months so spreadsheet
   apps parse them as numbers/dates. On-screen and PDF keep `AmountFormatter`/localized
   dates unchanged.

## ADR-028 — Party edit/delete parity: cascade tombstone + `ChipRow` scrollable filter pills (2026-08-27)

**Status:** accepted.

**Context.** The ledger's edit affordance only toggled ADR-027's business flag, and there
was no way to delete a party at all. Separately, the owner's Profit-report screenshot
showed the date-preset chip row WRAPPING on narrow screens — the last "Custom" pill was
squashed to one character per line. Both fixes touch frozen contracts, hence this ADR.

**Decision.**
1. **Party edit parity.** The ledger's edit-party dialog now carries the full add-party
   form: name (trimmed, deduped case/whitespace-insensitively against the business's
   other live parties via `FuzzyNameMatcher.normalize`, excluding the party itself),
   optional phone, and the ADR-027 business/personal pill. Saves go through the existing
   `ExpensesRepository.saveParty` (UPSERT outbox row). Gate: `expenses.edit` OR
   `expenses.manage_parties` (owners always pass) — `ExpensesSession.canManageParties`.
2. **Party delete = cascade tombstone.** ADDITIVE contract methods (frozen files):
   - `core:database` `ExpenseDao.liveForParty(partyId)` and
     `ExpenseAttachmentDao.liveForParty(partyId)` — one-shot live rows of a party.
   - `core:data` `ExpensesLedgerRepository.deletePartyCascade(partyId): List<String>` —
     tombstones children first (attachments → expenses → party), enqueues one outbox
     DELETE per row (id + `deleted_at` payload, same shape the sync engine already
     pushes), and returns the `local_cache_path` of every tombstoned attachment; the
     ViewModel deletes those on-device files. Attachments with a `drive_file_id` only
     get their metadata tombstoned — Drive-side purge is out of scope pre-OAuth.
   The server needs no new endpoint: the cascade is N ordinary tombstones in FIFO outbox
   order (children before parents mirrors the FK order). Gate: `expenses.delete`
   (`ExpensesSession.canDeleteParties`); the confirmation dialog warns that all entries
   and attached bills die too (`expenses.party.delete_confirm_*` keys), and the UI
   navigates back to the party list after `PartyLedgerEvent.PartyDeleted`.
3. **`ChipRow` in `core:designsystem`.** One reusable horizontally scrollable, never
   wrapping quick-filter row (`Row` + `horizontalScroll`, 8dp spacing, optional
   `contentPadding` INSIDE the scroll area so edge padding scrolls with content, and a
   `chip_row` test tag). Swapped in everywhere chips form a quick-filter row: report
   date presets, theme + backup-frequency chips (Settings), reminder lead-day chips,
   booking status/follow-up/source chips, payment-method chips (record-payment sheet),
   permission preset chips and the business-related yes/no pill. NOT converted:
   `MasterlistScreen` duplicate suggestions (already a `LazyRow`), 2-option
   `SegmentedButton` toggles (fixed-width by design), and lone `AssistChip` badges.

## ADR-029 — Events view windowing + `isSyncing` + inventory master-item gate (2026-08-27)

**Status:** accepted.

**Context.** Three same-day features touch frozen contracts additively: (1) the Booking
calendar gains an "Events view" — the month grid swaps for a FULL agenda list of every
booking, grouped by date and anchored at today, which must not eagerly load a
multi-year booking history; (2) the app-bar cloud icon must visibly animate while a
sync run executes, but `SyncStatus` exposed no "running right now" signal (only queue
counts); (3) the item-detail screen gains the Masterlist's edit/delete affordances,
which need the same permission gate.

**Decision.**
1. **Windowed events agenda.** ADDITIVE contract methods (frozen files):
   - `core:database` `BookingDao.minStartDate/maxStartDate(businessId)` — `MIN`/`MAX`
     over live rows (ISO-8601 TEXT compares chronologically).
   - `core:data` `BookingRepository.bookingDateBounds(businessId): ClosedRange<LocalDate>?`
     — earliest..latest live start date, null when the business has no bookings.
   The agenda reuses the existing `bookingsBetween` overlap query over a window that
   starts today-centred (−2/+4 months, `EventsAgenda.initialWindow`) and grows in
   6-month steps when the LazyColumn nears an edge, CLAMPED to the date bounds — so
   scrolling reaches every booking without ever querying empty decades or loading 800
   rows up front. Keys (`d:<date>` / `b:<id>`) keep the viewport stable when older
   items are prepended. The toggle lives in the calendar's existing overflow menu
   (label flips Month view ⇄ Events view, `booking.calendar.*_view` keys) and persists
   per device via the shared settings DataStore (`booking_calendar_events_view` —
   device UI state, never synced). Tapping a row opens the SAME booking-card sheet;
   the `detail` flow now falls back to `bookingRepository.booking(id)` for rows
   outside the shown month.
2. **`SyncStatus.isSyncing`** (ADDITIVE on the frozen `core:data` sync contract): true
   while a sync run (push+pull) executes. Implementation: a `core:sync` `SyncRunState`
   singleton the `SyncWorker` raises around `SyncEngine.runSync()` (try/finally so a
   crash never leaves it stuck; WorkManager serializes the unique work so a boolean
   suffices). The app-bar `SyncCloudIcon` spins the `CloudSync` glyph (1.2s linear
   rotation) while `isSyncing`; with reduced motion on, a static badge dot appears
   instead (§6 motion policy).
3. **`InventorySession.canManageMasterItems`** (`feature:inventory`, ExpensesSession
   pattern): owners always pass, else `inventory.manage_master_items` OR
   `inventory.edit`; signed-out/offline stays owner-mode (true). Gates the Masterlist
   FAB + row edit/delete AND the new item-detail overflow (Edit item / Delete item),
   which reuses the extracted `MasterItemEditorDialog`/`MasterItemDeleteDialogs` —
   identical dup validation, unit dropdown, photo crop and the
   delete-blocked-if-transactions rule; a confirmed delete pops back from the detail
   screen.

**Consequences.** Web/sync are unaffected (no schema/wire change). The events window
resets to today's anchor on process death (per-device UI state only). `isSyncing` is
process-local by design — a run on another device shows up via pulled data, not the
spinner.

## ADR-030 — Booking colour: `bookings.color` palette key end-to-end (2026-08-27)

**Status:** accepted.

**Context.** Owners want to colour-code bookings (Google-Calendar-style) so the month
grid tells events apart at a glance. This touches the frozen contracts (model, Room,
sync wire) plus the shared schema (migration 005) and palette
(`shared/booking-colors.json`, 16 curated swatches with an AA-checked `on_hex` each).

**Decision.**
1. **Contract (additive).** `Booking.color: String?` (`@SerialName("color")`, default
   null) — a palette KEY (e.g. `peacock`), never a raw hex, so palette tweaks restyle
   history and unknown keys degrade to the default look. Room v4→v5
   (`MIGRATION_4_5`: `ALTER TABLE bookings ADD COLUMN color TEXT`, exported schema
   5.json); both entity⇄model mappers carry it. NULL = the default themed
   (tertiary-container) look.
2. **Sync wire.** No wire special-casing: `encodeDefaults = true` puts `color` in every
   booking upsert payload, `WireConverter` passes non-money/non-enum keys through
   untouched, pulls select `*` and decode via the defaulted model field.
   **⚠️ ORDERING — server migration 005 FIRST** (same PGRST204 self-healing behaviour
   as ADR-027's party flag): until the owner applies shared migration 005, PostgREST
   rejects booking pushes (unknown column); the §8 push loop records a per-item error,
   holds only those ops and retries next run. Pulls never break. The field is
   deliberately NOT gated client-side — a gate would silently drop colours server-side.
   Verified empirically on 2026-08-27: the live project still returns
   `42703 column bookings.color does not exist` — 005 NOT yet applied.
3. **Palette loading.** `shared/booking-colors.json` is copied into `feature:booking`'s
   generated assets at build time (`copyBookingColors`, same single-source-of-truth
   pattern as event-types.json). `BookingColorsProvider : BookingColorCatalog` parses
   `{key, hex, on_hex, label_key}`; label keys resolve to generated string resources;
   entries with unrecognized keys are dropped (forward compatibility).
4. **Form.** Add + edit get a "Colour" row (`booking.form.color`): a Default swatch
   (null — slash + outline, the standard "no colour" vocabulary) followed by the 16
   swatches, 4 per row. Each swatch is a ≥48dp `Role.RadioButton` target whose
   contentDescription is the localized colour name; the selected swatch carries a 3dp
   primary ring plus a check mark tinted with the palette's `on_hex`.
5. **Rendering.** Month cell FILL uses the booking's colour only when EXACTLY ONE live
   booking covers the date AND it is firm (confirmed/completed — tentative never
   colours; it keeps the amber outline + 👤 regardless). Multi-booking days keep the
   default tertiary-container fill (no winner ambiguity). The date number on a coloured
   cell uses the palette's `on_hex` (every pair ≥ 4.5:1 AA). Agenda rows (month agenda
   + events view) show a small leading colour dot (decorative — text carries the
   information); the booking card shows a 14dp dot announcing the localized colour name.
   `CalendarMonthMapper.Day.fillColorKey` keeps the choice pure and unit-tested.

**Consequences.** Web should mirror the single-booking-fill / multi-default rule for
consistent cross-platform reading. Old app versions ignore the column entirely (Room
copy untouched pre-migration; model decode drops unknown keys server-side is N/A since
pulls map by model fields). A booking coloured with a FUTURE palette key renders the
default look here instead of crashing.

## ADR-031 — Per-event-type default booking colours (fallback chain) (2026-08-27)

**Status:** accepted; §2 ("custom is never coloured") removed by ADR-032 §6.

**Context.** With ADR-030 only explicitly coloured bookings stand out; most owners never
pick a colour, so the month grid stays monochrome. `shared/event-types.json` now maps
each built-in type to a `booking-colors.json` key (wedding → tomato, engagement →
flamingo, tilak → tangerine, room_booking → blueberry, birthday → banana, anniversary →
sage, custom → grape), with a documented cross-app resolution contract.

**Decision.**
1. **Fallback chain**, applied EVERYWHERE a booking's colour renders (month cell fill —
   single-firm-booking rule unchanged — agenda/events dots, booking-card dot):
   explicit `bookings.color` → the event type's default colour → the standard themed
   look. `BookingColorFallback` (feature:booking domain) is the single resolver; a key
   that doesn't resolve in the palette falls THROUGH to the next step (future palette
   keys degrade gracefully). `CalendarMonthMapper.map` takes the resolver as a pure
   `(Booking) -> String?` parameter so the mapper stays Android-free and unit-tested.
2. **Custom stays themed.** Free-text event types (and the literal `custom` key a
   blank custom label stores) get NO type default on Android — the shared file's
   `custom: grape` is parsed but deliberately ignored by
   `EventTypeCatalog.defaultColorKeyFor` — an uncoloured custom booking keeps the
   themed (tertiary-container/purple) look unless explicitly coloured.
3. **Stored data unchanged.** `bookings.color` NULL still means "follow the type";
   nothing is backfilled, no schema/wire change. Retinting a type in the shared file
   restyles every uncoloured booking of that type, past and future.
4. **Form.** While no explicit colour is chosen, the picker highlights the current
   type's default swatch with a SECONDARY ring (distinct from the primary
   selection ring + check) announcing "Default — follows event type"
   (`booking.color.follows_type`). Picking a swatch stores an explicit key; picking
   Default stores null. Changing the event type moves the highlight live.

**Consequences.** Wedding/engagement/tilak/… bookings are now tell-apart-at-a-glance by
default; the web app should apply the same chain (contract documented in the shared
file's `$comment`). Old app versions simply keep the themed look for uncoloured
bookings (they never read the type colour). Tentative bookings remain never coloured
on the grid (amber outline + 👤 rule unchanged).

## ADR-032 — DB-backed event-type presets + manage screen (2026-08-28)

**Status:** accepted.

**Context.** Event types were 7 hard-coded entries in `shared/event-types.json`
(localized per-locale via catalog keys). Users want their OWN types; shared migration
006 introduces the per-business `event_types` table (`label`/`icon` plain-text user
data, `color` a booking-colors key, `sort_order`, soft delete, partial unique index on
live labels) and seeds every EXISTING business with the 7 built-ins in English (see
shared docs/event-type-presets.md). This ADR wires the Android side end-to-end and
touches the frozen contracts throughout.

**Decision.**
1. **Contract (additive).** `core:model EventType` mirrors the table; Room v5→v6
   (`MIGRATION_5_6`: CREATE TABLE `event_types` + business/sort index, exported schema
   6.json; deliberately NOT seeded — see 4). `EventTypeDao` +
   `core:data EventTypeRepository` (`presets` flow in sort order, save/delete via
   Room+outbox, case-insensitive `labelInUse` duplicate check — stricter than the
   server's case-sensitive index, `seedDefaults`).
2. **Sync wire.** `event_types` joins `SyncTables.ALL` (business-scoped, no
   money/enum fields) + a `LocalApplier` case. **⚠️ ORDERING — server migration 006
   FIRST**, with the ADR-030 self-healing philosophy extended to PULLS: a missing
   table is a PostgREST *rejection* on the table's pull, and the engine previously let
   that abort the whole run — `pullTableGuarded` now drops ONLY that table's pull for
   the run (pushes already held per-item), so everything else keeps syncing until 006
   lands. Verified empirically on 2026-08-28 against the live project (see report).
3. **Seeding (client-side, creation only).** Businesses created AFTER 006 are seeded
   by the creating client: `seedDefaults` inserts the 7 template entries from
   `event-types.json` (copied into core:data assets at build time) — **in ENGLISH**
   (labels resolved from the catalog with an English-forced configuration context).
   Chosen over current-locale seeding for cross-client uniformity with the server
   migration's rows and a locale-independent "Custom" row (see 5). `seedDefaults` is a
   no-op when the business has ANY `event_types` row, live or tombstoned — existing
   businesses (server-seeded) are never reseeded, and a user who deletes every preset
   stays at zero. Callers: onboarding create-business + the e2e fixture.
4. **Room migration does NOT seed.** A pre-006 device upgrade gets the rows from the
   server pull (the migration seeded them there); seeding locally too would duplicate
   (different client ids, same labels → server unique-index rejects on push).
5. **Booking form.** The dropdown lists the business's LIVE presets (sort order) plus
   the always-available free-text Custom entry. A preset normalized-named `custom` (the
   seeded "Custom" row) is REPRESENTED by that free-text entry rather than listed —
   never two Custom rows. Selection is `EventTypeChoice` (Preset | Custom); a save
   records the preset's CURRENT `label` + `icon` into `bookings.event_type`/`event_icon`
   — **snapshot semantics**: renaming/deleting a preset never rewrites old bookings
   (unit-tested). Editing a legacy booking whose `event_type` is a built-in KEY
   normalizes to the matching preset (saving re-records the label — an upgrade, not a
   bulk rewrite). New-booking default: the "wedding"-normalized preset, else the first.
6. **Colour fallback (revises ADR-031).** The type-default step of the chain now
   resolves from the business's PRESET rows: `EventTypePresets.defaultColorKeyFor`
   matches `booking.event_type` against live preset labels NORMALIZED (trim, lowercase,
   spaces→underscores) so legacy keys (`room_booking`) match their seeded row
   (`Room Booking`) and follow the user's recolouring; no match → themed purple.
   ADR-031's "custom is never coloured" special case is REMOVED: the literal
   `custom`/"Custom" now matches the Custom preset row (seeded grape) like any other —
   presets are uniformly the single colour source; free-text labels stay themed unless
   the user creates a same-named preset. `BookingColorFallback` takes
   `presets: List<EventType>`; the static catalog's `defaultColorKey` is gone
   (`event-types.json`'s `color` is now only the seed template value).
   `EventTypeCatalog` (renamed entry type `BuiltInEventType`) remains solely to
   localize legacy key-recorded bookings.
7. **Cross-feature moves.** The palette catalog (`BookingColor*`) moved
   feature:booking → `core:data.color`, and the 16-swatch picker generalized into
   `core:designsystem ColorSwatchPicker` (+ `parseHexColor`), because feature:menu
   needs both and feature modules never depend on each other.
8. **Manage screen.** Menu → Settings → "Event types", row + screen gated on owner or
   `settings.manage_business` (mirrors the server's write RLS). List = icon + label +
   colour dot in sort order; tap to edit; add/edit dialog = label (duplicate-validated,
   case-insensitive) + emoji text field (same vocabulary as the booking form's custom
   emoji) + the shared swatch picker (Default = themed); delete is SOFT with a
   confirmation stating old bookings keep their recorded type; reorder via up/down
   arrows swapping adjacent `sort_order` values (each swap pushes both rows).

**Consequences.** The picker is finally user-shaped; renaming "Wedding" retints and
relabels only FUTURE bookings (recorded ones are historical facts). An offline pre-006
business that never syncs has no preset rows — the form still works via the Custom
entry, and the manage screen can build a set from scratch. Web must apply the same
normalized-label colour contract for consistent cross-platform reading.

## ADR-033 — Android App Links for samaroh-web URLs (2026-08-28)

**Status:** accepted.

**Decision.** `https://samaroh-web.vercel.app/…` URLs open in the app via an
`android:autoVerify` VIEW/DEFAULT/BROWSABLE intent-filter on `MainActivity`
(now `launchMode="singleTask"` so warm links arrive through `onNewIntent`
instead of stacking shell instances).

1. **Parser.** `app/applink/AppLink.parse(path)` (pure Kotlin, unit-tested) maps the
   web path to a sealed `AppLink`: the `/{locale}` prefix (`en|hi`) is stripped; then
   `/booking` → Booking tab (calendar), `/expenses[/{partyId}]` → Expenses tab
   (ledger when the id exists locally), `/inventory[/masterlist]` → Inventory tab
   (masterlist toggle), `/menu` → Menu, `/menu/settings…` → Settings,
   `/menu/reports` → Reports; unknown/root/malformed → Booking.
2. **Routing.** Reuses the reminder-notification deep-link plumbing: MainActivity holds
   a `pendingAppLink` Compose state (cold start `onCreate`, warm `onNewIntent`);
   `SamarohApp` navigates to the tab with the bottom-bar pattern and hands sub-targets
   to the feature graphs via ADDITIVE default parameters (`expensesGraph(partyIdToOpen)`,
   `inventoryGraph(openMasterlist)`, `menuGraph(openSettings)`) with consumed-callbacks —
   the same contract-preserving shape `bookingGraph(bookingIdToOpen)` established.
3. **Graceful unknown ids.** `ExpensesDeepLinkViewModel.partyExists()` gates the ledger
   navigation; a stale/foreign party id lands on the party list.
4. **Verification.** autoVerify needs the web deploy to serve
   `https://samaroh-web.vercel.app/.well-known/assetlinks.json` with this package +
   signing-cert fingerprints (debug AND release). After it is live, re-check on device:
   `adb shell pm verify-app-links --re-verify com.itsluminous.samaroh` then
   `adb shell pm get-app-links com.itsluminous.samaroh` (expect `verified`).

**Consequences.** Web links shared over WhatsApp etc. open natively for app users; the
locale segment never overrides the in-app language preference. New web sections need a
parser case (defaulting to Booking until added).

## ADR-034 — Non-translatable catalog entries; launch-first UPI donate (2026-08-28)

**Status:** accepted.

**Context.** On real Android 11+ devices the About screen's Donate-via-UPI row showed
the "no UPI app" toast despite many installed UPI apps. `UpiDonate` pre-checked
`intent.resolveActivity(packageManager)` and bailed when it returned `null` — and
package visibility filters PackageManager query results on real devices even with the
app's manifest `<queries><intent>` declaration for the `upi` scheme (OEM builds filter
aggressively; `MATCH_DEFAULT_ONLY` resolution is fragile with multiple handlers). The
pre-check was the bug: `startActivity` itself is exempt from package-visibility
restrictions, so the launch would have succeeded.

**Decision (donate launch).** No PackageManager pre-check and no `createChooser`
(a chooser always resolves, so it can never signal "no app"): fire the plain
`ACTION_VIEW upi://pay…` intent and treat `ActivityNotFoundException` as the single
authoritative no-UPI-app signal (localized toast). With several UPI apps installed the
system shows its own disambiguation sheet. The manifest `<queries>` block is removed —
nothing queries other packages anymore.

**Decision (catalog contract).** The shared string-catalog entry shape gains an
optional `"translatable": false` flag for data-like values (URIs, technical
identifiers) that must never be localized:

1. Such entries live ONLY in the canonical `en` catalog/fragment; key parity excludes
   them, and an entry for one in `hi` (or any locale) is a hard validation error — a
   silently-ignored translation would drift from the canonical value.
2. `gen-android.mjs` emits them once, in default `values/strings.xml`, with
   `translatable="false"` (plus `formatted="false"` when the value carries a literal
   `%`, e.g. percent-encoding); every locale falls back to it.
3. `gen-web.mjs` copies the `en` value into every locale's messages file.
4. Plurals cannot be non-translatable.

First entries: `menu.about.donate_upi_uri` (the full UPI deep link — payee VPA, payee
name, percent-encoded note; previously Kotlin constants) and
`menu.about.source_code_url`. `CatalogTestSupport`/`CatalogKeyParityTest` mirror the
contract; fixture-driven pipeline tests live in the shared repo
(`scripts/test-catalogs.mjs`).

**Consequences.** The donate flow works wherever a UPI app is installed regardless of
package-visibility behavior; URIs are single-sourced in the shared catalog for both
platforms and can never be "translated" into broken links.

## ADR-035 — Icon-free PDF invoices (2026-08-28)

**Status:** accepted.

**Context.** The PDF event block printed `{icon} {EventType}` (e.g. `💒 Wedding`).
Emoji glyphs render inconsistently across PDF fonts and viewers — often as tofu or
mismatched monochrome glyphs — so the owner asked for icon-free PDF output.

**Decision.** The PDF renderer prints only the localized event-type label; the event
icon emoji no longer appears anywhere in the PDF. The shared layout contract
(`shared/invoice/layout-spec.md` §3 + Localization) now states "no event icons/emoji in
PDF output" for BOTH renderers (Android + web). The icon is UNCHANGED everywhere else:
app UI (calendar cells, booking cards, formatted titles), Google Calendar event titles,
and the plain-text receipt (plain text renders emoji fine; it goes through a share
intent, not a PDF font). `PdfInvoiceRendererContentTest` pins the contract by recording
`drawText` calls (LEGACY-graphics shadow) and asserting no surrogate pairs in en + hi;
`InvoiceTextBuilderTest` pins that the text receipt still carries the icon.

**Consequences.** Regenerated invoices for existing bookings lose the emoji (cosmetic
only; the invoice number is unchanged). The web renderer must apply the same spec change.

## ADR-036 — Outbox enqueue triggers a debounced sync (2026-08-28)

**Status:** accepted (see 2026-09-08 amendment in Consequences).

**Context.** Sync ran only on: connectivity-gated WorkManager requests, the 15-minute
periodic job, app launch/foreground resume, sign-in, and explicit "Sync now" /
per-feature `requestImmediateSync()` calls (only `feature:booking` and a few other spots
wired those). An edit made mid-session in any other feature sat in the outbox — the
cloud badge showed pending items until the user backgrounded the app, tapped Sync now,
or the periodic job fired. Owner question: "why don't changes sync right away?"

**Decision.** Additive `SyncScheduler.requestSyncOnLocalChange()` (default: delegates to
`requestImmediateSync()`, so fakes/simple impls stay valid). `RoomOutboxWriter.enqueue`
calls it after EVERY outbox insert, so all features get push-within-seconds for free —
no per-ViewModel wiring. The WorkManager implementation is a trailing debounce: unique
one-shot work (`samaroh-sync-on-change`) with a 3 s initial delay and
`ExistingWorkPolicy.REPLACE` — a burst of edits collapses into ONE run ~3 s after the
last write; a write landing while a change-sync is RUNNING replaces (cancels +
reschedules) it, so nothing is silently dropped (the engine is cancellation-safe:
idempotent remote upserts, outbox rows removed only after a successful push). No
`setExpedited` — WorkManager forbids expedited work with an initial delay, and a plain
request runs promptly while the app is foregrounded (it is: the user just edited). The
CONNECTED constraint means offline edits simply stay queued, exactly as before.

**Loop safety.** A sync run can never re-trigger itself: the engine applies pulled rows
via DAO upserts (`LocalApplier`) and drains/rewrites the queue via `OutboxDao` directly —
neither path goes through `OutboxWriter`, the only place the trigger lives.

**Consequences.** Existing `requestImmediateSync()` call sites in ViewModels are now
redundant but harmless (KEEP on a separate unique chain) and are left in place. The
15-minute periodic job remains the safety net for pull-side freshness.

**Amendment (2026-09-08, with ADR-067):** the 13 per-ViewModel nudges immediately
following repository writes (booking form, booking calendar, event types) were removed —
the enqueue trigger covers them. Link-flow nudges (AddEntry/PartyLedger: a fresh Drive
scope must move pending uploads NOW), `PaymentReminderActionReceiver`, and onboarding
sign-in/invite pulls stay: those are not post-write nudges.

## ADR-037 — Explicit invite accept for existing accounts (2026-08-28)

**Status:** accepted.

**Context.** The §3 invite flow only auto-activated memberships via a trigger on
`auth.users` INSERT (new signups). For a user whose auth account PRE-DATED the invite,
nothing ever linked `user_id`, and the consolidated RLS baseline (002) let a user read
`business_members` only where `user_id = auth.uid()` and update rows only as the owner —
so the invitee could neither SEE nor ACCEPT their own invitation; the join screen listed
nothing and the accept button was a pure client-side navigation that never activated the
membership (every `has_perm` check then failed and the business stayed invisible).

**Decision.** Shared migration 004 (server): a `BEFORE INSERT` trigger on
`business_members` links `user_id` when the invited email already has an auth account
(status stays `invited` — acceptance is an explicit user action on the join screen,
spec §4.0 step 4), invited-self SELECT policies (membership row + business name), a
self-activation UPDATE policy plus a guard trigger pinning the only permitted non-owner
change to `invited → active` on the caller's own row (owner-set fields immutable), and a
backfill for pre-existing invited rows. Client (additive contract change):
`MembershipRefresher.activateInvite(memberId)` performs the server-side activation and
applies the result to Room; `OnboardingViewModel.acceptInvite` only proceeds to
LINK_GOOGLE on confirmed activation and surfaces `onboarding.join.accept_failed`
otherwise. Signup auto-activation (spec §3) is unchanged — `activateInvite` treats an
already-active-for-me row as success, so the two paths cannot race into an error.

**Consequences.** Joining a business requires connectivity (acceptance is meaningless
offline — RLS gates all business data anyway). Existing-account invitees get an explicit
accept step; brand-new signups continue to skip it via server auto-activation.

## ADR-038 — Permission-gated bottom nav + hidden write affordances (2026-08-28)

**Status:** accepted.

**What.** Two-layer UI enforcement of the §3 permission object (owner requirement:
members must not *see* affordances they cannot use — hide, never grey):

1. **Tab level.** `app`'s `NavPermissions.visibleTabRoutes(isOwner, permissions)` maps
   `booking.view`/`expenses.view`/`inventory.view` to bottom-nav tabs; the Menu tab is
   unconditional. `MainViewModel.visibleTabs` recomputes reactively from
   `PermissionGuard` (null until the first emission — the shell waits, avoiding a
   flash of tabs that then vanish; signed-out/no-business keeps the owner-mode
   default of all tabs). The start destination is the *first visible* tab (Booking
   unless hidden), and a `LaunchedEffect` redirects to the first visible tab whenever
   a sync recompute revokes the module the user is currently on.
2. **Affordance level (additive session gates).** `InventorySession.canRecordTransactions`
   (`inventory.create`) hides the stock screen's record-transaction FAB and the item
   detail's Add/Remove buttons. `ExpensesSession.canCreateEntries` (`expenses.create`)
   hides the ledger's You gave/You got buttons; `canDeleteEntries` (`expenses.delete`)
   splits the entry menu so Edit needs `expenses.edit` and Delete needs
   `expenses.delete` independently. Booking's pending-confirmations card is hidden
   without `booking.record_payment`, the tentative follow-up card without
   `booking.edit` (its Cancel action additionally needs `booking.delete`).

**Why.** RLS already blocks the writes server-side, but viewers were shown dead or
error-producing buttons, and members without a module's `view` permission still got
the tab (empty/erroring). Postgres RLS remains the authoritative layer; this is §3
layer 2 only.

## ADR-039 — Per-module `view_amounts` masking + booking audit-line fix (2026-08-28)

**Status:** accepted.

**What.** The §3 permission object gains one key per money-bearing module —
`booking.view_amounts`, `expenses.view_amounts`, `inventory.view_amounts`,
`reports.view_amounts` (schema shared@d2c30b8) — the ONE exception to the
absent-defaults-false rule: **absent = TRUE** (pre-existing permission objects keep
showing amounts; Viewer/Staff/Manager presets leave it true; owners toggle it off per
member via the matrix editor's new "View amounts" row, which appears automatically from
the JSON projection). `MemberPermissions` mirrors this with `viewAmounts: Boolean = true`
(`@SerialName("view_amounts")`); Room's converter and the sync payload round-trip it
losslessly either way.

**Enforcement is presentation-layer masking, designed once in `core:designsystem`:**
`AmountText` gains a `masked` mode rendering `AmountFormatter.MASKED` (₹••• — symbol-only,
no catalog key) with a localized "Amount hidden" accessibility label
(`auth.permissions.amount_hidden_a11y`) and no money-in/out tone (the color would leak the
sign). Sessions expose `canViewAmounts` per module (`ExpensesSession`/`InventorySession`
flows, booking's `BookingActor.permissions.viewAmounts`, reports' home/detail states):

- **Booking** — month summary card (Received/Pending), card total/deposit/paid/due,
  payment-history rows, pending-confirmation reminder texts and the WhatsApp reminder
  prefill all mask; invoice generation is *blocked* (button hidden) without
  `booking.view_amounts` — an invoice IS the amounts. `record_payment` without
  `view_amounts` is deliberately left orthogonal: granting that mix is the owner's call.
- **Expenses** — gave/got totals, party net balances, entry amounts and balance-after
  chips mask.
- **Inventory** — stock total values, item total value, transaction values, unit prices
  and the FIFO-cost snackbar mask; quantities stay visible.
- **Reports** — `reports.view_amounts = false` hides MONEY reports entirely from the
  reports home (revenue, dues aging, event types, sources, expense summary, profit,
  inventory valuation, personal expenses); occupancy and collection-days — counts and
  durations — stay. The report *detail* gate also denies money reports, covering
  revoke-while-open. Simplest coherent rule: a money report without its figures is
  meaningless, and per-cell masking of charts/CSV/PDF exports would be leaky.

**Honest caveat.** This is presentation-layer only: the amounts still sync to the
member's device (Room rows are unchanged; Supabase RLS row-level policies are unchanged —
RLS filters rows, not columns). A determined employee can read the local database. Real
secrecy requires revoking the module's `view` permission (no rows at all); `view_amounts`
is a workplace-courtesy screen, not a security boundary.

**Audit-line fix (bundled).** The booking card's "Added by {name} on {date}" showed the
CURRENT user's name — `BookingCalendarScreen` passed `actor.displayName` (the active
session's actor) as `creatorName`, so every viewer saw themselves as the creator. The
`detail` flow now resolves the creator from `bookings.created_by` → `MemberRepository
.memberForUser().displayName`, falling back to `Business.ownerName` when `created_by` is
the owner (owners may lack a member row locally) and to the localized
`booking.card.audit_added_unknown_member` ("a member") when unknown.

## ADR-040 — Sign-out wipes all session-scoped local data (2026-08-30)

**Status:** accepted.

**What.** The Menu identity row gains a sign-out icon (right side, `ExplainableIcon`,
Logout glyph) shown only while a session exists — offline/owner-mode ("Not signed in")
has no icon. Tapping it opens a confirmation dialog: when `SyncStatus.pendingCount > 0`
the body is the ICU plural `menu.sign_out.confirm_message_pending` ("N changes not yet
synced will be lost…"), otherwise the plain `menu.sign_out.confirm_message`. Confirming
runs, in order: (1) `SessionHolder.signOut()` — hardened in `SupabaseAuthManager` to
`clearSession()` locally when the server-side revoke fails offline; (2) the new
`core:data` **`SignOutCleaner.clearAll()`** (additive session contract); (3) a one-shot
`SignedOut` event the app shell answers by navigating to the onboarding **sign-in step**
(`ONBOARDING_SIGN_IN_ROUTE`, new optional `startAtSignIn` nav arg — the device already
has a chosen language) with `popUpTo(0)`, so back cannot return to signed-in UI.

**Local-data decision.** Sign-out clears the ENTIRE Room database
(`clearAllTables()`: business data, outbox, sync cursors, conflict log, Google link
rows), resets the `onboarding_complete` flag (a restart lands on onboarding, not on
empty tabs in owner mode), and clears every module-contributed `SessionScopedStore`
(Hilt `@IntoSet`, same pattern as ADR-024's `PostSyncHook`): `core:sync` wipes the
sync-meta DataStore (last-sync time), `core:google` wipes the per-device gcal push-state
DataStore. This is the simplest CORRECT behavior for a shared device: the next sign-in
— any account — re-pulls from the server from cursor zero, and the previous user's data
never leaks to the next one. The cost is deliberate: **unsynced outbox changes are
discarded**, which is exactly what the dialog's pending-count warning surfaces before
the user commits. Device-level preferences (theme, language, reminder settings, form
toggles) are kept — they carry no user data. Scheduled WorkManager sync runs are not
cancelled: a post-sign-out run finds an empty outbox and an anon client (RLS filters
every read to nothing) and no-ops.

## ADR-041 — Marker event types (`event_types.kind`) (2026-09-02)

**Status:** accepted.

**Context.** Owners record auspicious days (Lagan, Tilak) as "bookings" purely to see
them highlighted on the calendar — they have no customer, no payments, and pollute the
event-type report. The shared schema adds `event_types.kind text not null default
'booking' check (kind in ('booking','marker'))` (shared@0baf15e: baseline 001, idempotent
`scripts/alter-event-type-kind.sql` for the live DB, seed template flags lagan/tilak as
markers). This ADR wires the Android side end-to-end; it touches the frozen contracts.

**Decision.**
1. **Contract (additive).** `core:model EventTypeKind` (BOOKING|MARKER, wire lowercase);
   `EventType.kind` defaulted to BOOKING so rows pulled from a server WITHOUT the column
   decode unchanged (same additive-column pattern as ADR-027/030). Unlike the other
   enums, `fromWire` is TOLERANT (unknown → BOOKING): a future kind value degrades to
   the ordinary treatment instead of failing. Room v6→v7 (`MIGRATION_6_7`: `ALTER TABLE
   event_types ADD COLUMN kind TEXT NOT NULL DEFAULT 'booking'`, exported schema 7.json);
   converter stores the wire string.
2. **Sync wire.** `event_types` gains `enumFields = setOf("kind")` — local payloads carry
   the serial name ("MARKER"), the wire the lowercase check-constraint value ("marker").
   **⚠️ ORDERING — server column FIRST** (ADR-030 philosophy): until the owner applies
   the shared ALTER script, PostgREST rejects event-type pushes (PGRST204 unknown
   column) — the §8 push loop holds ONLY those ops per-item and retries; pulls never
   break (defaulted decode). Deliberately NOT gated client-side.
3. **Kind resolution is normalized-label matching** — `core:model EventTypeKinds`
   (normalize + kindFor + isMarker), the exact contract `EventTypePresets` (ADR-032)
   established for colours, hoisted to core:model because feature:reports needs it too
   and feature modules never depend on each other (`EventTypePresets.normalize` now
   delegates). A booking matching NO live preset is always a real booking — free-text
   types and tombstoned presets are never silently demoted to markers.
4. **Seeding.** `EventTypeSeed`/`AssetEventTypeSeedTemplate` carry the template's `kind`
   (absent → booking); the label map gains the template's `lagan`/`muh_dikhayi` keys
   (previously skipped for lack of a catalog string — both keys exist now).
5. **Calendar precedence.** `CalendarMonthMapper.map` gains a pure
   `isMarker: (Booking) -> Boolean` parameter: on a date covered by BOTH real and
   marker bookings the CELL uses only the real bookings (icons, names, firm/tentative
   treatment, single-booking colour fill); marker-only dates keep the marker's own
   icon/colour. The day sheet (`bookingsOn`) still lists everything — precedence is a
   cell-rendering rule, not a data filter.
6. **Manage screen.** The add/edit dialog gains a "Used for" pill row
   (`settings.event_types.kind_*`, same FilterChip vocabulary as the booking form's
   Confirmed/Tentative) with a helper line under the marker pill; list rows show a
   subtle `booking.marker.badge` chip on marker presets.
7. **Analytics.** `EventTypeBreakdownCalculator` excludes bookings resolving to a
   marker-kind preset (count AND revenue) and reports `excludesMarkers` so the report
   detail shows the `reports.event_types.marker_note` footnote only when something was
   actually dropped. Only the event-type breakdown changes: the other money reports
   (revenue, dues, profit…) aggregate payments/amounts, which marker bookings simply
   don't have — and a marker with an accidental amount still appearing there is the
   honest behaviour.

**Consequences.** Web should mirror the precedence + exclusion rules. Old app versions
ignore the column (defaulted decode; Room untouched pre-migration). Deleting a marker
preset makes its old bookings count again — acceptable: the preset is the single source
of kind truth, mirroring how recolouring works.

## ADR-042 — Menu tab is a nested nav graph (bottom-bar highlight fix) (2026-09-02)

**Status:** accepted.

**What.** The bottom bar's selected state already used `currentDestination.hierarchy`
matching, but Reports and the app-bar Sync-status screen were registered as ROOT-level
destinations (siblings of the four tabs), so their hierarchy contained no tab route and
NO tab highlighted while on them. Fix: the Menu tab is now a `navigation()` graph
(`MENU_TAB_ROUTE`, start destination `MENU_ROUTE`) containing `menuGraph` + `reportsGraph`
+ `syncStatusGraph`; `NavPermissions`/`MainViewModel`/App-Link routing use the graph
route (navigating to a graph route lands on its start destination, and the §3
first-visible-tab / revocation redirects work unchanged). Selection is extracted into
the pure `NavTabSelection.selectedTab(hierarchyRoutes, tabRoutes)` (unit-tested) used by
both the bar and the permission-revocation currentTab probe. The other three tabs need
no graph: their subscreens live in feature-internal NavHosts, so the root destination —
and therefore the hierarchy match — never changes there; the Menu tab's own nested
NavHost subscreens (Settings/Members/About) were likewise already covered.

**Consequence.** Opening Sync status from the app-bar cloud icon on any tab now
highlights Menu — correct: it IS a Menu subscreen, and back returns to the previous tab.

## ADR-043 — Contextual notification permissions + status rows (2026-09-02)

**Status:** accepted; the notification-permission request point moved by ADR-044 §5.

**Context (honest audit).** `POST_NOTIFICATIONS` was declared in the manifest but NEVER
requested at runtime: on Android 13+ (every modern device) the permission starts denied,
`BookingNotifier`/`ConflictNotifier` silently no-op behind their `canNotify()` guards,
and every reminder notification — payment confirmations, follow-ups, upcoming-event
alerts, the full-screen alarm style — was silently dropped. Additionally, on Android 14+
the full-screen-intent grant (`canUseFullScreenIntent`) can be off for sideloaded apps
(the notification downgrades to heads-up), and on Android 12+ the exact-alarm grant can
be revoked (the alarm falls back to inexact). Only the in-app pending-confirmations card
actually worked.

**Decision (spec §6: optional, in-context, fully usable when denied).**
1. **Contextual requests, never at launch.** The system POST_NOTIFICATIONS dialog fires
   (a) after saving a booking — the first moment reminders matter — and (b) on opening
   Settings → Booking reminders. Denial changes nothing; the OS itself stops the dialog
   after repeated denials.
2. **Status rows.** Settings → Booking reminders gains a "Reminder permissions" section
   driven by the pure, unit-tested `ReminderPermissionsStatus`: a Notifications row
   (state via `areNotificationsEnabled()`, covering both the runtime permission and
   channel/app-level blocks) always; Full-screen-reminders (API 34+,
   `canUseFullScreenIntent()`) and Exact-time-alarms (API 31+,
   `canScheduleExactAlarms()`) rows only while the ALARM style is selected. Denied rows
   show the consequence in words plus an "Allow" fix button deep-linking to the matching
   system screen (`ACTION_APP_NOTIFICATION_SETTINGS`,
   `ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT`, `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`);
   states re-read on every resume so returning from Settings refreshes immediately.
3. **No behaviour change for denied users** — notification posting keeps its silent
   no-op guards; the in-app cards remain the reliable path (§4.1).

## ADR-044 — Markers carry no payment surface; form-open notification recheck (2026-09-02)

**Status:** accepted.

**Context.** ADR-041 made marker-kind presets (Lagan, Tilak) first-class, but marker
BOOKINGS still rendered the full payment surface: the card showed Total/Paid/Due ₹0
rows, record-payment/invoice actions, the form offered amount fields, and — in edge
cases where a marker row carried money (preset flipped to marker after creation, or a
row from an older client) — the month summary counted it and the reminder engine could
create payment reminders for it. Separately, ADR-043's contextual POST_NOTIFICATIONS
request fired only AFTER saving a booking, so a user who opened the form but had
notifications disabled learned nothing until the save moment.

**Decision.**
1. **Card.** `BookingDetail` gains `isMarker` (resolved via `EventTypeKinds.isMarker`
   against the live presets, same normalized-label contract as everywhere). A marker
   card hides Total/Deposit/Paid/Due, the payment-history section, and the
   record-payment, invoice AND WhatsApp actions — the share text is specifically a
   payment REMINDER quoting the due, meaningless for a marker. Customer, dates, status
   chip, audit line, edit and cancel remain.
2. **Summary + confirmations.** The month summary's Received/Pending exclude marker
   bookings (and their payments) entirely; the pending-payment-confirmations card
   filters marker bookings too (belt — see 4).
3. **Form.** `BookingFormState.isMarkerType` (live, from the current selection —
   including a free-text label that normalizes onto a marker preset). While true the
   form hides Total amount / Security deposit / Advance / auto-Due; invoice number,
   source, colour, notes, dates, customer and status STAY (the owner's complaint was
   amounts; an invoice number or source may still be meaningful bookkeeping). Hidden
   fields keep their typed text — switching the type back restores the values; only a
   SAVE with a marker selected forces `total`/`deposit` to 0 and skips the advance
   payment row.
4. **Reminder engine.** Marker bookings are filtered OUT of payment planning
   (`bookingsEndedBefore` minus markers) and `PaymentReminderPlanner.staleDismissals`
   gains an `isMarker` predicate, so a pending payment reminder whose booking now
   resolves to a marker is dismissed on the next daily/post-sync pass. UPCOMING-event
   reminders still fire for markers — a Lagan day is exactly the kind of event the
   owner wants to be reminded of. Agenda/events rows never had a payment chip (they
   show the booking STATUS), and money reports aggregate amounts/payments that markers
   don't have (ADR-041 §7) — both verified, no change.
5. **Notification recheck on form OPEN (moves ADR-043's request point).** Opening the
   add/edit form re-checks POST_NOTIFICATIONS via the pure, unit-tested
   `NotificationPermissionGate`: prompt when API 33+, notifications disabled, and
   (never requested before OR `shouldShowRequestPermissionRationale` is true — i.e. a
   system dialog can still actually appear). A per-device "requested once" flag
   (`booking_notification_permission_requested`, shared settings DataStore via
   `NotificationPromptPrefs`) disambiguates Android's tri-state rationale: requested
   before + no rationale = permanently denied → stay silent forever; the Settings →
   Booking reminders status rows (ADR-043 §2) remain that user's fix path. The
   post-save request is REMOVED (the same form was just open — asking twice in one
   flow is the nagging §6 forbids).

**Consequences.** A marker with legacy money keeps its payment rows in Room (nothing is
deleted); they are simply invisible and uncounted until the type changes back — then
everything reappears, mirroring ADR-041's "the preset is the single source of kind
truth". Web should mirror the same card/summary/reminder exclusions.

## ADR-045 — Reminder style honored by every reminder kind + Test button (2026-09-03)

**Status:** accepted.

**Context (the "full-screen popup shows a normal notification" report).** Three
candidate causes were investigated on an API 35 emulator:

- **(a) Android 14+ full-screen-intent grant.** When `canUseFullScreenIntent()` is
  false the OS silently demotes the full-screen notification to a heads-up. ADR-043's
  status row + deep link exist and work, but the row was quiet (small error-colored
  caption + text button) and nothing warned at the moment of demotion.
- **(b) Android DESIGN, not a bug.** While the device is ON and UNLOCKED the system
  deliberately shows a full-screen-intent notification as a heads-up banner; the
  activity takes over only when the screen is off/locked. An owner testing with the
  phone in hand always sees "a normal notification" — expectation mismatch.
- **(c) Style not applied at fire time.** REAL BUG: only the UPCOMING-EVENT pass read
  `booking_reminder_style`; payment confirmations and tentative-booking follow-ups
  ALWAYS posted plain notifications regardless of the selected style. An owner who
  chose "Full-screen popup" and then received a (payment) reminder as a plain
  notification had no way to tell the kinds apart.

**Decision.**
1. **Every reminder kind honors the style.** `ReminderEngine.runDailyPass` resolves
   the prefs ONCE and passes style+sound to all three passes.
   `postPaymentReminder`/`postFollowUpReminder` take `style`/`soundUri` (no defaults —
   the compiler forces every call site to decide) and, for FULLSCREEN, attach a
   full-screen intent to a generalized `FullScreenReminderActivity` (new body-text
   variant) with MAX priority, ALARM category and the chosen sound (per-sound payment
   channel variant, same immutable-channel workaround as upcoming). Payment/follow-up
   full-screen notifications post directly from the 09:00 pass — no extra alarm hop —
   while upcoming keeps its exact-alarm path.
2. **Cross-feature test-fire contract (additive).** New `core:data` interface
   `reminders.ReminderTestFirer` — implemented by `feature:booking`'s
   `BookingReminderTestFirer`, consumed by `feature:menu` (same pattern as
   `SyncStatus`). A "Test" button beside the style selector fires ONE sample reminder
   through the EXACT production pipeline: Simple → `postUpcomingReminder`; Full-screen
   → `UpcomingReminderAlarmReceiver.scheduleExactAt(now + 3 s)` so the sample travels
   the identical AlarmManager → receiver → full-screen-notification path (the 3 s also
   let the owner lock the screen and see the true takeover).
3. **No silent demotion on test.** Pure `ReminderPermissionsStatus.blocksFullScreenTest`
   gates the button: full-screen style + API 34+ + grant off → a fix-it dialog
   deep-linking to `ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT` instead of a test that
   quietly lies.
4. **Expectation-setting copy + loud rows.** A localized hint under the style options
   states the system behavior (screen on → banner; screen off/locked → takeover), and
   DENIED permission rows are loud: error-container background, warning icon, filled
   Allow button.

**Consequences.** The full-screen style now means "alarm-style for ALL booking
reminders", matching what the owner expected. Post-sync re-posts keep
`setOnlyAlertOnce`, so style changes re-render quietly. Verdict on the report:
(c) fixed in code; (b) documented in-product; (a) made loud and test-guarded.

## ADR-046 — Dedicated "Samaroh" calendar, prompt calendar pushes, duplicate repair (2026-09-06)

**Status:** accepted. Supersedes ADR-015's "primary calendar" decision; extends the
frozen sync contract additively (`LocalMutationListener`).

**Context (three owner reports).**
1. *Calendar events lag hours behind booking changes.* The only calendar triggers were
   a 6-hour periodic and an enable-time one-shot; booking mutations never enqueued the
   calendar worker (the ADR-036 debounce only fed the DATA sync).
2. *Events land on the primary calendar.* ADR-015 chose `primary` because
   `calendar.events` cannot create calendars. Google now offers
   `https://www.googleapis.com/auth/calendar.app.created` — "Make secondary Google
   calendars, and see, create, change, and delete events on them" (scope table, updated
   2026-08) — which removes exactly that blocker with least privilege.
3. *An edit produced a second event.* Root causes found in the old engine:
   - the planner keyed ONLY on the device-local fingerprint store and ignored the
     synced `bookings.gcal_event_id`; any state miss (sign-out wipe ADR-040, reinstall,
     an interrupted pass, a second device) re-CREATED already-pushed events;
   - the state-store write in the engine's `finally` ran in a cancelled coroutine
     context when WorkManager cancelled the worker (REPLACE/constraint loss), throwing
     and LOSING the just-pushed event ids;
   - the enable-time one-shot and the periodic's immediate first run could execute the
     engine concurrently over the same empty state (double bulk-push), and
     disable-cleanup shared the one-shot's unique work name, so a pending cleanup
     silently swallowed (KEEP) the enable-time push — the "enable did nothing" race.

**Decision.**
1. **Prompt pushes via the outbox path.** New `core:data` contract
   `LocalMutationListener` (multibound set, notified by `RoomOutboxWriter` after every
   enqueue — same moment as the ADR-036 debounce nudge; listener failures never fail
   the write). `core:google` contributes `BookingMutationCalendarTrigger`: mutations of
   `bookings`/`booking_payments` for a gcal-enabled business enqueue a DEBOUNCED
   calendar one-shot (3 s, REPLACE, own unique work name). Create/edit/cancel/delete
   and payment changes now reach Google Calendar within seconds.
2. **Dedicated calendar.** Link-time scopes become `drive.file` + `calendar.events` +
   `calendar.app.created`. With the new scope granted, the engine finds-or-creates the
   "Samaroh" calendar: the SYNCED `google_accounts.calendar_id` is the cross-device
   registry (the scope has no calendar-list access); a cached id is verified and
   re-created if the user deleted the calendar. On the first pass after the grant the
   engine MIGRATES recorded primary-calendar events via `events.move` (ids preserved;
   delete+recreate fallback on 403) and deletes stray app-created events left on
   primary — matched by the new extended-property marker or the localized
   "Managed by Samaroh" description line (en+hi), never touching other events.
   Accounts still on the legacy grant keep pushing to primary (graceful fallback); the
   silent token fetch falls back to the legacy scope set, and Settings shows a
   localized re-link hint (`settings.gcal.relink_hint`).
3. **Duplicate-proofing.** Every pushed event carries private extended properties
   (`samarohBookingId`, `samarohManaged=1`). The planner ADOPTS a booking whose state
   entry is missing but whose synced `gcal_event_id` is set — planned as an update of
   that event, never a create; an update whose event vanished (404/410) re-creates it.
   Engine passes are serialized by an in-process mutex; the state store write is
   `NonCancellable`; disable-cleanup got its own unique work name and enabling cancels
   any pending cleanup. A repair pass (only on passes that created/adopted) lists
   managed events by extended property and deletes any second event claiming an
   already-recorded booking.

**Consequences.** `google_accounts.calendar_id` changes are outbox-synced (they always
were on link; now also when the engine sets them). The engine no longer checks
`GoogleServicesConfig.isConfigured` (the worker gates it) so it stays unit-testable.
Owner action required once per Google Cloud project: add `calendar.app.created` under
Google Auth Platform → Data Access, then re-link in Settings.

## ADR-047 — Rich calendar event description, PATCH updates, remote-pull calendar trigger (2026-09-06)

**Status:** accepted. Extends ADR-046 additively (`RemoteChangeListener` in the frozen
sync contract; `GcalEventMapper` description/fingerprint format).

**Context (three owner reports).**
1. *The event description shows only amounts.* The owner wants the booking's full
   picture in Google Calendar — customer, phone, event type, status, all amounts,
   invoice number, source and notes — without opening the app.
2. *Everything is on one line.* The old `settings.gcal.event_description` key rendered
   `Total · Paid · Due` in a single line.
3. *Another member's edit doesn't reach my calendar.* The ADR-046 trigger rides the
   OUTBOX (`LocalMutationListener`), which only local mutations touch. A booking edited
   by another member arrives via the sync PULL (`LocalApplier` writes DAOs directly) and
   the calendar only caught up on the 6-hour periodic.

**Decision.**
1. **Rich multi-line description.** `GcalEventMapper.description` renders one field per
   line — customer name, phone (when set), event type, status, total, security deposit,
   advance paid, due, invoice number (when assigned), source (when set), notes
   (verbatim, LAST before the footer) and the localized "Managed by Samaroh" footer.
   Labels reuse the existing `booking.*` catalog keys; the only new key is
   `settings.gcal.description_line` (`"{label}: {value}"`). Amounts render via
   `AmountFormatter` (Indian grouping, ADR-002). Locale = the app's current locale at
   push time.
2. **One-time re-push via a fingerprint format version.** The push fingerprint now
   includes every description-visible field (phone, invoice number, source, notes) plus
   a `FORMAT_VERSION` salt. Bumping the version invalidates every stored fingerprint at
   once, so the next pass re-pushes each recorded event exactly ONCE — as an UPDATE of
   the recorded event id (planner update path / ADR-046 adoption), never a create, so
   the format migration cannot duplicate events.
3. **Updates PATCH.** `RestCalendarService.updateEvent` sends PATCH (via
   `X-HTTP-Method-Override` on POST — `HttpURLConnection` cannot send PATCH natively)
   instead of PUT: a full-resource PUT clears writable fields the body omits (user-set
   reminders, colour); PATCH touches only the app-owned fields. The event body nulls
   the unused start/end date variant explicitly so timed ↔ all-day switches still clear
   the stale pair under PATCH semantics.
4. **Remote-pull calendar trigger.** New additive `core:data` contract
   `RemoteChangeListener` (multibound set, `@Multibinds` default empty): after a sync
   run whose pull applied rows, `SyncEngine` reports the applied business-scoped tables
   as `table → business ids`; listener failures never fail the run. `core:google`
   contributes `RemoteBookingCalendarTrigger`: applied `bookings`/`booking_payments`
   for a gcal-enabled business enqueue the SAME debounced calendar one-shot as the
   local trigger. Remote edits now reach the calendar within one sync cycle.

**Loop convergence (the gcal_event_id write cycle).** The calendar engine records
pushed event ids on the booking row (`recordEventId` → outbox UPSERT). That write
re-enters BOTH triggers: locally via `LocalMutationListener`, and — after the server
echoes the row — via the pull → `RemoteChangeListener`. The cycle converges because the
fingerprint deliberately EXCLUDES `gcal_event_id` and the audit timestamps: the
follow-up pass plans empty and returns before any network call or write, so no new
mutation is produced and the chain stops (one free no-op pass per echo, debounce
collapses bursts). Guarded by `CalendarSyncEngineTest's convergence test` (bounded-runs assertion)
and a mapper test pinning fingerprint stability across `gcalEventId` changes; a comment
on `GcalEventMapper.fingerprint` forbids adding either field.

**Consequences.** Existing events get one PATCH re-push with the new description after
this build first syncs. `settings.gcal.event_description` is no longer referenced by
Android (kept in the catalog for the web track). The sync engine's constructor gains a
multibound set — Hilt injects it automatically; tests default it empty.

## ADR-048 — Per-business calendar named after the business (2026-09-06)

**Status:** accepted. Refines ADR-046's dedicated-calendar decision; additive column on
`business_settings` (frozen contract; shared baseline + `scripts/alter-gcal-calendar-id.sql`).

**Context (owner report).** The dedicated calendar is named "Samaroh" (a localized
catalog key). The owner wants it named after HIS BUSINESS ("Four Season Marriage Hall")
— the calendar represents the venue, not the app. Structurally, calendar sync is
enabled PER BUSINESS (`business_settings.gcal_sync_enabled`) but ADR-046 stored the
calendar id PER USER (`google_accounts.calendar_id`): one calendar per Google account,
shared by every business — wrong unit, and no way to give two businesses two names.

**Decision.**
1. **Registry moves to the business.** New synced column
   `business_settings.gcal_calendar_id` (Room v8 `MIGRATION_7_8`; shared baseline
   001 edit for fresh databases + owner-run `scripts/alter-gcal-calendar-id.sql` for
   the live one). `google_accounts.calendar_id` is DEPRECATED as a push target: it
   remains the no-scope primary fallback, the legacy-adoption source, and a mirror
   (first business only) so servers without the new column still sync a registry.
   Until the owner applies the alter, PostgREST rejects `business_settings` pushes
   (PGRST204) — held per-item and retried, the ADR-027/030 self-healing pattern;
   pulls select `*` and decode via the defaulted model field.
2. **Find-or-create per enabled business; name = business name.** The engine resolves
   the target per business: registered id → verify + keep; else adopt the legacy
   ADR-046 calendar (first business to sync claims it — an id already claimed by
   another business is not stolen; that business creates its own and MIGRATES its
   recorded events over, `events.move`, no stray cleanup on a shared source); else
   create fresh (+ ADR-046 primary migration). Blank business name falls back to the
   localized "Samaroh".
3. **Renames.** The owner's existing "Samaroh" calendar is renamed to the business
   name via `calendars.patch` — VERIFIED authorized under `calendar.app.created`
   (Calendars: patch scope table). A 403 falls back to create-new + migrate (ADR-046
   shape). Later business-name edits re-title the calendar: `businesses` joins both
   calendar triggers (outbox + remote pull, the row id IS the business id — the sync
   engine now also reports applied `businesses` rows to `RemoteChangeListener`s), and
   the engine checks a device-local last-set-name cache (`GcalSyncStateStore`) so a
   no-op pass still makes ZERO calendar HTTP (the ADR-047 free-echo invariant holds);
   a stale cache costs one GET+PATCH pass. Multi-business: every enabled business gets
   its own calendar, each carrying its own name.

**Convergence.** The engine's `gcal_calendar_id` write goes through the outbox and
echoes back like any row, but neither trigger lists `business_settings`, so registry
writes never re-fire a pass (tested); the rename pass converges because the name cache
equals the business name after one PATCH (tested: rename happens once, third pass free).

**Consequences.** Owner action once: run `scripts/alter-gcal-calendar-id.sql` in the
Supabase SQL editor (until then the registry also rides the google_accounts mirror).
`settings_gcal_calendar_name` stays as the blank-name fallback only.

## ADR-049 — Attachment-import fix, real link-Google prompt, calendar skip when unlinked (2026-09-06)

**Status:** accepted. Field-evidence-driven (owner phone capture 2026-09-06); additive —
no frozen-contract changes.

**Context (field evidence).** (a) EVERY image attachment failed with "Couldn't add that
file" and ZERO logcat: `AttachmentCompressor.compressImage` null-checked the return of
the `inJustDecodeBounds` pass, which is null BY CONTRACT on device — the elvis fired on
every image (gallery AND camera). Unit tests stayed green because legacy Robolectric
shadows return a Bitmap from that pass. (b) The post-save "connect Google" dialog was a
stub: link status hardcoded `false`, Connect just dismissed. (c) On a device whose
signed-in user has no local Google link, EVERY booking mutation burned the calendar
worker's full 5 retries on `DriveNotAvailableException` — a permanent local state, with
a stack trace per attempt.

**Decision.**
1. **Bounds pass never null-checks the decode result** (only the stream open); prepare
   failures now leave a `SamarohAttach` logcat breadcrumb. Compressor/add-entry tests run
   under `@GraphicsMode(NATIVE)` so Robolectric decodes like a device — the faithful
   regression for this whole class of bug.
2. **`feature:expenses` gains a `core:google` dependency** (precedent: `feature:menu`)
   to complete the §4.2 prompt: `AddEntryViewModel` reads real
   `GoogleAccountLinker.linkState` (prompt only on `NotLinked`; `NotConfigured` finishes
   quietly), and Connect runs the full link flow in place — account picker, incremental
   scope-consent sheet, then a data-sync nudge so queued uploads start immediately.
   The ledger's pending badge switches to a "link your Google account" hint (CloudOff)
   while unlinked. New keys `expenses.ledger.pending_upload_unlinked`,
   `expenses.google_prompt.link_failed`.
3. **Calendar worker verdict semantics:** `DriveNotAvailableException` (not signed in /
   no link row / no silent token) maps to a quiet SUCCESS-skip (one info line), not
   retry/failure — retrying cannot succeed, and both link flows kick a fresh push on
   success while the 6-hour periodic covers the rest. Transient faults keep
   retry-with-backoff up to 5 attempts (`CalendarSyncWorker.resolveFailure`, unit-tested).

**Consequences.** Attachments import again (root cause of the field bug); unlinked users
get an actionable path to Drive storage instead of a dead-end dialog; booking mutations
on unlinked devices cost one log line instead of five stack traces. Emulator-verified:
booking create/cancel → debounced push → skip → `Worker result SUCCESS`; remote pull
trigger unchanged.

## ADR-050 — Shared image-compression levels, EXIF-upright attachments, honest attachment errors (2026-09-06)

**Status:** accepted; quality constants made user-tunable by ADR-053, the item-photo
default changed by ADR-056. Owner-directed picker/compression upgrade; additive — no
frozen-contract changes. Extends ADR-025 (cropper) and ADR-049 (attachment fix).

**Context.** Four call sites each hard-coded their own scale-and-encode: expense
attachments (JPEG 85/2048, `AttachmentCompressor`), inventory item photos (WebP 80/320,
`ItemImageStore`), the onboarding logo (`LogoProcessor`) and a fourth, INLINE duplicate
in `BusinessProfileViewModel`. The owner wants compression to be a per-use-case
argument: **~10% compression for invoice/bill attachments** (they must stay readable)
and **~50% for inventory item images** (rendered as small thumbnails). Separately, the
attachment image path decoded without EXIF rotation (camera JPEGs stored sideways —
the gap ADR-025 fixed only for the cropper), errors collapsed "too large" into
"couldn't read", and a missing camera app crashed the capture buttons.

**Decision.**
1. **One shared pipeline in `core:designsystem`** (`imaging/`): `CompressionSpec`
   (quality, longest-side cap, JPEG/WebP) + `ImageCompression` (power-of-two subsample →
   exact scale → encode; never upscales) + `decodeUprightImage` (bounded two-pass decode
   + EXIF upright rotation, reporting `rotationDegrees`/`wasDownsized`). The cropper's
   `loadCropSourceBitmap` is now a thin wrapper over the same decoder. Precedent for
   non-composable shared code in designsystem: the ADR-025 cropper geometry.
2. **Levels are arguments, named per use-case.** The owner's "~N% compression" maps to
   encoder `quality = 100 − N`; dimension caps are per use-case and unchanged:

   | Use case | Spec | Quality | Max side | Format |
   |---|---|---|---|---|
   | Invoice/bill image attachment | `DocumentLight` | 90 | 2048px | JPEG |
   | Inventory item photo | `ItemPhoto` | 50 | 320px | WebP |
   | Business logo (onboarding + settings) | `Logo` | 85 | 320px | WebP |
   | PDF attachment | — | copied byte-identical (bounded) | — | — |

   Interpretation: for item photos the ≤320px WebP dimensions already do the heavy
   byte-saving, so the ~50% level is applied as ENCODER QUALITY 50 at those dimensions
   (unit test pins the ordering: item output < a light encode of the same pixels).
   Invoices go from quality 85 → 90 (lighter touch than before — readability first).
   The logo keeps its existing treatment; `BusinessProfileViewModel`'s inline duplicate
   now rides the same shared call.
3. **EXIF everywhere.** `AttachmentCompressor` decodes through `decodeUprightImage`,
   so camera/gallery invoices store upright (regression test writes a rotated JPEG and
   asserts swapped output dimensions). Item photos/logos were already upright via the
   cropper's decode; that decode is now the same code path.
4. **Keep-original-when-smaller.** When re-encoding an image would not shrink it (an
   already-efficient small image) AND nothing had to change (no downsize, no rotation),
   the original bytes are copied verbatim with their original mime — attachments never
   get bigger or lossier for no reason.
5. **Honest attachment errors + bounded copies.** Document (PDF) attachments are
   size-checked up-front via the provider-declared size and streamed through a bounded
   copy (25 MB cap, memory O(buffer)); over-cap picks return `TooLarge`, rendered as a
   dedicated snackbar (`expenses.entry.attach_too_large`) distinct from `Unreadable`
   ("couldn't add"). Capture buttons catch `ActivityNotFoundException` and show
   `common.camera_missing` instead of crashing on camera-less devices.
6. **Crop policy unchanged, now explicit.** Item photos and the business logo keep the
   ADR-025 interactive SQUARE crop (their storage/rendering is square). Invoices/bills
   are documents: they attach DIRECTLY with no crop step — not even an optional one —
   because readability is the point and the preview thumb + remove affordance already
   covers "wrong pick". Square-cropping a bill destroys it; a free-form crop editor is
   scope without evidence of need.

**Consequences.** Any future image use-case picks (or adds) a named `CompressionSpec`
instead of copy-pasting encode code; quality/size questions are answered in one file.
Attachment imports are upright, honestly refused when oversized, and never bloated by a
pointless re-encode. Tests for the levels/EXIF/crop-policy run under
`@GraphicsMode(NATIVE)` (the ADR-049 lesson — legacy shadows lie about codecs). Stored
formats and the sync/Drive mirroring contracts (ADR-023) are unchanged.

## ADR-051 — Sync-noise fixes: no-op re-apply guard, calendar cancellation semantics (2026-09-06)

**Status:** accepted. Field-evidence-driven (owner phone logcat + Room capture
2026-09-06); additive `byId` DAO queries on the frozen `core:database` contract.

**Context (two live-log defects).**
1. *"debounced calendar push requested" on EVERY sync run.* Filtered logcat showed the
   line firing on every run alongside `pushed=0 pulled=11 itemErrors=1` (the held
   business_settings PGRST204 item, ADR-048 pending alter). The push retry itself was
   innocent — push failures/rewrites go through `OutboxDao` directly, never
   `RoomOutboxWriter`, so `LocalMutationListener`s never see them, and neither calendar
   trigger lists `business_settings`. The real leak was the PULL: Room persists the
   keyset cursor (`sync_cursors.last_pulled_at`) as epoch MILLIS while Postgres
   `timestamptz` compares at microseconds, so `updated_at > cursor` re-matched every
   table's boundary row on every run (≈11 tables ⇒ `pulled=11` forever). Each re-served
   identical row counted as "applied", so `appliedTables` always contained
   `bookings`/`businesses` and `RemoteBookingCalendarTrigger` enqueued a calendar push
   per sync run; the spurious "applied" count also re-ran every `PostSyncHook`.
2. *"calendar sync attempt 0 failed" + `JobCancellationException` WARN.* The on-change
   one-shot used REPLACE: a new debounced request cancelled an in-flight worker, and the
   engine's `runCatching` captured the coroutine's `CancellationException` into its
   `Result`, which `resolveFailure` WARN-logged and retried as if the pass had failed —
   noise plus a wasted retry, against structured-concurrency rules.

**Decision.**
1. **One timestamp precision — millis.** `WireConverter.parseTimestamp` truncates to
   millis (the precision Room stores); in-memory entities, LWW comparisons and cursors
   now agree with persistence.
2. **No-op re-apply guard.** `LocalApplier.apply` returns whether the row CHANGED Room:
   the incoming entity is compared (data-class equality) against the stored row and an
   identical row skips the write. The engine counts only changed rows as applied, so
   boundary re-pulls no longer feed `appliedTables`, the remote-change listeners or the
   post-sync hooks. The boundary rows are still re-FETCHED each run (≤1 per table,
   cheap, self-limiting) — fixing that would need sub-ms cursor storage (schema change)
   for no observable win. Additive `byId` lookups added to the seven DAOs that lacked
   one (frozen contract, additive per ADR-001).
3. **Cancellation is not failure.** `CalendarSyncEngine.syncBusiness`/`disable` rethrow
   `CancellationException` out of `runCatching` (`rethrowCancellation()`), and
   `CalendarSyncWorker.resolveFailure` rethrows it defensively — a cancelled pass is
   recorded by WorkManager as cancelled, never WARN-logged or retried. The
   `NonCancellable` state-store write (ADR-046) still persists partial progress first.
4. **On-change policy REPLACE → APPEND_OR_REPLACE.** An in-flight calendar pass now
   completes and the new request chains after it instead of being killed mid-run
   (ADR-046's mutex already serializes engine passes; the chained follow-up plans empty
   and makes zero HTTP per the ADR-047 free-echo invariant). A failed/cancelled
   predecessor is replaced, not inherited. The 3 s initial delay still debounces bursts
   while the request is pending.

**Consequences.** Steady-state sync runs report `pulled=0` and stay silent: no calendar
one-shot churn, no spurious post-sync hook runs, no cancellation WARNs. The held
business_settings item keeps retrying per ADR-048 until the owner applies the alter —
now without side effects. Genuine local mutations, remote edits and business renames
still trigger the calendar push exactly as before.

## ADR-052 — View expense attachments: source resolution + Drive media download (2026-09-06)

**Status:** accepted. Additive on three frozen contracts (ADR-001 process):
`ExpenseAttachmentDao.updateLocalCachePath`, `ExpensesLedgerRepository.updateAttachmentLocalCachePath`,
`DriveService.downloadFile`.

**Context.** Ledger rows render attachment thumbnails but nothing opened them. The bytes
live in Google Drive (the authoritative store, §4.2); the device may or may not hold a
local cache copy (`expense_attachments.local_cache_path`, Room-only state): a row synced
from another device has a `drive_file_id` but no local file, and a row created offline on
this device has a local file but no `drive_file_id` yet.

**Decision.**
1. **`AttachmentContentResolver`** (feature:expenses, plain class provided by
   `AttachmentsModule`) resolves a tapped attachment in priority order:
   (1) live `local_cache_path` file → open directly; (2) `drive_file_id` + Google linked →
   download `files.get?alt=media` with the current user's token, cache into the
   compressor's attachments dir (`files/expense_attachments`, already covered by
   `expenses_file_paths.xml`), stamp the row's `local_cache_path` (NO outbox op —
   device-only state), then open; (3) `drive_file_id` but NOT linked →
   `NeedsGoogleLink`; (4) neither → `NotAvailable`. Download failures (typically
   offline) map to `DownloadFailed` and a friendly localized retry message; the partial
   file is deleted. The download target name is deterministic (`drive-{id}-{fileName}`)
   so retries overwrite instead of piling up partials.
2. **Drive media download** reuses the existing REST plumbing: `DriveService.downloadFile`
   → `GoogleApiHttp.downloadToFile`, a streaming GET that writes the binary body straight
   to disk (`request()` buffers text and would corrupt media bytes). Same
   `GoogleAccessTokenProvider` silent-token path as uploads; `drive.file` scope covers
   files the app created.
3. **Open UX (party ledger).** Images → full-screen in-app `Dialog` viewer (the inventory
   tap-to-expand pattern); PDFs → `ACTION_VIEW` chooser through `ExpensesFileProvider`,
   with a manifest `<queries>` block so a missing PDF viewer is detected honestly and
   rendered as a localized snackbar instead of an empty system chooser. While a Drive
   download runs, the tapped thumbnail shows a scrim + spinner
   (`openingAttachmentId`); one resolution at a time. The `NeedsGoogleLink` case shows a
   link-to-view dialog that runs the §4.4 link flow in place (same consent plumbing as
   the add-entry prompt) and re-opens the tapped attachment on success, plus nudges sync
   so this device's pending uploads move too.

**Consequences.** A downloaded file becomes the local cache — the thumbnail upgrades from
the generic icon to the image preview reactively (Room flow re-emits on the
`local_cache_path` update). Cache-path stamping deliberately bypasses the outbox: the
column never syncs. There is no separate entry-detail surface; the ledger rows are the
attachment surface (add/edit only stages new local files).

## ADR-053 — Image-viewer actions + user-tunable compression quality (2026-09-06)

**Status:** accepted. Owner-directed; additive only (new DataStore keys, new shared
component, constructor extensions on non-frozen classes). Extends ADR-050 (compression
levels) and ADR-052 (attachment viewer/resolver).

**Context.** The ADR-052 image viewer was a bare tap-to-close dialog: no way to save a
bill to the device, no way to delete a wrong bill without deleting the whole entry, and
no distraction-free view. Separately, the ADR-050 compression levels were fixed
constants; the owner wants the squeeze tunable per use case from Settings.

**Decision.**
1. **One shared viewer** — `ImageViewerDialog` (`core:designsystem/component`), used by
   the expenses ledger AND both inventory expand dialogs (stock list + item detail).
   Actions are `ExplainableIcon`s in a top chrome bar:
   - *Full screen*: immersive mode on the DIALOG's own window (system bars + chrome
     hidden); tapping the image restores. Outside immersive mode a tap still CLOSES the
     viewer — the pre-existing expand-dialog gesture.
   - *Download*: copies the shown file into public Downloads via `MediaStoreImageSaver`
     — `MediaStore.Downloads` + `IS_PENDING` on API 29+ (no permission), legacy
     public-dir write + scan behind a runtime `WRITE_EXTERNAL_STORAGE` request on 26–28
     (`maxSdkVersion="28"`). Success snackbar names the location (`Download/Samaroh`).
   - *Delete* (optional `ImageViewerDeleteAction`): confirmation dialog, semantics owned
     by the feature.
2. **Expenses delete cascade** (`AttachmentDeleter`): tombstone the
   `expense_attachments` row + outbox DELETE (authoritative), remove the local cache
   file, then BEST-EFFORT Drive `files.delete` (the pre-existing `DriveService.deleteFile`;
   `drive.file` scope covers app-created files) only when a `drive_file_id` exists and
   Google is linked. A Drive failure is logged and swallowed — the metadata tombstone
   wins on every device; the orphan merely lingers in the owner's Drive. Gating follows
   the entry-row convention: the action shows for `expenses.delete` OR `expenses.edit`.
   The viewer closes on delete; ledger thumbnails drop reactively via the Room flow.
3. **Inventory viewer scope: fullscreen + download ONLY.** Download is offered only when
   the photo resolves to a LOCAL file (a remote Storage photo is an authenticated Coil
   request, not bytes on disk — saving it would mean a second download pipeline for no
   demonstrated need). Delete is NOT in the inventory viewer: clearing an item's photo
   is a masterlist EDIT (existing "Remove photo" in the editor dialog, with its own
   permission gate); the expand dialog also appears in read-only stock contexts, and
   wiring a photo-clear from there would duplicate the editor's save path rather than
   compose with it.
4. **Compression quality is a preference** (`ImageQualityPreferences`, `core:data`, keys
   `image_quality_bills` / `image_quality_item_photos` in the shared `"settings"`
   DataStore). Settings → *Image quality* offers three plain-language chips per use
   case with a size hint; the chip values map to encoder qualities —
   bills high/balanced/low = 90/75/60 (band 60–100, default 90), item photos = 75/50/30
   (band 30–90, default 50). Values are coerced into the band on read AND write, so a
   corrupt store can never produce an unreadable bill. **Max dimensions and formats stay
   fixed per ADR-050** — only `quality` is user-tunable.
5. **Call sites read the pref, not a constant.** `AttachmentCompressor` takes a
   `specProvider` resolved at prepare time (`DocumentLight.copy(quality = pref)`), and
   `LocalItemImageStore` injects the preferences (`ItemPhoto.copy(quality = pref)`) —
   a Settings change applies to the NEXT encode, no restart. Defaults preserve ADR-050
   behavior byte-for-byte when the keys are unset.

**Consequences.** Bills can be exported to the device and deleted individually; a wrong
bill no longer forces deleting the entry. The viewer is one component, so future image
surfaces inherit the actions. Compression is owner-tunable within safe bands;
`SamarohAttach` byte logs make the effect observable. Drive-side deletion is
opportunistic by design — devices that never link simply leave the file, exactly like
the pre-existing party-cascade behavior (ADR-028).

## ADR-054 — Cancelled booking card: Restore + permanent Delete (2026-09-07)

**Status:** accepted. Feature-module change only; no frozen-contract edits (the
existing `BookingRepository.deleteBooking` tombstone path and `countBookingsOn`
conflict query are reused as-is).

**Context.** Opening a CANCELLED booking (events/agenda view, day sheet, month grid —
anywhere the card opens) still offered "Cancel booking" plus the full active-action
surface (edit, record payment, invoice, WhatsApp payment reminder). Cancelling an
already-cancelled booking is a no-op wearing a destructive label, and recording a
payment or sending a payment reminder against a cancelled event is nonsense. There was
also no way OUT of the cancelled state: no un-cancel, and no way to permanently remove
the dead record.

**Decision.**
1. **Action matrix is a pure function.** `BookingCardActions.forBooking(status,
   isMarker, permissions…)` derives every card action's visibility; the sheet renders
   exactly that state. Cancelled cards show ONLY Restore + Delete; active cards keep
   the pre-existing rules (including the ADR-041/044 marker money blackout). Edit,
   record-payment, invoice and the WhatsApp payment-reminder are all HIDDEN on a
   cancelled card — a cancelled booking has no editable future, no collectible dues.
2. **Restore → CONFIRMED, gated `booking.edit`.** The pre-cancellation status is NOT
   recoverable — `cancelBooking` overwrites `status` in place and no history column
   exists (adding one would break the frozen `core:model`/`core:database` contract for
   marginal value). Confirmed is the deliberate landing state: it is the app-wide
   default status and matches the tentative-follow-up "Confirm booking" precedent. The
   web track (shared `web-booking` fragment) landed the same semantics concurrently.
3. **Restore conflict warning — non-blocking, form-consistent.** If the booking's date
   range meanwhile gained other live bookings, an AlertDialog warns first (max per-day
   `countBookingsOn` across the range, mirroring the add-form's `conflictCount`; the
   cancelled booking itself is excluded by the query's `status != 'cancelled'` filter).
   "Restore anyway" proceeds — halls can host multiple events (§4.1), so restore is
   never blocked.
4. **Calendar re-push rides the existing mutation trigger.** Restore is a plain
   `saveBooking` → outbox UPSERT → `BookingMutationCalendarTrigger` → calendar
   one-shot. At cancel time the engine deleted the event AND cleared `gcalEventId`
   (ADR-051), so the planner sees no pushed state and plans a CREATE — the event
   reappears with a fresh id (logcat `SamarohGcal: created event …`).
5. **Delete = permanent tombstone, gated `booking.delete`, always confirmed.** Reuses
   `deleteBooking` (sets `deleted_at`, enqueues outbox DELETE): the booking leaves
   every list, calendar cell, agenda row and — via sync — every device. The
   confirmation dialog says exactly that ("This will permanently remove the booking on
   every device.", localized). No gcal residue: the event was already deleted at
   cancel time, and the planner's delete-on-vanish branch backstops any leftover state
   entry when the tombstone push triggers one more pass.

**Consequences.** The cancelled card is honest: two actions, both labeled with their
real effect. Restore/Delete visibility is unit-tested as a status × permission matrix
(`BookingCardActionsTest`); restore status/conflict logic and delete tombstoning are
ViewModel-tested. Strings live in the shared `booking` fragment (en + hi); the
duplicate keys the web track added concurrently were converged into the canonical
`booking.card.*` set in the same shared commit.

**Addendum (2026-09-07) — visual differentiation.** Owner feedback: Restore and Delete
rendered as twin text buttons and read as interchangeable. Per M3 conventions the two
now differ in both color and container weight: **Restore** is a filled `Button` with
`containerColor = SamarohTheme.semanticColors.moneyIn` (the ledger "You got" green
precedent — a semantic token, so it stays green even under Material You dynamic
color), and **Delete permanently** is an `OutlinedButton` with error content color and
an error border. The delete confirmation dialog's confirm action was already
error-red; the *cancel-booking* confirmation dialog's confirm action was aligned to
the same error color (the trigger button on active cards already was). Styling only —
action visibility, permissions and behavior are unchanged.

## ADR-055 — Item photos mirror to Drive as the durable copy (2026-09-07)

**Status:** superseded by ADR-063/065 (Drive-only item photos; the Storage download
seam is gone). Originally: owner-directed; additive (new seam in `core:data`, new
`core:database` query, one new SyncEngine pass). Extends ADR-023 (item-image Storage
mirroring) and reuses the ADR-018 attachment queue/trigger pattern in spirit.

**Context.** Item photos upload to Supabase Storage (`inventory-images`) during the
outbox drain (ADR-023) — that is the SERVING source shared with the web app. Expense
attachments, by contrast, live durably in the owner's Drive (§2/§4.2). Item photos had
no durable copy: `master_items.drive_image_id` existed end-to-end (Room, model, sync
mappers, backup manifest) but nothing on Android ever set it.

**Decision.**
1. **Drive is the durable copy; Storage stays the serving source.** After a photo's
   Storage upload has succeeded, the device that took it ALSO uploads it to
   `Samaroh/{Business}/images/inventory/{item-name}-{item-id}.webp` (§9.1;
   `DriveTarget.InventoryImages` existed already) and stamps the file id into
   `master_items.drive_image_id` (Room + outbox upsert, so it syncs and the ADR-023
   backup manifest — which already reads `drive_image_id` — can reference it).
2. **A derivable pending set, not a queue table.** `ItemPhotoDriveMirror` (seam in
   `core:data`, implemented by `core:google`'s `DriveItemImageMirror`, consumed
   `Optional` by `core:sync` — the exact `AttachmentUploader` wiring shape). Pending =
   live row with `drive_image_id IS NULL` (new additive `MasterItemDao`
   query) whose `image_path` is already a STORAGE object path and whose device-local
   `{itemId}.webp` file still exists. Web-added photos have no local file → only the
   device that took a photo mirrors it.
3. **Silent, non-blocking, retried every sync run.** `SyncEngine.runSync` calls
   `mirrorPending()` AFTER the outbox push (so the Storage upload of a new photo has
   already happened inside the push) and drains the stamped row upserts with a second
   push in the same run. Unlike the attachment upload, the mirror NEVER blocks a
   `master_items` push and never fails a sync (wrapped `runCatching`): not linked =
   everything simply stays pending until a later run finds Google linked — the
   "pending until linked" semantics of the attachment queue without its blocking. No
   prompt anywhere: linking is an explicit Settings/onboarding action; the mirror is a
   background bonus of being linked (same opportunism as the ADR-028/053 Drive
   cascades).
4. **Photo replace/remove invalidates the copy.** The masterlist editor clears
   `driveImageId` whenever the saved `imagePath` differs from the stored one, so the
   next sync mirrors the NEW photo (a fresh Drive file; the old one lingers in Drive
   exactly like ADR-053 delete leftovers — durable copies are never eagerly destroyed).
5. **Bug fix folded in (file-key integrity).** `MasterlistViewModel` minted DIFFERENT
   UUIDs for a new item's photo file and the item row itself, so `{itemId}.webp` never
   matched — photo cleanup on delete missed the file (disk leak) and the mirror could
   never find it. The editor now mints ONE `newItemId` when it opens; the cropper and
   the save path both use it. The `inventory-images` dir/file convention moved to
   `core:data` (`ItemImageFiles.kt`) so writer (`feature:inventory`) and reader
   (`core:google`) share one definition. Photos of items created BEFORE this fix keep
   their mismatched file names and are simply never mirrored from this device — their
   Storage copy is unaffected.

**Consequences.** A linked owner's Drive accumulates every item photo under
`images/inventory/`, restore/backup tooling can rely on `drive_image_id`, and devices
that never link lose nothing. One more push pass per sync run only when something was
actually mirrored. Failure modes are logged under `SamarohDriveMirror`.

## ADR-056 — Defaults: item-photo quality → Space saver, backup frequency → daily (2026-09-07)

**Status:** accepted. Owner-directed defaults change; touches `core:model` /
`core:database` default VALUES only (no schema shape change). Extends ADR-053 (quality
preference) and §4.4 (backups).

**Context.** Item photos render as ≤320px thumbnails — the owner wants the smallest
files out of the box; bills must stay readable. Weekly backups proved too coarse for
active businesses.

**Decision.**
1. **Bill photos default stays High (q90)** — unchanged, now pinned by test.
2. **Item photos default becomes Space saver (q30)** — `ImageQualityPreferences.
   ITEM_DEFAULT` 50 → 30 (the lowest chip; band 30–90 unchanged). Settings renders the
   Space-saver chip selected on a fresh install; an explicit user choice is untouched
   (the keys only default when UNSET).
3. **Backup frequency defaults to daily** everywhere a client default materializes:
   the `BusinessSettings` model + Room entity defaults, `BackupFrequency.fromWire`'s
   unknown-value fallback, and the Settings UI's no-row state. The shared baseline
   schema (`001_schema.sql`) column default changed 'weekly' → 'daily', and
   `scripts/alter-backup-daily.sql` (shared repo) migrates an EXISTING deployment: it
   alters the column default and flips current 'weekly' rows to 'daily' (an explicit
   monthly/manual choice is preserved). The owner runs it once in the Supabase SQL
   editor.

**Consequences.** Fresh installs store item photos at roughly a third of the previous
size and back up daily. No stored user choice is overridden client-side; the alter
script intentionally rewrites only 'weekly' rows (the old default) server-side.

## ADR-057 — Zero-stock items shown at the end of the stock list (2026-09-07)

**Status:** accepted. Feature-level UI semantics change in `feature:inventory`
(deliberate divergence from the web stock screen's `quantity > 0` filter).

**Context.** The Current Inventory screen hid items at zero stock (or with no
transactions yet). Users add an item on the Masterlist, flip to the stock view, and
conclude the item VANISHED — the top confusion report for inventory.

**Decision.** The stock list now shows every live master item: in-stock rows first,
then zero-stock rows, each group alphabetical (the DAO's name ordering + a stable
partition). Zero-stock rows render dimmed (55% alpha) with quantity 0 and ₹0 value so
in-stock rows still dominate visually; search matches them too. The `allZero` empty
state died with the filter (all-zero now just renders an all-dimmed list); the
Masterlist screen is unchanged. The DAO/repository were already returning zero-stock
rows (LEFT JOIN) — the filter lived only in the ViewModel, so this is presentation-only
with no contract change.

**Consequences.** "Where did my item go" resolves itself; the visual weight still
communicates what is actually in stock. Android intentionally diverges from web parity
here until the web track adopts the same ordering.

## ADR-058 — Drive mirror covers storage-only photos; human-readable Drive names (ADR-055 addendum) (2026-09-07)

**Status:** superseded by ADR-063/065 (the Storage-download half) — §9.1 naming lives
on via the Drive uploads. Originally: owner-directed; additive (new seam in `core:data`, new binding in
`core:auth`, `core:google` implementation changes). Extends ADR-055, whose documented
gap this closes.

**Context.** ADR-055 mirrored an item photo to Drive only when the device-local
`{itemId}.webp` file existed — i.e. only photos taken on THIS device. The owner is about
to re-import ~100 inventory items via the web, whose images land in Supabase Storage
(the serving source) with no local file anywhere: under ADR-055 those rows would never
gain a durable Drive copy. Manually uploading to Drive would leave `drive_image_id`
unset and produce duplicates once mirroring ever ran. Separately, Drive names were
machine-y: item photos as `{name}-{uuid}.webp`, attachments keeping their local cache
name (`bill-{uuid8}.jpg`) — not what a human wants when browsing their own Drive.

**Decision.**
1. **Storage-only rows mirror too.** A pending row (live, `drive_image_id IS NULL`,
   Storage `image_path`) with NO local file now downloads its bytes through a new
   `core:data` seam `ItemPhotoStorageDownloader`, implemented in `core:auth`
   (`StorageItemPhotoDownloader`) over the shared authed Supabase client —
   `downloadAuthenticated` on the private `inventory-images` bucket, RLS as the
   signed-in user, exactly like the ADR-023 display resolver. The bytes pass through a
   cache-dir temp file into the existing `DriveUploader` and the row is stamped
   (Room + outbox) as before. Web imports AND the ADR-055 legacy-photo gap (pre-fix
   mismatched file keys) both become mirrorable from any linked device.
2. **Throttled: at most 10 storage downloads per sync run**
   (`DriveItemImageMirror.MAX_STORAGE_DOWNLOADS_PER_RUN`). A download+upload is two full
   image round-trips per row; syncs fire on every mutation, on foreground and
   periodically, so a 100-item import drains in ~10 unremarkable runs rather than one
   sync doing 200 transfers on a phone connection. Local-file mirrors (this device took
   the photo — one cheap upload, arriving one at a time in practice) stay unthrottled.
   Undelivered rows simply remain pending; the next run continues.
3. **Human-readable Drive names** via a shared `DriveNameFactory` (`core:google`):
   item photos upload as `{item name}-{yyyyMMdd-HHmmss}.webp`, expense attachments as
   `{party name}-{yyyyMMdd-HHmmss}.{ext}` (extension from the stored `file_name`, MIME
   fallback). Bases sanitize for Drive (path separators/control chars → spaces,
   whitespace collapsed, 80-char cap, `item`/`expense` fallback when blank; Devanagari
   passes through untouched). Timestamps render in the DEVICE zone (the owner's wall
   clock) from the injected `Clock`. Names issued within the same second uniquify with a
   `-2`, `-3`… suffix (the set resets each second — bounded memory); Drive tolerates
   duplicate names, but a human browsing the folder should not have to. The Room row's
   `file_name` (app display, local download name) is untouched — the new name is
   Drive-side only.
4. **No rename pass.** Files already mirrored under ADR-055's `{name}-{uuid}` or an
   attachment's cache name keep their names; only NEW uploads use the convention
   (durable copies are never eagerly rewritten, same spirit as ADR-053 leftovers).

**Consequences.** After the web re-import, every item photo lands in the owner's Drive
with a recognizable name within a handful of syncs, `drive_image_id` converges through
the normal outbox (no manual-upload duplicates), and the §9.1 `{item-name}-{item-id}`
naming from ADR-055 is superseded for new uploads. One extra download round-trip per
storage-only mirror, capped per run.

## ADR-059 — Member access to Drive-hosted bills: link-scoped sharing + public-link fallback (2026-09-07)

**Status:** accepted; §6 (item mirrors not shared) superseded by ADR-063 §4. Additive on frozen contracts (ADR-001 process): Room migration
8→9 (`expense_attachments.drive_permission_ensured`, device-only), additive
`ExpenseAttachmentDao` queries, `DriveService.ensureAnyoneReaderPermission` /
`DriveService.downloadPublicFile`, new `core:data` seam `AttachmentPermissionRepair`.
Extends ADR-052 (attachment resolver) and reuses the ADR-055/058 sync-pass pattern.

**Context.** Bills live ONLY in the uploader's Google Drive (`drive.file` scope — §4.2,
ADR-018). A `drive.file` file is private to the account whose app created it, so
another business MEMBER's token gets 404 on `files.get`: member bill-viewing failed on
Android (the ADR-052 resolver's own-token download) and on the web (the ledger's
`drive.google.com/file/d/{id}/view` chips). Item photos were never affected — Supabase
Storage is their serving source (ADR-023); Drive is only their private durable copy.

**Decision.**
1. **Every bill upload also creates a link-scoped reader permission** —
   `permissions.create` with `role=reader, type=anyone` (file discovery stays off: the
   file is viewable by anyone WITH the link but never searchable). `drive.file` covers
   sharing on app-created files — the same authority the ADR-053 delete cascade already
   exercises. Best-effort inline in `DriveAttachmentUploader`: a permission failure
   never fails the upload; the row's flag stays pending and the repair pass (3) retries.
2. **Resolver fallback ladder** (`AttachmentContentResolver`): local cache → own-token
   `files.get?alt=media` (linked users; their own uploads) → PUBLIC LINK download
   (`https://drive.google.com/uc?export=download&id={id}`, NO credentials — works for
   anyone-with-link files, including signed-out clients) → only then the ADR-052
   "link your Google account to view" prompt (specifically: not-linked + Drive answered
   but withheld the file — an old bill awaiting repair), with network-level failures
   still mapping to the friendly `DownloadFailed` retry state. The `uc?export=download`
   endpoint was chosen over `files.get?key=API_KEY` because the app deliberately ships
   no API key (only the OAuth web client id, spec §6). A 2xx answer whose Content-Type
   is HTML (sign-in page / large-file interstitial — bills are far below that
   threshold) is treated as a failure so an HTML page is never cached as a bill; the
   endpoint is exercised by an integration-shaped test against a local mock HTTP
   server (the ADR-052 download-test pattern).
3. **Retroactive repair on the uploader's device** — pre-ADR-059 bills lack the
   permission. `AttachmentPermissionRepair` (seam in `core:data`, implemented by
   `core:google`'s `DriveAttachmentPermissionRepair`, consumed `Optional` by
   `core:sync` — the exact ADR-055 mirror shape) runs once per sync after the push:
   pending = live row with `drive_file_id` whose DEVICE-ONLY
   `drive_permission_ensured` flag (new column, never synced — exactly like
   `local_cache_path`; preserved across pulls by `LocalApplier`) is unset; at most 10
   rows per run (ADR-058 throttle spirit), oldest first. `permissions.create` is
   idempotent for `type=anyone`, so re-ensuring is harmless. A 403/404 answer means the
   file belongs to ANOTHER member's account: the local flag is set so this device stops
   retrying — the verdict never syncs, so the uploader's own device still repairs the
   file. Not linked stops the pass silently; transient failures stay pending.
4. **Threat model — stated honestly.** Anyone WITH a bill's link can view that bill;
   the mitigations are that Drive file ids are high-entropy and unguessable, discovery
   is off (the permission grants access by id, not by search), and the ids live only in
   `expense_attachments` behind Supabase RLS (business members only) — links never
   leave the app's surfaces. This is the standard "anyone with the link" posture and is
   the deliberate trade for member access without per-member Drive grants (which
   `drive.file` cannot express and which would break on member churn). A leaked link
   exposes exactly one bill image/PDF; revocation = deleting the file (ADR-053 delete
   already does).
5. **Web needs no change** (verified): the ledger chip's
   `drive.google.com/file/d/{id}/view` URL renders anyone-with-link files for any
   browser, signed in or not, once the permission exists.
6. **Item-photo Drive mirrors are deliberately NOT shared.** Members are served from
   Supabase Storage (ADR-023); the ADR-055/058 Drive copies remain the owner's private
   durable backup, so no permission is created on them.

**Consequences.** A member tapping a bill gets the bytes via the public path with no
Google link and no prompt; the link dialog survives only as the honest last resort.
Existing bills become member-visible as the uploader's device syncs (10 per run —
typically within the hour). One extra Drive POST per bill upload. Devices that never
link simply leave their rows pending, as ever. Failure modes are logged under
`SamarohAttach` (inline) and `SamarohDriveRepair` (repair pass).

## ADR-060 — µs-exact pull cursor + replica-consistency gate on reminder planning (2026-09-07, the "hundreds of pending confirmations" incident)

**Status:** accepted.

**Problem (verified on the owner's device DB).** The owner's fresh sign-in mass-created
pending payment reminders for long-settled past bookings — again, after ADR-024. Two
compounding defects:

1. **The keyset pull silently stalled after ONE page per table.** ADR-051 truncates
   every timestamp to milliseconds (Room stores epoch millis), including the pull
   cursor — but Postgres `timestamptz` carries MICROSECONDS. The bulk booking import
   stamped 805 bookings and 632 payments with one identical transaction timestamp
   (e.g. `…12.851423`); after page 1 the keyset predicate
   `ts > '…12.851' OR (ts = '…12.851' AND id > lastId)` matched the WHOLE tie block via
   the truncated `>` while the `=` tie-breaker never matched anything, so page 2
   re-served page 1, the anti-loop guard "position did not advance" fired, and the pull
   froze at exactly 200 rows per table — forever (both cursors observed frozen at the
   same millisecond, 200/805 bookings and 200/632 payments on device).
2. **The reminder engine planned against that permanently partial replica.** With most
   payments missing, `due = total − Σpayments` was positive for every settled past
   booking in the pulled window; the engine created pending reminders (observed
   `created_at` = the two engine passes after sign-in), pushed them to the server, and —
   because the payments could never arrive — RE-created successors after each dismissal.
   The owner's server-side cleanup (`Planning/cleanup-stale-reminders.sql`) could not
   help: the rows were freshly generated after it ran.

**Decision.**
1. **Raw wire cursor** (`core:database` + `core:sync`): `sync_cursors.last_pulled_raw`
   (additive TEXT column, Room 9→10) stores the cursor timestamp EXACTLY as the server
   serialized it; `RemoteStore.pull` takes the cursor as that string, so the keyset
   `eq`/`gt` comparisons run at full server precision and tie blocks of any size
   paginate. A cursor without the raw value (legacy or stalled install) is treated as
   ADR-024-legacy: the keyset id is dropped, the pull re-includes rows AT the stored
   millisecond (idempotent applies) and rebuilds the raw position from the first page —
   which un-sticks stalled installs on their first sync after the update.
2. **`ReplicaIntegrity` contract** (`core:data`, additive; impl `core:sync`): "is the
   local replica a consistent snapshot?" — false while a sync run executes, and after a
   pull that aborted (transport) or skipped a rejected table, until a later pull
   completes cleanly (`SyncMetaStore` gains complete/incomplete pull stamps; session-
   scoped, so sign-out resets). Unconfigured builds and signed-out (offline-continue)
   usage are always consistent — purely local data is its own source of truth.
3. **Reminder engine gate** (`feature:booking`): the MUTATING passes (payment planning
   incl. its cleanup, tentative follow-ups) are skipped while the replica is
   inconsistent — creation AND dismissal, since a missing booking row must not dismiss a
   legitimately synced reminder. Read-only upcoming-event reminders still run. The pull
   that restores consistency re-runs the engine via `ReminderPostSyncHook`, so deferred
   planning happens in the same sync cycle.
4. **Post-sync hooks fire after EVERY completed pull** (was: only when rows were
   applied), so the due≤0 cleanup pass self-heals locally-fabricated reminders promptly
   even when nothing new arrives — previously a device with bogus rows and a quiet
   server waited for the next daily 09:00 pass.

**Contract note.** Frozen-contract touches, all additive: `sync_cursors` column +
migration 9→10, `ReplicaIntegrity` in `core:data`, `PostSyncHook` invocation semantics
widened. `Planning/cleanup-stale-reminders.sql` (owner-run, not in this repo) dismisses
the server rows this incident already created; devices self-heal via 1+4.

## ADR-061 — Canonical grouped unit list in `shared/units.json` (2026-09-07)

**Status:** accepted.

**Problem.** Samaroh's item editor offered five units (`pcs`, `qty`, `kg`, `litre`,
custom); the legacy inventory tool the owner migrated from offered a full grouped set
(Count / Weight / Liquid / Distance). The list is rendered by BOTH apps, so it needs a
single cross-app source of truth — like event types (event-types.json).

**Decision.**
1. **`shared/units.json`** is the canonical list: groups in picker order, each unit with
   a stable `key`, its frozen `wire` value (the exact `master_items.unit` string) and a
   catalog `label_key`. The original five wire values are UNCHANGED for compatibility;
   the new units add `sets units items boxes packets` (Count), `g mg ton` (Weight),
   `ml cup` (Liquid), `m cm mm km ft in` (Distance). Free-text custom stays.
2. **Android binds it to compile-time enums** (`feature:inventory` `UnitOption` /
   `UnitGroup` with `@StringRes` labels — lint-checked, no runtime JSON parse), and
   `UnitCatalogParityTest` reads `shared/units.json` and fails the build on ANY drift
   (wire values, grouping, order, frozen five). The unit dropdown renders group headers
   (non-selectable) with the units in file order and Custom last.
3. **Labels** (en + real Hindi, incl. the four group headers) live in the shared
   `strings/fragments/inventory.*.json`; measurement units carry their abbreviation in
   the label ("Grams (g)" / "ग्राम (g)"), matching the legacy tool.
4. A stored free-text unit that equals a new wire value (an old custom "g") now renders
   with the canonical localized label — deliberate upgrade, the stored string is
   untouched.

**Contract note.** `master_items.unit` semantics unchanged (any string remains valid);
`core:model` comment updated to point at units.json. Web adopts the same file.

## ADR-062 — Offline item photos: post-sync disk-cache warm-up (2026-09-07)

**Status:** accepted; §2 rationale partially voided by ADR-063 §2 (item photo
caching moved to the Drive-cache convention).

**Problem.** Storage-hosted item photos rendered offline ONLY if that exact image had
been on screen while online: Coil's disk cache is populated by display requests, so
web-added photos the device never scrolled — or entries evicted from the size-bounded
cache — were blank offline. (Serving-path keying is NOT the issue: ADR-023 already uses
the bucket's stable authenticated URL with `memoryCacheKey`/`diskCacheKey` = object
path and `respectCacheHeaders(false)`.)

**Decision.** `feature:inventory` contributes `ItemImagePrefetcher` as a `PostSyncHook`
(ADR-024 pattern; hooks run after every completed pull per ADR-060): for every live
master item whose `image_path` resolves to a Storage object, probe Coil's disk cache by
the stable key and enqueue a download ONLY on a miss (memory cache disabled — screens
fill it on render). Failures are dropped silently; the next sync retries. Alternatives
rejected:
- **Download-once into the local file convention** (`inventory-images/{itemId}.webp`):
  that directory means "photo added on THIS device" to the ADR-055/058 Drive mirror — a
  mirrored download would masquerade as a local original, re-upload web photos to the
  owner's Drive, and need its own staleness tracking when a photo is replaced. The
  disk-cache warm-up reuses the existing keying, eviction and invalidation semantics
  (a replaced photo = a new object path = a new key).
- **Invoices/bills**: explicitly NOT prefetched — expense attachments keep their
  current on-demand behavior.

**Consequences.** After one online sync, the whole inventory (list, detail, expand
viewer) renders with airplane mode on. Item photos are WebP ≤320px (ADR-025), so a full
warm-up is a few MB once; subsequent syncs are cache probes only.

## ADR-063 — Drive-first item photos: Drive is THE image store (2026-09-07)

**Status:** accepted. Owner-directed pivot. Frozen-contract touches, per ADR-001:
Room migration 10→11 (`master_items.drive_permission_ensured`, device-only),
additive `MasterItemDao` queries, `ItemImageResolver` signature revised,
`ExpensesLedgerRepository.deletePartyCascade` return widened + additive
`deleteExpenseCascade`, `CurrentInventoryLine/Row.driveImageId`. Supersedes the
serving/mirroring halves of ADR-023 and the storage-download half of ADR-058; extends
ADR-052/059 (resolver ladder + link sharing), ADR-053 (delete cascades), ADR-055
(Drive upload), ADR-062 (offline warm-up).

**Context.** The owner deleted the Supabase `inventory-images` bucket believing the
Drive migration complete — Storage serving is DEAD. All 33 item photos exist in his
Drive with `drive_image_id` set (ADR-055/058 mirror). Bills already serve from Drive
for every member (ADR-059). Drive is now THE image store for item photos too.

**Decision.**
1. **Serving ladder** (`LocalFirstItemImageResolver`, `core:data`; binding moved from
   `core:auth` to `DataModule`): (1) the row's local `image_path` file → (2) the legacy
   `{itemId}.webp` original → (3) the Drive-download cache
   `inventory-images/drive-{driveImageId}.webp` → (4) `drive_image_id` set → download
   own-token `files.get?alt=media`, fall back to the PUBLIC LINK (`uc?export=download`,
   HTML-interstitial guard upstream) — the exact ADR-052/059 attachment ladder — cache
   the file, re-render → (5) placeholder. `ItemPhotoDriveFetcher` (feature:inventory)
   downloads via temp-file + rename (a torn download is never a cache hit) and dedupes
   concurrent requests per id. Rendering passes `ItemPhoto(itemId, imagePath,
   driveImageId)`; the Coil remote path (authenticated Storage URLs, ADR-023 §2) is
   retired.
2. **Offline warm-up pivots with it** (ADR-062): `ItemImagePrefetcher` now downloads
   not-yet-cached Drive photos into the file cache after every completed pull and
   sweeps orphaned `drive-*.webp` entries (a replaced photo = a NEW drive id, so the
   cache never serves stale bytes and never grows unbounded). ADR-062's "don't write
   into the local convention" concern is void: the mirror now keys off local ORIGINALS
   (`{itemId}.webp` / local `image_path`), never `drive-*` cache files.
3. **New photos upload DIRECTLY to Drive** — the ADR-023 Storage upload
   (`StorageItemImageMirror`, the engine's `ensureItemImageMirrored` outbox patch) is
   retired. `image_path` KEEPS the local-file convention and syncs as-is (meaningless
   on other devices by design); `drive_image_id` is the cross-device source of truth.
   The ADR-055 mirror's pending predicate becomes "no `drive_image_id` + local bytes
   exist"; the ADR-058 Storage downloader is deleted (bucket gone — a hypothetical
   storage-only row without a drive id simply keeps its placeholder). Unlinked users:
   the photo stays local-only and renders locally; the mirror picks it up on the first
   sync after linking (unchanged pending-until-linked semantics). Item rows are NEVER
   blocked on the photo upload (unlike bills, §8) — the row pushes immediately.
4. **Anyone-with-link sharing, like bills** (ADR-059 posture): the mirror ensures the
   reader permission inline on every new upload (best-effort, stamped into the new
   device-only `master_items.drive_permission_ensured`, preserved across pulls by
   `LocalApplier` and across edits while `drive_image_id` is unchanged), and the
   ADR-059 repair pass now covers `master_items` too — 10 rows per set per sync run,
   oldest first, 403/404 = not-my-file = stop retrying locally. The existing 33 photos
   repair from the owner's phone within ~4 syncs. THREAT MODEL unchanged from ADR-059:
   anyone WITH a link can view that one photo; ids are high-entropy, discovery is off,
   ids live behind RLS. ADR-059 §6 ("item-photo mirrors are deliberately NOT shared")
   is superseded — serving from Drive requires the permission.
5. **Deleting an expense ENTRY (and the party cascade) also deletes Drive bills**:
   `deleteExpenseCascade` tombstones the entry's attachments + the entry (children
   first, one outbox DELETE each); both cascades return
   `CascadeDeletedAttachment(driveFileId, localCachePath)` and the ViewModel hands
   them to `AttachmentDeleter.cleanUpCascade` — local cache removed, best-effort Drive
   `files.delete`, non-fatal on failure, skipped when unlinked (ADR-053 semantics
   extended from the viewer to cascades).

**Consequences.** Inventory photos render from Drive on every device (members via the
public link once repaired), keep working fully offline via the file cache, and new
photos take one upload instead of two. `master_items.image_path` on the server now
carries device-local paths for Android-added photos — readers must treat
`drive_image_id` as authoritative (web change tracked separately). Failure modes log
under `SamarohItemImage` (fetch), `SamarohDriveMirror` (upload), `SamarohDriveRepair`
(permissions).

## ADR-064 — Reminder auto-dismissal narrowed to truly-paid or gone bookings (2026-09-07)

**Status:** accepted. Owner-directed behavior change in `feature:booking` planning
(`PaymentReminderPlanner`); no schema/wire change.

**Context.** The owner's rule: NEVER auto-remove a payment reminder unless the booking
is genuinely paid off (the 2026-08 past-bookings mass-removal was a ONE-TIME setup
wish, not a standing policy). The ADR-024 cleanup dismissed on bare `due <= 0`, which
also swept bookings with UNKNOWN totals (total 0 → due 0), and on marker-kind
resolution — both broader than the rule.

**Decision.** Auto-dismissal (both `plan()`'s settled branch and `staleDismissals`)
now fires in EXACTLY three cases — nothing else, ever:
1. **truly paid**: `total > 0 AND due <= 0`;
2. **cancelled**;
3. **deleted**: soft-deleted, or absent from the replica — judged only on a CONSISTENT
   replica (ADR-060 gate), where absence means deleted on the server.

Removed: the bare `due <= 0` sweep (unknown-total bookings keep their reminders until
the user fills the total or dismisses manually) and the `isMarker` dismissal (a preset
flipped to marker no longer silently clears an existing reminder; markers still NEVER
get new payment reminders — they stay excluded from planning). The one-pending-per-
booking dedup (ADR-024) is unchanged: it collapses same-booking duplicates to the
earliest, which is ordering hygiene, not removal.

**Consequences.** The phantom reminders from the ADR-060 initial-sync race are for
settled bookings (total > 0, due ≤ 0 once all payments pull) — the cleanup still
clears them legitimately. A reminder on an unknown-total or marker booking now
requires a user action to leave the card; that is the owner's explicit preference.

## ADR-065 — Image architecture final state: migration machinery retired (2026-09-08)

**Status:** accepted. Owner-directed consolidation — the storage→Drive migration is
COMPLETE; fresh users get the simple architecture with ZERO migration passes. Frozen-
contract touches, per ADR-001: `MasterItem.imagePath` becomes `@Transient` (off the
wire), `RemoteMappers.MasterItem.toEntity` threads the preserved local path, additive
`SyncTableSpec.localOnlyKeys`. Consolidates and closes out ADR-023 (retired), ADR-055/
058/059/062/063 (their permanent halves are THE architecture now). The shared baseline
schema changed destructively (pre-launch, same precedent as the Aug 2026 consolidation).

**The final state (what a fresh user gets):**

- **ALL images live in Google Drive except the business logo.**
  - *Item photos*: saved device-local (`inventory-images/{itemId}.webp`), uploaded
    DIRECTLY to Drive by `DriveItemImageMirror` (never blocks the row push), shared
    anyone-with-link inline, `drive_image_id` = the cross-device source of truth.
  - *Bills (expense attachments)*: Drive-only since inception (§4.2/ADR-018), uploaded
    before their row op, shared anyone-with-link inline (ADR-059).
  - *Business logo*: the sole Supabase Storage citizen (`logos` bucket — web reads it
    for invoices; Android keeps a local file + embeds bytes in backups). This is the
    ONLY bucket a fresh project needs.
  - *Invoice PDFs*: generated on demand, shared via the system sheet; never persisted
    server-side (verified: nothing in either app ever wrote to `booking-invoices`).
- **Serving ladders (kept verbatim from ADR-052/059/063):** local file → own-token
  Drive download → public-link download → placeholder/prompt. Offline caches kept:
  the `drive-{id}.webp` file cache + post-sync prefetcher (ADR-062/063) for item
  photos, `local_cache_path` for bills.
- **The permission-repair pass is KEPT — as transient-failure resilience, not
  migration.** Every upload ensures the anyone-with-link permission inline; the pass
  is the only retry when that inline call fails (network blip, quota, process death
  between upload and share) — without it the file would stay member-invisible
  forever. The mechanism was already failure-driven (pending = device-only flag
  unset), so nothing needed slimming beyond the docs; the historical backlog it also
  drained is gone.

**What was removed (the migration machinery):**

1. **`master_items.image_path` no longer syncs and the server column is DROPPED.**
   The path is device-local by definition (only ever resolvable on the device that
   took the photo). `@Transient` keeps it out of outbox payloads and pull decodes;
   `LocalApplier` preserves the local value across pulls (the exact `local_cache_path`
   shape); `WireConverter` strips `image_path` from LEGACY outbox payloads written by
   older app versions (`SyncTableSpec.localOnlyKeys`) so their pushes cannot fail
   against the dropped column (PGRST204). Shared baseline `001_schema.sql` drops the
   column and removes it from `get_current_inventory` (web never read it from the RPC
   and has a client-side fallback); `scripts/alter-drop-image-path.sql` converges the
   live DB. The Room column STAYS (device cache — no migration; only its semantics
   narrowed from dual-form to local-only).
2. **The dual-form path classifier (`isLocalItemImagePath`) is gone.** Every non-null
   `image_path` is a local path now; the resolver and the mirror just check
   `File(path).isFile` — a legacy Storage-era relative path on an old device simply
   fails the check and the row serves via `drive_image_id` (every migrated row has
   one).
3. **Storage buckets `inventory-images` + `booking-invoices` removed from the shared
   baseline `003_storage.sql`** (only `logos` remains). Verified no writers in either
   app repo. The dead `storage-kt` Gradle dependency (core:auth, core:sync — never
   installed on the client, zero imports) is removed.
4. **Migration-era operational tooling retired:** `scripts/cleanup-storage.mjs` (+ its
   `package.json`) deleted from the shared repo — the buckets it emptied no longer
   exist; `Planning/fix-missing-storage-buckets.sql` deleted (the bucket is
   intentionally gone). (The ADR-058 `ItemPhotoStorageDownloader`/Storage mirror/
   authenticated-URL resolver were already deleted by ADR-063.)

**Wire-contract tests** pin the fresh-user guarantee: a pushed `master_items` row never
carries `image_path` (current payloads via `@Transient`, legacy payloads via the
`localOnlyKeys` strip) and a pulled row never clobbers the device-local path. Bills
were never Storage-touching. Compile-level: no Supabase Storage API is even on the
classpath.

**Consequences.** A fresh install performs ZERO Supabase Storage calls for item photos
and bills — Drive is the one image store, the logo the one Storage object. Readers of
the server schema use `drive_image_id`/`drive_file_id` exclusively. The owner runs
`alter-drop-image-path.sql` once, AFTER all devices run this app version (older
versions would push the dropped column and wedge their outbox).

## ADR-066 — Periodic calendar catch-up reconciled at app start (2026-09-08)

**Status:** accepted. Additive: one new query on `GoogleAccountLinkDao`
(`hasAnyLink`, `core:database` frozen-contract touch per ADR-001), everything else
within `core:google` over existing `BusinessRepository` reads.

**Problem.** The 6-hour periodic calendar catch-up (`samaroh-gcal-periodic-{biz}`) was
scheduled ONLY from the Settings gcal toggle. A reinstall, a sign-in on a new device, or
a sync-delivered enable (another member flipping the toggle) never scheduled it on this
device: booking edits made offline then NEVER reached Google Calendar, because the
on-change triggers (ADR-046/047) cover mutations, not the backlog. Same bug class as
ADR-024 (reminder worker only scheduled on Booking-tab entry).

**Decision.** `CalendarPeriodicReconciler` (`core:google`) reconciles WorkManager with
LOCAL state — no network: per non-deleted business, `business_settings.gcal_sync_enabled`
(Room) × `GoogleAccountLinkDao.hasAnyLink()` (Room). The link check is deliberately NOT
the session-derived `GoogleAccountLinker.linkState`: at process ON_START the Supabase
session restore has not completed, so a session-gated state races to "not linked" and the
startup pass silently no-ops (observed on-device); sign-out wipes all local data
(ADR-040), so any `google_accounts` row belongs to the current user. Enabled AND linked →
`ensurePeriodicSync` (idempotent KEEP); disabled → `cancelPeriodicSync` (new narrow
cancel — a sync-delivered disable must not leave a zombie job; unlike `disable()` it
leaves one-shots alone); enabled but NOT linked → leave as-is (scheduling would only burn
quiet skips; the link flow kicks a sync and the next pass schedules). Trigger points:

1. **Every process ON_START** via `CalendarSyncStartupInitializer` (androidx.startup +
   ProcessLifecycleOwner, own manifest entry — the §8 data-sync / ADR-024 pattern);
   reconcile runs on a background scope, failures logged, never crash app start.
2. **After any sync run that applied `business_settings` rows** — the reconciler is a
   second multibound `RemoteChangeListener` (ADR-047 mechanism), so a remote
   enable/disable takes effect without waiting for an app restart. By listener time the
   pulled `google_accounts` link row is also in Room, so a new-device sign-in schedules
   on the first sync run.

## ADR-067 — Dead-seam removals: unused DAO methods, retired Wave-0/1 scaffolding (2026-09-08)

**Status:** accepted. Subtractive-only cleanup; zero behavior change (verified by full
gate + connected e2e suite).

**Context.** A holistic audit (2026-09-08) verified zero main-source AND zero test
references for a set of never-wired seams. Per ADR-001, `core:database` DAO removals
need this entry.

**Removed:**

1. `BusinessMemberDao.membershipsForEmail` — ADR-009's pending-invite auto-detection
   query; the ADR-037 explicit-accept flow made it obsolete before it was ever wired.
2. `ExpenseDao.totalPaise` — one-shot twin of `totalPaiseFlow` (the only variant used).
3. `PaymentReminderDao.updateStatus` — reminder writes go through
   `BookingRepository.saveReminder` (Room + outbox); a direct status UPDATE bypassing
   the outbox would be a sync bug if ever used, so the method's existence was a trap.
4. `BookingDao.upsertAll` — sync applies per-row via `LocalApplier`; bulk upsert never
   had a caller.
5. `LocalOnlyAttachmentUploadQueue` (core:data) — the Wave-1 no-op placeholder ADR-018
   deprecated and unbound; the `AttachmentUploadQueue` interface stays (used by
   `AddEntryViewModel`; `core:google` binds the Drive-backed impl).
6. `PlaceholderScreen` (core:designsystem) — Wave-0 stub for not-yet-implemented
   destinations; every feature shipped. Its `app.placeholder.*` catalog keys become
   unused (removal is a shared-repo decision, tracked there).

**Rule reaffirmed:** reminder/booking/expense status changes MUST go through the
repository layer so the outbox sees every write; never add direct-UPDATE DAO shortcuts.

## ADR-068 — Shared Drive download ladder: `DriveFileFetcher` (2026-09-08)

**Status:** accepted. Behavior-preserving convergence; additive `core:google` class,
no contract-interface changes.

**Problem.** The own-token → public-link download ladder existed twice with drifted
details: expenses' `AttachmentContentResolver` (ADR-052/059) and inventory's
`ItemPhotoDriveFetcher` (ADR-063). Only the inventory copy had the empty-file guard
(an interstitial page must never be cached as content); only the expenses copy carried
the link-prompt error discrimination.

**Decision.** `core:google` `drive/DriveFileFetcher.fetchInto(driveFileId, target)`
owns the two rungs + the empty-file guard + failure cleanup, returning
`DriveFetchResult.Success` or `Failure(lastError, linked)`. Feature policy deliberately
stays put: expenses keeps its 4-way `AttachmentOpenResult` mapping (incl.
`NeedsGoogleLink` when `!linked && error is GoogleApiException`), Room cache-path
stamping, and deterministic overwrite naming; inventory keeps temp-file + rename and
in-flight dedupe. Net effect on expenses: it GAINS the empty-file guard (safer; a 0-byte
own-token "success" now falls through to the public rung instead of opening an empty
file).

## ADR-069 — User-selectable sort for the stock and party lists (2026-09-08)

**Status:** accepted. Presentation-level feature in `feature:inventory` +
`feature:expenses`; additive `core:data` settings class and `core:designsystem`
component. No DAO/repository contract changes.

**Context.** The Current Inventory (stock) list and the Expenses party list had fixed
orderings (DAO `ORDER BY name COLLATE NOCASE ASC`). Users asked to see recent activity
first, and to be able to flip back to alphabetical.

**Decision.** Both lists gain a compact sort menu (shared
`core:designsystem` `SortMenuButton` — sort icon, dropdown, selected checkmark,
localized `common.sort.*` labels): **Last updated** (default), **Name A→Z**,
**Name Z→A**. The choice persists PER DEVICE and PER LIST in the settings DataStore
(`ListSortPreferences`, keys `sort_order_inventory_stock` /
`sort_order_expenses_parties`; unset/unknown values fall back to last-updated).
Sorting is applied in the ViewModels over the DAO's stable name ordering — queries are
untouched.

- **"Last updated" semantics** (newest first): a party's `lastEntryAt` =
  `MAX(expenses.created_at)` over live entries (the value the row already displays);
  an item's `lastTransactionAt` = `MAX(inventory_transactions.transaction_date)` over
  live rows. Rows with no activity yet (null) sink to the end of their group; ties
  fall back to name ascending so every order is deterministic.
- **ADR-057 interaction:** the zero-stock-at-the-end partition ALWAYS wins over the
  chosen sort — the list is sorted first, then stably partitioned, so the in-stock
  group leads and BOTH groups follow the same selected order internally.
- **Search** filters first, then the sort applies within the results.
- UI placement: inventory puts the menu in its own `TopAppBar` actions; the expenses
  home has no nested top bar (the app bar is business-level), so its menu sits at the
  trailing edge of the search row — the list's header line.

**Consequences.** The party list's DEFAULT order changes from alphabetical to
last-entry-first (matching the ledger mental model); alphabetical remains one tap away
and the device remembers the choice. The expenses "last entry" display basis
(`created_at`, not `expense_date`) is now load-bearing for ordering — if the data-fix
track changes that basis, the sort follows automatically via the same query.

## ADR-070 — Inventory transaction edit/delete with FIFO replay (2026-09-08)

**Status:** accepted. Additive `core:database` query, additive
`InventoryOverviewRepository` methods (`core:data`), presentation in
`feature:inventory`.

**Context.** Inventory transactions were append-only: a typo'd quantity or price could
only be "fixed" with a compensating transaction, polluting the history. Expenses
entries already have per-row Edit/Delete gated by `expenses.edit`/`expenses.delete`;
inventory rows need parity. The complication is FIFO (ADR-007/012): every `remove`
consumed specific `add` lots by decrementing their `remaining_quantity`, so mutating
any historical row invalidates the stored lot remainders of everything after it.

**Decision.** Per-row Edit + Delete in the item detail's transaction history, gated by
`inventory.edit` / `inventory.delete` (new `InventorySession` gates). Edits change
quantity, unit price (add rows only), date and notes; deletes tombstone (never hard
delete — sync parity with every entity). Both run a **FIFO replay** of the affected
item (`FifoReplay`, pure function in `core:data`):

- Input: the item's LIVE transactions in chronological order (new DAO one-shot
  `liveTransactionsChronological`: `transaction_date`, `created_at`, `id` ASC — a
  deterministic total order) with the proposed mutation applied (and re-sorted, since
  an edit can move `transaction_date`).
- **Validation:** walking forward, a `remove` larger than the cumulative stock at its
  point in time means the history would go negative → the whole mutation is REJECTED
  with a localized error and NOTHING is written.
- **Rewrite:** `add` lots get `remaining_quantity` recomputed from scratch;
  `remove` rows get their FIFO weighted-average unit cost recomputed (an edit upstream
  changes what a later remove consumed, so its cost follows). Only rows whose synced
  fields actually changed are upserted (fresh `updated_at`) and outboxed — the same
  changed-lots outboxing the incremental `removeFifo` path does, extended over the
  whole history (mirrors the web migration tooling's replay approach).
- A remove's typed unit price is ignored on edit — its cost is always derived.

**Consequences.** Editing/deleting old rows is safe offline and syncs as ordinary row
upserts + one tombstone; other devices converge via LWW. Replay cost is O(item
history), acceptable because per-item histories are small. The negative-stock rule
means some legitimate-looking edits are refused until the user fixes the later removes
first — deliberate: silent negative stock corrupts the FIFO valuation.

## ADR-071 — Icon-only explainable FABs (2026-09-08)

**Status:** accepted. `core:designsystem` component change + call-site updates in
`feature:expenses` (Add person) and `feature:inventory` (record transaction).

**Context.** The expenses home used an extended FAB ("Add person" label); §6 requires
every icon-only control to explain itself via long-press (`ExplainableIcon`). Owner
direction: FABs should be icon-only (less occlusion over lists), but must not lose
their meaning.

**Decision.** `SamarohFab` gains an optional `explanationRes`: when set, the FAB is
rendered as the same translucent-container + opaque-border surface with a
`combinedClickable` — tap acts, **long-press shows the localized toast**, and the
string doubles as the accessibility label (ExplainableIcon parity; Material's
`FloatingActionButton` has no long-press slot, hence the Surface-backed twin with
identical shape/colors/56dp container/1dp elevation). The expenses Add-person FAB
drops its extended text and uses the icon + explanation; the inventory FAB keeps its
icon and gains the explanation. `SamarohExtendedFab` remains for screens that keep a
label (members).

**Consequences.** All primary-action FABs read uniformly icon-only; discoverability is
preserved through contentDescription + long-press. New FABs should pass
`explanationRes` rather than relying on the label.

## ADR-072 — "Always full screen" reminder style (overlay-backed takeover) (2026-09-08)

**Status:** accepted.

**Context.** ADR-045 documented that the "Full-screen popup" style takes over ONLY on a
locked/off screen — Android deliberately shows a full-screen-intent notification as a
heads-up banner while the device is in use. Owners want a mode where the reminder takes
over regardless: phone unlocked, another app open. That requires starting
`FullScreenReminderActivity` directly from the alarm receiver / daily pass, which the
background-activity-launch (BAL) restrictions normally forbid — but the user-granted
SYSTEM_ALERT_WINDOW special access ("Display over other apps") exempts the app, and a
foreground app may always launch.

**Decision.**
1. **Third style, wire-compatible.** `ReminderStyle` (both the feature:menu and
   feature:booking copies of the DataStore contract) gains
   `FULLSCREEN_ALWAYS("fullscreen_always")`. The two existing stored values decode
   unchanged; `fromWire` stays tolerant, so the new value read by an OLDER build (no
   such entry) or any future value degrades to NOTIFICATION. The three options are
   re-worded for what they actually do — "Notification" (banner only), "Full screen
   when locked" (today's behaviour renamed), "Always full screen" — each with its own
   supporting line (replacing the single ADR-045 hint, which cannot describe three
   styles at once).
2. **Pure launch policy.** `FullScreenLaunchPolicy.pathFor(style, overlayGranted,
   appInForeground)`: NOTIFICATION → plain; FULLSCREEN → full-screen-intent
   notification; FULLSCREEN_ALWAYS → DIRECT_ACTIVITY when the overlay grant OR app
   foreground provides a BAL exemption, else the full-screen-intent notification —
   never a direct start the OS would silently discard. `FullScreenTakeover` supplies
   the system state (`Settings.canDrawOverlays`, `ActivityManager.getMyMemoryState`)
   and performs the guarded `startActivity`.
3. **DIRECT means notification + launch.** On the direct path the full-screen
   notification still posts (alarm sound, shade record, payment actions) and the
   activity is ALSO started; `FullScreenReminderActivity` is `singleInstance`, so the
   OS-driven full-screen intent on a locked screen and our direct start dedup.
4. **Every reminder kind branches per style.** The upcoming pass schedules the exact
   alarm for BOTH full-screen styles with the style riding in the intent (like the
   sound; scheduled the morning it fires, so drift is negligible) — the receiver picks
   the launch path at fire time. Payment/follow-up posts resolve the path inline. The
   Test button (ADR-045) rides the identical alarm path carrying the style.
5. **Contextual permission ask + status rows.** Picking "Always full screen" without
   the overlay grant shows an explanation dialog deep-linking to
   `ACTION_MANAGE_OVERLAY_PERMISSION`; denial changes nothing (the style degrades to
   the "when locked" behaviour — §6, every permission optional). The ADR-043 status
   rows gain an ungated "Display over other apps" row shown only for this style, and
   the FSI/exact-alarm rows now show for both full-screen styles. Test gating: the
   overlay fix-it dialog wins for the ALWAYS style (a test fired from inside the app is
   foreground-exempt and would take over even without the grant — lying about what a
   real background reminder does); the ADR-045 FSI gate still covers the notification
   fallback. `SYSTEM_ALERT_WINDOW` joins the feature:booking manifest as an optional
   special-access permission.

**Consequences.** With the grant, reminders take over mid-use — exactly what the owner
asked for; without it, behaviour is indistinguishable from "Full screen when locked".
Older builds sharing the DataStore render the unknown style as NOTIFICATION until
updated. Web has no equivalent surface; nothing to mirror.

## ADR-073 — Reminder default sound = system default; v2 channel generation (2026-09-09)

**Status:** accepted.

**Context.** An unset `booking_reminder_sound_uri` preference relied on whatever sound
the reminder notification CHANNEL happened to carry — never an explicit choice. Because
Android notification channels are immutable after creation, any install whose channel
ended up without an (audible) sound could never be fixed by code that merely "sets the
sound" on the same channel id; and the ringtone picker's "Default" entry was stored as
an explicit URI instead of collapsing to the unset preference it means.

**Decision.**
1. **Unset means SYSTEM DEFAULT, never silence.** `ReminderSoundPolicy.effectiveSoundUri`
   resolves an unset preference to `Settings.System.DEFAULT_NOTIFICATION_URI`; every
   reminder post resolves through it. Users who explicitly picked a ringtone keep it —
   only the unset fallback changes.
2. **Channel GENERATION v2.** Channel ids gain a `_v2` generation segment
   (`booking_payment_reminders_v2`, `…_v2_<soundHash>` for the full-screen styles'
   per-sound variants — the standard immutable-channel workaround kept from ADR-045).
   The v2 base channels set the system default sound EXPLICITLY; full-screen variants
   keep the alarm-stream audio attributes. A future channel-default change bumps the
   generation again.
3. **Legacy cleanup.** `ReminderSoundPolicy.deleteLegacyChannels` deletes every pre-v2
   reminder channel (the old base ids and old per-sound hashes) on each ensure pass, so
   system settings list only live channels. Deleting a channel cancels its posted
   notifications; reminders re-post on the next daily pass, so the worst case is a
   one-day-old notification disappearing once at upgrade.
4. **Picker canonicalization.** The ringtone picker declares
   `EXTRA_RINGTONE_DEFAULT_URI = DEFAULT_NOTIFICATION_URI` and hides the Silent entry
   (unset never means silence); picking "Default" stores the UNSET preference rather
   than an explicit copy of the default URI, so the pref has one canonical
   representation and follows the system default if the user later changes it.

## ADR-074 — Full-screen reminders repeat their sound until acknowledged (2026-09-09)

**Status:** accepted.

**Context.** A venue owner who chose a full-screen (alarm-style) reminder wants it to
behave like an alarm: a single sound play is easy to miss from across a hall. The plain
"Notification" style should keep its unobtrusive single play.

**Decision.**
1. **Notification path: `FLAG_INSISTENT`.** For BOTH full-screen styles ("Full screen
   when locked", "Always full screen") the posted reminder notification carries
   `Notification.FLAG_INSISTENT`, so the OS loops the channel sound until the
   notification is dismissed or opened. This covers the heads-up-banner presentation
   (screen in use) and the Android-14 demoted-to-plain case. The NOTIFICATION style
   never sets the flag (`ReminderRepeatPolicy.insistent`). DND is respected for free —
   the system mutes channel sound under any interruption filter.
2. **Popup path: the activity takes the loop over.** When `FullScreenReminderActivity`
   becomes visible it is THE alert: it cancels its paired notification (extras carry
   the tag + id) — silencing the insistent loop so audio never doubles — and plays its
   own LOOPING `MediaPlayer` (alarm-stream attributes, the resolved ADR-073 sound)
   while visible. The loop stops on Dismiss, on View, and in `onStop`: a full-screen
   popup the user navigated away from (home/back/screen-off) has been seen, which
   counts as acknowledging it. DND respected explicitly: any active interruption
   filter keeps the popup visual-only (`ReminderRepeatPolicy.shouldLoopInPopup`).
3. **Honest Test button.** The Settings Test sample rides the identical pipeline
   (ADR-045), so it loops exactly like a real reminder until dismissed. The style
   descriptions now state the repeat ("The sound repeats until you dismiss it") in
   both locales.

## ADR-075 — Menu search: static index over every menu destination (2026-09-09)

**Status:** accepted.

**Context.** The Menu tab hides ~30 destinations behind nesting (Settings rows,
sub-screens, ten reports, About rows); owners asked "where is X?" often enough that the
tab needs search. The index covers DESTINATIONS, not data — bookings/expenses/items
have their own tabs.

**Decision.**
1. **Static index.** `MenuSearchIndex.entries` (feature:menu) lists every destination:
   each Settings row/section (language, theme, dynamic colour, booking reminders +
   sound, booking form fields, calendar watermark, image quality, Google link,
   calendar sync, backup, sync status, business profile, event types), Members, the
   About rows (version/source/licenses/donate), the ten reports and sign-out. Each
   entry carries string-resource ids for its title, a context line (the screen it
   lives on — doubles as the result's breadcrumb) and keywords (existing resources
   only, e.g. built-in event-type names on the Event-types entry). Owner-gated rows
   (`ownerOnly`) and sign-out (`requiresSignedIn`) filter with the session.
2. **Both locales.** `MenuSearch.resolve` resolves every entry's texts in en AND hi via
   `createConfigurationContext`, so a query in either language matches regardless of
   the app locale; titles display in the current locale. Matching is
   normalized-substring, all query tokens must match.
3. **Live filter UI.** A search field sits at the top of the Menu home; a non-blank
   query replaces the section rows with results, empty query restores the normal menu.
4. **Direct navigation.** Results deep-link: nested Menu screens via
   `MenuScreenTarget → routeFor` (back returns to the search); reports via a new
   optional `report` query arg on the Reports route (`reportsRoute(arg)` — the arg is
   `ReportType.routeArg`, carried as a string because feature modules never depend on
   each other; an app-module test pins the two lists together); sign-out opens the
   ADR-040 confirmation dialog. Rows without their own screen (theme, image quality…)
   open their parent screen — no scroll-to-row plumbing exists yet, and none was added.

## ADR-076 — Double-booking warnings ignore marker-kind bookings (2026-09-10)

**Status:** accepted.

**Context.** ADR-041 introduced MARKER-kind event types (Lagan/Tilak auspicious days):
calendar-only rows with no customer/payments meaning. The non-blocking double-booking
warning (§4.1) still counted them as occupancy — creating a real booking on a Lagan day
warned about a "conflict" that isn't one, and creating the marker itself warned about
the real bookings it landed on.

**Decision.**
1. **Conflict counters count only booking-kind, non-cancelled, live rows.** The add/edit
   form's `conflictCount` and the restore path's `restoreConflictCount` (ADR-054) now
   fetch the range's bookings (`bookingsBetween`) and filter in Kotlin with the shared
   `EventTypeKinds.isMarker` normalized-label resolution — the same single contract the
   calendar cells and reports use, deliberately NOT duplicated into SQL (SQLite `LOWER`
   is ASCII-only; the Kotlin normalization is the source of truth). A free-text type
   matching a live marker preset counts as a marker; an unmatched type stays a real
   booking (never silently demoted, per ADR-041).
2. **A marker being created/edited/restored never triggers the warning** — it is not a
   booking, so there is nothing to conflict with (`isMarkerType`/preset resolution
   short-circuits to zero).
3. `BookingRepository.countBookingsOn` remains on the frozen contract (unchanged
   semantics) but no longer feeds the conflict counters.

**Consequences.** Marker days behave as pure calendar annotations; real double-bookings
still warn (counting only the real bookings sharing the dates). The editing-booking
self-exclusion moved from count-subtraction to an id filter — same behavior, simpler.

## ADR-077 — NOTES module: Keep-style notes tab (2026-09-10)

**Status:** accepted.

**Context.** Venue owners keep operational notes (vendor lists, checklists, day plans)
outside the app. Shared migration `005_notes.sql` (samaroh-shared) created `notes`,
`note_tags` and `note_tag_links` with a new `notes` permission module
(view/create/edit/delete — no amounts, so no `view_amounts` key); the Android app gains
a fifth bottom tab with a Keep-style UI.

**Decision.**
1. **Contract extensions (additive).**
   - `core:model`: `Note` (kind note|checklist, title/content, `checklist` as a
     `List<NoteChecklistItem>` — ONE LWW jsonb blob per note, never child rows —
     `color` = booking-colors key, `pinned`, `status` active|completed|trashed,
     `completedAt`/`trashedAt`), `NoteTag`, `NoteTagLink` (SOFT links: untag sets
     `deleted_at`, retag clears it), `NoteStatus` (strict wire enum), `NoteKind`
     (tolerant — unknown → NOTE, like `EventTypeKind`), and
     `MemberPermissions.notes: NotesPermissions` between inventory and reports
     (mirrors the schema; presets: Viewer=view, Staff=view+create, Manager=all).
     The matrix editor derives the new rows automatically from the JSON projection;
     only the group label needed a mapping (`notes.permission.group`).
   - `core:database` v11 → v12 (`MIGRATION_11_12`): the three tables; instants as
     epoch-millis, the checklist as the wire JSON document (TEXT), wire-string enums.
     `note_tag_links` keeps its composite PK `(note_id, tag_id)`.
   - `core:data`: new `NotesRepository` (+ Room impl): live per-business flows for
     notes/tags/links, `saveNote`/`saveTag`/`saveTagLink` (Room + outbox in one step),
     `purgeNote` (tombstone + DELETE push) and `purgeTrashedBefore` for the sweep.
2. **Sync wiring, incl. FIRST composite-PK table.** `SyncTables` gains `notes`
   (enum-cased `status`+`kind`; the checklist jsonb passes through `WireConverter`
   untouched), `note_tags`, and `note_tag_links` with a new `idColumn2` spec field:
   the keyset pull orders/filters by `(updated_at, note_id, tag_id)` — with a two-column
   PK the single id tie-breaker is not unique (bulk tag writes share one trigger
   timestamp AND one note_id), so a page boundary inside such a tie block would skip
   rows without the third leg (the ADR-024/060 lesson). The sync entity id of such rows
   is `"noteId|tagId"` ('|' never appears in uuids); repositories enqueue the same
   composite string so LWW matching holds. Links are NEVER hard-deleted or DELETE-op'd
   (soft links only), so `updateTombstone` stays single-column. `completed_at`/
   `trashed_at` joined `WireConverter`'s timestamp normalization; `titleOf` learned
   `title` for conflict notifications.
3. **Lifecycle semantics.** Trash/restore/complete/pin are `notes.edit`-gated status
   UPDATEs (matches the RLS mapping — RLS can't see which column an UPDATE touches).
   Delete on an active/completed note → Trash (`trashed_at` stamped). `notes.delete`
   gates "delete forever" (Trash purge with confirmation) AND the client-side 30-day
   sweep: `NotesTrashSweeper` hard-tombstones live TRASHED notes older than 30 days,
   running as a `PostSyncHook` (multibound — covers app start via the startup sync
   nudge) and on Notes-tab open (covers offline-only installs). Purge = tombstone;
   synced rows are never hard-deleted (§8).
4. **UI (feature:notes, single destination).** Hamburger DRAWER (Notes / Completed /
   Trash / divider / tag list as filters), live search over title+content+checklist
   items+tag names, pinned-section-first staggered 2-column card grid (card colour =
   booking-colors palette; checklist previews with inline, edit-gated checkbox toggles;
   tag chips), TWO bottom create buttons ("Create note" / "Create checklist") in the
   expenses gave/got bar shape, and the note POPUP dialog: view mode (Share via
   plain-text `ACTION_SEND` incl. `[x]`/`[ ]` checklist state, Edit, Complete/Restore,
   Delete, pin toggle) and edit mode (title, body or checklist add/toggle/remove/
   move-up, `ColorSwatchPicker` reuse, tag chips with type-ahead filter + create-on-
   the-fly that reuses live names case-insensitively). Every mutation is
   permission-gated in the ViewModel too; a view-only member gets a Share-only popup.
5. **Tab gating.** `NavPermissions` adds the Notes route (hidden without `notes.view`,
   between Inventory and Menu); `NotesSession` mirrors `ExpensesSession` (owners pass,
   signed-out/offline keeps owner-mode).

**Consequences.** The fifth tab ships offline-first like every module. The `idColumn2`
engine extension is generic — future composite-PK tables reuse it. The web track owns
the same schema; nothing here is Android-specific on the wire.

## ADR-078 — "Create invoice" share-sheet target (2026-09-10)

**Status:** accepted.

**Context.** Owners receive supplier invoices as WhatsApp images/PDFs and re-enter them
manually. Sharing the file straight into the expenses add-entry flow removes the
re-picking dance.

**Decision.**
1. **Manifest activity-alias** `.CreateInvoiceShareTarget` (targets the singleTask
   `MainActivity`, localized label `expenses.share_target.label`) with an `ACTION_SEND`
   filter for `image/*` + `application/pdf` — an alias so the share sheet shows its own
   label without a second activity.
2. **Routing.** `ShareTargetIntents.parse` (testable) re-validates the intent (SEND +
   `EXTRA_STREAM` + image/PDF mime, resolver-resolved when the sender declared a
   wildcard) on cold start (`onCreate`) and warm delivery (`onNewIntent`). The file
   parks in the one-shot process singleton `ShareTargetHolder` (a content uri survives
   neither nav-arg encoding nor process death, and the read grant is process-scoped);
   the shell lands on the Expenses tab and the feature graph opens the party picker.
3. **Gates.** The picker REQUIRES a signed-in session AND `expenses.create` (owners
   pass) — unlike the in-app owner-mode default, a signed-out device gets the graceful
   `share_target.signed_out` message, a permission-less member `share_target.no_permission`.
4. **Party picker** ("Who is this invoice for?"): the business's parties with the same
   `FuzzyNameMatcher` normalized type-ahead the home list/add-person flow uses; picking
   navigates to add-entry (direction PAID — an invoice to pay) with a `fromShare` flag.
5. **Prefill.** `AddEntryViewModel` consumes the holder when `fromShare` is set and
   pushes the file through the EXACT existing picked-attachment pipeline
   (`AttachmentCompressor` → staged chip → save → metadata row + Drive upload queue).
   Consuming clears the holder so a later plain add-entry never re-attaches a stale
   share; abandoning the picker clears it too.

**Consequences.** The system share sheet gains a Samaroh "Create invoice" entry for
images and PDFs everywhere (Photos, Files, chat apps). Pre-onboarding shares simply
open the app to onboarding — no crash path; everything downstream reuses ADR-050/052
attachment behavior unchanged.

## ADR-079 — Notes feedback batch: compact dot picker, tag type-ahead, tag management, phantom-row guards (2026-09-10)

**Status:** accepted.

**Context.** Owner feedback on the notes tab (ADR-077): the 4-per-row swatch grid
dwarfs the note editor; the tag row listed EVERY business tag; tags could not be
renamed or deleted; and the notes grid showed grey empty "phantom" rows.

**Decision.**
1. **Compact colour dots** — `core:designsystem` gains `ColorSwatchDotsRow`, a compact
   variant of `ColorSwatchPicker` (same `ColorSwatchEntry` contract, ADR-030/031
   semantics): ONE horizontally scrollable row (ChipRow pattern) of 26dp visual dots
   inside 48dp touch targets; selected = primary ring, effective default = thinner
   secondary ring, Default keeps the slash vocabulary. Used by the NOTE editor and the
   BOOKING form; the Menu event-type dialog keeps the grid variant. The note editor's
   content field grows to `minLines = 8` with the freed space.
2. **Tag type-ahead** — the note editor never lists all tags. `TypeAheadField`
   (300 ms debounce) surfaces at most 8 matching live tags as the user types, plus a
   `Create "x"` suggestion when no live tag matches exactly; chosen tags render as
   removable `InputChip`s. Pure suggestion shaping lives in
   `NotesFilter.tagSuggestions` (blank query → NO suggestions).
3. **Tag management** — an edit icon next to the drawer's Tags header (notes.edit
   gated) opens a manage-tags dialog: inline RENAME with case-insensitive
   duplicate-name validation against live tags, and DELETE confirmed with the tag's
   live linked-note count. Confirm tombstones the tag AND soft-unlinks its live links
   (existing `saveTag`/`saveTagLink` upserts — no repository/DAO contract change);
   notes stay untouched, active drawer filters on the tag clear.
4. **Phantom-row guards** — blank-text checklist items never render in card previews
   or the view popup (`NotesFilter.checklistPreview`); `RoomNotesRepository.saveNote`
   strips blank items at the repository boundary (covers inline toggles and future
   callers, plus divergent rows arriving from other clients get normalized on next
   local save); and saving a brand-new note with no title, content or non-blank item
   is a dismiss, not a persist (no empty grey cards).

**Consequences.** Both colour pickers share one compact component; note/booking forms
get their vertical space back. Blank checklist items become unrepresentable through
Android save paths and invisible if synced in from elsewhere. Tag hygiene (rename/
delete) no longer requires SQL.

## ADR-080 — Business-profile editor permission gate + discardable failed sync items (2026-09-11)

**Status:** accepted.

**Context.** A viewer could open Settings → Business profile, edit and save: the local
save "succeeded" (Room + outbox), then the push died with an RLS violation that sat in
Sync status retrying forever. Two gaps: the profile editor was the ONE Settings write
surface with no §3 layer-2 UI gate (gcal toggle, backup, event types and members were
already gated — audited in this change), and a permanently rejected outbox item had no
way out.

**What.**

1. **Profile editor gate.** `BusinessProfileViewModel` gains
   `canEdit: StateFlow<Boolean?>` — owner or `settings.manage_business`, null until the
   first permission emission (no editor flash — the ADR-038 pattern; signed-out/offline
   stays owner-mode editable). `save()`/`setLogo()` refuse when not editable (defence in
   depth). The screen renders a read-only label+value view of the same details plus a
   localized hint (`settings.business.read_only_hint`) for everyone else — save button,
   logo picker and editable fields are hidden entirely (hide, never grey, ADR-038).
   `SettingsViewModel.setGcalSyncEnabled` / `setBackupFrequency` / `backUpNow` gain the
   matching VM-level guards their UI gates already implied (parity with
   `EventTypesViewModel`).

2. **Discard change (frozen-contract additive extensions).** `SyncStatus` gains
   `suspend fun discardItem(outboxId: Long)` (same additive pattern as ADR-029's
   `isSyncing`); `OutboxDao` gains `entryById`; `SyncCursorDao` gains
   `delete(businessId, tableName)`. The Sync status screen's error rows (expanded) offer
   a localized **Discard change** action behind a confirmation dialog (reuses the web
   track's `settings.sync.discard_confirm_title/_message` keys; snackbar
   `settings.sync.discarded`). `RoomSyncStatus.discardItem` removes the outbox row,
   **drops the entity's table pull cursor** (payload `business_id` scope, or the global
   scope for unscoped tables) and requests an immediate sync: the pull cursor has already
   passed the rejected row, so without the reset the diverged local row (the viewer's
   phantom edit) would persist until the row next changed remotely. The EPOCH re-pull is
   safe — identical rows re-apply as no-ops (ADR-051) — just not free; discard is a rare,
   user-confirmed action.

**Why hide instead of grey.** Owner requirement (§3): members must not see affordances
they cannot use. Postgres RLS remains the authoritative layer; all of this is §3 layer 2.

**Consequences.** Viewers see business details read-only and can no longer create doomed
outbox rows from the profile editor; stuck RLS-rejected items are user-dismissable and
the device converges back to the server's state on the next sync. One deliberate
non-goal: discard does not try to surgically revert the local row itself — the cursor
reset + re-pull is the single convergence mechanism.

## ADR-081 — Note popup overhaul: wide dialog, create-mode pin removal, checklist drag reorder, compact remove cross (2026-09-11)

**Status:** accepted; point 3 (checkbox-handle drag) and the editable-row model superseded by ADR-082.

**Context.** Owner feedback on the note popup (ADR-077/079): the dialog feels cramped —
the platform default width wastes screen, the create popup's pin icon crowds the header,
the per-row move-up arrow + full-size remove cross eat checklist row width, and one-step
move-up is a clumsy way to reorder.

**Decision.**
1. **Near-full-width dialog** — `NoteEditorDialog` sets
   `DialogProperties(usePlatformDefaultWidth = false)` and sizes the surface at
   `fillMaxWidth(0.95f)`: slim margins, materially wider text fields.
2. **No pin in the CREATE popup** — the header's pin toggle renders only for existing
   notes (`pinToggleVisible`: `canEdit && ACTIVE && noteId != null`); a new note always
   starts unpinned. Remaining pin surfaces: the toggle in the view-mode popup and the
   edit popup of an existing note (immediate vs buffered, unchanged from ADR-077), plus
   the read-only pinned badge on grid cards and the pinned-first grid split.
3. **Checklist drag reorder** — the move-up arrow is gone. LONG-PRESSING a row's
   CHECKBOX picks the row up (`LongPress` haptic) via
   `detectDragGesturesAfterLongPress`; the row translates with the finger
   (`graphicsLayer` + `zIndex`) and swaps one position each time it crosses a
   neighbour's measured midpoint, compensating the drag offset by the crossed row's
   height so the motion stays continuous. The index maths is the pure
   `ChecklistReorder.move` (unit-tested); the ViewModel API is
   `moveChecklistItem(itemId, toIndex)` (replaces `moveChecklistItemUp` — the
   `notes_editor_move_up` key stays in the catalog for the web track). Rows are wrapped
   in `key(item.id)` so the active gesture survives reorder recompositions.
4. **Compact remove cross** — `ExplainableIcon` gains optional `targetSize`/`iconSize`
   (defaults 48/24dp, §6 unchanged); checklist rows use the 32/18dp compact variant so
   the per-item cross reads differently from the dialog's 48dp top close cross and the
   row saves width. Compact targets stay ≥32dp.

**Consequences.** The popup uses the screen it has; checklist reordering is one gesture
instead of N taps of an arrow. Trade-off accepted: the per-item remove target drops
below the 48dp default (dense in-row control, ≥32dp floor); the checkbox keeps its full
target and still toggles on tap — long-press is additive.

## ADR-082 — Notes: fine-grained checklist permissions, live view popup, add-only checklist rows with whole-row drag (2026-09-11)

**Status:** accepted. Supersedes ADR-081 point 3 (checkbox-handle drag) and the
editable checklist rows of ADR-077/081. Contract change: `core:model`
`NotesPermissions` gains two keys mirroring shared schema/migration 007.

**Context.** Three drivers landed together. (1) Shared migration 007
(`samaroh-shared` 84adc7d) split the notes permissions: `view_checklists`
(ABSENT → inherits `view`) and `toggle_checklist` (ABSENT → inherits `edit`),
with RLS + a BEFORE UPDATE guard enforcing that a toggle-only member may change
ONLY checklist `done` flags (plus `updated_by = auth.uid()`; `updated_at` is
server-set). (2) Bug: the note VIEW popup rendered the snapshot taken at open —
an inline checkbox toggle persisted to Room but the open popup never updated.
(3) Owner feedback simplified the checklist editor; the web track shipped the
model first (69c03cc) and Android must match its semantics.

**Decision.**
1. **`NotesPermissions.viewChecklists`/`toggleChecklist` are NULLABLE**
   (`Boolean?`, wire keys `view_checklists`/`toggle_checklist`): absent must stay
   distinguishable from explicit false, because absent INHERITS the parent action
   and explicit false never falls through — the client normalizes exactly like
   the DB (`coalesce(view_checklists, view, false)` /
   `coalesce(toggle_checklist, edit, false)`) via the `viewChecklistsEffective` /
   `toggleChecklistEffective` accessors, the ONLY sanctioned read path for
   gating. Default wire encoding omits unset keys, so pre-007 member rows keep
   inheriting after any re-save.
2. **Matrix editor renders NORMALIZED values and writes EXPLICIT ones.**
   `PermissionMatrix.groups` resolves a JSON-null inheriting action to its
   parent's value (the member's real capability); flipping such a row pins the
   explicit negation — from then on that key no longer follows its parent. The
   notes group labels come from the shared `notes.permission.*` keys (the
   checklist split makes generic "View"/"Edit" ambiguous there).
3. **Enforcement:** without normalized `view_checklists`, checklists are
   filtered out of the home pipeline ahead of everything else — grid, search,
   section empty-states and drawer tag counts all derive from the filtered
   cards, and `openNote` can't reach them. Inline checkbox toggles (cards + view
   popup) gate on normalized `toggle_checklist` instead of `notes.edit`. The
   **Create checklist button requires `create` AND normalized
   `view_checklists`** — a member who cannot SEE checklists must not create one
   they could never find again (UI hides the button; the ViewModel re-guards).
   Toggle pushes stay full-row upserts: the DB guard compares OLD vs NEW per
   column, so an up-to-date local row passes; a stale row is rejected and the
   outbox op is rebased by the next pull (LWW), same as every other conflict.
4. **The VIEW popup observes the live note.** The home state overlays the open
   (non-editing) editor with the note's current Room row (title, content,
   checklist, colour, pin, status, tags) on every emission — inline toggles,
   concurrent edits and sync pulls reflect instantly. Edit mode keeps its buffer
   untouched; `startEditing` seeds from the overlaid (live) state, and
   `togglePin` no longer hand-patches the editor.
5. **Checked items render struck-through** (with the dimmed on-surface-variant
   colour in the popup) in the view popup, the edit rows and card previews —
   one consistent affordance across all three checklist surfaces.
6. **Checklist rows are ADD-ONLY and drag as whole rows** (matching web
   69c03cc): a row is checkbox + plain text + the compact 32/18dp remove cross —
   to change a text, remove and re-add. ONE "Add item" field sits pinned below
   the rows: Enter (IME Done) appends the trimmed text, clears the field and
   KEEPS focus for the next item; Save folds a typed-but-not-entered text in.
   LONG-PRESSING anywhere on a row picks it up (LongPress haptic, 8dp
   `shadowElevation`, 1.03 scale, zIndex 1); the row follows the finger, the
   hovered target slot advances on midpoint crossing (`RowDrag.targetIndexFor`)
   while neighbours animate aside with a 150 ms tween (`RowDrag.rowShift`), and
   the reorder commits ONCE on drop (`moveChecklistItem`) with the shift
   snapping (not animating) back so nothing double-moves. `RowDrag` is pure
   Kotlin, unit-tested against the same cases as the web `rowDrag.ts` suite;
   `ChecklistReorder.move` remains the commit-time index math. The ViewModel's
   `addChecklistItem()`/`setChecklistItemText` are replaced by
   `setNewItemText`/`commitNewItem`; a new checklist starts with ZERO rows (the
   phantom-card guard already dismisses an empty save).

**Consequences.** Owners can hand a member "tick the shopping list" without
"rewrite my notes"; both clients and the DB agree byte-for-byte on the
inheritance rule. The popup can no longer go stale by construction. Items lose
in-place text editing — accepted (owner call; removal + re-add covers the rare
fix) in exchange for a calmer editor and an unambiguous whole-row drag.

## ADR-083 — Tombstoned names never block re-creation: LIVE-only, case-insensitive name uniqueness (shared migration 008) (2026-09-25)

**Status:** accepted (contract change in `samaroh-shared`, submodule bump to follow;
no Room schema change; additive DAO test only).

**Context.** The owner deleted parties and later tried to add someone with the same
name again ("bhuneshwar singh", "Ganga Bhog", …). The outbox items never left the
device: every retry failed with PostgREST 409 / Postgres `23505` on
`parties_business_id_name_key` (live probes T1–T4 on 2026-09-25; the earlier
`42501` report was not reproducible). Root cause: the 001 baseline declared
`unique (business_id, name)` on `parties` and `master_items` as plain NON-PARTIAL
constraints, so a soft-deleted (tombstoned) row keeps owning its name forever.
Both clients already dedup against LIVE rows only and mint a fresh id for a
re-created name, so every re-create of a deleted name was blocked server-side.
`note_tags` (005) and `event_types` (001) already used partial indexes and were
never affected.

**Decision.**

1. **Server contract (shared `008_live_name_uniqueness.sql`).** The two plain
   constraints are dropped and replaced by partial unique indexes on
   `(business_id, lower(name)) WHERE deleted_at IS NULL`
   (`uq_parties_biz_name`, `uq_master_items_biz_name`) — the same shape as
   `uq_note_tags_biz_name`. Uniqueness is now (a) over LIVE rows only and
   (b) CASE-INSENSITIVE, which is stricter than before for mixed-case twins; the
   migration pre-checks live data and aborts listing any offending names
   (live DB had none).
2. **Client contract (unchanged, now pinned).** Clients NEVER resurrect a
   tombstoned id — a re-created name is a brand-new row with a new UUID
   (`AddPersonViewModel.save`, `MasterlistViewModel`, tag/preset creation). Every
   duplicate-steering source stays LIVE-only and case-insensitive:
   `PartyDao.partiesWithBalance`/`searchByName`, `MasterItemDao.itemsForBusiness`/
   `searchByName`, `NoteTagDao.tagsForBusiness`, `EventTypeDao.countLabelUses`
   (all `deleted_at IS NULL`, matched with `FuzzyNameMatcher.normalize` /
   `equals(ignoreCase = true)` / `COLLATE NOCASE`). Room keeps NO local uniqueness
   on names, so a tombstoned twin and its live re-creation coexist on device
   exactly as on the server. New `LiveNameSteeringDaoTest` pins all four sources.
3. **Self-healing.** Nothing to do on the device: the stuck outbox items are plain
   inserts with fresh ids; once 008 is applied server-side the next sync retry
   succeeds (23505 was the only rejection).

**Consequences.** Deleting and re-adding a person/item works on both clients.
Because names are now case-insensitively unique server-side, a client that lets
"Ram Sweets" and "ram sweets" both exist would get 23505 — both clients already
reject that case-insensitively, so behaviour is unchanged in practice. Anything
that ever relied on `ON CONFLICT (business_id, name)` would break (audited: nothing
in either app or the Planning import scripts does).

## ADR-084 — Expense-attachment parity: tombstone pull leg, edit-form removal, item-list search (2026-09-27)

**Status:** accepted. Additive only: a new `SyncTableSpec` field, one new
`sync_cursors` key shape, additive ViewModel/UI, one new shared string key
(`inventory.masterlist.no_results_message`, shared 7127e68). No Room schema change,
no server migration, no wire-shape change.

**Context.** Three web/Android gaps reported by the owner.

1. *Remote bill removals never reached Android.* A bill removed on the web (or in
   another phone's viewer) stayed visible here after every sync. Root cause is in the
   pull, not the applier or the image cache: `expense_attachments` is an IMMUTABLE table
   (no `updated_at` by design — 001_schema.sql), so it pulls by a `created_at` keyset.
   Every client removes an attachment by writing `deleted_at` ONLY (web
   `updateExpense` → `.update({deleted_at})`; Android `updateTombstone(...,
   touchUpdatedAt = false)`), which never moves the row past the device's `created_at`
   cursor — the tombstone sits BEHIND the cursor forever and is never re-served. The
   `LocalApplier` would have applied it correctly had it ever arrived. This affected
   Android→Android removals too, not just web→Android.
2. *Edit entry could add bills but not remove saved ones.* The ADR-053 viewer delete
   exists, but the edit form (the place the web offers removal) showed only newly
   staged files; saved attachments were invisible there, and the 4-bill cap ignored
   them.
3. *Item list had no search* while the stock screen and the web Masterlist both do.

**Decision.**

1. **Tombstone pull leg for immutable tables.** `SyncTableSpec.tombstoneCursorColumn`
   (set to `deleted_at` for `expense_attachments` only) makes `SyncEngine.pullTable`
   run a SECOND keyset pull over `(deleted_at, id)` after the main `created_at` leg,
   with its own persisted position under `sync_cursors.table_name =
   "expense_attachments#deleted_at"` (`SyncTableSpec.tombstoneCursorKey`). Postgres
   `>`/`>=` exclude NULLs, so live rows are never re-served by this leg; the same
   `applyWithLww` path handles it (a remote tombstone still drops a pending local op).
   The ADR-080 discard reset clears both legs' cursors. Chosen over adding
   `updated_at` + trigger server-side because it is purely client-side, works
   against the CURRENT schema on install (no "migration must land first" window in
   which attachments would stop syncing), and keeps the immutable-row contract intact.
   The first run after upgrade pulls every historical attachment tombstone once (cheap
   metadata rows; idempotent applies).
2. **Edit-form removal mirrors the web dialog's UX and wire contract.** In edit mode
   the form lists the entry's live attachments (a one-shot snapshot at open — a pull
   mid-edit must not resurrect a chip the user removed) before the newly staged ones,
   each with the existing compact X (`expenses.entry.remove_attachment`, no confirm —
   the web chip has none). Removal is DEFERRED to Save exactly like web
   (`removedAttachmentIds` → applied in `updateExpense`): Back/cancel keeps every bill.
   On Save each removed attachment runs the existing ADR-053 `AttachmentDeleter`
   cascade — row tombstone + outbox DELETE (the authoritative, web-identical wire
   write), local cache file removal, and BEST-EFFORT Drive `files.delete` when a
   `drive_file_id` exists and Google is linked. *Drive handling choice:* web leaves the
   Drive file in place only because it has no Drive client at all (its ADR calls the
   removal "a legitimate metadata tombstone"); Android already owns a Drive client and
   an accepted contract (ADR-053) that deletes the orphan for the same row tombstone,
   so the edit form reuses it rather than introducing a second, weaker removal path in
   the same app. The cross-device contract both clients share is the tombstone; the
   Drive delete stays non-fatal and swallowed. The 4-bill cap now counts kept existing
   + newly staged (`AddEntryState.attachmentCount`). Gated as before: the edit route
   itself requires `expenses.edit`.
3. **Item-list search** = the stock-screen component and rule verbatim (outlined
   field, `inventory.list.search_placeholder`, live case-insensitive name substring,
   hidden while the list is empty), with the `inventory.list.no_results` title and the
   new `inventory.masterlist.no_results_message` body. `MasterlistViewModel.items`
   stays unfiltered (the duplicate-name suggestions must see every item);
   `listState` carries the filtered view.

**Consequences.** Removals converge on every device within one sync in both
directions. Anything else that ever becomes an immutable, tombstone-only table gets
convergence by setting one field. The redundant `created_at` cursor doc in
`SyncTables` now points here.

## ADR-085 — FILES module: Drive-indexed file storage, restricted folders, nav overflow rule (shared migration 009) (2026-09-29)

**Status:** accepted. Implements `samaroh-shared/docs/files-tab-design.md` (decisions
D1–D22) — the cross-platform contract the web track implements in parallel. Additive:
new `feature:files` module, Room 12→13, new `FilesRepository` interface, new
`SyncTableSpec` field, new `core:data` seams, permission model extension.

**Context.** Owner requirement: a Files tab behaving like file storage proxying to the
business's Google Drive folder — folders, uploads of any type, search, view/upload/
delete permissions, folder-level access, and a share-sheet entry (ADR-086). The design
stage fixed the contract: three Supabase tables `folders`/`files`/`folder_access` as a
METADATA INDEX; bytes live in the UPLOADER's own Drive (`drive.file`, ADR-065 posture),
shared anyone-with-link inline; all three rows MUTABLE with `updated_at` (one pull leg).

**Decision (Android).**

1. **Model/Room.** `Folder`, `FileItem`, `FolderAccess` in `core:model`;
   `FilesPermissions(view, upload, manage_folders?, delete)` with
   `manageFoldersEffective = manage_folders ?? upload` (byte-for-byte the DB
   `has_files_perm` coalesce; explicit false never falls through). Presets per D7 (Staff
   materializes `manage_folders=true`). Room `MIGRATION_12_13` adds the three tables;
   `files` carries the DEVICE-ONLY `local_cache_path` / `drive_permission_ensured`
   columns (the bills shape) which `LocalApplier` preserves across pulls. `FileItem.
   driveFileId` is nullable locally ONLY while the upload waits in the outbox.
2. **Repository (`RoomFilesRepository`).** Room + outbox in one step. Tombstones are
   whole-row UPSERTs carrying `deleted_at` (mutable-row contract, D10); folder delete
   cascades CLIENT-SIDE children-first, files before folders, one op per row
   (ADR-028 style). `folder_access` rows are soft links with the composite
   `"folderId|memberId"` entity id (ADR-077 shape) — never a DELETE op.
3. **Sync.** `SyncTables` += `folders`, `files` (`localOnlyKeys` = the two device
   columns), `folder_access` (`idColumn=folder_id`, `idColumn2=member_id`). `files`
   UPSERTs go through the new `FilesUploader` seam (`core:data`, bound by `core:google`
   `DriveFilesUploader`): upload to `Samaroh/{Business}/files/{Folder}/{Sub}/{name}`
   (`DriveTarget.Files`, find-or-create, original bytes + original name) → inline
   anyone-with-link permission (repair pass `DriveAttachmentPermissionRepair` extended to
   `files`, 10 rows/run) → payload patched with `drive_file_id` → row push. A staged row
   tombstoned before it ever uploaded yields `UploadResult.Obsolete` / a tombstone
   payload with a null id, and the engine DROPS the op (nothing exists server-side).
   Unlinked → op held with the existing `attachment-pending-storage-link` marker.
4. **`created_at` is SERVER-OWNED for `folders`/`files` (`SyncTableSpec.serverOwnedKeys`,
   stripped by `WireConverter.toWire`).** Live verification found the 009 guard triggers
   compare `new.created_at <> old.created_at` EXACTLY, while Room persists instants at
   millisecond precision (ADR-051) and Postgres keeps microseconds: the first whole-row
   upsert after any pull (rename, restrict, tombstone) was rejected with
   `folders: id, business_id, parent_id, created_by and created_at are immutable`. The
   web never trips it because it omits `created_at` on insert (server default) and
   PATCHes on update. Android now omits `created_at` on every push of these two tables:
   INSERT takes the server default (identical to web), ON CONFLICT UPDATE leaves it
   untouched. Consequence: an offline-created row's `created_at` becomes its first-sync
   time (as on web). **Contract note for the release stage:** any future guard-pinned
   `timestamptz` column needs the same treatment (or a `date_trunc('milliseconds', …)`
   compare server-side); `folder_access` has no guard and is unchanged.
5. **UI (`feature:files`).** Single destination with in-memory folder navigation
   (breadcrumbs `All files › …`, Up, system back = up one level), GLOBAL search over
   the accessible index with `files.search.result_path` subtitles (D11), grid/list
   toggle persisted per device (`FilesViewPreferences`), folders A–Z then files newest
   first, `Restricted` chip, thumbnails (staged/cached image file or the public Drive
   thumbnail for images/PDFs, type icon otherwise), `Uploading…` / pending-unlinked
   badges. Long-press sheets: file → Open / Open in Google Drive / Download / Copy link /
   Delete; folder → Rename / Manage access (owner only) / Delete. Open: images → the
   shared `ImageViewerDialog` over `FileContentResolver` (staged original → `files-cache/`
   via the ADR-059 `DriveFileFetcher` ladder); others → `drive.google.com/file/d/{id}/view`
   in a Chrome Custom Tab (`androidx.browser` 1.8.0 added). Download → `MediaStoreImageSaver`
   (any MIME; it is a byte copy). Every affordance is permission-HIDDEN (ADR-038):
   `upload` → FAB; `manage_folders` (effective) → New folder / Rename; `delete` →
   delete actions; owner → Manage access. Rows under a tombstoned ancestor are hidden
   client-side (no server cascade, D2); a stale folder id shows `files.access.no_access`.
6. **Upload (D8/D13).** System `OpenMultipleDocuments` picker (`*/*`); `FileUploadIntake`
   copies ORIGINAL bytes into `files-staging/{id}` (bounded copy: >25 MiB rejected
   before/while copying → `files.upload.too_large`; >20 → `files.upload.too_many`;
   unreadable stream → `files.upload.failed`), writes the row + outbox op, nudges sync.
   Configured-but-unlinked users get the `Connect Google Drive` prompt first (Connect =
   ADR-049 link flow incl. consent intent, then the picker; Not now = picker anyway,
   staged with `files.upload.pending_unlinked`). Unconfigured Google skips the prompt.
   Depth cap 10 enforced at folder creation. *Deviation from the doc's wording:* Android
   surfaces `files.upload.queued` at staging time and the row's `Uploading…` badge
   disappears when the background drain finishes; `files.upload.done` /
   `files.upload.in_progress` are NOT shown on Android (the upload happens in the sync
   worker, not in the screen's lifetime). Those two keys stay web-consumed.
7. **Access editor (D6).** Owner-only dialog: Everyone / Only selected members +
   checklist of non-owner, non-revoked members (display names). Save writes
   `folders.restricted` and the `folder_access` diff as soft-link upserts (re-grant reuses
   the PK row). Members see exactly what RLS returned; no client re-derivation.
8. **Navigation (D15).** `FILES_ROUTE` is a top-level module in canonical order
   Booking, Expenses, Inventory, Notes, Files, Menu. `NavPermissions.barTabRoutes` caps
   the bottom bar at `BAR_MODULE_CAP = 4` visible modules + Menu; `overflowModuleRoutes`
   feed a **"More" section at the top of the Menu tab** (`MenuOverflowModule` rows,
   `files.nav.more_section`) and the menu search index (`MenuSearchTarget.Module`).
   While an overflowed module is the current destination the Menu bar item stays
   highlighted. App Link `/{locale}/files` → Files (`AppLink.Files`).
9. **Permissions UI.** `PermissionMatrix.inheritsFrom += manage_folders → upload`;
   the editor renders the `files` group with the shared `files.permission.*` labels;
   `fullAccess()` includes files.
10. **Backup (D20).** `BackupExporter.BUSINESS_SCOPED_TABLES` += `folders`, `files`,
    `folder_access`; uploaded `files` rows join the attachment manifest
    (`drive_file_id`, `name`, `mime_type`); `docs/backup-format.md` updated; the schema
    guard test covers the three tables.

**Verification.** Full gate green (1268 unit tests incl. new sync/repo/DAO/migration/
ViewModel/tree/routing tests). Emulator (Android_16_AOSP_Medium, owner test business,
migration 009 already applied live): Menu › More › Files, folder create → pushed,
restrict → pushed (after item 4), rename → pushed, share-sheet chooser + folder picker,
in-app picker staging (badge, viewer, search path, sheet), cascade delete → server
tombstone, staged-file op dropped; Hindi strings. NOT verified live: the Drive upload
itself and Open in Drive / Copy link / Download of an uploaded file (the AOSP emulator
has no Google account — the op stayed queued with the storage-link marker, exactly the
unlinked contract); covered by the fake-Drive unit tests.

## ADR-086 — Unified share target: "Save to Samaroh" chooser (invoice / item photo / Files) (2026-09-29)

**Status:** accepted (design D18). Replaces the ADR-078 `.CreateInvoiceShareTarget`
alias; the ADR-078 party-picker flow itself is unchanged.

**Decision.**

1. **Manifest.** ONE `activity-alias` `.ShareTarget` → `MainActivity`, label
   `files.share_target.label`, filters `ACTION_SEND` + `ACTION_SEND_MULTIPLE` for `*/*`.
2. **Intake.** `ShareIntents.parse` (app) turns either action into `List<SharedFile>`
   (uri, MIME from the ContentResolver — a wildcard declaration is never trusted — name,
   size) parked in the `core:data` `ShareIntakeHolder` singleton (uris do not survive
   nav args). `MainActivity` raises `pendingShare`; the shell shows `ShareChooserDialog`.
3. **Routing (`ShareRouting.availableActions`, pure, unit-tested).** Create invoice:
   single image/PDF ∧ `expenses.create`; Set as item photo: single image ∧
   `inventory.manage_master_items`; Save to Files: ≤ 20 files of any MIME ∧
   `files.upload`. Owners pass every gate; rows are permission-HIDDEN; nothing left →
   `files.share_target.no_options`; no business/session → `files.share_target.signed_out`;
   no usable stream → `files.share_target.unsupported`.
4. **Hand-offs.** Invoice → the existing expenses `ShareTargetHolder`/`SharedInvoiceFile`
   + party picker (ADR-078, unchanged). Item photo → Inventory tab, Masterlist,
   `SharedPhotoItemPickerDialog` (type-ahead over master items,
   `files.share_target.pick_item_title`) → the existing edit-item dialog with the picture
   pre-staged into the cropper (`MasterItemEditorDialog.initialPhotoUri`; the
   crop → ≤320px WebP → Drive-mirror pipeline is untouched); the pending uri lives in
   `MasterlistViewModel` so a shell recomposition cannot drop it. Save to Files → Files
   tab, `FolderPickerDialog` (whole accessible tree, top level preselected,
   `files.share_target.pick_folder_title`) → the same `FileUploadIntake` staging as the
   in-app picker → `files.share_target.saved`. The picker's visibility lives in
   `FilesViewModel.folderPickerVisible` for the same reason (a `remember`-only flag was
   lost when the shell recomposed the graph on the flag flip — found on the emulator).
5. **Removed.** `ShareTargetIntents` (expenses) and its test — the activity no longer
   parses invoice shares itself.

**Consequences.** Sharing anything to Samaroh always lands in one chooser; a member
without any of the three permissions sees a clear message instead of a dead end. The
emulator harness cannot grant MediaStore uri read permission from the shell, so the
chooser/picker flows were verified end-to-end while the payload copy was exercised via
the in-app picker and unit tests.

## ADR-087 — Menu becomes title-bar overflow (kebab); Files takes its bottom slot; picker "New folder" (2026-09-29)

**Status:** accepted (owner feedback on the 0.17 Files drop). Supersedes the ADR-085 D15
bottom-bar OVERFLOW rule (`BAR_MODULE_CAP` + the Menu's "More" section) on Android;
extends ADR-086's folder picker.

**Context.** ADR-085 kept the Menu as the fifth bar item and overflowed Files into a
"More" section inside it, so a full-permission owner reached the brand-new module via
Menu › More › Files. The owner wants Files DIRECTLY in the bar and the Menu out of it.

**Decision.**

1. **Bottom bar = modules only.** `NavPermissions.visibleTabRoutes` returns the visible
   modules in canonical order (Booking, Expenses, Inventory, Notes, Files) — five at
   most, exactly Material 3's cap, so nothing overflows and `BAR_MODULE_CAP` /
   `barTabRoutes` / `overflowModuleRoutes` / `MenuOverflowModule` /
   `MenuSearchTarget.Module` are removed. A module without `<module>.view` is HIDDEN
   (ADR-038) and the bar simply has one fewer item — the Menu is never re-shown in its
   place. No visible module → no bar at all (`showsBottomBar`) and the shell starts on
   the Menu (`startDestination`). The `files.nav.more_section` key stays in the shared
   catalog (web-mobile still overflows; Android no longer references it).
2. **Menu = title-bar kebab.** A `MoreVert` `ExplainableIcon` (label
   `common.nav.menu`) sits in the shell app bar to the RIGHT of the sync cloud and
   pushes the existing `MENU_TAB_ROUTE` graph over the current tab
   (`navigate(MENU_TAB_ROUTE) { launchSingleTop }`); it is hidden while the Menu graph
   is open (`showsMenuKebab`). Everything the Menu tab held — search (ADR-075),
   identity/sign-out, Settings tree, Reports, Members (owner), About, Sync status —
   is untouched and reachable from the kebab. The Menu home gains a back arrow
   (`MenuScreenScaffold.onBack`) when a tab lies beneath it; system back and the
   arrow pop to that tab; tapping a bar tab pops the Menu (`popUpTo(start)`). Inside
   the Menu graph NO bar item is selected (`NavTabSelection` returns null — the
   ADR-042 "Menu stays highlighted" clause is retired). App Links `/menu…` and
   `/reports` push the Menu the same way (Reports on top); every other App Link and
   the reminder deep link are unaffected.
3. **Folder picker "New folder" (design D18 extension).** `FolderPickerDialog` (share
   sheet → Save to Files) gets a `New folder` row (`files.action.new_folder`,
   `CreateNewFolder` icon) at the end of the tree — permission-HIDDEN behind the
   effective `files.manage_folders` (inherits `upload`, D5) and hidden when the SELECTED
   row is at the depth cap (D13). It opens the standard `FolderNameDialog` validated
   against the selected parent's LIVE siblings; `FilesViewModel.createFolder(name,
   parentId)` now returns the new id synchronously (Room + outbox write in a tracked
   `Job`) and the picker selects it as the destination. `stage()` joins that job so the
   share never lands in a folder that has not been written yet. Move-to-folder is out of
   scope (D14), so this is the only choose-a-folder picker; any future one must reuse
   this dialog.

**Consequences.** Zero new string keys (`common.nav.menu`, `files.action.new_folder`
reused). `NavPermissions.visibleTabRoutes` may now be EMPTY; `MainViewModel.visibleTabs`
callers must go through `startDestination`. e2e tests open the Menu via the kebab's
content description. Web-mobile keeps the D15 overflow rule — this ADR is Android-only
(the shared design doc's D15 row describes the pre-087 Android behaviour).

## ADR-088 — Debug-build request auth-role diagnostics (`SamarohAuthz`) (2026-09-30)

**Status:** accepted (P0 investigation: every owner push failing RLS `42501` while the
app "looked synced").

**Context.** A sync run that carries only the anon key fails every upsert with `42501`
and gets empty pulls — indistinguishable in `SamarohSync` logs from a healthy run with
nothing to do. Diagnosing WHICH role a request executed as required a proxy.

**Decision.** `core:auth` installs `RequestAuthDiagnostics` on the shared Ktor client in
**debug builds only** (`BuildConfig.DEBUG` in `AuthModule.provideSupabaseClient`). It
logs, per Supabase request, `<METHOD> <path> role=<jwt role> sub=<8 chars>` (or
`no-authorization`) under tag `SamarohAuthz`, derived from the bearer JWT's claims.
Never the token itself, never in release. `adb logcat -s SamarohAuthz SamarohSync` now
answers "anon or user?" in one line.

**Consequences.** Debug-only interceptor (`@OptIn(SupabaseInternal)` for
`client.httpClient.httpClient`); no behaviour change. Release builds are untouched.

## ADR-089 — Sync never runs as `anon`: auth gate, signed-out banner, self-healing queue (2026-09-30)

**Status:** accepted (P0 fix, v0.18.1). Additive extensions of the FROZEN contracts:
`core:data` gains `SyncAuthGate`/`SyncAuthState`/`SyncErrorCodes` and
`SyncStatus.authState` (defaulted, ADR-029 pattern); `core:database` gains
`OutboxDao.holdAll`. Web parity in `samaroh-web` (`replayOutbox` guard +
`SessionLostBanner`).

**Context.** The owner's phone (v0.18.0) was found signed out. Root cause chain, with
evidence:

- supabase-kt 3.0.3 `AuthImpl.tryImportingSession` CLEARS the persisted session on any
  non-5xx refresh failure — log line *"Couldn't refresh session. The refresh token may
  have been revoked. Clearing session... (Status code 400)"*, then `clearSession()`,
  which reports `SessionStatus.NotAuthenticated(isSignOut = true)` — the same value a
  deliberate sign-out produces. Reproduced on the emulator by revoking the device's own
  session server-side (`POST /auth/v1/logout?scope=local`) and forcing a refresh:
  `Invalid Refresh Token: Refresh Token Not Found` → prefs key
  `sb-<ref>-supabase-co-session` wiped.
- The app then ran in "offline owner mode" (all tabs, `Menu → Not signed in` with NO
  sign-in action — the only way in was a full sign-out wipe), and the sync engine kept
  running with the anon key: every push `42501` (red cloud with a count but no
  explanation), every pull empty, `lastSyncTime` still stamped. With an empty queue
  the cloud icon was even the GREEN check.
- The startup expedited sync also RACED the auth library's storage load: the first
  `GET /rest/v1/businesses` went out as `role=anon` before *"Successfully loaded
  session from storage!"*.
- Ruled OUT (emulator, release APKs from GitHub): upgrading v0.17.0 → v0.18.0 over a
  signed-in install keeps the session (*"Successfully loaded session from storage!"*,
  identity row shows the owner, pull as `authenticated`). No persistence/R8/DataStore
  change shipped in 0.18.0. The phone's session was therefore revoked or expired
  SERVER-side (candidates: Supabase Auth "single session per user", session time-box /
  inactivity timeout, or a refresh-token-family revocation) — our own password-grant
  REST logins on 2026-09-25 and 2026-09-30 are the most likely trigger if single-session
  is enabled. A refresh-token REUSE (same token refreshed out of band, then by the app
  ~100 s later) did NOT evict the session on this project.

**Decision.**

1. **Auth gate.** `SyncAuthGate` (`core:data`), implemented by `SupabaseAuthManager`:
   `awaitAuthState()` calls `auth.awaitInitialization()` (fixes the startup race) and
   maps `SessionStatus` + a persisted marker to `SyncAuthState`: `SIGNED_IN`,
   `REFRESH_PENDING` (transient refresh failure — session kept, no network this run,
   WorkManager retries), `SIGNED_OUT` (no session BUT the marker says an account was
   signed in on this device), `NO_ACCOUNT` (never signed in / explicit sign-out),
   `NOT_CONFIGURED`. The marker is `auth_last_signed_in_user_id` in the settings
   DataStore — written on every successful sign-in and on every authenticated run,
   cleared by `signOut()`. It exists because `isSignOut` cannot tell a wipe from a
   sign-out (see Context).
2. **Engine pre-flight.** `SyncEngine.runSync()` awaits the gate FIRST. Anything but
   `SIGNED_IN` never touches the network: `SIGNED_OUT`/`NO_ACCOUNT` stamp every outbox
   row with `SyncErrorCodes.WAITING_FOR_SIGN_IN` via `OutboxDao.holdAll` (no
   `attempt_count` bump; overwrites stale `42501` texts) and return
   `SyncOutcome(authState=…)`; `REFRESH_PENDING` returns `networkFailed=true`.
   `RoomSyncStatus.itemErrors` filters the hold code out — held rows are PENDING, not
   errors (no "Discard" offered).
3. **Surfacing.** `SyncStatus.authState` feeds: the app-bar cloud icon (`SyncIndicator.
   needsSignIn` → red `CloudOff`, explanation `sync.signed_out.icon`, tap opens Sync
   status; never the green check while signed out); a persistent shell banner under the
   offline banner while `SIGNED_OUT` (`sync.signed_out.banner` + `Sign in`); the Sync
   status screen's error-container card (`sync.signed_out.status_title` /
   `sync.no_account.status_title` + message + `Sign in`) and heading
   `sync.waiting_for_sign_in.pending`; and the Menu identity row's `Sign in` action
   whenever there is no session and Supabase is configured (`menu.identity.sign_in`,
   shared with web).
4. **Re-sign-in path.** All three `Sign in` affordances navigate to
   `ONBOARDING_SIGN_IN_ROUTE` ON TOP of the current screen (local data intact — unlike the
   ADR-040 landing). `OnboardingViewModel`: entered at sign-in, back LEAVES the flow
   (`canGoBack()`); a lost session shows `onboarding.sign_in.signed_out_notice`;
   "Continue without an account" returns straight to the app (`DONE`) when a live
   business already exists instead of forking into a second one. Signing in as the
   SAME account hits the existing returning-user fast path (`existingBusinessId`) → the
   expedited sync drains the held queue with no further user action (emulator: held note
   pushed `role=authenticated`, banner and badge gone). A DIFFERENT account keeps today's
   behaviour: the server's RLS rejects the other business's rows (per-item errors);
   ADR-040 sign-out remains the supported way to switch accounts.
5. **Web parity.** `replayOutbox()` returns `signedOut=true` and leaves the queue
   untouched when `auth.getSession()` has no session (clients without an `auth`
   surface are trusted); `SessionLostBanner` (app layout, non-guest only) appears on
   `SIGNED_OUT` / a restored tab without a session and disappears — replaying the held
   queue — on `SIGNED_IN`/`TOKEN_REFRESHED`. Keys `auth.session_lost.{banner,sign_in}`.

**Consequences.** New shared keys: `sync.signed_out.{banner,action_sign_in,icon,
status_title,status_message}`, `sync.no_account.status_title`,
`sync.waiting_for_sign_in.pending`, `onboarding.sign_in.signed_out_notice`,
`auth.session_lost.{banner,sign_in}`. Offline/no-account users with queued changes now
see the red cloud + "Not signed in — changes stay on this device" instead of anonymous
`42501` errors. Tests: `SyncEngineAuthGateTest`, `SyncAuthStateMappingTest`,
`SyncIndicatorTest`, `MenuHomeViewModelTest`/`OnboardingViewModelTest` additions;
web `outbox-signed-out.test.ts`, `session-lost-banner.test.tsx`. The owner only has to
sign in again on the phone (0.18.1) — no data was lost: every change is still in the
local outbox and pushes on sign-in. Recommended owner check: Supabase Dashboard → Auth →
Sessions ("single session per user", time-box/inactivity settings); nothing to rotate.

## ADR-090 — Files feedback batch: rename & move (shared migration 010), lazy folder picker, wide chooser dialogs, open-file routing fix (2026-09-30)

**Status:** accepted (owner feedback on the 0.18 Files drop; web track implements the same
items in parallel from the revised design doc). Additive extensions of the FROZEN
contracts: `FilesRepository.updateFile`, `core:data` `FilesDriveMirror` seam,
`DriveService.fileParents`/`updateFile`, `core:google` `DriveFolderResolver`;
cross-feature component `WideDialog` in `core:designsystem`. Shared:
`supabase/migrations/010_files_rename_move.sql`, design doc D14/D16/D17/§6/§7 revised,
15 new `files.*` keys (en + hi).

**Context.** Six owner items: (1) rename files and folders; (2) folder pickers showed the
whole tree flat instead of a lazy root-first tree; (3)/(4) the folder picker and the
share-sheet chooser were too narrow with title-sized text; (5) opening an uploaded
non-image file asked for a Google account EVERY time; (6) move files/folders to another
folder. Design D14 had pinned `folder_id`/`parent_id` immutable server-side and left file
rename out of v1, so (1) and (6) needed a contract revision, not just UI.

**Root cause of (5).** ADR-085 opened non-image files with
`CustomTabsIntent.launchUrl(context, "https://drive.google.com/file/d/{id}/view")`. An
unpinned `CustomTabsIntent` is an implicit `ACTION_VIEW` on that URL; Android hands it to
the VERIFIED App Link owner of `drive.google.com` — the Google Drive app — instead of a
browser. Drive then runs its own account picker because the file is anyone-with-link in
ANOTHER account's Drive (or the phone's Drive app is signed into a different account than
the one Samaroh linked via Credential Manager), so every tap produced the chooser.
Expense bills never had the problem because they resolve the BYTES (`AttachmentContentResolver`
ladder) and fire `ACTION_VIEW` on a `FileProvider` content uri with the MIME (ADR-052).

**Decision.**

1. **Gating (mirrors the server, byte-for-byte).**
   - **File rename / move**: `files.delete` OR (`files.upload` ∧ `created_by = me`) —
     exactly the 009 `files_update` policy, so nothing the UI offers can be rejected by
     RLS later (a looser "any `files.upload`" gate would have let Staff rename another
     member's file locally and then 403 forever in the outbox). Owners pass via
     `canDelete`; the signed-out/offline default (every gate true) passes. Pure
     `FileActionGates.canRenameOrMoveFile`, evaluated per row (`FileRow.canRenameOrMove`,
     needs `FilesSession.userIdFlow`).
   - **Folder rename / move**: effective `files.manage_folders` (inherits `upload`, D5) —
     moving is restructuring the hierarchy, the same permission as create/rename.
   - Every action is permission-HIDDEN in the long-press sheet (ADR-038).
2. **Server (shared 010).** `guard_folders_update` / `guard_files_update` replaced:
   `parent_id` and `folder_id` are mutable via UPDATE. Folders: cycle guard for EVERYONE
   (destination = self or a live descendant → exception), non-owners additionally need
   `manage_folders` and `can_access_folder(destination)` (RLS `WITH CHECK` cannot see the
   not-yet-written row's new chain, so the guard checks it explicitly). Files: `name` and
   `folder_id` may change for whoever passed `files_update`; the policy's `WITH CHECK`
   already requires access to the destination folder. Identity columns and
   `drive_file_id`/`mime_type`/`size_bytes` stay immutable. Validated on scratch
   Postgres 15: 001→010 + seed replay, 18 RLS probes (owner/staff/viewer × rename, move,
   cycle, restricted destination, `manage_folders=false`, inherited `manage_folders`,
   23505 duplicate on move). **Owner must apply 010** (idempotent `create or replace`);
   until then a pushed MOVE is rejected with the 009 immutability error and stays in the
   outbox as a per-item error — renames already work on 009.
3. **Metadata via the outbox.** Folder rename/move = `saveFolder(copy(name/parentId,
   updatedBy, updatedAt))` (whole-row upsert, `created_at` stripped per ADR-085 §4). File
   rename/move = new `FilesRepository.updateFile` (whole-row upsert preserving the
   device-only columns + one outbox op; no-op for an unknown row).
4. **Client validation (`FilesTree`, unit-tested).** File name 1–255 chars, no `/`,
   duplicates allowed (D12). Move: `SAME_LOCATION`, `INTO_SELF` (self or descendant),
   `TOO_DEEP` (destination depth + moved subtree height > 10), `DUPLICATE` (live
   case-insensitive sibling folder name). The move picker shows the error inline and
   disables Move; `FilesViewModel.move` refuses silently as a second guard.
5. **Drive mirror, best-effort (D14).** `FilesDriveMirror` (`core:data`) bound to
   `DriveFilesMirror` (`core:google`): linked account only, never throws, 403/404 logged
   at info and swallowed — the ADR-053/084/D10 delete posture. File rename → `files.update
   name`; file move → destination chain find-or-create (`DriveFolderResolver`, the
   `RestDriveUploader` memo) + `addParents`/`removeParents` from `files.get?fields=parents`;
   folder rename/move locate the mirror folder FIND-ONLY by its OLD name chain (a folder
   nobody uploaded into has no mirror → no-op). Paths are root-first folder NAMES below
   `files/`, computed from the in-memory index BEFORE the metadata write. The index stays
   authoritative; hand edits in Drive are never reconciled.
6. **Lazy folder picker (one component for share destination AND move).**
   `FolderPickerDialog` renders `FilesTree.pickerRows(folders, expanded)`: `All files`
   (selectable) + ROOT folders only; rows with children carry an expand/collapse chevron
   (`ExplainableIcon`, labels `files.picker.expand`/`collapse` with the folder name);
   children indent one level per depth, A–Z per level; the preselected destination's
   ancestors start expanded (`FilesTree.ancestorIds`); New folder (ADR-087) auto-expands
   the parent and selects the child. Parameters `titleRes`/`confirmRes`/`initialSelection`/
   `selectionError` make the move variant (`files.move.title`/`confirm`, current location
   preselected, inline error) the same dialog.
7. **Wide dialogs.** New `core:designsystem` `WideDialog`: `Dialog(usePlatformDefaultWidth
   = false)` + Material surface at 92 % width (≤ 560 dp), `titleLarge` heading, body capped
   at 60 % screen height, actions row. The folder picker and the share chooser
   (`ShareChooserDialog`) use it with compact `bodyLarge`/`bodyMedium` rows instead of
   `ListItem` inside a platform-width `AlertDialog`. `ExplainableIcon` gains a
   pre-resolved-`String` overload for labels with a placeholder.
8. **Open-file routing (D16 revised).** Non-image tap → `FileContentResolver.resolve`
   (staged original → `files-cache/` via the ADR-059 own-token→public ladder) →
   `FilesEvent.OpenWithApp(file, mime)` → `FilesFileProvider` (`${applicationId}.files.
   fileprovider`, paths `files-cache/` + `files-staging/`) + `ACTION_VIEW` chooser with the
   MIME and a read grant — identical to bills. No resolvable viewer →
   `files.file.no_viewer_app`. "Open in Google Drive" (explicit action) keeps the Drive
   viewer URL but the Custom Tab is now PINNED to a browser (`CustomTabsClient.
   getPackageName`, fallback the default `https` handler; `<queries>` for the Custom Tabs
   service, `VIEW */*` and `VIEW https BROWSABLE` added to the module manifest). Images
   are unchanged (in-app viewer).

**Verification.** Gate green (1327 unit tests: new `FilesTreeMoveTest`, `FileActionGatesTest`,
`FileOpenRoutingTest`, `DriveFilesMirrorTest`, `RoomFilesRepositoryTest.updateFile`, 8 new
`FilesViewModelTest` cases — rename/move events + mirror paths, cycle refusal, per-row gate
matrix Staff/Manager/Viewer/Owner, open routing image→viewer / pdf→`OpenWithApp` /
Open-in-Drive→url). Emulator (Android_16_AOSP_Medium, debug build, offline owner mode,
test data `TEST-AGENT…` — local only, never synced): folder tree, staged pdf/png/txt via
the in-app picker; tapping the txt fired `ACTION_VIEW dat=content://….files.fileprovider/…
typ=text/plain cmp=com.android.htmlviewer` (logcat) — no Drive URL; the pdf reported
`files.file.no_viewer_app` (AOSP has no PDF viewer); rename file (prefilled dialog,
snackbar), move file 2026 → Q4 via the lazy picker (chevrons, pre-expanded path,
"already in this folder" inline, `Moved to Q4`), move folder with the cycle message live,
share chooser + share picker (wide, roots only, expand → child selected), Hindi strings.
NOT verified live: the Drive `files.update` calls (no Google account on the AOSP
emulator) — covered by `DriveFilesMirrorTest`; the server 010 guards — covered by the
scratch-Postgres probes.

**Consequences.** Shared keys added: `files.action.rename_file`, `files.action.move`,
`files.file.{name_label,name_required,name_invalid,renamed,no_viewer_app}`,
`files.move.{title,confirm,done,same_folder,into_self,too_deep}`,
`files.picker.{expand,collapse}`. Design doc D14 (rename/move in), D16 (bytes via
FileProvider, never an implicit Drive VIEW), D17 (Rename/Move rows), §6/§7 (lazy picker)
revised in place. Web must gate identically (D14) and add the same picker shape.

**Reconcile addendum (2026-09-30, cross-track parity).** Web shipped the same contract
(`samaroh-web` b6deb8a); three presentation divergences were reconciled so the pickers behave
identically: (1) the move picker now HIDES the moved folder and its whole subtree
(`FilesTree.pickerRows(excludeSubtreeOf)`, `FolderPickerDialog(excludeFolderId)`) instead of
listing it and steering with the cycle error — the `INTO_SELF` check stays as defence;
(2) the duplicate-on-move error uses the move-specific `files.move.duplicate_folder`
("…already exists in the destination") that web added in shared d6e94e8, not the
new/rename `files.folder.duplicate`; (3) the move picker shows the `files.move.selected_hint`
("Moving to: {path}") helper under the list. Web in turn adopted Android's LIVE validation
(error shown for the current selection, Move disabled until valid) instead of validating on
confirm. Gating, name rules, depth/cycle guards were already byte-identical.

## ADR-091 — Expenses summary period switch (This month default) + shrink-to-fit summary text (2026-10-01)

**Status:** accepted (owner feedback; shipped in parallel with the web track — same three
periods, same default, same persisted choice).

**Context.** The Expenses tab header card summed "You gave"/"You got" over EVERY live
entry since the business started, so after a few months the numbers told the owner
nothing about the current month, and on a 360dp phone the Hindi labels and lakh-scale
amounts wrapped onto two lines, pushing the party list down. Reports already resolve
"This month" on a calendar-month basis and shrink money cells to fit (`ReportCell`), but
that logic was private to `feature:reports`.

**Decision.**

1. **Period switch, default THIS MONTH.** The totals card carries a single-choice
   segmented control — *This month* / *This year* / *All time* — above the two cells.
   The choice is persisted per device in the settings DataStore
   (`SummaryPeriodPreferences`, key `summary_period_expenses`, values
   `this_month|this_year|all_time`; unset/unknown → this month) — the ADR-069 sort-pref
   shape, one key per summary card so later cards can remember their own window.
   `SummaryPeriod` lives in `core:data/settings` next to `ListSortOrder`.
2. **Windows by `expense_date`, on the DEVICE-local date.** `SummaryPeriodRange.bounds`
   (pure, `feature:expenses/domain`) maps THIS_MONTH → first..last day of the month,
   THIS_YEAR → 1 Jan..31 Dec, ALL_TIME → unbounded. "Today" is
   `LocalDate.now(clock.withZone(ZoneId.systemDefault()))` — the SAME rule the add-entry
   form uses for its default `expense_date` — so an entry a user dates "today" is always
   inside that user's "This month" even when the injected app clock (UTC) is already on
   the next day. The window is recomputed every time the period preference emits.
3. **Additive query contract (core:database + core:data, frozen-contract exception).**
   `ExpenseDao.totalPaiseBetweenFlow(businessId, direction, from, to)` — the existing
   `totalPaiseFlow` plus `expense_date >= :from AND expense_date <= :to` (ISO `TEXT`
   compares lexicographically; uses the existing `(business_id, expense_date)` index) —
   and `ExpensesLedgerRepository.totalsBetween(businessId, from, to)`. ALL_TIME keeps the
   unbounded `totals`; no schema change, no sync impact.
4. **Shrink-to-fit is a design-system component.** `ReportCell`'s BasicText auto-size is
   promoted to `core:designsystem` `AutoShrinkText` (single line, `TextAutoSize.StepBased`
   between `style.fontSize × AUTO_SHRINK_MIN_FONT_SCALE (0.6)` and `style.fontSize`;
   overflow per caller, default ellipsis) and `AmountText(autoShrink = true)`, which
   CLIPS rather than ellipsizes — an amount never hides digits behind "…". Reports now
   call the shared component (behaviour unchanged). The summary card applies it to the
   period labels, the two cell labels and both amounts; the masked ₹••• (ADR-039) goes
   through the same path so the mask never wraps either. Convention going forward: text
   inside a FIXED-WIDTH cell (summary cards, table columns, segmented buttons) shrinks;
   body copy wraps; quick-filter chip rows scroll (`ChipRow`) — three rules, no fourth.
5. **Masking unchanged.** `view_amounts = false` still renders ₹••• for both cells in every
   period; the switch itself is not gated (it leaks no amounts).

**Verification.** Unit: `SummaryPeriodRangeTest` (month edges incl. leap/short months,
year edges, all-time null, IST vs UTC and LA vs UTC date roll-over against a fixed UTC
clock), `SummaryPeriodPreferencesTest` (default, round-trip, storage strings, unknown →
default), `RoomExpensesLedgerRepositoryTest.totalsBetween` (inclusive edges, tombstones
excluded, empty window → 0), `ExpensesHomeViewModelTest` +4 (default month totals, year/
all switch, persistence across a fresh ViewModel, mask preserved across switches). Gate
green; emulator screenshots of the three periods on the narrow default layout show single-
line labels and amounts (en + hi).

**Consequences.** Shared keys (added by the web track, consumed here — none added on
Android): `expenses.summary.period_label`, `expenses.summary.period_month`,
`expenses.summary.period_year`, `expenses.summary.period_all`. New DI-visible
`SummaryPeriodPreferences` (`@Singleton`, settings DataStore). `ExpensesHomeViewModel`
now takes `Clock`. `ReportDetailScreen` loses its private auto-size copy.

## ADR-092 — Booking card renders `bookings.notes` (web parity) (2026-10-02)

**Status:** accepted (owner bug report: "tapping a booking does not show its notes; web
does").

**Context.** The add/edit form has saved free-text `notes` on the bookings row since the
first booking commit (0b193f0), and the sync pull (`Booking.serializer()` →
`Booking.toEntity()` → Room `notes` column → `BookingEntity.toModel()`) carries the value
intact — the Room row on the device matches the server row. But `BookingCardSheet` never
read `booking.notes`: there was no permission branch, no marker branch and no blank check
hiding it — the field was simply **never rendered**, on any version. Web's
`BookingDetail.tsx` shows it as plain secondary text directly under the dates line, with
no permission key (booking notes are a different concept from the ADR-077 Notes tab and
its `notes.*` permissions), for marker bookings too, and only when truthy. Web also
appends ` · <notes>` to each payment-history line; Android omitted that as well.

**Decision.** Mirror web exactly, via a pure helper (`feature:booking/domain/
BookingCardNotes`): `displayNotes(notes)` = trimmed non-empty text or null (nothing
rendered); `paymentLine(date, method, notes)` = `date · method[ · notes]`. The card shows
the booking notes under the dates (`bodyMedium`, `onSurfaceVariant`, test tag
`booking_card_notes`), ungated, markers included; payment rows use `paymentLine`. The
booking LIST/agenda and calendar cells are unchanged — web shows notes on the detail
only. No new string keys (user text is rendered verbatim); no contract change.

**Verification.** Unit: `BookingCardNotesTest` (trim, null/blank → null, payment line
with/without notes). E2E: `BookingFlowTest.bookingCard_showsBookingNotes` (en + hi)
seeds a booking with notes and asserts the card shows them. Gate green; emulator
screenshot of a seeded booking card with notes.

## ADR-093 — Metadata text convention (2026-10-02)

**Status:** accepted (owner feedback on the ADR-092 card: "the notes and the 'Added by'
line look like one block"; applied in parallel by the web track).

**Context.** The booking card rendered the free-text notes (`bodyMedium`,
`onSurfaceVariant`) directly above the audit line (`bodySmall`, `onSurfaceVariant`) — and
because this app floors every body style at 16sp (§6 persona), `bodySmall` IS `bodyMedium`
here, so content and provenance were pixel-identical and read as a single paragraph. The
same ambiguity existed on the Inventory row ("Updated {date}" in `bodyMedium`/
`onSurfaceVariant`, same as any hint) and the Files row ("Added by {name}" spliced into
the size caption with " · "). There was no shared role for "text ABOUT a record".

**Decision.**

1. **One metadata text role in `core:designsystem`.** `SamarohTheme.metadataTextStyle` =
   `MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)` and
   `SamarohTheme.metadataColor` = `colorScheme.outline`. `labelSmall` (11sp/16sp line) is
   the only sub-16sp role the app already uses (captions, chart axes), so metadata is
   *smaller* than any body copy without introducing a new size; the monospace face makes it
   read as a stamp rather than a second paragraph; `outline` is one step quieter than
   `onSurfaceVariant` and a real scheme token (no alpha compositing — stays correct under
   dynamic colour and on tinted surfaces). Contrast against `surface` is ≥4.5:1 in both
   fallback schemes.
2. **`MetadataText(text, modifier, maxLines, overflow)`** is the only sanctioned way to
   render it; features never spell out the style. It adds no text — callers pass a
   localized string.
3. **What counts as metadata:** provenance/attribution about a record — *who* recorded it,
   *when* it was recorded or last touched ("Added by … on …", "Updated …", "Edited by …").
   **What does NOT:** anything that *is* the record — booking notes, customer phone, the
   booking dates, amounts, file size, item counts. Those stay body/label roles.
   *Reconciled with web (2026-10-02, same day):* a **date/time stamp line** on a ledger
   entry or inventory transaction row, and a "last entry …" relative time, ARE metadata —
   they are *when* stamps that sit directly next to free-text notes, which is exactly the
   ambiguity this ADR removes. Only the booking's own date range (the thing being booked)
   stays content. Specifically, **content text that sits next to a metadata line uses `onSurface`,
   not `onSurfaceVariant`**, so the content/metadata contrast is two steps (size+face AND
   colour), never one.
4. **Applied everywhere a metadata line exists today:**
   - Booking card (`BookingCardSheet`): audit line "Added by {name} on {date}" →
     `MetadataText` (test tag `booking_card_audit`); booking notes → `bodyMedium` +
     `onSurface` (was `onSurfaceVariant`).
   - Inventory list row (`CurrentInventoryScreen`): "Updated {date}" → `MetadataText`.
   - Files list row (`FileListRow`): "Added by {name}" moved OUT of the joined
     `subtitle · size · pending` caption onto its own `MetadataText` line beneath it
     (caption is now single-line; the row grows by one 16sp line only when an uploader is
     known). Grid tiles now also carry the attribution as a `MetadataText` line under the
     size (design §6 lists `files.file.added_by` for every file listing; web tiles show it).
   - *Reconciliation pass (web parity, same release):* Expenses home party row "{relative
     time}" last-entry stamp → `MetadataText`; party ledger entry date line above the notes
     → `MetadataText` (notes stay `bodyLarge`/`onSurface`); inventory item-history
     transaction timestamp → `MetadataText`, and that row's notes → `onSurface` (§3).
   Audited and intentionally left alone: Notes tab (renders no timestamps/authors), Menu
   "last sync"/"last backup" rows (system status, not record provenance — converge
   opportunistically if they are next touched). The cross-platform rule lives in
   `shared/docs/ui-conventions.md`.

**Verification.** Unit: `MetadataTextTest` (font size < bodyMedium, `Monospace`, colour ==
`outline` and != `onSurfaceVariant`, text rendered verbatim). Existing `BookingFlowTest.
bookingCard_showsBookingNotes` still asserts the notes node. Gate green; emulator
screenshot of a seeded booking card with notes above the smaller monospace audit line.

**Consequences.** No string keys added or changed; no contract change. New public API in
`core:designsystem`: `SamarohTheme.metadataTextStyle`, `SamarohTheme.metadataColor`,
`MetadataText`. Web applies the same convention (smaller, monospace, muted) in parallel.

## ADR-094 — Reminder delivery ledger: dismissed stays dismissed + Snooze with presets (2026-10-05)

**Status:** accepted (owner bug: "the '1 day before' reminder keeps coming back after I
dismiss it"). `feature:booking` only; no schema, wire or repository-contract change — the
ledger is DEVICE state in the shared settings DataStore (ADR-016 key contract extended
with the `reminder_ledger.` prefix; see `SettingsDataStoreModule`).

**Root cause (verified in code; reproduced on the emulator).** Upcoming-event reminders
("N days before") were STATELESS: `ReminderEngine.runUpcomingReminders` recomputed the
day's list and, every time it ran, either re-`notify()`ed the notification (NOTIFICATION
style — `setOnlyAlertOnce` only mutes the sound of an update to a notification STILL in
the shade; a dismissed one simply re-appears) or re-armed the exact alarm at
`max(09:00, now + 1 s)` (both full-screen styles — so every pass after 09:00 rang the
insistent alarm again one second later). The pass is no longer "daily": ADR-060 §4 runs
it after EVERY completed sync pull, and ADR-036 on-change sync plus the ADR-089 auth gate
make pulls frequent — a dismissed reminder returned within minutes. There was no
acknowledgement anywhere: swipe-dismiss had no `deleteIntent`, the popup's Dismiss just
`finish()`ed, nothing was persisted per (booking, offset), and nothing survived a reboot
(no boot receiver). Payment / follow-up notifications had the same re-post-every-pass
behaviour (their rows stay PENDING by design, ADR-064), so a swiped "Did X pay?" also
came back after the next sync.

**Decision.**

1. **`ReminderLedger` — at-most-once delivery per key, per device.** A
   `ReminderLedgerKey` identifies one delivery: `Upcoming(bookingId, daysAway, startDate)`
   (any date edit or lead-day change is a NEW key and fires again — an unchanged booking
   never does) or `Row(reminderId)` for payment / follow-up rows (a chained successor is
   a new key). Each key carries a `ReminderFireState`: `SCHEDULED` (exact alarm armed),
   `FIRED` (shown), `ACKED` (user dismissed/tapped/viewed/acted — never shown again) or
   `SNOOZED` (+ due time). Every planning pass (`runDailyPass`) skips any key whose state
   is FIRED/ACKED/SNOOZED; SCHEDULED is re-armed idempotently (same `PendingIntent`),
   which is also how a lost alarm recovers. Entries carry a `keepUntil` date (the event
   day for upcoming keys; 90 days for rows) and are pruned on every pass. The ledger is
   deliberately NOT a synced row: notifications are per-device state and the
   `payment_reminders` row's status (PENDING/CONFIRMED/SNOOZED/DISMISSED) keeps its
   ADR-064 meaning untouched — dismissing a payment NOTIFICATION leaves the row on the
   in-app card.
2. **Every exit is an acknowledgement.** Each reminder notification sets a
   `deleteIntent` → `ReminderAckReceiver` (swipe, clear-all and auto-cancel tap all
   deliver it; an app-side `cancel()` does not — correct, that is not a user act).
   `FullScreenReminderActivity` persists ACK on Dismiss, View, and in `onStop` (ADR-074
   already treats leaving the popup as acknowledgement). The payment action receiver
   (Yes-full / Not-yet) drops the key with the row. The alarm receiver itself is gated:
   an armed alarm whose key was meanwhile ACKED/FIRED (style switched, user acted) is
   swallowed instead of ringing.
3. **Snooze on all three styles.** Upcoming and follow-up notifications gain a **Snooze**
   action (the payment notification is at the platform's 3-action cap — its "Not yet"
   already IS a snooze that re-chains at +7 days; the payment popup still offers the
   chooser). The full-screen popup gains a Snooze button. Both open the same
   `SnoozeChooserDialog` — in-activity for the popup, hosted by the transparent
   `SnoozeChooserActivity` for the notification action — with presets 10 min, 30 min,
   1 h, 3 h, Tomorrow at 09:00 (`SnoozePresets`, pure: "tomorrow" is the NEXT local
   calendar day at 09:00 in the device zone, DST-safe). Snooze = ACK now + ONE one-shot
   exact alarm (`ReminderSnoozer` → `ReminderSnoozeAlarmReceiver`), recorded in the
   ledger as `SNOOZED(until)`; sync/daily passes never re-plan it. At fire time
   `ReminderEngine.refire` re-validates with `SnoozePolicy` (mirrors ADR-064: booking
   deleted/cancelled, payment truly paid, follow-up no longer tentative, upcoming event
   already started → dropped, nothing posts) and otherwise posts through the SAME style
   pipeline as a first delivery (notification, or full-screen notification + direct
   takeover per ADR-072), then goes back to FIRED. The engine's dismissal path also
   disarms any snooze for the row it dismisses. Exact-alarm handling is the existing
   rule (`setExactAndAllowWhileIdle` when permitted, inexact fallback — shared
   `AlarmManager.setExactOrInexact`). Wall-clock math uses the DEVICE zone
   (`ZoneId.systemDefault()`): the injected `Clock` is UTC (`DataModule`), and the
   pre-existing 09:00 full-screen alarm had been computed in the clock's zone — i.e. it
   rang at 14:30 IST; fixed alongside (found while verifying the "tomorrow 09:00"
   preset on the emulator, which armed for 14:30 before the fix).
4. **Reboot recovery.** `ReminderBootReceiver` (`BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`)
   re-arms SNOOZED entries (past-due ones ring at once), keeps ACKED acked, and runs a
   planning pass so today's full-screen alarms are re-scheduled. A real boot
   additionally forgets FIRED-but-unacked deliveries (the OS lost those notifications,
   the user never dismissed them — the pass re-posts); an app update keeps them (posted
   notifications survive updates, only alarms are lost). "Dismissed stays dismissed" therefore holds across process death
   AND reboot.
5. **Strings.** `booking.reminder.snooze`, `snooze_title`, `snooze_10m/30m/1h/3h`,
   `snooze_tomorrow` ({time}), `snoozed_until` ({time}), `upcoming_today` (replaces
   "in N days" when a snoozed reminder re-fires on the event day) — en + hi in the
   booking fragment. The post-snooze confirmation is a toast: both hosting activities
   finish on the spot and have no scaffold for a snackbar (documented exception).

**Consequences.** Payment/follow-up notifications no longer silently refresh their text
on every pass (a changed due amount shows on the in-app card and on the NEXT chained
row); ADR-073's "deleting a legacy channel re-posts on the next pass" one-time upgrade
behaviour no longer applies (a FIRED key stays fired). `ReminderEngine` gains `ledger` +
`snoozer` constructor dependencies (tests updated). Web has no reminders (platform
native); nothing to mirror. Tests: `ReminderLedgerKeyTest`, `SnoozePresetsTest`,
`SnoozePolicyTest`, `ReminderEngineIdempotenceTest` (posted once across passes;
deleteIntent carries the key and ACK blocks re-posts; changed dates re-fire; full-screen
alarm armed once and not re-armed after ack; payment row posts once with the row still
PENDING; snooze arms the alarm at the preset, blocks planning, refires once per style;
snoozed reminders dropped on cancel/delete/paid; boot reset; prune).

## ADR-095 — Reminder state is per user AND per device: `payment_reminders` goes device-local, deliveries follow permissions (2026-10-07)

**Status:** accepted (owner bug + owner design requirement). Frozen-contract touches, all
additive or narrowing: `BookingRepository.saveReminder` no longer enqueues an outbox op;
`core:sync` drops the `payment_reminders` `SyncTableSpec` and its `LocalApplier` branch;
`SyncEngine.push` drops queued ops for tables that are no longer synced; the Room table
and `PaymentReminder` model are unchanged (no Room migration). Shared repo: migration
`011_retire_payment_reminders.sql` (comment-only) + `scripts/drop-payment-reminders.sql`.

**Reported.** A member with limited permissions (booking view, expenses view — no
`booking.record_payment`) saw two permanent sync errors on his phone, "Add payment
reminder" and "Update payment reminder": Postgres `42501 new row violates row-level
security policy for table "payment_reminders"` (console log 2026-10-07T13:14Z).

**Root cause (verified in code).** `payment_reminders` was a SYNCED business-wide table
(RLS: SELECT needs `booking.view`, INSERT/UPDATE need `booking.record_payment`,
`002_rls.sql`), yet the rows were PLANNED BY EVERY DEVICE: `ReminderEngine.
runPaymentReminders` ran on each pull for whoever was signed in, created a PENDING row for
every ended booking with `due > 0` and `saveReminder` enqueued it — a viewer device thus
manufactured rows the server would never accept, and they sat in the outbox retrying
forever (ADR-080's Discard is manual). The design was also wrong for the owner
irrespective of the bug: one shared row set means the same account on two phones (and two
different members) overwrite each other's PENDING/SNOOZED/CONFIRMED/DISMISSED state —
"Not yet" on one phone silently moved the reminder on every other phone. Web never read
or wrote the table (verified: zero references in `samaroh-web/src`).

**What is actually shared vs per device.** The business facts a reminder is derived from
— bookings, dates, totals, payments, tentative status — are synced rows already. The
reminder itself (that THIS user on THIS device should be asked "Did X pay?" today, and
whether they answered) is delivery state, exactly like the ADR-094 ledger. Nothing in a
`payment_reminders` row needs to cross devices: "Yes, full" records a PAYMENT (synced),
which makes every other device auto-dismiss its own row on the next pass (ADR-064 truly
paid); "Confirm booking" on a follow-up flips the BOOKING status (synced), ditto.

**Decision.**

1. **Reminder rows are device-local (and therefore per user).** `payment_reminders` in
   Room stays as is but is no longer a sync table: `saveReminder` writes Room only, there
   is no `SyncTableSpec` (no pull, no push) and no `LocalApplier` branch. Planning,
   chaining (+7 days), dismissal and the in-app confirmations card all keep working
   unchanged against the local rows, which are derived from the synced bookings and
   payments on each device (the ADR-060 consistency gate still protects the derivation).
   Per-user follows from ADR-040: sign-out wipes Room, so the next account starts with no
   rows. Independent state per device is now the DESIGN, not a race: two phones of the
   same owner each keep their own pending/snoozed rows; what converges them is the synced
   payment or status change, never the other phone's reminder row.
2. **Legacy outbox ops are dropped automatically.** `SyncEngine.push` removes any queued
   op whose `entity_type` has no `SyncTableSpec` (fresh or already in error) instead of
   pushing it — the member's two stuck items disappear on the first sync after the
   update, no manual Discard needed. Pulled server rows already in Room simply become
   local rows; stale pull cursors for the table are left (harmless, never read).
3. **The ledger is user-scoped and wiped on sign-out.** `ReminderLedger` keys become
   `reminder_ledger.<userScope>.<key>` — the Supabase user id, or `local` in signed-out
   owner mode. The scope is remembered in the same DataStore (`reminder_ledger_scope`)
   because boot/alarm receivers run before the auth session has loaded
   (`CurrentUserProvider` emits null while initializing) and must still find the user's
   SNOOZED/ACKED entries. Legacy unscoped entries (0.20.0) are adopted into the current
   scope by `prune` on the first pass, so the upgrade keeps "dismissed stays dismissed".
   New `ReminderSessionStore` (`SessionScopedStore`, `@IntoSet` in
   `BookingFeatureModule`) disarms every snooze alarm and clears every ledger entry + the
   scope on sign-out — one account's acknowledgements never leak to the next on a shared
   device; the scope is belt-and-braces for the same guarantee.
4. **Deliveries follow the member's §3 permissions — the same gates as the surfaces they
   lead to.** `ReminderEngine` now takes `BookingActorProvider`: payment reminders (row
   planning AND notification) only for an owner or a member with
   `booking.record_payment` (the confirmations card and both actions already required
   it); tentative follow-ups only with `booking.edit` (confirming needs it); upcoming
   event reminders with `booking.view`. A snoozed reminder re-checks the grant at fire
   time (revoked → dropped). The payment notification masks the due amount as ₹••• when
   `view_amounts` is off (`BookingNotifier.postPaymentReminder(maskAmount)`), matching
   every other amount surface. The card actions `snoozeReminder`/`snoozeFollowUp` gain
   the VM-level guard their UI gate already implied (ADR-080 parity).
5. **Server.** `payment_reminders` is RETIRED. Shared migration 011 is a catalog comment
   only — deliberately non-destructive so phones still on ≤ 0.20.0 (side-loaded releases
   can lag) keep syncing until they update; `scripts/drop-payment-reminders.sql` drops
   the table + `reminder_status` enum once every device is ≥ 0.20.1 (an older build's
   pull of a missing table would otherwise mark its replica inconsistent and stop
   planning, ADR-060). `seed.sql` no longer seeds reminder rows; `cleanup-data.sql`
   guards its reminder step with `to_regclass`. Web: nothing to change (verified).

**Rejected alternative.** Keeping server rows as owner/manager-written records with
client gating (only `record_payment` devices enqueue, viewers compute locally) would have
fixed the RLS error but kept the shared-state model the owner explicitly does not want,
and would have needed a second code path for viewers. The device-local contract is
strictly simpler: one path, no sync, no server rows, no RLS surface.

**Consequences.** A fresh sign-in on a new device plans its own reminders from the pulled
data (as before) but never pushes them. The Settings → Sync status screen can still
render a legacy `payment_reminders` entry (`SyncEntryDisplay` keeps the branch) until the
engine drops it. `BackupExporter` still includes the local rows (device data worth
restoring). Tests: `RoomBookingRepositoryReminderTest` (no outbox op),
`SyncEnginePushTest` (legacy reminder op dropped, not pushed or retried; `payment_reminders`
absent from `SyncTables`), `ReminderLedgerScopeTest` (per-user namespace, remembered scope
during auth init, local scope, legacy adoption, cross-scope prune, sign-out wipe),
`ReminderEnginePermissionTest` (viewer gets no row/notification; `record_payment` and
owner do; amount masked without `view_amounts`; follow-up needs `edit`; upcoming needs
`view`; snooze re-fire dropped after revocation).

## ADR-096 — Marker event types are badged wherever types are listed for choice (2026-10-07)

**Status:** accepted (applied in parallel by the web track; shared keys
`booking.event_type.marker_badge` / `booking.event_type.marker_hint`, shared@4cec650).

**Context.** ADR-041/044 made marker-kind presets (Lagan, Tilak) first-class — no amounts,
no availability conflicts, no status surface — but the Add/Edit booking form's EVENT TYPE
dropdown listed them exactly like bookable types: `"⭐ Lagan"` next to `"💒 Wedding"`.
The user could only discover the difference AFTER selecting one, when the amount fields
silently disappeared (ADR-044 §3) with no explanation. The Settings → Event types list
already badged markers (ADR-041 §6) with its own inline pill, so the two surfaces also
looked different.

**Decision.**
1. **One `MarkerBadge` in `core:designsystem`** (`component/MarkerBadge.kt`): an outlined
   flag glyph + short label in a `secondaryContainer` small-shape pill, `labelSmall`, sized
   to sit after a `bodyLarge` row label. Callers pass the localized label
   (`booking.event_type.marker_badge` — en "Marker", hi "सूचक"); the flag is decorative
   (no content description — the label carries the meaning). A cross-feature component,
   hence this ADR (AGENTS.md "ADR process").
2. **Picker model.** `BookingFormState.pickerEntries: List<EventTypePickerEntry>` =
   `pickerPresets` × `isMarker`, where the flag is RESOLVED via
   `EventTypeKinds.isMarker(presets, label)` — the same normalized-label contract the
   card/summary/reports/`isMarkerType` use — so the badge shown before choosing can never
   disagree with the amount blackout applied after choosing (tombstoned presets resolve
   false, like everywhere else). `pickerPresets` stays (Custom-row filter).
3. **Form.** Dropdown rows flagged marker get the badge as `DropdownMenuItem.trailingIcon`.
   While `isMarkerType` is true the type field shows the badge as its `prefix` and the
   one-line `booking.event_type.marker_hint` ("Marks a date only - no amounts or
   availability conflicts") as `supportingText` — explaining the hidden amount fields
   in place. Nothing else in the form changes; the field keeps its dropdown arrow.
4. **Manage screen.** `EventTypesScreen` `PresetRow` swaps its inline pill for the shared
   `MarkerBadge` with the new key, so markers look alike on both surfaces. The existing
   colour dot is untouched. `booking.marker.badge` is no longer referenced on Android
   (kept in the catalog — never rename; web may still use it).

**Consequences.** Two new shared keys, zero renames. Tests: `EventTypePickerEntryTest`
(flag follows preset kind in sort order, Custom never a row, tombstoned marker not a
marker row, selecting a marker row flips `isMarkerType`, empty presets) and the e2e
`BookingFlowTest.eventTypePicker_badgesMarkers_andExplainsSelection` (en + hi: two badged
rows in the open picker from the seeded template, hint shown and Total amount gone after
picking Lagan).

## ADR-097 — Payment reminders need BOTH `booking.record_payment` AND `booking.view_amounts`; revocation retracts delivered reminders (2026-10-08)

**Status:** accepted (owner's final rule, "Option B"). `feature:booking` only — no schema,
wire, string or repository-contract change. Supersedes ADR-095 §4's payment clause (the
`record_payment`-only gate and the ₹••• masked notification); follow-up and
upcoming-event gates from ADR-095 are unchanged.

**Context.** ADR-095 delivered "Did X pay ₹N for Y?" to any member holding
`booking.record_payment`, masking the amount as ₹••• when `booking.view_amounts` was
off. That mirrored the amount surfaces, but it produced a nudge the recipient cannot
reason about: the reminder exists to prompt an ACTION on a specific due, and a member who
may not see dues has no way to tell whether "₹•••" is ₹500 or ₹50,000, nor to judge a
partial payment. Conversely a member who may see amounts but not record payments can do
nothing about the prompt. Both are noise; for the amount-blind member it is also a side
channel (the card and notification confirm that SOME due exists).

**Decision.**

1. **One predicate, three surfaces.** `BookingActor.canReceivePaymentReminders` (now in
   `domain/BookingActor.kt`, alongside `canReceiveFollowUps` / `canReceiveUpcomingReminders`)
   is `isOwner || (permissions.recordPayment && permissions.viewAmounts)` — keys
   `record_payment` and `view_amounts` of `BookingPermissions` in `core:model`
   (`view_amounts` absent = true, so legacy permission objects are unaffected). It gates:
   - `ReminderEngine.runDailyPass` — payment planning (row creation, notification, the
     full-screen notification + alarm path) runs only when the predicate holds;
   - `ReminderEngine.refire` — a snoozed payment reminder re-checks the predicate at fire
     time; revoked (either key) → dropped, ledger entry removed, nothing posts;
   - `BookingCalendarViewModel.buildState` — `pendingConfirmations` is EMPTY unless the
     predicate holds, and `snoozeReminder` keeps the same VM-level guard;
   - `BookingCalendarScreen` — the pending-confirmations card shell is gated on the same
     predicate (`canSeePaymentReminders`), so the VM filter and the UI gate can never
     disagree.
   Lacking either key therefore yields NO payment reminder anywhere: no notification, no
   popup, no snooze re-fire, no card rows.
2. **No masked variant.** `BookingNotifier.postPaymentReminder` loses `maskAmount`; the
   card row always renders the formatted due. Nothing else used the masked reminder path
   (verified: `maskAmount` had a single call site).
3. **Revocation retracts.** When a planning pass finds the member no longer qualifies
   (`retractPaymentReminders`), every payment-row ledger entry of the current user scope
   belonging to that business is walked: the posted notification is cancelled (an
   app-side cancel — deliberately NOT an ACK), its armed snooze alarm is disarmed and the
   ledger entry removed. The device-local `payment_reminders` rows are left as they are
   (PENDING stays PENDING — ADR-064's "never dismiss unless paid/cancelled/deleted"
   holds; the card filter hides them). Re-granting both keys makes the next pass deliver
   the same row afresh (no duplicate rows — the planner reuses the pending row). The
   retraction runs under the same ADR-060 consistency gate as planning, so a half-pulled
   `business_members` row (which resolves to a view-only actor) cannot retract and
   re-post a reminder spuriously. Follow-up and upcoming entries are not touched.
4. **Unchanged.** Recording a payment from the booking card / payment sheet is governed by
   `record_payment` alone (as before — a member who may record but not see amounts can
   still be told an amount in person and enter it). Tentative follow-ups (`booking.edit`)
   and upcoming-event reminders (`booking.view`) keep their ADR-095 gates.

**Rationale.** A reminder prompts an action; only people who can both see the due and
record its settlement should be nudged. Anyone else either cannot act (no
`record_payment`) or cannot evaluate what they are acting on (no `view_amounts`).

**Consequences.** Web has no payment-reminder or pending-dues card/list (verified:
`samaroh-web/src` has no reminder surface; `payment_reminders` was never read, ADR-095),
so nothing to mirror. Tests: `ReminderEnginePermissionTest` (record_payment without
view_amounts → no row, no notification, no alarm, also under the full-screen style;
view_amounts without record_payment → same; both → posted with the real amount and no
₹•••; owner → posted; snooze re-fire dropped after revoking either key; revoking
view_amounts cancels the posted notification and clears the ledger entry while the row
stays PENDING; revoking record_payment disarms a pending snooze; retraction leaves
follow-up/upcoming deliveries alone; re-grant delivers the same row again),
`BookingCalendarViewModelTest` (card empty for either single key, populated for both and
for the owner; `snoozeReminder` no-op without view_amounts).

## ADR-098 — Tapping a reminder opens THAT booking's card (notification tap, Partial… action, popup View) (2026-10-11)

**Status:** accepted (owner request). `feature:booking` + `app` shell only; no schema, wire,
string or repository-contract change.

**Context (verified in code).** Every reminder notification (upcoming-event, "Did X pay?",
tentative follow-up) and the full-screen popup's View button relaunched the app with a bare
`EXTRA_BOOKING_ID`, and the shell handed that id to `bookingGraph(bookingIdToOpen)`, which
navigated to the **edit form** (`booking/form?bookingId=…`) — not the booking card the
calendar opens on tap. The content `PendingIntent` used `bookingId.hashCode()` as its request
code, so two reminders for one booking (upcoming + payment) shared one PendingIntent and the
last post's extras won (`filterEquals` ignores extras). The payment notification's "Partial…"
action also opened the app without acknowledging the delivery (an action tap does not
auto-cancel, so the ADR-094 `deleteIntent` ack never fired).

**Decision.**

1. **One link, every surface.** `BookingDeepLink(bookingId, businessId, ledgerKey,
   notificationTag, notificationId)` (`feature:booking/reminders/BookingDeepLink.kt`) is the
   intent contract: `applyTo(intent)` / `from(intent)` round-trip the extras
   (`EXTRA_BOOKING_ID` kept wire-compatible — a legacy intent with only the id still decodes;
   new `EXTRA_BUSINESS_ID`, `EXTRA_LEDGER_KEY`, `EXTRA_OPEN_NOTIFICATION_TAG/ID`).
   `BookingDeepLinks.launchIntent` builds the launcher intent (`NEW_TASK | CLEAR_TOP`;
   `MainActivity` is `singleTask`, so a warm app receives it in `onNewIntent`, a dead process
   cold-starts with it) and `pendingIntent` wraps it IMMUTABLE + `FLAG_UPDATE_CURRENT` with a
   **per-delivery request code** (`"open:" + ledgerKey.encode()`, else the booking id) — so
   concurrent reminders for one booking keep distinct content intents. The notification
   body tap, the payment notification's Partial… action and `FullScreenReminderActivity`'s
   View all build this same link; `postUpcomingReminder` / `postFullScreenUpcomingReminder` /
   `UpcomingReminderAlarmReceiver.scheduleExact*` / `FullScreenReminderActivity.intent` gain
   an ADDITIVE `businessId` parameter the engine fills from the booking.
2. **Shell routing — the link never travels through Compose state.** `MainActivity`
   decodes the link (cold `onCreate`, warm `onNewIntent`) and parks it in the singleton
   `BookingDeepLinkHolder` (`StateFlow`, same shape as ADR-086's `ShareIntakeHolder`).
   `SamarohApp` only WATCHES the holder: it navigates to the Booking tab if the tab is in
   the member's visible tabs and is not already current (a member without `booking.view`
   has no Booking tab — the link is consumed and nothing booking-related is shown).
   `bookingGraph()` takes no deep-link parameter any more; `BookingFeatureHost` watches the
   holder to pop its internal stack back to the calendar (a warm link may arrive over the
   form); `BookingCalendarViewModel` collects the holder, applies the landing and
   **consumes the link only once its own state reflects it** (card detail emitted / month
   switched; `Calendar` landings consume at once).
   *Why (verified on the emulator, 2026-10-11):* the first cut threaded the link through
   `SamarohApp → bookingGraph(bookingToOpen)` like ADR-033's sub-targets. It worked warm
   and failed cold: the root `NavHost` builder lambda captures unstable shell state, so
   EVERY recomposition of `SamarohApp` yields a new builder → a new `NavGraph` →
   `NavController.setGraph` in-place sync, after which navigation-compose 2.8.5
   re-creates the Booking feature host (fresh inner `NavHostController`, fresh
   `hiltViewModel`). A dummy state tick reproduced it; a `remember`ed builder did not.
   Consuming the link was itself such a recomposition, so the ViewModel that had just
   selected the card was dropped ~100 ms later. The holder keeps the link out of the
   graph builder, and consume-on-applied lets a successor ViewModel re-apply a link whose
   first applier was cleared mid-way. The pre-existing shell behaviour (feature hosts
   re-created on shell recomposition — inner nav stack and ViewModels lost) is NOT fixed
   here; it is recorded in `docs/backlog.md` as a follow-up.
3. **Landing = what a calendar tap does.** The pure `BookingDeepLinkResolver` decides:
   live or **cancelled** booking of the active business with `booking.view` →
   `Card(id, startDate)`: the month view shows the booking's month, the events view grows
   its window to cover the date (`EventsAgenda.windowCovering`) and scrolls to that date
   group (`flatIndexOfDate`; one-shot `agendaScrollTarget` consumed by the list once the
   window covering the date has loaded), and `selectedBookingId` opens the SAME
   `BookingCardSheet` the calendar opens. **Deleted since** (tombstoned row) → `Date`: land
   on its date, no card. Unknown id, or no `booking.view` → `Calendar`: nothing changes.
4. **Other business: v1 has nothing to switch.** `ActiveBusinessProvider` (ADR-017) defines
   the active business as the FIRST live local business; eleven consumers across every
   module share that deterministic rule and NO business switcher exists. A reminder whose
   `businessId` (or whose booking's `business_id`) differs from the active business
   therefore lands as `Calendar` — Booking tab, no card, nothing of the other business shown.
   The link carries `businessId` precisely so a future switcher ADR can add a "select then
   continue" step here without touching the notification wire. (Today the engine does plan
   reminders for every local business, so the case is reachable only for a device holding
   two memberships; before this ADR such a tap opened the FOREIGN booking's edit form.)
5. **Tap = ACK, on every route.** Body tap keeps the auto-cancel → `deleteIntent` →
   `ReminderAckReceiver` path (ADR-094). In addition `MainActivity` calls
   `BookingDeepLinks.acknowledgeOpened` on arrival: it cancels the notification the link
   names (the Partial… action leaves it in the shade otherwise) and marks the ledger key
   ACKED — idempotent with the deleteIntent ack, and with the popup's own ack
   (`FullScreenReminderActivity` still acks + cancels its paired notification before
   launching the link, and `finish()`es, so the takeover is dismissed).

**Consequences.** The edit form is no longer a deep-link target (the card's Edit action
remains one tap away). `bookingGraph()` loses its `bookingIdToOpen` parameter (app-only
caller); `BookingCalendarViewModel` gains a `BookingDeepLinkHolder` constructor dependency
(tests updated); `ReminderReceiverDependencies` and the app's `ShellEntryPoints` expose the
holder. `EventsAgendaState` gains `window` (the loaded range) so the UI can tell a
stale list from the grown one. Web: notifications are Android-only; `samaroh-web` has only the
`/{locale}/booking` calendar route and no "open booking by id" URL — nothing to mirror, and
the App Link parser (ADR-033) stays unchanged. Tests: `BookingDeepLinkTest` (round-trip,
legacy intent, distinct request codes per key, launcher flags; the upcoming, full-screen
upcoming + popup, payment body + Partial…, and follow-up posts all carry the link; two
reminders for one booking keep distinct content intents), `BookingDeepLinkResolverTest`
(card / cancelled card / deleted → date / unknown / foreign business / legacy id / no view /
no business), `EventsAgendaTest` (`windowCovering`, `flatIndexOfDate`),
`BookingCalendarViewModelTest` (month + card + scroll target + link consumed only after the
card emitted; a link parked before the ViewModel exists is applied by the new instance;
cancelled card; deleted → date, no card; foreign business, no permission, unknown →
nothing; events window grows to the date), e2e `ReminderDeepLinkTest` en/hi (real posted notification's content intent fired →
card on the booking's month; cold launch with the intent → card; deleted booking → month
shown, no card).

## ADR-099 — The shell's root nav graph is built ONCE; feature graphs take `State` inputs (2026-10-12)

**Context.** `SamarohApp` declared its root graph inline: `NavHost(navController, startDestination)
{ bookingGraph(); expensesGraph(partyIdToOpen = …) … }`. `NavHost` remembers the graph keyed on
the builder lambda, and the lambda captured shell VALUES — `pendingAppLink`, `onboarded`,
`visibleTabs`, `menuHasParent` (flips whenever the Menu is pushed or popped), the share one-shots.
Whenever one of them changed, the builder was a new instance → `createGraph` ran again →
`NavController.setGraph` found a structurally equal graph and re-synced the back stack in place,
replacing EVERY destination node (and its `content` lambda) on every such recomposition. ADR-098
hit the consequence while threading a reminder deep link through the builder (the Booking host
lost the ViewModel that had just opened the card) and worked around it with a holder; the
backlog kept the structural fix.

**Decision.**
1. **One graph per (controller, start destination).** `app/ui/StableNavGraph.kt` →
   `rememberStableNavGraph(navController, startDestination) { … }` = `remember(controller,
   start) { controller.createGraph(...) }`; `SamarohApp` passes the result to
   `NavHost(navController, graph = …)`. The builder runs once per shell composition and may
   capture only stable references: the controller, the Hilt `MainViewModel`, `State`s,
   holders (`BookingDeepLinkHolder`, ADR-098).
2. **Feature graphs read one-shot targets as `State`.** Signature change (additive in
   meaning, source-breaking for the single app caller): `expensesGraph(partyIdToOpen:
   State<String?>, shareTargetRequested: State<Boolean>, …)`, `inventoryGraph(openMasterlist:
   State<Boolean>, sharedPhotoUri: State<Uri?>, …)`, `filesGraph(saveToFilesRequested:
   State<Boolean>, …)`, `menuGraph(canGoBack: State<Boolean>, onBack: () -> Unit,
   openSettings: State<Boolean>, …)` (was `onBack: (() -> Unit)?`). Each destination's content
   reads the State at composition time, so the ADR-033 / ADR-086 one-shots keep working with
   the once-built graph. The shell derives them with `rememberUpdatedState` + `derivedStateOf`
   (`pendingAppLink as? AppLink.Expenses`, `pendingShareInvoice && onboarded`, …); callbacks
   that close over parameters go through `rememberUpdatedState` too
   (`onAppLinkConsumedState.value()`), and the onboarding-complete landing reads
   `visibleTabs` live from its State instead of the first-composition snapshot.
3. **Holders stay the preferred mechanism** for cross-process one-shots (ADR-098's
   `BookingDeepLinkHolder`): nothing here changes it, and the `State` parameters are the
   stepping stone the backlog named for migrating `partyIdToOpen` / `openMasterlist` /
   `openSettings` to holders if they ever need to survive the shell.

**Test.** `app/src/test/.../ui/StableNavGraphTest` (Robolectric Compose): a shell mirroring
`SamarohApp` (root NavHost with transitions, a tab destination hosting an inner
`NavHostController` + ViewModel, a nested `navigation()` graph) ticks a shell value five
times → the `feature` destination node is the SAME instance throughout, the host is composed
once (one inner controller, one ViewModel), a `State` one-shot set afterwards is observed,
and a Menu push/pop with a value change in between leaves the node identity intact. Measured
with the plain `NavHost(startDestination) { … }` builder capturing the value: 5 ticks → 5
distinct node instances (5 back-stack re-syncs). Note for the record: in this harness the
re-sync alone did NOT re-create the host composable or its ViewModel (navigation-compose
2.8.5 keeps the back-stack entry, so the entry-scoped ViewModelStore and the saveable inner
controller survive); the ADR-098 field observation of a dropped ViewModel is therefore pinned
here by the node-identity assertion, not by a host-recreation count.

**Consequences.** Shell recompositions (sync badge, offline/signed-out banners, deep-link
consumption, Menu push/pop) no longer touch the NavGraph at all. Any future shell input a
feature graph must observe MUST be passed as a `State`/holder — a value captured by the
builder is frozen at first composition (documented on `rememberStableNavGraph`). Web:
nothing to mirror (no shell NavHost).

## ADR-100 — Invoice: notes block, no business-type line, display invoice number + file name (2026-10-12)

**Context.** Owner feedback round (`shared/docs/invoice-layout.md`, canonical
`shared/invoice/layout-spec.md` 2026-10-12): the PDF said `Marriage Hall` under the business
name, the "notes" the owner saw were `Imported — …`, and the file was `88.pdf`. Root causes:
(1) the header printed `businesses.business_type`; (2) the only notes ever printed were
`booking_payments.notes` in the payment table — written by the one-time import — because no
section printed `bookings.notes`; (3) the owner typed `88` into the manual invoice-number
field (ADR-020) and both the header and the file name show the stored value verbatim.

**Decision (Android half of the shared contract; web mirrors).**
1. **Header** = logo (top-left, 56×56 pt, when `logo_path` points at the cached local file,
   ADR-065 — unchanged) + name (20 pt bold) + address + owner name (11 pt grey), blank lines
   skipped. The business-type line is gone from the PDF; `businesses.business_type` is
   untouched everywhere else.
2. **NOTES block** (`invoice.notes_title`) after the Event block, only when `bookings.notes`
   is non-blank: the notes verbatim — trimmed, newlines kept, emoji stripped (ADR-035),
   word-wrapped to the content width (`InvoiceText.wrap`, over-long words broken by
   character), never truncated. The text receipt gets `Notes: …` right after the event line.
   The payment table keeps its *Notes* column (per-payment notes, 28-char cut as before);
   the owner clears the import markers once with `shared/scripts/clear-import-payment-notes.sql`.
3. **Display form** — ONE pure helper, `core:model InvoiceNumbers.display(stored, prefix)`
   (additive to the frozen module, ADR-001 process): bare digits → `{prefix}-{n:04d}`
   (`88` → `INV-0088`, `0088` → `INV-0088`, `12345` → `INV-12345`, `88`+`SGH` → `SGH-0088`);
   anything else verbatim. Stored `bookings.invoice_number` NEVER changes (the edit form
   still shows/freezes the stored value — it is an input, not a display). Used by: PDF
   header (`InvoiceData.displayNumber`), text receipt, Google Calendar description
   (`GcalEventMapper.description(…, invoicePrefix)`; the prefix joins the fingerprint and
   `FORMAT_VERSION` bumps to `v3`, so existing events re-push once with the new line).
   Android's booking card has no "Invoice no." line today (web-only) — nothing to change.
4. **File name** = `InvoiceNumbers.pdfFileName` = `{display}.pdf` with chars outside
   `[A-Za-z0-9._-]` → `-` (`INV-0088.pdf`, `SGH-2026-0042.pdf`); `PdfInvoiceRenderer` writes
   it, so save/share pick it up unchanged.

**Tests.** `InvoiceNumbersTest` (the shared table + sanitising), `InvoiceTextTest` (emoji
strip, wrap never drops text), `PdfInvoiceRendererContentTest` (no business type; `88` →
header `INV-0088` + `INV-0088.pdf`; `SGH` prefix → `SGH-0042.pdf`; notes block after the
event block and before the payment table, payment notes untouched, no emoji; blank notes →
no block; long notes complete), `InvoiceTextBuilderTest` (display number, `Notes:` line
placement, omitted when blank), `GcalDescriptionLocalizedTest` (display form + prefix in
fingerprint).

## ADR-101 — Expense against an event: `expenses.booking_id`, "Record expense" on the card, the ledger's event chip (2026-10-12)

**Context.** Owners pay for an event's extras (flowers, DJ, extra staff) and want that spend
tied to the booking without a second bookkeeping system. Shared contract
`shared/docs/expense-against-event.md` (schema `012_expense_booking_link.sql`:
`expenses.booking_id uuid null references bookings(id) on delete set null`); both apps
implement it identically. The server column must exist before this build ships (PGRST204
otherwise — the owner applies 012 first).

**Decision (Android half).**
1. **Contract extensions (frozen modules, ADR-001 process, all additive).** `core:model
   Expense.bookingId: String? = null` (`@SerialName("booking_id")`, defaulted so pre-012
   servers and older backups decode). `core:database` v13 → v14 `MIGRATION_13_14`
   (`ALTER TABLE expenses ADD COLUMN booking_id TEXT`), `ExpenseEntity.bookingId`, new
   `PartyDao.liveByExactName(businessId, name)` (`lower(trim(name))` equality, live rows
   only, earliest `created_at`). `core:data ExpensesRepository.liveParty(businessId, name)`.
   Sync: the `expenses` `SyncTableSpec` has no column list (pulls `*`, pushes the serialized
   model), so the column crosses the wire with no engine change; `LocalApplier` decodes the
   model. Backup: `BackupExporter` is `SELECT *` per table, so `booking_id` is exported
   automatically; restore treats an absent key as null (`docs/backup-format.md`).
2. **Entry point.** `BookingCardActionState.showRecordExpense` =
   `canRecordExpense && !isMarker && !cancelled`, rendered beside Record payment with the
   Expenses-tab wallet glyph (`booking.card.action_record_expense`). `canRecordExpense` is
   `expenses.create` carried on `BookingActor` (owners true; `SessionBookingActorProvider`
   reads `member.permissions.expenses.create`) — the permission schema has no
   `expenses.add`. Hidden, never greyed (ADR-038).
3. **Cross-module seam in `core:data` (`navigation/BookingExpenseDraft.kt`).** Feature
   modules never depend on each other, so: `BookingExpenseDraft(bookingId, businessId,
   customerName, customerPhone, defaultNotes)` + singleton `BookingExpenseDraftHolder`
   (ADR-098/099 holder pattern — set by the Booking card via
   `BookingCalendarViewModel.recordExpense`, watched by the shell to switch to the Expenses
   tab (dropped when the member has no Expenses tab), navigated by the Expenses tab host to
   the new nested route `expenses/entry_for_booking/{bookingId}`, consumed by
   `AddEntryViewModel` which copies it into `SavedStateHandle` so recreation keeps the
   pre-fill). `defaultNotes` is built on the Booking side in composition
   (`expenses.entry.booking_notes_default` = `{eventType} · {dates}` with the card's own
   `eventTypeLabel` + `formatDateRange`) — the one place with both the localized label and
   the card's date formatting. The reverse direction, the chip tap, goes through the
   `BookingCardOpener` interface, bound in the app (`di/NavigationBridgeModule`) to the
   ADR-098 `BookingDeepLinkHolder`, so it lands exactly where a reminder tap lands.
4. **Form behaviour (contract §1/§2).** Direction `paid` (title "You gave"), amount empty,
   date today, notes pre-filled (editable/clearable; seeded once), attachments none; the
   customer name is shown as a plain line since the route has no party. On SAVE, in order:
   `liveParty(businessId, trim(customer_name))` (case/whitespace-insensitive, tombstones
   never match, earliest `created_at`) → else create `Party{name = trimmed customer, phone =
   customer_phone or null, business_related = false}` which needs strict
   `expenses.manage_parties` (`ExpensesSession.canCreateParties`, RLS `parties_insert`; NOT
   the ADR-028 `edit || manage_parties` edit gate) — missing → snackbar
   `expenses.entry.party_create_forbidden`, nothing written. Phone is never back-filled.
   One `expenses` row through the normal write path (Room + outbox); `AddEntryEvent.Saved`
   now carries the party id and the booking route lands on that party's ledger (new row and
   chip visible). The ordinary party routes are unchanged (`bookingId = null`).
5. **Rendering (contract §3).** `PartyLedgerViewModel` resolves one `EventChip` per linked
   entry from `BookingRepository.booking(id)`: live booking → `{first name} · {event type}`
   (`core:i18n EventTypeLabels`, new public helper mirroring `core:invoice`'s private table,
   localizes legacy built-in keys; preset labels pass through); tombstoned / not pulled →
   the notes' first `·` segment when they still have the default shape, else no chip; never a
   bare id. Rendered as an `AssistChip` (`expenses.ledger.event_chip` = `Event: {label}`,
   `labelSmall`) under the notes — content, not `MetadataText`. Tap opens the card only with
   `booking.view` (`ExpensesSession.canViewBookings`) and a resolvable booking; otherwise the
   chip is plain content (shown, never greyed). Amount masking unchanged. Reports unchanged
   (`booking_id` is a back-reference only); the booking card does not list its expenses.

**Tests.** `ExpenseBookingLinkMigrationTest` (13→14, existing rows null, new rows linked),
`LiveNameSteeringDaoTest.liveByExactName` (case/whitespace, tombstone excluded, earliest
first, business-scoped), `BookingCardActionsTest` (gate, independence from record_payment,
marker/cancelled blackout), `BookingCalendarViewModelTest.recordExpense` (holder set, card
closed, nothing written), `AddEntryViewModelTest` booking mode (pre-fill + consume; foreign
draft → unusable; existing live party by normalized name → linked, no create; no party +
manage_parties → personal party created with phone; no party − manage_parties → blocked,
nothing written; ordinary route never links), `PartyLedgerViewModelTest` (resolvable chip
fields; tombstoned/missing → notes fallback or omitted; `fallbackLabel` shapes; tap opens via
`BookingCardOpener` only with `booking.view` and a resolvable booking).

**Consequences.** `AddEntryScreen.onDone` now receives the party id; `BookingCardSheet` gains
`onRecordExpense`; `BookingCalendarViewModel`, `AddEntryViewModel`, `PartyLedgerViewModel`
and `ExpensesDeepLinkViewModel` gain constructor dependencies (tests updated). Web mirrors
the contract on its own ("Record expense" in the booking detail dialog, chip in the ledger).

## ADR-102 — Calendar day colour: one colour per day, most severe wins (supersedes ADR-030 rule 5) (2026-10-12)

**Context.** Two red bookings on one day rendered the day purple. Nothing blended: ADR-030
rule 5 set the custom fill only when EXACTLY ONE firm booking covered the day
(`shown.singleOrNull()`), so any multi-booking day fell back to the themed default
`tertiaryContainer`. Shared rule: `shared/docs/calendar-day-color.md` (2026-10-12); the
order of `shared/booking-colors.json` is now contractual (severity, warm → cool).

**Decision.** `CalendarMonthMapper.fillColorKey(firmColorKeys, paletteOrder)` replaces the
`singleOrNull()` rule, over the FIRM (confirmed/completed) bookings shown on the date after
the ADR-041 marker rule, each resolved through the unchanged ADR-031 fallback chain
(`bookings.color` → preset default → null): no firm booking → no fill; all equal → that
colour (two red → red; all-null → themed default); mixed → the most severe palette key =
lowest `booking-colors.json` index (an unlisted key ranks after every listed one, the
themed default after everything, so a mixed set always yields a palette colour). Never
blended, no "multiple" colour. Tentative bookings still never fill (amber outline + 👤 only);
status does not influence the choice among firm bookings; the date number's on-colour
follows the winning fill as before. `map()` gains `paletteOrder` (the ViewModel passes
`BookingColorCatalog.colors.map { it.key }`); `hasFirmBooking` / `hasTentativeBooking` are
unchanged.

**Tests.** `CalendarMonthMapperTest`: the contract table — one firm red, two firm red → tomato;
red + sage → tomato; sage + graphite → sage; sage + null → sage; null + null → default;
red + tentative → tomato with the outline; tentative only → none with the outline; marker
red + real sage → sage; status-agnostic choice; unknown keys rank after the palette and
before the default; same-type pair shares the type default. Web: pills stay per-booking;
the function is the rule if web ever paints a per-day colour.

## ADR-103 — Booking tab month summary: two cells, one line each, shrink-to-fit (2026-10-12)

**Context.** The Booking tab's summary card (`Received ₹X · Pending ₹Y`, §4.1) laid the two
amounts out in a plain `Row` of wrapping `Text`s. With Hindi labels and lakh-scale amounts on
a 360dp phone the pending text wrapped onto a second line (card grew taller) or was pushed
past the card's edge.

**Decision.** `ui/calendar/MonthSummaryRow(receivedText, pendingText)`: each cell takes half
the row (`weight(1f)`) and renders with the design-system `AutoShrinkText` (ADR-091 money-cell
convention): ONE line, font shrinks between the style size and
`AUTO_SHRINK_MIN_FONT_SCALE` (0.6) to fit, ellipsis below the floor; colours unchanged
(moneyIn / moneyOut). The strings (`booking.summary.received/pending`) and the
`view_amounts` masking are untouched. The remaining width behaviour (narrow → smaller type,
never a second line) matches the Expenses summary tiles.

**Test.** `MonthSummaryRowTest` (Robolectric Compose): in a 240dp box with long Hindi
label + 8-digit amounts both cells are displayed, each `TextLayoutResult.lineCount == 1`,
the pending cell ends inside the box and starts after the received cell; widening to 800dp
yields a cell no shorter than the narrow one (shrink, not wrap). `feature:booking` gains the
Compose UI-test dependencies for unit tests.

## ADR-104 — Reports date-range quick filter: one shared component, ±3/±12 months around today (2026-10-12)

**Context.** Every report page carried a three-chip row (This month / 3 months / 12 months /
Custom) whose "N months" ran over whole calendar months up to the END of the current month,
and web used a different end (today) — the same chip meant different ranges on the two
platforms, and nothing looked forward (upcoming bookings and dues). Shared contract:
`shared/docs/reports-range-filter.md` (2026-10-12).

**Decision.**
1. **Presets, in chip order**, `RangePreset(id)`: `MINUS_12M(minus_12m)`, `MINUS_3M(minus_3m)`,
   `THIS_MONTH(this_month)`, `PLUS_3M(plus_3m)`, `PLUS_12M(plus_12m)`, `CUSTOM(custom)`;
   `DEFAULT = MINUS_12M` (the trailing-twelve-months meaning of the old default is kept, its
   END moves from end-of-month to today — identical ranges on both platforms is the point).
   `LAST_3_MONTHS` / `LAST_12_MONTHS` are gone; the `reports.range.last_*` keys are deprecated
   in the shared catalog (web switch pending, then deleted).
2. **Range math** (`DateRanges.forPreset`, both ends inclusive, device-local `today`):
   `−N` = `today − N months … today`; `This month` = whole calendar month; `+N` = `today …
   today + N months`; `today ± N months` = `LocalDate.plusMonths` (same day-of-month, clamped
   to the last day of the target month). `CUSTOM` carries explicit picker dates; asked for
   math it yields the default range. Consequence for month charts: a window ending mid-month
   touches 13 calendar months (tests updated).
3. **One component**: `ui/RangeQuickFilter(selected, onPreset, onCustomClick)` renders the six
   `FilterChip`s (`reports.range.minus_12m / minus_3m / this_month / plus_3m / plus_12m /
   custom`, typographic `−` U+2212) inside the design-system `ChipRow` (scrolls, never wraps or
   shrinks — ADR-091); Custom routes to the picker and is never selected by its own tap. The
   report detail screen (all ten reports) uses it; `RangePreset.labelRes()` is the only label
   mapping. Preset ids are the persisted form should the choice ever be remembered.

**Tests.** `DateRangesTest` (each preset; clamping 31 Mar − 3 → 31 Dec, 31 Mar + 3 → 30 Jun,
31 May − 3 → 28 Feb, leap-day cases; default and CUSTOM fallback; id round-trip and order),
`RangeQuickFilterTest` (Robolectric Compose: six chips in order with catalog labels, selected
state follows the preset, preset vs Custom tap routing, narrow row scrolls),
`ReportDetailViewModelTest` (13 months for the default window). `feature:reports` gains the
Compose UI-test dependencies for unit tests.

## ADR-105 — Delete a recorded payment from the booking card (soft delete, same gate as recording) (2026-10-13)

**Context.** A wrongly recorded payment could only be corrected by the owner via SQL. The
booking card lists every live payment but offered no way back; the due stayed wrong on every
device and the invoice printed the bad row. Shared strings landed in `samaroh-shared` d8146b0
(`booking.payment.delete`, `delete_confirm_title`, `delete_confirm_body` `{amount}` `{date}`,
`deleted`); web mirrors the same contract in its booking detail dialog.

**Decision.**
1. **Gate = recording.** Each row of the card's payment history gets a trash
   `ExplainableIcon` (`booking.payment.delete`) when `BookingCardActionState.showDeletePayment`
   = `canRecordPayment && !isMarker && !cancelled` — exactly `showRecordPayment`: whoever may
   add a payment may take a wrong one back. Hidden, never greyed, otherwise; a `booking.edit` /
   `booking.delete` holder without `record_payment` does not see it. Markers have no payment
   surface; a cancelled booking is a dead record (ADR-054).
2. **Always confirmed.** Tap → `AlertDialog` titled `delete_confirm_title`, body
   `delete_confirm_body` with the row's amount (`AmountFormatter`, `MASKED` without
   `view_amounts`) and its `paid_on` (`formatDate`), destructive `common.action.delete` in the
   error colour, `common.action.cancel`. The pending id lives in `rememberSaveable`; the row is
   re-resolved from the detail so a payment that vanished meanwhile just closes the dialog.
3. **Soft delete through the normal path.** New additive contract method
   `BookingRepository.deletePayment(paymentId)` (frozen interface, extension recorded here):
   `BookingPaymentDao.tombstone` (`deleted_at = updated_at = now`) + outbox
   `("booking_payments", id, DELETE, {id, deleted_at, business_id})`. The sync engine pushes a
   DELETE op as a PostgREST PATCH of `deleted_at`/`updated_at` (never a row delete); the payload
   additionally carries `business_id` (new optional `tombstonePayload` argument) so
   `BookingMutationCalendarTrigger` can scope the Google Calendar re-sync — tombstones of child
   rows used to resolve to nothing and the event description's due would have gone stale.
   Idempotent: unknown or already-tombstoned ids are no-ops (no second op).
   `BookingCalendarViewModel.deletePayment(payment)` re-checks the gate (owner or
   `record_payment`), requires a live non-cancelled booking and a live payment, then emits
   `BookingEvent.PaymentDeleted`.
4. **Due is never stored** (§2), so every reader recomputes: card (`detail` flow),
   month summary (`paymentsForBookings`), reports (`paymentsBetween`), calendar description
   (`totalPaidPaise`), invoice — all already filter `deleted_at IS NULL`; verified, no query
   changed. Invoice numbering is per booking (`bookings.invoice_number`), untouched.
5. **Reminders re-plan naturally.** `PaymentReminderPlanner.plan` creates a new PENDING row
   whenever due > 0 and no PENDING row exists — CONFIRMED/DISMISSED rows only feed the
   defensive `max(last + 7, end + 1)` date; a new row id is a new ADR-094 ledger key, so the
   notification fires again. No stale "paid" dismissal blocks it (test added). The on-change
   sync after the outbox write runs the post-sync planning pass (ADR-060 §4).
6. **Snackbar, hosted by the card.** `booking.payment.deleted` (and, converging per the AGENTS
   snackbar convention, the former `booking.payment.recorded` / `invoice_failed` toasts) show
   via a `SnackbarHostState` owned by the calendar screen. While `BookingCardSheet` is open it
   hosts that state ITSELF at the top of its content — the modal sheet is a separate window
   that covers the Scaffold's host, and a partially expanded sheet clips a host at the bottom
   of its column. `showSnackbar` is forked (`launch`) so a share intent queued behind a
   confirmation is never held back.
7. **RLS finding → shared migration 013** (`013_payment_tombstone_by_recorder.sql`, 477822f).
   `002_rls.sql` lets only `booking.edit` UPDATE `booking_payments`, so a record_payment-only
   member's tombstone PATCH is rejected (42501) and retries forever. 013 adds one permissive
   UPDATE policy scoped to the live → tombstoned transition for `booking.record_payment`
   holders (`using deleted_at is null`, `with check deleted_at is not null`); `booking.edit`
   keeps the unrestricted policy. Must be applied BEFORE the first client that carries the
   icon ships (handoff `~/.luminous/handoff/shared-013-owner-ddl.md`; owners and edit holders
   work without it). Not replayed on a scratch Postgres here (no daemon on this Mac) —
   the handoff carries the post-apply probe.

**Tests.** `BookingCardActionsTest` (delete follows record_payment exactly; edit/delete alone
never surface it; hidden on markers and cancelled), `BookingCalendarViewModelTest`
(tombstone + due restored on the open card + `PaymentDeleted`; refused without
`record_payment`; allowed for a non-owner recorder; cancelled booking and tombstoned row are
no-ops; exactly one op for exactly the chosen row), `RoomBookingRepositoryTombstoneTest`
(Room tombstone, dropped from every live read, DELETE op payload `{id, deleted_at,
business_id}`, idempotent), `BookingMutationCalendarTriggerTest` (payment tombstone enqueues
via payload `business_id`), `PaymentReminderPlannerTest` (paid-then-unpaid re-plans a fresh
PENDING row despite CONFIRMED/DISMISSED rows), e2e `BookingFlowTest.deletePayment_restoresDue`
(En + Hi: record → trash → dialog with amount + date → Delete → row gone, due restored,
snackbar).

**Also fixed — e2e harness: the "first Hi class renders English" quirk is gone
(`LocalizedE2eTest.disarmAppCompatLocaleSync`).** Root cause (verified in logcat and AppCompat
1.7 source): with `autoStoreLocales` opted in, the FIRST `AppCompatActivity` of a process on
API 33+ queues `AppCompatDelegate.syncLocalesToFramework` from `attachBaseContext` on a worker
thread. The job uses the ENABLED state of `AppLocalesMetadataHolderService` as its "already
synced" marker (manifest: `enabled="false"`; the suite reinstalls every run), then calls
`getApplicationLocales()`, which on 33+ resolves the framework `LocaleManager` through the
ACTIVE delegates — registered only in `onCreate`, after the job was queued. Losing that race it
reads "no app locale", finds AppCompat's storage empty and pushes an EMPTY locale list: the
per-app `hi` set by the harness was wiped, the process flipped to the system locale and the
just-resumed activity was recreated in English (`ReminderDeepLinkHiTest.warm_…` failed whenever
a `Hi` class launched the process's first activity; `En` is unaffected, so the full suite masked
it behind the alphabetically-earlier `En` classes). The harness now sets that marker itself
before applying the locale (what the sync does on success → the job is a no-op) and
additionally polls until the process configuration reports the requested locale before
launching the activity (fails loudly after 5 s instead of a vague missing-text assertion).
Production is unaffected (storage and framework agree there).

**Consequences.** `BookingCardSheet` gains `onDeletePayment` and `snackbarHostState`
(defaulted); `BookingCardActionState` gains `showDeletePayment` (defaulted); every
`BookingRepository` fake implements `deletePayment`. Test tags: `booking_card_payment_row`,
`booking_card_delete_payment`, `booking_card_due`. Observed while verifying, NOT changed here:
`state.today` / the record-payment sheet's default `paid_on` come from the injected UTC `Clock`,
so between 00:00 and 05:30 IST a payment defaults to yesterday's date (the audit line uses the
device zone) — same class of issue ADR-094 §3 fixed for alarms; worth its own ADR.

## ADR-106 — Expense against an event, revision 2: the EVENT PARTY (`parties.booking_id`), "Show event", "Expenses history" on the card (2026-10-13)

**Status:** accepted (owner feedback on ADR-101: the expense is the EVENT's, not the customer's).
Implements shared `docs/expense-against-event.md` **revision 2** (samaroh-shared 8c7e7a0: migration
`014_party_booking_link.sql`, strings `booking.card.expenses_history`, `booking.card.expenses_total`,
`expenses.ledger.show_event`; `expenses.ledger.event_chip` deprecated). Web mirrors the same contract.
**The owner applies 012 then 014 BEFORE this build ships** (PGRST204 otherwise — handoff
`~/.luminous/handoff/shared-014-owner-ddl.md`).

**Context.** Revision 1 (ADR-101) booked the expense against the booking's CUSTOMER as a person
(`business_related = false`, name = customer name) and annotated ledger rows with an `Event: {label}`
chip. The owner's model is different: event spend belongs to the EVENT, is business spend, and should be
visible from the booking card. The party also had no link back to its booking, so a renamed party or an
edited booking split the ledger.

**Decision (Android half).**
1. **Contract extensions (frozen modules, ADR-001 process, all additive).** `core:model
   Party.bookingId: String? = null` (`@SerialName("booking_id")`, defaulted so pre-014 servers and older
   backups decode — `PartyBookingLinkSerializationTest`). `core:database` v14 → v15 `MIGRATION_14_15`
   (`ALTER TABLE parties ADD COLUMN booking_id TEXT`), `PartyEntity.bookingId`, new
   `PartyDao.liveByBooking(businessId, bookingId)` (live rows, earliest `created_at`) and
   `ExpenseDao.liveForBooking(bookingId)` (live, `expense_date DESC, created_at DESC`). `core:data
   ExpensesRepository.livePartyForBooking` + `entriesForBooking`; both mappers (`core:data`, `core:sync`)
   carry the column. Sync: the `parties` `SyncTableSpec` has no column list, so `booking_id` crosses the
   wire with no engine change (pull `*`, push the serialized model). Backup: `SELECT *` rows export it
   automatically; restore accepts absence → null (`docs/backup-format.md`).
2. **The event party name is ENGLISH, device-independent** (`core:i18n EventPartyName`, contract §2.1):
   `{EventTypeLabel} - {dd-MMM-yyyy} - {CustomerName}`. The month is a fixed `Jan…Dec` table and the digits
   are plain `Int.toString()` — no locale-aware formatter anywhere, so a `hi-IN-u-nu-deva` default locale
   yields the identical string (`EventPartyNameTest`). `{EventTypeLabel}` is `bookings.event_type` trimmed
   as stored (a Hindi custom label stays Hindi — it IS the data); a legacy built-in KEY (matched by the
   shared `normalize` rule — `wedding`, `room_booking`, and the stored seeded label `Room Booking` which
   normalizes to the same key) resolves to the preset's English catalog label through an English-forced
   `createConfigurationContext`. `EventTypeLabels` gains `lagan`/`muh_dikhayi` (kept in step with
   `shared/event-types.json`) and loses the chip-only `customerFirstName`. The Booking card builds the name
   in composition and ships it in the `core:data BookingExpenseDraft` (`eventPartyName` REPLACES rev-1's
   `customerName`; `customerPhone` + `defaultNotes` unchanged); the add-entry form shows it read-only
   (`entry_booking_party`).
3. **Resolution at SAVE (`AddEntryViewModel.resolveBookingParty`, contract §2.2, exact order):** (1) by
   LINK — `livePartyForBooking` reuses the live party with `booking_id = booking.id` whatever its current
   name (the owner may have renamed it; the booking may have been edited), earliest `created_at` on an
   offline race; (2) by NAME — `liveParty(normalized §2.1 name)`, tombstones never match, `booking_id` NOT
   back-filled (no silent edits); (3) CREATE `{name = §2.1, phone = customer phone or null,
   business_related = TRUE, booking_id, notes = null}` — needs strict `expenses.manage_parties`
   (`ExpensesSession.canCreateParties`, RLS `parties_insert`); a `create`-only member gets
   `expenses.entry.party_create_forbidden` with the event party name and nothing is written. Phone never
   back-filled. `business_related = true` because event spend IS business spend (reports roll it up under
   the event party's name; rev 1's `false` was wrong). **Nothing migrates retroactively:** v0.22.0 event
   expenses keep their rev-1 customer party (`business_related = false`, no `booking_id`); the next expense
   recorded from that card resolves by link (none) → by name (the new §2.1 name ≠ the customer name) →
   creates the event party. The owner may merge by renaming/deleting the old party; this ADR does not.
4. **"Show event" replaces the event chip (contract §3).** `PartyLedgerViewModel` resolves a
   `ShowEventTarget(bookingId, businessId)` per linked entry AND one for the party itself when
   `parties.booking_id` points at a LIVE local booking; tombstoned / not-yet-pulled bookings yield no
   target (never a bare id, never the rev-1 notes fallback). The screen renders an outlined
   `AssistChip` `expenses.ledger.show_event` (`labelSmall`, calendar glyph; tags `ledger_show_event`,
   `ledger_party_show_event`) ONLY when `booking.view` holds AND a target exists — hidden, never greyed
   (ADR-038). The header control sits directly under the app bar above Net balance (the title slot's fixed
   height clipped it below the phone line — verified on the emulator). Tap → `BookingCardOpener` → ADR-098
   `BookingDeepLinkHolder` (lands where a reminder tap lands). `EventChip`, `EventChipView` and the use of
   `expenses.ledger.event_chip` are gone; the key stays in the catalog (deprecated) until the web drops it.
5. **"Expenses history" on the booking card (contract §3b).** `BookingCalendarViewModel.detail` combines
   `expensesRepository.entriesForBooking(id)` (strictly `expenses.booking_id`-based — plain-ledger entries
   against the event party are NOT listed) and the actor from `actorFlow` (NOT the possibly-initial
   `uiState`, so the gate holds on the first emission); `BookingDetail.expenses` =
   `BookingExpensesHistory.visibleRows(actor, rows)` — EMPTY without `expenses.view` (owners / owner-mode
   always see them). `BookingActor` gains `canViewExpenses` / `canViewExpenseAmounts`
   (`SessionBookingActorProvider` maps `permissions.expenses.view` / `.viewAmounts`; owners true).
   `BookingCardSheet` renders the section directly below Payment history, styled identically (divider,
   `titleSmall` heading, `bodyMedium` line `date · notes` single-line ellipsised via
   `BookingCardNotes.expenseLine`, trailing `AmountText` — paid = money-out, received = money-in as in the
   ledger), footer `booking.card.expenses_total` = `BookingExpensesHistory.totalPaise` (Σpaid − Σreceived,
   `bodyLarge` like *Paid*, sign shown by tone). **Entirely absent** when there are no rows (no divider,
   heading or empty state); amounts masked per `expenses.view_amounts` (new `canViewExpenseAmounts`
   parameter, independent of `booking.view_amounts`); rows are read-only. The total is NEVER subtracted
   from Due — booking money math is unchanged. Placed inside the non-marker block (markers have no money
   surface and the action is hidden on them). Tags: `booking_card_expenses_history`,
   `booking_card_expense_row`, `booking_card_expenses_total`.
6. **23505 on the party insert (contract §2.2 step 5) — not changed here.** Android's push already never
   dead-letters: a rejected `parties` op is held and retried on every sync (ADR-083 §3), the expense op
   behind it waits in per-entity FIFO. A client-side "pull, re-resolve from step 1, re-point the expense"
   pass on `uq_parties_biz_name` collisions is recorded in `docs/backlog.md` (Platform); the local
   link→name dedup against pulled rows makes the race rare.

**Tests.** `EventPartyNameTest` (contract example; day/month/year format incl. `Sep` never `Sept`;
identical under `hi-IN-u-nu-deva` and `ar-EG` default locales; whitespace collapse; stored labels pass
through incl. Hindi; legacy keys and normalize-matched seeded labels → English catalog label),
`PartyBookingLinkSerializationTest` (wire key, legacy row decodes unlinked), `PartyBookingLinkMigrationTest`
(14→15: existing parties null, new rows linked), `LiveNameSteeringDaoTest.liveByBooking` (by link whatever
the name, tombstone excluded, earliest first, business-scoped) + `liveForBooking` (newest first by date then
created_at, tombstones / other bookings / plain entries excluded), `AddEntryViewModelTest` (pre-fill shows
the event party name; by-link beats by-name and ignores tombstones; by-name without back-fill; create =
business-related + linked + phone; `create`-only member blocked with the event party name; ordinary route
never links), `PartyLedgerViewModelTest` (targets only for live bookings; header target from
`parties.booking_id` and omitted once the booking is tombstoned; open only with `booking.view`),
`BookingExpensesHistoryTest` (total, gate incl. owner-mode null actor, tombstones dropped, expense line),
`BookingCalendarViewModelTest` (no linked rows → empty; newest-first + total + due unchanged; member without
`expenses.view` → empty, with it → rows). Full gate green; connected suite 40/40; emulator (en + hi):
record expense shows `Wedding - 20-Oct-2026 - Sandhya Upadhyay`, a second expense reuses the party, both
Show event controls render and open the card, the card lists both rows + total, a card without expenses
shows no section, the Hindi UI keeps the English party name.

**Consequences.** `BookingExpenseDraft.customerName` → `eventPartyName` (feature-internal callers
updated); `AddEntryState.bookingCustomerName` → `bookingPartyName`; `AddEntryEvent.PartyCreateForbidden
.partyName`; `PartyLedgerState.eventChips/canOpenBookings` → `showEventTargets/partyEventTarget/
canOpenBookings`; `BookingCalendarViewModel` gains an `ExpensesRepository` dependency; `BookingCardSheet`
gains `canViewExpenseAmounts` (defaulted); every `ExpensesRepository` fake implements the two new methods.

## ADR-107 — Every modal bottom sheet is a `ScrollableSheetScaffold`: scrolling body, pinned action footer (2026-10-14)

**Context.** The booking card (`BookingCardSheet`, opened from a calendar tap, the agenda, a
reminder deep link and "Show event") was a bare `ModalBottomSheet { Column { … } }`. A plain
column inside the M3 sheet neither scrolls nor grows past the window: with long `bookings.notes`
(ADR-092) plus a payment history (ADR-105) plus an expenses history (ADR-106) the content
exceeded the screen, the sheet clipped at full height and everything below the fold — the
amounts, the histories and the whole ACTION ROW (Record payment, Record expense, Invoice, Share,
Cancel booking) — was unreachable (emulator: the fully expanded sheet showed notes to "Line 13"
and swiping did nothing). `RecordPaymentSheet` had its own ad-hoc `weight(1f, fill = false) +
verticalScroll` body, the day chooser and the Files action sheet had no overflow handling at all.

**Decision.**
1. **One sheet shell — `core:designsystem ScrollableSheetScaffold`** (cross-feature component,
   ADR-001 process): `ModalBottomSheet` → `Column { header?; body; footer? }` where the body is a
   `verticalScroll` column with `weight(1f, fill = false)` (short sheets stay content-height,
   tall sheets grow to the window and scroll in the middle), and `header` / `footer` are
   PINNED outside the scroll region, inside the sheet's system-bar insets plus `imePadding`.
   Tags `sheet_scroll` (body) and `sheet_footer` (footer) for UI tests. Nested scrolling is the
   M3 sheet's own: dragging the body down scrolls it to its top first, then drags the sheet;
   the handle always drags.
2. **Opens FULLY expanded (`skipPartiallyExpanded = true`).** The half-expanded stop would park
   the pinned footer below the fold, defeating the pinning; the experimental `SheetState` stays
   internal to the scaffold so feature callers need no Material opt-in. Swipe-down from the top
   dismisses (verified on the emulator).
3. **UX per sheet.** *Booking card*: the snackbar host is the pinned header (ADR-105 — it must
   never scroll away), title/customer/dates/notes/amounts/payment history/expenses history/audit
   line SCROLL, and `BookingCardActionsFooter` (icon row, Cancel booking, the cancelled card's
   Restore/Delete pair — the whole `BookingCardActionState` matrix, ADR-054) is the pinned
   footer: the primary actions are always reachable without scrolling, matching M3's sheet
   guidance (sticky actions, scrolling content) and the web card's sticky footer. *Record
   payment*: the title + Cancel/Save row stays the pinned header (the §6 IME rule — the M3 sheet
   window gets no IME insets, so actions live where the keyboard cannot cover them), the form
   scrolls. *Day chooser*: date heading pinned, agenda rows scroll (`day_sheet` tag kept on the
   row column), "Add new event" pinned as footer. *Files action sheet*: the `ListItem` rows
   scroll (zero horizontal content padding — the items carry their own inset).
4. **Rule going forward:** no feature renders `ModalBottomSheet` directly; new sheets use the
   scaffold (the booking form / expense entry remain full screens with their own pinned save row).

**Tests.** `ScrollableSheetScaffoldTest` (Robolectric, 360×480dp: header + footer displayed and
in-window with 20 rows, body has a scroll action, last row reachable by `performScrollTo`, header/
footer still displayed afterwards; short content hugs its height), `BookingCardSheetScrollTest`
(Robolectric, 360×560dp, 12 notes lines + 6 payments + 5 expenses: Record payment / Record expense /
Invoice / Share displayed and clickable BEFORE any scroll, footer inside the window, every row
composed, expenses total not displayed until `performScrollTo`, footer position unchanged by the
scroll), e2e `BookingFlowTest.bookingCard_longContent_actionsPinnedAndHistoryScrolls` (en + hi, real
sheet on the emulator: pinned actions, scroll action, total reachable, footer still displayed).
Emulator (medium phone): the long card opens full-height with the action row at the bottom, the
middle scrolls through amounts → payment history → expenses history → audit line, drag-down on the
body scrolls back to the top, a second drag dismisses.

**Consequences.** `BookingSheets.kt` no longer imports `ModalBottomSheet`; the card's action
surface moved into the private `BookingCardActionsFooter`. Web mirrors the UX: `BookingDetail`'s
action `Stack` became a `position: sticky; bottom: 0` footer of the drawer paper
(`booking-detail-actions`), Jest + Playwright (360×640, long notes) cover it.

## ADR-108 — Assistant context + in-app Help from the single-source guide (2026-10-23)

**Status:** accepted (owner request: "summon Gemini over any screen and ask how to do X").
Consumes `samaroh-shared` `help/guide.json` + `help/routes.json` (shared commit `25ec3a4`)
and the contract `shared/docs/assistant-context.md`. New module `core:help`; additive seams
in `core:data`; `feature:menu` gains the Help screen; `app` wires the shell.

**Context.** The guide track made one JSON the source of every how-to — 18 screens, 74 tasks,
en + hi, button names validated against the string catalog — and publishes it as a public
help site (GitHub Pages). Android had no way to tell an assistant WHICH screen is open, no
in-app Help, and no "take me there" from a how-to. Gemini needs a public URL + structured
data per screen; the owner needs the same steps inside the app, in Hindi, without network.

**Decision.**

1. **The guide ships in the APK, never duplicated.** `core:help`'s `generateHelpAssets`
   copies `shared/help/guide.json` + `routes.json` into a generated asset dir on every build
   (the `copySharedDataAssets` / `generateStrings` pattern). `HelpGuideSource` parses it once
   per process (lazy; `MainActivity` preloads on IO). `HelpGuide.forPlatform("android")`
   drops web-only screens/tasks/steps. Unit tests read the SHARED file (system property),
   never the copy, so a stale copy cannot pass.
2. **`CurrentScreenTracker` (core:data) is the screen-of-record.** A plain singleton
   (`StateFlow<CurrentScreen(screen, overlay)>`): every feature host reports its INNER
   destination (`setScreen`, the shell graph only knows the tab), the booking calendar
   reports the card / record-payment sheet as an `overlay` (the deeper sheet wins). Writers
   only SET — never clear on dispose, because during a nav transition the incoming
   destination reports before the outgoing one leaves. The mapping is the contract's table:
   `HelpScreenIds` mirrors `guide.json` screen ids (drift-tested); About → `menu`, every
   Settings subscreen + Sync status → `settings`, onboarding → `sign_in`; the Help screen
   reports the `HELP` sentinel (hides the `?`, resolves to the index).
3. **`onProvideAssistContent`** = `AssistContextProvider.current(appLocale, isOwner,
   permissions)`: `webUri` = the Pages URL of the current screen in the APP language
   (`resources.configuration.locales[0]`, i.e. the per-app locale), `structuredData` = compact
   JSON-LD `WebPage` {name, description, url, inLanguage, samaroh{screenId, language,
   app:"android", guideIndexUrl, tasks[{id, title, steps[]}]}} with tasks filtered to the
   member's grants (hide-not-grey — the assistant must not explain a button the member does
   not have; grants from `MainViewModel.shareContext`, owner mode when signed out). Unknown
   screen → index URL + envelope without name/tasks. Cap 8 KB with the contract's
   deterministic order (drop step text from the LAST task with steps, then whole tasks from
   the end; envelope never dropped). **No user data by construction:** `AssistContextBuilder`
   is pure — its only inputs are the public guide, a screen id and a language; the no-PII
   test feeds fixture names/phones/amounts/ids and greps every screen × language payload.
   Payloads are memoised per (screen, lang, grants) — the call is on the main thread.
4. **In-app Help** (`feature:menu/ui/help`, route `menu_help?screen=`): Menu → Help row
   (`common.menu.help`, shared with web) + a Menu-search entry. `HelpCatalog.visible` =
   platform + permission filter (a screen or task whose `permission` the member lacks is
   not listed; a screen left with no task disappears); `HelpCatalog.search` is
   language-agnostic like ADR-075 (every token must substring-match some text in EITHER
   language; a screen-level match keeps all its tasks). UI: section header (title, summary,
   share icon → `ACTION_SEND` of the public page URL), collapsible task rows (title + step
   count; expanded while searching), numbered steps in the app language, **Show me**.
5. **Show me = ADR-098 holder pattern.** `HelpNavigationHolder` (core:data) parks the
   task's `deepLink` id; the shell resolves it with `HelpDeepLinkResolver` (exhaustive over
   `routes.json` — `HelpDeepLinkResolverTest` iterates the shared file) and switches to the
   owning tab (hidden tab → dropped); the Booking / Expenses / Inventory / Menu hosts
   receive the id as a `State` (ADR-099) and land on the inner screen, then consume.
   Argument-carrying routes (`expenses/ledger/{partyId}`, `inventory/item/{id}`,
   `reports/detail/{type}`) land on their parent list, as `routes.json` prescribes.
   `booking/card` is landed by `HelpBookingCardOpener` (app): the soonest upcoming live
   booking, else the most recent one, routed onto `BookingDeepLinkHolder` — exactly a
   reminder tap's landing (month + card open); no booking → calendar only. Menu targets
   pop to the Menu home first so back returns there, not to Help. `auth/sign_in` →
   ADR-089's sign-in step.
6. **Contextual `?`** (`menu.help.for_this_screen`): an `ExplainableIcon` in the shell app
   bar, left of the kebab, on every signed-in screen except Help itself; opens the Menu and
   pushes Help scrolled to the current screen's section (flat LazyColumn index: header +
   tasks + divider per screen; `helpListIndexOfScreen`). Current screen = the tracker's
   effective id, so over the booking card it lands on the card's section.
7. **Found and fixed on the way — tab switch from inside the Menu.** Every tab switch in
   the shell used `navigate(tab) { popUpTo(start) { saveState = true }; launchSingleTop;
   restoreState }`. From inside the Menu graph (pushed over a tab, ADR-087) this is a no-op:
   `popUpTo … saveState` files the popped `menu_tab`/`menu` entries as the START tab's saved
   state (`backStackMap[start] = <popped stack>`) and `restoreState` re-pushes them in the same
   call — the bar tap, a reminder deep link, Record expense, App Links and Help "Show me"
   all visibly did nothing while the Menu was open (verified on `4e98b34`, pre-ADR-108).
   One `navigateToTab(route)` now pops `MENU_TAB_ROUTE` inclusive and UNSAVED first, then
   performs the Material switch; every caller, the bar items included, goes through it.
   e2e `HelpScreenTest.questionMark_…` pins the bar tap from the Menu.
8. **Guide and UI ship together** (AGENTS.md hard rule 7): any UI change to a flow the guide
   describes updates `guide.json` in the same CR. Machine-checked part: `core:i18n
   HelpGuideCatalogKeysTest` (every `keys` entry of the guide resolves to a generated
   string in `values/` and `values-hi/`), `HelpGuideContractTest` / `HelpDeepLinkResolverTest`
   (ids and routes), `GrantedPermissionsTest` (every `permission` the guide gates on exists in
   the shared schema and resolves on `MemberPermissions`).

**Consequences.** New strings: `menu.help.share_link`, `menu.help.step_number` (Android);
`common.menu.help`, `menu.help.subtitle/search_placeholder/no_results/show_me/for_this_screen/
step_count` are shared with the web track. `guide.json` gained `app_shell/get_help` and a Help
step in `menu/menu_sections` (Android-only). `bookingGraph`/`expensesGraph`/`inventoryGraph`/
`menuGraph` gain `helpTarget`/`onHelpTargetConsumed` (+ `openHelp`/`onHelpConsumed` on the
Menu) — additive `State` parameters with defaults. `ShellEntryPoints` exposes the holder and
the card opener. Web: mirrors the Help screen from the same `guide.json` (its own track);
`onProvideAssistContent` has no web equivalent (browsers expose the URL). Emulator has no
Gemini: `AssistContentTest` (e2e, en + hi) calls `activity.onProvideAssistContent` on the
calendar, the open booking card, the record-payment sheet, Expenses and Settings and asserts
URL + JSON-LD; the real-phone check is `~/.luminous/handoff/gemini-phone-test.md`.

## ADR-109 — e2e harness never races the system: posted notifications, keyboard arrival, settled layout (2026-10-24)

**Context.** The nightly instrumented run (`CI / Instrumented tests (emulator)`, API 35 x86_64
software GL, ~2 rendered frames/s under load) failed on 6 of the 12 scheduled runs between
2026-10-12 and 2026-10-23 — all on the same commit (`6c64a11`, v0.23.2), alternating red and
green with no code change in between, i.e. pure harness flakiness. Logcat from the uploaded
`connected-reports` artifacts and the system's own timestamps pin three mechanisms, none of
them a product bug (every failing flow works on the device and passes on every green run):

1. **`ReminderDeepLink{En,Hi}Test.warm_notificationTapOpensBookingCard` →
   `NoSuchElementException: Array contains no element matching the predicate`** (10-12, 10-13,
   10-15, 10-16, 10-19, 10-21). The test called `notifier.postUpcomingReminder(...)` and read
   `NotificationManager.activeNotifications` on the very next line. `notify()` only hands the
   record to `NotificationManagerService`, which enqueues it on its own handler thread and
   posts it later — a further `DELAY_FOR_ASSISTANT_TIME` (200 ms) behind when a notification
   assistant is installed, which every emulator image has (`android.ext.services`). In the
   10-19 run the post (`FlashNotifController: startFlashNotification`) is logged ~300 ms after
   the read that found nothing. Locally the window is a few milliseconds, so it never failed on
   a developer machine.
2. **`ReminderDeepLinkHiTest.warm_…` → `timed out waiting for text 'भुगतान का ब्योरा'`**
   (10-16, 10-19 — always in the run where the `En` twin had just failed with #1). The `En`
   test's reminder was posted AFTER it had already failed, and nothing cancelled it. The `Hi`
   test then matched `first { it.tag == UPCOMING_NOTIFICATION_TAG }` against the shade, which
   returned the OLDER, stale `En` notification whose content intent names a booking the `Hi`
   test's `clearAllTables()` had erased; the shell routed it as "unknown booking → calendar"
   (ADR-098) and the card never opened. Logcat: the `onNewIntent` pause/resume cycle at
   `58.574`, the `Hi` reminder's own post at `58.761` — after the tap.
3. **`BookingFlowHiTest.tentativeBooking_showsPersonIconOnCalendar` → `timed out waiting for
   text '👤'`** (10-23). The dump shows the Add-booking form still open: status Tentative,
   customer "Sunil" typed and FOCUSED, no blocker dialog — the Save tap never reached the
   button. The tap was `performClick()` on the very next line after the first
   `performTextInput`: the text field's focus requests the IME (`ImeTracker … onRequestShow
   57.573`, `onShown 57.749`), and when the keyboard insets arrive the form's `imePadding()`
   column shrinks, moving the pinned Save row up by the keyboard height (from ≈2200 px to
   1285 px in the dump). `performClick()` reads the node's bounds on the test thread and
   injects the touch on the main thread a moment later; with the keyboard landing in between
   the touch went to the OLD coordinates — the empty keyboard gap — and the form stayed open
   (`waitForText("Sunil")` then passed trivially on the field's own text). Measured locally:
   the keyboard is laid out 90–105 ms after `performTextInput` returns on a form's first
   field; on the CI emulator that is several frames.

A seventh red run (10-13, `ReminderDeepLinkHiTest.cold_…` timing out right after #1 in the same
class, 4m42s total vs the usual ~3m) has no surviving artifact; it is consistent with a slow
run plus the class's stale-state cascade and is covered by the same hygiene below.

**Decision.** The suite interacts with the system only through helpers that wait for the
system's asynchronous effect, never through the raw Compose/Android call:

- `awaitNotification(tag, id)` polls `activeNotifications` for the notification with THIS
  tag AND id (`bookingId.hashCode()`, as the notifier posts it) up to `UI_TIMEOUT_MS`; the
  failure message lists the shade. `clearStaleNotifications()` (`cancelAll`) runs in
  `@Before` next to the permission grant, so nothing a failed test posted can be picked up
  by the next one.
- `SemanticsNodeInteraction.tap()` replaces every `performClick()` in `app/src/androidTest`:
  it waits for Compose idle, then re-reads the node's `boundsInWindow` across one REAL rendered
  frame (`Choreographer.postFrameCallback` on the main thread, which also drains any queued
  insets/layout message) until two consecutive reads agree, then injects the click. Cost: one
  frame per tap (≈16 ms locally, ≈0.5 s on the CI emulator).
- `SemanticsNodeInteraction.typeText(text)` replaces every `performTextInput(text)`: after
  typing it waits (≤ 2 s) for `rootWindowInsets.isVisible(ime())` on the resumed activity's
  decor view, then for Compose idle, so the keyboard-shifted layout is what the next helper
  measures. Logs how long the keyboard took (`SamarohE2e: soft keyboard laid out …`) for
  post-mortems; gives up quietly on a device that shows no soft keyboard.

Verified: `ReminderDeepLinkEnTest` + `ReminderDeepLinkHiTest` + `BookingFlowHiTest` in isolation
and the full `connectedDebugAndroidTest` on `Android_16_AOSP_Medium` (API 36, swiftshader, no
window — the CI rendering path), then the dispatched `CI` workflow.

**Consequences.** Harness only — no production code, resources or schema change, no release.
AGENTS.md (e2e section) names the four helpers and makes a bare `performClick()` /
`performTextInput()` in `app/src/androidTest` a review blocker. `InventoryFlowTest`'s explicit
IME hide before the FAB stays (the FAB really is under the keyboard window there).

## ADR-110 — Hinglish (`hi-Latn`) as the third app language (2026-10-25)

**Status:** accepted (owner request). Consumes `samaroh-shared` `df242d0` — `strings/catalog.hi-Latn.json`
+ 15 `hi-Latn` fragments (1097 keys × 3 locales), the Hinglish guide (`guide.json` `hi-Latn`
texts, 18 screens / 74 tasks / 211 steps), the Pages site `help/hi-Latn/`, and
`codegen/lib.mjs androidValuesQualifier`. Decision record for the tag and the register:
`shared/docs/hinglish.md`.

**Context.** The owner's staff speak Hindi but type and read it in Roman letters with English
nouns ("Payment record karein"). Neither `en` nor Devanagari `hi` is what they read fastest.
The shared track added the register as a THIRD locale, not a transliteration of `hi`; this ADR
is the Android consumption: resources, pickers, formatters, Help/assistant, invoice, tests.

**Decision.**

1. **Tag `hi-Latn`, directory `values-b+hi+Latn/`.** A script subtag has no two-letter
   resource qualifier; Android's BCP-47 form is `b+hi+Latn` (API 24+, minSdk 26). Codegen emits
   it (`GeneratedStringsTest` pins the three directories, name parity and Latin-only values).
   **Resolution verified**, not assumed: `HinglishResourceResolutionTest` (Robolectric against
   the real compiled table, `sdk = [26, 35]` — the AppCompat backport path and a per-app-locale
   OS) proves a `hi-Latn` / `hi-Latn-IN` request lands on `values-b+hi+Latn` ("Kharche"), a
   `hi` / `hi-IN` request on `values-hi` ("खर्च") and never the other way round — the matcher
   compares the request's script against each directory's (explicit or likely) script, so
   `values-hi` (likely `Deva`) is excluded for a `Latn` request and vice versa; non-translatable
   keys fall back to `values/` under every locale. `HinglishQualifierTest` drives the same via the
   configuration qualifier string. On the device (API 36, `connectedDebugAndroidTest`) the three
   `HiLatn` e2e classes resolve their expectations from a `hi-Latn` configuration context and
   find them on screen after `LocaleManager.setApplicationLocales("hi-Latn")`.
2. **`LocaleManager`** (core:i18n): `supportedLocales = [en, hi, hi-Latn]` (picker order),
   `supportedTagOf(tag)` = exact **language + script** match (region ignored, locale lists take
   their head) — replaces every `startsWith("hi")` / `startsWith(tag)` in the Settings picker,
   the Settings row and onboarding: `"hi-Latn".startsWith("hi")` ticked Hindi for Hinglish.
   `settingsNameRes` / `commonNameRes` map a tag to its own-script name key
   (`settings.language.name_hi_latn` / `common.language.hi_latn` = "Hinglish" in every
   catalog). `locales_config.xml` advertises `hi-Latn` to the Android 13+ system picker;
   `MenuSearch` indexes every supported locale; `AppLink` strips the web's `/hi-Latn/` segment;
   the Calendar-sync managed-by markers cover every supported locale.
3. **Formatting locale: Hinglish → `en-IN`** (`FormatLocale`, core:i18n). Hinglish has no
   formatting data of its own: ICU has `hi_Latn` only since CLDR 38 (API 31+) and there it
   inherits `en_IN`; on 26–30 the script is dropped and `hi` formats dates as `25 अक्तू॰ 2026` —
   Devanagari inside a Latin-script UI. `FormatLocale.of(appLocale)` returns `Locale("en","IN")`
   for any Latin-script Hindi locale and the locale itself otherwise (so `en`/`hi` output is
   byte-identical to before). Every formatting site resolves through it: booking
   `Formatting.currentLocale`, reports `ReportLabels.currentLocale`, Sync-status dates, Menu
   `formatInstant`, snooze labels, expenses entry dates, inventory dates / `formatQuantity`
   decimal symbols, Files size labels, and the invoice (`Context.displayLocale`). The e2e
   harness mirrors it (`LocalizedE2eTest.formatLocale`). Money is untouched (`AmountFormatter`
   is locale-free Indian grouping). Result under Hinglish: Latin digits, English month/day names,
   Indian day-month order (`25 Oct 2026`), `1,06,51,161` groups — what Hinglish speakers write.
   Seeded event-type labels stay English (ADR-032 §3; `seededPresetLabel` rule unchanged).
4. **Help + assistant (ADR-108) in Hinglish.** `HelpLanguage.of(locale)` returns `hi-Latn` for
   Latin-script Hindi, `hi` for other Hindi, `en` otherwise (script, never region);
   `LocalizedText` / `HelpStep` gain `@SerialName("hi-Latn") hiLatn` (nullable only for parse
   tolerance — the contract test requires it on every text and rejects Devanagari outside a
   quoted own-script label); `all()` feeds the language-agnostic search (`HelpCatalog`), which
   now matches a Hinglish query too. `onProvideAssistContent` under `hi-Latn` reports
   `…/help/hi-Latn/<screen>.html`, `inLanguage: "hi-Latn"`, Hinglish title/steps
   (`AssistContextBuilderTest`); Gemini's Hinglish lane (`help/gemini/saved-info.hi-Latn.md`)
   is the shared track's.
5. **Invoice follows the app language** (unchanged mechanism: `Context.withAppLocale()` reads
   `AppCompatDelegate.getApplicationLocales()`), so a Hinglish app produces a Hinglish PDF with
   the Latin font and `en-IN` dates. Allowed by the owner; no Devanagari font needed for it.
6. **Notifications / receivers / workers** use the application context. **Verified on API 33+**
   (the e2e emulator, API 36): the framework applies the per-app locale to the whole process
   configuration, so `context.getString` in `UpcomingReminderAlarmReceiver`, the reminder
   workers and `SyncWorker` resolves `values-b+hi+Latn` — the Settings "Test reminder" posts a
   Hinglish notification. **Known, pre-existing gap on API 26–32** (AppCompat backport): only
   AppCompat activity contexts carry the per-app locale; a cold receiver/worker process renders
   notifications in the DEVICE language until an activity has run. This is exactly as it was for
   `hi` and is not widened by Hinglish; fixing it (persisting the chosen tag in the settings
   DataStore and wrapping receiver contexts) is its own change — see `docs/backlog.md`.

**Tests.** core:i18n: `GeneratedStringsTest` (3 dirs, name parity, catalog mirror,
Latin-only), `HinglishResourceResolutionTest` + `HinglishQualifierTest` (Robolectric sdk 26 +
35), `LocaleManagerTest`, `FormatLocaleTest`; `HelpGuideCatalogKeysTest` walks every locale's
generated dir. core:help: `HelpLanguageTest`, contract test "every text carries all three
languages", builder test Hinglish payload. feature:onboarding: VM offers/keeps `hi-Latn`,
pre-selects from stored `hi-Latn` / `hi-IN` / `en-US`; `LocaleApplierTest` persists the tag.
app: `AppLinkParserTest` `/hi-Latn/…`. e2e: `OnboardingFlowHiLatnTest`,
`LanguageSwitchHiLatnTest` (the suite now walks en → hi → hi-Latn → en, asserting the target
strings DIFFER from the start's — `hi` and `hi-Latn` share a language, only the script-qualified
resources tell them apart), `HelpScreenHiLatnTest`; `awaitProcessLocale` compares language AND
script. Not tripled: the other classes stay `En`/`Hi` (suite time).

**Consequences.** `LocaleManager` gains constants, `supportedTagOf`, two name-res helpers;
`FormatLocale` is new; `HelpLanguage.HI_LATN` / `ALL`; `LocalizedText.hiLatn` / `all()`,
`HelpStep.hiLatn` / `all()` (additive, defaulted). No schema, repository or string-key change
(the keys came from the shared track). AGENTS.md: "en + hi + hi-Latn", the formatter rule
(resolve through `FormatLocale`), the e2e third variant. No release.

## ADR-111 — Pre-event reminder: N minutes before a booking's START TIME, exact alarm with inexact fallback (2026-11-08)

**Status:** accepted (owner requirement: "remind me 1 hour before the event starts"). Android
only (`feature:booking` + `feature:menu` settings + shared strings/guide); no schema, wire or
repository-contract change — the reminder derives from the synced `bookings.start_time`
(nullable `LocalTime`, confirmed in `core:model Booking.startTime`) and is DEVICE delivery
state in the ADR-094 ledger. Web has no reminders (platform native); the Help task is marked
`platforms: ["android"]` and publishes to Pages like every guide change (ADR-108).

**Context.** The upcoming-event reminder (ADR-094 `Upcoming` key) rings "N DAYS before" at
09:00 — a date-level nudge. A venue owner also wants a minute-level one on the event day:
"Wedding - Meera starts at 5:30 PM" an hour before, regardless of style. That needs an alarm
at an arbitrary wall-clock time, which on Android 12+ is EXACT only with the
`SCHEDULE_EXACT_ALARM` special permission (`USE_EXACT_ALARM` is reserved for alarm-clock /
calendar apps and is NOT appropriate here). The permission is denied by default on Android
14+ for apps targeting 33+, and may be revoked at any time.

**Decision.**

1. **Pure planner.** `PreEventReminderPlanner` (`domain/`): a booking qualifies iff it has
   a `startTime`, is live and non-cancelled, and has not started; the trigger is
   `start − lead`, clamped to `now + 1 s` when the lead window has already begun (a booking
   created 30 min before its start with a 1 h lead rings at once — the user still has until
   the start). **Marker types (Lagan/Tilak) are included** — a marker is an event worth being
   reminded of, consistent with the upcoming reminder. Presets 15 / 30 / 60 / 120 / 180
   minutes plus Custom… (1..1440). The planning HORIZON is 7 days (`horizonDates(today)`),
   walked with the existing `bookingsStartingOn` per date — no new DAO/repository method.
2. **Ledger key `PreEvent(bookingId, startDateTime, leadMinutes)`** (wire
   `preevent|<id>|<yyyy-MM-ddTHH:mm>|<lead>`). Any date/time edit or lead change is a NEW key
   and fires again; an unchanged booking fires at most once. `keepUntil` = the start date.
   Same lifecycle as every ADR-094 key: SCHEDULED → FIRED → ACKED (swipe/tap/view/dismiss) /
   SNOOZED (presets, `ReminderSnoozer`; `refire` re-validates with
   `PreEventReminderPlanner.stillRelevant` — started/cancelled/deleted/re-timed → dropped).
   Tap deep-links to THAT booking's card via the ADR-098 `BookingDeepLink`; the notification
   id is `preEventNotificationId(bookingId)` so it coexists in the shade with the same
   booking's "in N days" reminder.
3. **Engine pass = reconcile + arm** (`ReminderEngine.runPreEventReminders`, per business,
   gated on `booking.view` like upcoming reminders — ADR-095). Reconcile: every SCHEDULED
   `PreEvent` entry whose plan no longer holds (reminder switched off, grant lost, booking
   gone / cancelled / un-timed / re-timed / lead changed / started) has its alarm cancelled
   and the entry dropped — "cancelled or deleted → cancelled". Arm: each planned booking whose
   key is not FIRED/ACKED/SNOOZED is (re-)armed idempotently and recorded SCHEDULED. **One
   `PendingIntent` per booking** (`PreEventReminderAlarmReceiver.requestCode = "preevent:"+id`
   — distinct from the upcoming popup's `id.hashCode()`), so a re-key REPLACES the stale
   alarm instead of ringing next to it. Only the ledger key rides in the intent; style, sound,
   text and permission are resolved AT FIRE TIME (`ReminderEngine.firePreEvent`: key must
   still be the current plan — enabled, same lead, same start, member still has view — else
   swallowed and forgotten), because the alarm may have been armed days earlier. All three
   styles arm the alarm (unlike the upcoming reminder, where NOTIFICATION posts at pass
   time): the receiver posts through `BookingNotifier.postPreEventReminder`, which branches
   on the style exactly like the other kinds (plain / full-screen-intent + insistent sound /
   direct takeover, ADR-072). Body: `booking.reminder.pre_event_starts_at` ("Starts at
   {time}", formatted through `FormatLocale.default()`, ADR-110) — true whether the alarm
   rang on time or late.
4. **Exact when permitted, inexact otherwise — never a crash (§6).** The shared
   `AlarmManager.setExactOrInexact` already degrades to `set()`. New `ExactAlarmGate`
   (function type; `system(context)` reads `canScheduleExactAlarms()` on API 31+) lets the
   engine KNOW it degraded. Settings shows the existing exact-alarm status row for the
   NOTIFICATION style too while this reminder is on, plus a "may be a few minutes late" hint
   under the section (`ReminderPermissionsStatus.preEventInexact`). New
   `ExactAlarmPermissionReceiver` listens for
   `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` and runs a pass, so every
   SCHEDULED entry is re-armed exactly the moment the grant arrives. Reboot / app update:
   the existing `ReminderBootReceiver` pass re-arms (SCHEDULED entries survive in the ledger).
5. **Default ON, ask for the permission only when it is actually needed.** The owner's
   wording implies on-by-default (`booking_pre_event_enabled` = true,
   `booking_pre_event_lead_minutes` = 60 — per device like every reminder pref, shared
   DataStore key contract extended). A permission dialog on install for a feature with no
   data yet would be noise, so: the pass sets `booking_pre_event_exact_prompt_pending` only
   when it armed a pre-event alarm INEXACTLY for a timed booking inside the 7-day horizon
   (`PreEventReminderPlanner.needsExactAlarms`), and clears it once exact alarms are
   permitted. `ExactAlarmPromptHost` on the Booking tab (the screen a user actually visits)
   shows the rationale ONCE per device (`…_exact_prompt_shown`; pure
   `ExactAlarmPromptPolicy`), Allow deep-links to `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`,
   Cancel changes nothing. Settings → Booking reminders shows the SAME dialog when the user
   switches the reminder ON without the grant (`promptExactAlarmOnEnable`), and its status
   row keeps offering the fix forever. The dialog text lives in the booking namespace
   (`booking.reminder.exact_alarm_title/_body`) so both features reference one copy; the
   button reuses `settings.reminders.permission_fix` ("Allow").
6. **Settings changes and saves re-plan at once.** `PreEventPrefsReplanner` collects
   (enabled, lead) and runs a pass on change, so toggling or picking a preset re-arms/cancels
   without waiting for the next sync or 09:00 run. It is FOREGROUND-ONLY: started on every
   process ON_START and stopped on ON_STOP by `BookingReminderStartupInitializer` (the Hilt
   graph exists by then, unlike the ContentProvider-time `create()`). *Why (found on the
   emulator, 2026-11-08):* the first cut started it once per process and never stopped it;
   the instrumented suite builds one Hilt graph per test class, and the stale graph's
   collector reacted to the next class's `settings.clear()` by running a pass on a database
   instance the new class was `clearAllTables()`-ing — `SQLITE_BUSY` crash. Settings only
   change from inside the app, so a foreground-bound collector loses nothing. Likewise the
   booking FORM asks for a re-plan after every save (`BookingChangeReplanner`, bound to
   `EngineBookingChangeReplanner`): online the on-change sync's pull already re-runs the
   engine, but OFFLINE (signed-out owner mode) nothing would arm a pre-event alarm for a
   booking created today until the 09:00 worker — too late for this afternoon's event.
7. **Settings UI** (`ReminderSettingsScreen`, between lead days and style): section "Before
   the event starts", switch "Remind before the start time" with the no-time/marker
   supporting line, and — only while on (hide, don't grey) — "How long before" chips
   (`settings.reminders.pre_event_lead_minutes/_hours` plurals; whole hours read as hours),
   Custom… minutes dialog, the inexact hint. Guide: new android-only task
   `settings/pre_event_reminder` ("Get a reminder 1 hour before an event starts" /
   "Event ke 1 ghante pehle reminder paayein").

**Rejected alternatives.** `USE_EXACT_ALARM` (policy-reserved for alarm/calendar apps; a
booking app asking for it risks Play rejection). A WorkManager job instead of an alarm
(minute precision is not guaranteed; Doze defers it). Carrying style/sound in the alarm intent
like the 09:00 popup does (that alarm is armed the morning it fires; this one may be armed a
week earlier — stale style was observed in design review). A separate "arm in app" prompt on
install (rejected by the "don't nag" rule above). A new `bookingsStartingBetween` DAO method
(seven indexed point queries per business per pass are cheap and keep the frozen contract
untouched).

**Consequences.** `ReminderEngine` gains an `exactAlarms: ExactAlarmGate` constructor
parameter (defaulted; Hilt uses the secondary `@Inject` constructor — tests build the engine
with a stub gate). `ReminderReceiverDependencies` exposes `preEventReplanner()`; `BookingFormViewModel` gains a
`BookingChangeReplanner` constructor parameter (test passes a counting lambda).
`UpcomingReminderPrefs` / `DeviceSettings` gain the two pre-event fields;
`ReminderPermissionsStatus.rows` gains `preEventEnabled`. Manifest: two receivers
(`PreEventReminderAlarmReceiver`, exported `ExactAlarmPermissionReceiver` with the system
action filter). Tests: `PreEventReminderPlannerTest` (trigger math per preset, no-time
skipped, started skipped, in-window → now+1 s, horizon, sort, `stillRelevant` matrix,
`needsExactAlarms`), `ReminderLedgerKeyTest` (round-trip, re-key on each field, no collision
with Upcoming), `ReminderEnginePreEventTest` (Robolectric: exact alarm at start−1 h, lead
change re-keys + cancels stale, no-time / beyond-horizon / viewer-less skipped, marker
included, idempotent re-arm, FIRED/ACKED never re-armed, cancelled/deleted/switched-off
disarm, edit re-keys, inexact + prompt flag without the grant, no flag without a timed
booking, grant-later pass clears flag and re-arms exactly, fire posts once per style and
records FIRED, stale fire swallowed, snooze re-fires once and drops after start),
`ReminderPermissionsStatusTest` + `ReminderSettingsViewModelTest` (menu side). e2e
`PreEventReminderEn/HiTest`: timed booking → pass arms → the REAL alarm rings (exact app-op
granted via `appops`) → notification text "Starts at {time}" in the run's locale → tap opens
the card → key ACKED; an un-timed booking gets no key. Release v0.26.0.

## ADR-112 — No bottom bar with a single visible module (2026-11-30)

**Status:** accepted (owner requirement, kupraki verbatim: "If someone has just one tab
access, then no point in showing just one tab icon in bottom toolbar or in web no point in
showing the left pane. Remove in such cases."). Contract: shared `docs/files-tab-design.md`
D15 / §6 "Navigation", amended 2026-11-30 (shared `b59a379`); web follows in its
`docs/decisions.md` entry of the same date. No schema, permission-shape, repository or
string-key change.

**Decision.** `NavPermissions.showsBottomBar` is true only with at least
`NavPermissions.MIN_BAR_TABS` (2) visible module tabs. Zero tabs (start on the Menu) keep
their behaviour; one tab now also gets no bar. The shell still starts on that module
(`startDestination` unchanged), the title-bar Menu kebab (ADR-087) stays the only nav, and
the Menu home keeps its back arrow (the Menu is pushed over the tab, so `menuHasParent` is
true) — system back also returns. The list is reactive: a sync that drops a member to one
module removes the bar live; regaining a second module restores it.

**No gap.** The bar moved into `app/ui/ShellBottomBar.kt` (`ShellBottomBar`, the Scaffold
`bottomBar` slot), which emits nothing when the bar is hidden. An empty slot makes the
Scaffold's content padding fall back to the system navigation-bar inset alone, exactly the
zero-module state since ADR-087, and the shell's `consumeWindowInsets(padding)` IME fix
(pinned save rows) is unaffected.

**Root Menu, 0 → 1 live.** A member who starts ON the Menu (no module) and then gains exactly
one module live would have no bar to leave by. `NavPermissions.menuBack` gives the root Menu
home a back arrow as soon as any module is visible; it opens that module through the same
`navigateToTab` path a bar tap from the root Menu already takes for 0 → 2+.

**Tests.** `NavPermissionsTest` (each module alone: no bar, starts on it, kebab shown;
2+ keep the bar; `menuBack` pop / none / open-tab), `ShellBottomBarTest` (Robolectric
Compose: one/zero tabs render no bar and 0 dp bottom content padding; two/five tabs render
the bar with padding; live shrink to one removes it; hi and hi-Latn labels), e2e
`NavSingleModuleEn/Hi/HiLatnTest` on the real shell (booking-only member: no bar, kebab →
Menu → back arrow returns; member session dropped → five-tab bar back live; 0 → 1 module
live on the root Menu: the back arrow opens the module). `app/src/androidTest` binds a
`TestSessionHolder` (production session unless a test overrides it) so the suite can act as
a non-owner member.

## ADR-113 — Active business = remembered choice within the usable set; Booking reads the provider (2026-11-30)

**Status:** accepted (kupraki's multi-business feature, step 4 of 5: groundwork, no visible
UI change). Supersedes ADR-017's "first live local business" rule. Additive contract
extensions only; no `core:model`/`core:database` change, no Room schema bump, no migration.

**Context.** One account can own or belong to several businesses (the schema has no
per-user uniqueness), and Room already holds all of them: the pull loops every local
business, sync cursors are keyed `(business_id, table)`, and outbox payloads carry
`business_id`. But `SessionActiveBusinessProvider` picked the first live business BY NAME,
and Booking bypassed it (`BookingFormViewModel`, `BookingCalendarViewModel` read
`businesses().first()` directly). A pending invite also makes its business row visible
(shared migration 004), so the app could show or write a business the user cannot use, and
Booking could write to a different business than the other tabs showed.

**Decision.**
1. **Usable set** (`ActiveBusinessSelector.usableBusinesses`, new interface in
   `core:data/session`, ADDITIVE; `ActiveBusinessProvider` unchanged). It is computed for
   `SessionHolder.accountIdentity` (new member, default `session`): the live session, else
   the account last signed in on this device (`auth_last_signed_in_user_id`, ADR-089) while
   its session loads at start-up or after it was lost, else no account. With an account: a
   live business it owns (`owner_user_id`) or holds an ACTIVE membership in. Pending and
   revoked are excluded. The own row is matched by user id, else by an UNCLAIMED INVITED row
   (`user_id` null) addressed to a non-blank email — the RLS rule (002/004: an active
   member always has `user_id = auth.uid()`). The same `memberFor` now backs
   `DefaultPermissionGuard`, so a row claimed by another user never matches by email in
   either. With no account (device-local owner mode, ADR-017 default kept): every live
   local business except invite-only ones (member rows present, none ACTIVE);
   `BusinessChoice.isOwner` is then true.
2. **Default order**: owned first, then name case-insensitive (`Locale.ROOT`), then id.
3. **Active business**: the remembered id when it is in the usable set, else the first of
   the usable set. A remembered id that is no longer usable (revoked, tombstoned, unknown,
   pending) is ignored, never honored; it is not rewritten, so it applies again if the
   business becomes usable again on this device before sign-out. When the usable set is
   EMPTY but live local businesses exist (every membership pending/revoked, or a business
   created signed out before this sign-in), the pre-ADR-113 pick stays (first live by name,
   the stored id plays no part; it is NOT in the usable set). With a live session the
   permission gates deny it and only Menu shows, as before; null would read as "no
   business yet" and open every tab in owner mode.
4. **Remembered choice**: `active_business_id` in the settings DataStore
   (`ActiveBusinessSelectionStore`, `core:data/settings`), device-local, never synced, and a
   `SessionScopedStore` so `SignOutCleaner` wipes it (ADR-040). `select(businessId)` writes
   it only for a usable business and returns false otherwise. No UI calls it yet; the
   switcher (step 5) will.
5. **Business resolution never waits on the network and never flips at start-up**: the
   identity falls back to the last signed-in account, so the business is resolved under
   that account's rule while supabase is `Initializing` (which can include a token
   refresh) or after a lost session. Unchanged: the permission GATES still read the live
   session (`CurrentUserProvider`), so in those windows they keep their owner-mode default
   (ADR-017/ADR-089). `SupabaseAuthManager.signOut` removes `active_business_id` in the
   same edit as the marker, so an interrupted sign-out cannot leave it steering owner mode.
6. **Booking reads the provider**: both view models take `ActiveBusinessProvider` instead
   of picking `businesses().first()`. A new-booking form binds to the business it was
   opened in and saves there even if the active business changes while it is open. An
   EDIT form binds to the booking's own business only when it is in the usable set; an edit
   whose business is not usable, or a Save before the form has loaded, is refused, so a
   booking is never re-homed. `SessionBookingActorProvider` now honors a member's booking
   grants only for an ACTIVE membership (as RLS `has_perm`); a pending or revoked row gets
   view-only. `BookingCalendarViewModel` shares one
   subscription of the active business (`shareIn`, replay 1, cache dropped when stopped);
   its combines are not atomic across a change of business, and the step-5 switcher resets
   the screen on a switch. No other bypass exists: `ReminderEngine`, `ItemImagePrefetcher`
   and `CalendarPeriodicReconciler` deliberately loop every business; onboarding's
   `existingBusinessId` is only UI state.

**Consequences.** Upgrade: an account that already has several usable businesses lands
on its default (owned first) until the step-5 switcher ships; nothing is stored, so it
can pick again then. Switching is a pointer change: no wipe, no drain, works offline; unsynced
outbox rows of the previous business keep pushing (payloads carry `business_id`, RLS is per
row). DI: `AuthModule` binds `ActiveBusinessSelector` to the same singleton as
`ActiveBusinessProvider` (mirrored in `TestAuthModule`); `DataModule` binds the store and
contributes it `@IntoSet` as a `SessionScopedStore`. Tests: `SessionActiveBusinessProviderTest`
(pending invite never active — red on the old provider; usable set; default order; stored
valid/stale/tombstoned/pending; select; sign-out; device-local; email match),
`ActiveBusinessSelectionStoreTest`, `DefaultSignOutCleanerTest` (wipe with the real store),
`BookingFormViewModelTest` (writes to the active business; switch mid-form; edit stays in
its own business; non-usable or orphan edit refused), `SessionBookingActorProviderTest`,
`AccountIdentityMappingTest`, `DefaultPermissionGuardTest` (claimed row never matches by
email).
Known limits: a revoked business row lingers in Room (hidden, not deleted); a business
created signed out keeps its `local-…` owner id after sign-in, so it stays unusable (as
before this ADR; adoption is separate work); reminders still
plan for every business (ADR-098 §4: a tap on another business's reminder lands on the
calendar until the switcher adds select-then-open).

## ADR-114 — FitButtonRow: side-by-side buttons shrink together, never wrap one (2026-11-30)

**Context.** Owner report: on the full-screen reminder (ADR-111) at a big system font, the
third button (View) became a sliver whose label spanned three lines while Dismiss and
Snooze sat on one. Root cause: a plain `Row` of unweighted buttons measures its children in
order, so the first two took their full width and the last got the leftover. The same class
showed up in other rows (audit in the CR): equal-weight rows wrapped a long label (booking
card Restore / Delete wrapped even at default font in Hinglish), and the 56dp sticky bars
(ledger You gave / You got, notes New note / New checklist, inventory item Add / Remove)
wrapped their `titleMedium` label into a fixed height that clipped it.

**Decision.** `core:designsystem` `FitButtonRow(buttons: List<FitButton>)`: each `FitButton`
carries its label and draws its own button with the modifier, content padding and label
slot the row hands it. The row measures every label (`TextMeasurer`) and picks ONE font
scale for all of them — the largest step (0.02) at which every label fits on one line — so
the labels shrink together. Two layouts: `equalWidth = true` (equal cells, the default — peer
action bars) and `equalWidth = false` (buttons keep their own widths, packed with an
`alignment` — dialog actions, the reports export row, the onboarding logo row). Floor:
`MinTextSize` = 14sp at DEFAULT font — the stock M3 button label. Above default font it
does not grow with the font scale (resolved as the sp that renders as 14dp, through API
34+'s non-linear sp curve), so at the largest font a row can shrink far enough to stay one
row while never drawing a label smaller than a normal button; below default font it is
14sp, so a smaller font can still shrink. Below the floor the buttons stack in a column at
full size (no truncated action label) — e.g. the Hinglish booking-card Restore / Delete
labels ("Hamesha ke liye delete karein") stack even at default font, where they used to
wrap inside half-width buttons. The scale search tries the off-grid floor itself before
stacking. Default in-button horizontal padding 8dp in equal
cells (they centre the label, so this only shows near the edge), 8dp gaps; the packed
reports-export and onboarding-logo rows use 16dp (M3: 24dp), so those buttons are slightly
narrower at default font too. The reminder popup's side padding drops 32dp → 16dp so the
row keeps room. Accessibility trade-off, accepted on the owner's request ("fonts
contracted to fit in one row"): at large font scales a shrunk label can be well under the
user's chosen size; the floor bounds how far.

**Rejected alternatives.** Per-button `AutoShrinkText` (labels end up at different sizes);
weights alone (equal widths, but a long label still wraps); ellipsizing (an alarm action
must stay readable); a floor relative to the scaled size (0.6× of 2.0× still forced the
reminder row to stack on a 360dp phone).

**Consequences.** New public API in `core:designsystem` (`FitButton`, `FitButtonRow`,
`FitButtonRowDefaults`). Callers: `FullScreenReminderActivity.ReminderActionRow`,
`BookingSheets` (Restore / Delete), `PartyLedgerScreen` bar, `NotesHomeScreen` bar,
`ItemDetailScreen` bar, `ReportDetailScreen.ExportButtonsRow`, `NoteEditorDialog.EditActions`,
`CreateBusinessAndLinkGoogleScreens` logo row. The bars use `heightIn(min = 56.dp)` instead of
a fixed height. M3 `AlertDialog` actions already wrap (FlowRow) and are unchanged. Tests:
`FitButtonRowTest` (scale search, budgets, shared size, floor → stack, packed mode),
`ReminderActionRowFitTest` (en / hi / hi-Latn at font scale 1.3 / 1.5 / 2.0 on 328dp and
284dp rows: one row, equal widths, one line, one shared size).

## ADR-115 — Help moves into the Menu; no app-bar `?` (2026-11-30)

**Status:** accepted (owner requirement, kupraki verbatim: "move the help icon to be inside
three dot menu."). Contract: shared `docs/files-tab-design.md` D15 / §6 "Navigation",
amended 2026-11-30; web follows in its `docs/decisions.md` entry of the same date.
Supersedes ADR-108 §6 (the contextual `?` `ExplainableIcon` in the app bar). No schema,
permission-shape, repository or string-key change; `menu.help.for_this_screen` stays in the
catalog, unused on Android (the usage audit only warns).

**Decision.** The kebab (ADR-087) is a direct push of the Menu graph, not a dropdown, so the
Help "inside the three-dot menu" is the Menu home's existing Help row; no new chrome.
1. The app bar is business name, sync cloud, kebab. The `?` icon and its
   `openHelpForCurrentScreen` / `openHelp` plumbing are gone.
2. Tapping the kebab records the screen on display: `NavPermissions.helpOriginForKebab`
   over `CurrentScreenTracker.state.effective` (an open sheet with its own guide page wins,
   as the `?` did; null, blank and `HELP` give null). The shell keeps it in
   `helpOriginState` (`rememberSaveable`: a language switch from Settings recreates the
   activity and restores the back stack, so the origin is restored too) and clears it when
   the Menu graph is no longer on the BACK STACK (`getBackStackEntry(MENU_TAB_ROUTE)` fails,
   checked once per back-stack change; no back stack yet = unknown, so a recreation does not
   wipe the restored origin), not when something is pushed over it (sign-in from the
   identity row keeps it). A Menu
   opened another way after that (App Link `/menu…`, a root Menu for a member with no
   module) has no origin; an App Link that arrives while the kebab's Menu is still open
   keeps it (same Menu visit). Help "Show me" landings inside the Menu do not touch it.
3. `menuGraph(helpOrigin: State<String?>)` (replaces `openHelp`/`onHelpConsumed`):
   `routeFor(MenuScreenTarget.HELP, origin)` → `menu_help?screen=<origin>`, so the Help row
   AND the Help search result open the guide at that section (the existing
   `HelpViewModel.SCREEN_ARG` pre-scroll); null opens it at the top. The origin stays the
   kebab's screen while the user moves between Menu subscreens. Web differs here: a web
   Menu subpage has no back arrow to the Menu home, so its Menu links report the subpage
   itself (shared D15).
4. Unchanged: `onProvideAssistContent` (assistant context), `CurrentScreenTracker`
   reporting, the guide's screen ids and `routes.json`.

**Tests.** Feature, not a defect: no red-first test. `NavPermissionsTest` (origin = screen
or overlay; null/blank/HELP → none), `MenuSearchIndexTest` (Help route carries the origin,
other targets ignore it), e2e `HelpScreenEn/Hi/HiLatnTest`
(`noAppBarHelpIcon_menuHelpOpensAtTheScreenTheKebabWasTappedOn`: no help icon by label or
by the Help row's name; kebab on Notes → Help at the Notes section, from Expenses → the
Expenses section, both far below the first viewport;
`menuOrigin_survivesActivityRecreation`; `menuOpenedByAppLinkAfterTheKebabMenuClosed_opensHelpAtTheTop`:
the origin is forgotten when the Menu closes).

## ADR-116 — Business switcher, first-sign-in picker, create another business (2026-11-30)

**Status:** accepted (kupraki's multi-business feature, step 5 of 5; design: kupraki picked
Option B, "Bottom sheet / dialog, Create pinned"). Builds on ADR-113 (usable set,
`select()`), ADR-107 (sheets), ADR-112/115 (app bar = business name, sync cloud, kebab).
No `core:model`/`core:database`/repository-interface change, no Room schema bump, no new DI
binding (`ActiveBusinessSelector` and `ActiveBusinessSelectionStore` were already bound;
`TestAuthModule`/`TestSyncModule` unchanged). Two additive strings,
`business.booking_edit_refused` and `business.switcher.unavailable` (shared `business.*`
fragment, en/hi/hi-Latn).

**Decision.**
1. **App bar.** The business name is a button (`BusinessSwitcherTitle`: the auto-sized name
   plus a decorative ▾; accessibility name `business.switcher.open`, "{business}, switch
   business"). It is not icon-only, so no `ExplainableIcon`.
2. **Switcher sheet** (`BusinessSwitcherSheet`, on `ScrollableSheetScaffold`): header
   `business.switcher.title`; one `BusinessChoiceRow` per usable business in provider order
   (owned first, then name); two-line rows whose name wraps; the open business tinted, with
   a check, "{role} · Current" and `selected` semantics; **Create new business pinned in the
   footer, always last** — a one-business account sees its business plus Create. The rows
   live in `feature:onboarding` (`ui/BusinessChoiceList.kt`, public) so the picker and the
   sheet share them; `app` already depends on every feature. Tapping the open business only
   closes the sheet.
3. **Switch** (`MainViewModel.switchBusiness`, viewModelScope so a recomposition cannot cut
   it): `select()` (refused unless usable — never a pending, revoked or foreign business),
   wait until it is the active business (if it does not follow within 5 s, a refusal: the
   change below then adopts whatever became active), compute that member's tabs, and publish the
   outcome as `pendingSwitch` STATE, read with the lifecycle (a channel was consumed by a
   stopped activity instance in the e2e run). The shell then pops the WHOLE back stack
   (`popUpTo(0)` inclusive, nothing saved) and `clearBackStack`s EVERY tab, the landing tab
   included: a tab can be on the back stack and still hold a saved stack from an earlier tab
   switch (the tab gate pushes the new first tab fresh), and a later `restoreState` would
   bring the old business's screens back. It lands on the first visible tab (Menu with none)
   and shows `business.switcher.switched`; a refused pick shows `business.switcher.unavailable`.
   A pointer switch only: works offline, and unsynced outbox rows of the old business keep
   pushing (payloads carry `business_id`, RLS per row). `switchInFlight` (rows disabled,
   reminder routing held) lasts until the shell applied the reset and `businessRouting` shows
   the new business. `navigateToTab` pops the Create page unsaved, like the Menu. When the
   active business changes WITHOUT a switch (a sync revoked access, a sign-in over the running
   app picked another one, process death between select and reset), the shell adopts it with
   the same reset and no snackbar; the business it last showed is kept in saved state.
4. **First-sign-in picker** (`OnboardingStep.PICK_BUSINESS`, `PickBusinessScreen`): after a
   sign-in, 2+ usable businesses and no usable remembered id → the same rows full screen,
   none marked, Create last; picking calls `select()` and finishes. Exactly one → it is
   selected and loaded; none → the create/join fork as before. Onboarding does not run on a
   relaunch, and a re-sign-in that kept a usable remembered id skips the picker. Create from
   the picker uses the onboarding form; back returns to the picker. A re-sign-in with a usable
   remembered business writes nothing and changes nothing (ADR-089: back returns to where the
   user was). Over the running app, back on the picker is held (leaving would keep a business
   nobody chose); if it opens another business, the shell adopts it (3).
5. **Create new business** (`CREATE_BUSINESS_ROUTE`, `business/new?createOnly=true`, in
   `onboardingGraph`): the onboarding create form (`onboarding.create.*`) under a top bar
   titled `business.switcher.create`, back closes it, no Google step (it was offered at the
   first onboarding; Settings links later). The owner is the live session, else the account
   this device belongs to (ADR-113 `accountIdentity`), so a business created while the
   session loads or is lost is usable and syncs after sign-in. One tap is one business: a
   submit while saving or after success is ignored, the page stays busy (back held) until the
   switch lands, and the three writes (business, owner member, presets) run `NonCancellable`.
   On success the shell runs the same switch as (3). Every onboarding create (fork, picker)
   also selects the new business. With no account at all (device-local mode) Create stays
   available, as the first business was created: offline-first never blocks.
6. **Reminder for another business** (ADR-098 §4 completed): `BookingDeepLinkResolver`
   returns `Landing.OtherBusiness` when the LINK's business id differs from the active one,
   is usable AND the local booking row belongs to it; the calendar then leaves the link
   pending. The shell (routing only once `businessRouting` has real values, never cold-start
   placeholders) switches (3) with the same check in the ViewModel, so a stale or crafted
   intent naming a business but no booking of it changes nothing. It lands on Booking when
   that member can view it (else drops the link) and re-parks the link for the new calendar
   (the old one may have consumed it mid-switch) unless a newer link is pending, which opens
   the card. Reminder routing is held on the Create new business page, so a reset never drops
   a business being created. A link for a business the account cannot use keeps the plain calendar landing;
   a legacy link without a business id never switches. Reminders still fire for every
   business (ADR-098, kupraki's default).
7. **Booking edit refused** (left open by ADR-113): a Save of an edit whose business is not
   usable shows `business.booking_edit_refused` (`FormBlocker.BusinessUnavailable`); a tap
   before the form loaded, or for a booking that is gone, stays ignored.
8. **Help.** No new screen id: the create page reports `APP_SHELL` (the guide's
   `create_business` task) and the sheet sets it as overlay. `guide.json` already describes
   this UI (`app_shell.switch_business`, `app_shell.create_business`,
   `sign_in.choose_business`), so it is unchanged.

Defaults kept (kupraki): the remembered business is per device and wiped at sign-out;
view-only members see Create new business; order owned first, then by name.

**Tests.** Feature, not a defect: no red-first test. Unit: `OnboardingViewModelTest` (picker
for 2+, none remembered; one loads it; usable remembered skips; stale remembered still
picks; pick selects; non-usable pick refused; create from picker; create-only mode, owner
under a lost session), `BusinessSwitcherSheetTest` (Create last with 1 and 3, one current),
`PickBusinessScreenTest`, `BusinessSwitchingTest` (lands on first tab; reminder switch rules),
`MainViewModelSwitchTest` (new business's tabs; non-usable refused; reminder only for a
booking of that business; routing waits for real values), `BookingDeepLinkResolverTest`/
`BookingCalendarViewModelTest` (other usable business stays pending, opens after the
switch; mismatched booking never switches), `BookingFormViewModelTest` (refusal explained),
create-only double submit. e2e (en/hi/hi-Latn): `BusinessSwitcher*Test` (order, one current,
Create last, lands on the first tab), `CreateBusinessFromSwitcher*Test`,
`PickBusinessScreen*DeviceTest`; en/hi: `ReminderSwitchesBusiness*Test`,
`SwitchDropsOldBusinessScreens*Test` (a saved ledger of the old business never returns; it
failed on the first version of the reset).
Known limits: the hermetic suite pins Supabase unconfigured, so a real sign-in reaching the
picker is not e2e-covered (the step decision is unit-tested; the screen is device-tested).
After a reset onto a tab that is not the graph's start destination, a later tab switch
pushes over it instead of popping (same as after onboarding completion today).

## ADR-117 — Pending invitations in the switcher, the picker and after sign-in (2026-12-01)

**Status:** accepted (kupraki, 2026-12-01: "Add invitations to the switcher — show pending
invitations at sign in as well as in switcher"; web parity with samaroh-web `a4a261b`).
Extends ADR-116 (Option B sheet; design Option C's invitation row is only the visual
reference for the rows) and ADR-037 (self-activation, shared migration 004). Supersedes
"invitations only in onboarding (0 businesses)". No `core:model`/`core:database`/
`core:data` repository-interface change, no Room schema bump, no new production DI binding
(`PendingInvitations` is a constructor-injected class). Additive `core:auth` contract:
`MembershipRefresher.readMemberships()` (read-only server read, `MembershipSnapshot`,
`BusinessSummary`) and `pullBusinessIfMissing(id)` (insert-only). `TestAuthModule` now binds
`MembershipRefresher` to the test-only `TestMembershipRefresher` (production refresher
unless a test scripts a server). No new string key: reuses `business.invites.*` (shared
`ce56243`) and `onboarding.join.*`. Guide: the two invitation steps in
`app_shell.switch_business` and `sign_in.choose_business` now apply to Android too.

**Decision.**
1. **Own invitations only** (`core:auth` `PendingInvitations`). RLS is not a filter: an
   owner reads every pending row of its own business (002 `business_members_select`) and the
   self-activation guard exempts owners, so a row is offered only when it is INVITED, not an
   owner row, live, and either claimed by the caller (`user_id`) or unclaimed and addressed
   to the caller's non-blank email (case-insensitive, not trimmed, as 004), and its business
   is not already usable and not removed.
2. **Network only, nothing replaced.** `load()` always reads the server through
   `readMemberships()`, which writes nothing to Room (`refresh()` replaces local business
   and member rows and would revert unsynced edits, such as an offline invoice counter bump,
   on every switcher open). Its only write is the insert-only repair below. A failed read is
   `Unavailable` and shows no Invitations section (web's failed-read state), never rows
   cached in Room. The sign-in step reuses the rows the sign-in `refresh()` already read.
3. **Accept, then select.** `accept()` re-reads and accepts only an id still among the
   caller's own invitations, activates it (`activateInvite`, which stores that row), requests
   a NEW sync run (`requestSyncOnLocalChange`, REPLACE: the sign-in sync may still be running
   from before the activation, and `requestImmediateSync` keeps it), stores the business row
   only when the device has none (`pullBusinessIfMissing`, never overwriting), and waits 5 s
   for it to be usable (one more pull, and a sync run if it then stores, only while the row
   is missing); it selects nothing. The
   switcher then switches through `MainViewModel.switchBusiness` (ADR-116: `select()` refuses
   a non-usable business); onboarding calls `select()` and finishes only when it returns
   true. A failure marks the row with `onboarding.join.accept_failed` and re-reads (offline
   keeps the row). While an accept runs, the businesses, the other rows and Create are
   disabled, and the shell holds reminder routing (the accept is about to switch business).
   **Repair.** Activated but never usable here (the business row could not be stored): the
   invitation is no longer pending, and the sync engine would not bring the row (it pulls
   businesses by `updated_at`, which an activation does not change). So every `load()`
   stores the missing business of the caller's own ACTIVE, live memberships (insert-only)
   and requests a new sync run for its data: the business appears once that run is done.
4. **Switcher.** After the businesses: header `business.invites.title`, one row per
   invitation (mail icon, business name, `onboarding.join.invited_as`, Accept & join;
   without a business name, "Invited as …" once). Create new business stays pinned last.
   Read each time the sheet opens (a rotation is not an open; an accept survives a close).
5. **After sign-in.** An account with 1+ usable businesses and own pending invitations
   (from the sign-in refresh) gets the `INVITES` step first: `onboarding.join.title`,
   `business.invites.sign_in_subtitle`, cards with Accept & join, then Not now (continues
   as without invitations: picker for 2+ with nothing usable remembered, else the app) and
   Check again. When a re-read leaves no invitation (accepted elsewhere, withdrawn), the
   step continues as Not now. Back does nothing there (signed in). The picker lists the
   invitations after the businesses, Create last. Email and Google sign-in both pass
   through it. 0 usable keeps the existing join step.

**Tests.** Feature, not a defect: no red-first test. Unit:
`SupabaseMembershipRefresherReadTest` (the real class without a server: the read writes
nothing; a local business row is never replaced; no server HTTP mock, which would need a
new test dependency), `PendingInvitationsTest` (own
rows only incl. an owner's view of others', untrimmed email, claimed by another; usable,
removed, blank email; offline/signed-out/unconfigured unavailable; accept activates then
reports with a new sync run; one retry of the business pull; another person's id never
activated; failures; the insert-only repair of own active memberships only, and its sync),
`OnboardingViewModelTest`
(step shown with only own invitation; owner sees none; offline skips; Not now with 1 and 2;
accept selects after activation, from the step and the picker; refused; never usable;
another person's id; Check again offline), `BusinessInvitationsViewModelTest`,
`BusinessSwitcherSheetTest`, `PickBusinessScreenTest`, `InvitationsStepScreenTest`. e2e:
`SwitcherInvitations*Test` (en/hi/hi-Latn: only own row, Create last, accept lands in it),
`SwitcherInvitationsOffline*Test` (en/hi), `InvitationScreens*DeviceTest` (en/hi/hi-Latn).
Known limit (as ADR-116): no hermetic real sign-in, so the step decision is unit-tested and
its screen device-tested.

## ADR-118 — Only the invitee makes a membership active (shared migrations 015, 016) (2026-12-01)

**Status:** accepted (kupraki: owners stop being able to make someone an active member
without that person accepting, "Open a shared migration task"; sign-up: "Require Accept
after sign-up too"). Consumes samaroh-shared `345c190` (`015_member_consent.sql`) and
`96af774` (`016_signup_invite_accept.sql`); submodule at `4f71cc6` (guide wording below).
No code change, no contract change. Web parity: samaroh-web `docs/decisions.md`
2026-12-01 entry.

**Database rule.** An owner inserts only pending invitations for others (`invited`, not
owner, no user id; 004's email link still fills the account); only the invitee's Accept
turns a row `active`. Owners keep names, permissions, revoke and soft delete. Refused for
owners: activating, un-deleting or restoring someone else's row to `active`, linking a row
to another account, moving it to another business, marking a not-yet-accepted row as
owner, and changing `businesses.owner_user_id`. Service role and auth triggers are
unchanged. After 016, sign-up only links a new account to its pending invitations (status
stays `invited`); the person accepts on the join / invitations step like an existing
account. Amends spec §3 (auto-activation at sign-up).

**Android impact: none in code.** Onboarding's invite-only fork already shows the join
screen for an account whose memberships are all invited, and the after-sign-in invitations
step (ADR-117) accepts through the 004 self-activation. Member add (new invited row),
permission edits and revoke stay whole-row outbox upserts (`RoomRepositories.saveMember` →
`SyncEngine` → `PostgrestRemoteStore.upsert`), which pass because they do not make a row
newly active. Android has no Restore access action (web's Restore now re-invites,
`revoked -> invited`). A stale upsert that would un-revoke or re-activate a member (edited
here after another device revoked it) is now refused by the server (42501): the outbox
records the failure, holds only that entity's later ops, and the entry shows on Sync status
with its discard action; other entities keep syncing.

**Guide** (ADR-108): members show as Invited until they tap Accept & join; the Restore
access step is web-only; Join the business you were invited to keeps its Android fork step
and gains web steps (Your invitations after sign-in; Not now). `HelpGuideContractTest` and `HelpCatalogTest` hold unchanged.

## ADR-119 — Tab choice: hide tabs and pick the landing tab, per business, on the device (2026-12-09)

**Status:** accepted (kupraki: "Some users may not want all tabs for their business. In
settings, please add one option for user to toggle which options they want to see, and it
should be configurable per business. No need to save this setting in any database, it can be
saved in device (android or web). User should also be able to set the default landing tab when
they have multiple tabs enabled. And if user has only one tab enabled, then hide the bottom
toolbar."; design: kupraki picked "Option B without the preview"). Contract: samaroh-shared
`7ea3a84`, `docs/files-tab-design.md` D15 amendment and §6 "Tab choice" (rules 1-8, D4-D6);
submodule bumped to it. The web ships the same contract in its own step. No
`core:model`/`core:database`/repository-interface change, no Room schema bump, no Supabase
change, no new dependency. Additive in `core:data`: `navigation/NavTabs.kt`
(`NavModuleIds`, `TabChoice`, `NavTabs`, `TabChoiceRules`) and
`settings/TabPreferencesStore` (+ `DataStoreTabPreferencesStore`, bound in `DataModule` and
`@IntoSet` as a `SessionScopedStore`; `DataModule` is not replaced in the e2e graph, so
`TestAuthModule`/`TestSyncModule` are unchanged). `core:auth` gains `NavTabsSource`, a plain
`@Inject` class (no binding).

**Decision.**
1. **Model and storage.** Per business id the device stores the HIDDEN module ids and an
   optional landing id in the settings DataStore: `nav_tabs.<businessId>.hidden` (string
   set) and `nav_tabs.<businessId>.landing` (string). `shown = permitted − hidden`, all of
   `permitted` when that is empty; landing = the stored one if shown, else the first shown,
   else the Menu. Wiped at sign-out with every other `nav_tabs.` key (ADR-040); a session that
   lapses without a sign-out keeps it (shared D4). A device-local / lost-session owner-mode
   shell applies the active business's choice too; with no business there is none.
2. **One source.** `NavTabsSource.tabs(userId, business)` combines permissions (unchanged
   owner/view rule, now `NavModuleIds.permitted`, which `NavPermissions.visibleTabRoutes`
   delegates to) with the store. `MainViewModel.navTabs` (replaces `visibleTabs`) and the
   Tabs page read it, so the bar, every landing and the page agree.
3. **Shell.** The bar renders `shown` (0/1/2+ rules of ADR-087/112 apply to it: one shown →
   no bar, Menu back arrow). `permitted` keeps every guard and explicit destination: the tab
   gate, booking reminders (also a business switch for a reminder), Record expense, Help Show
   me, App Links and the share chooser. A hidden tab opened that way shows with no bar item.
   Landing (`NavPermissions.landingRoute`) is applied at all five call sites: the cold-start
   start destination, the tab gate, the business switch (`BusinessSwitching.landingRoute`, a
   reminder still lands on Booking when permitted), onboarding completion and the root Menu's
   back arrow.
4. **Start destination follows the landing** (closes most of ADR-116's known limit). The
   cold-start graph starts on the landing tab, and every reset that leaves one tab on the back
   stack (business switch, onboarding completion, root Menu → tab, the re-root in 5) makes it
   the graph's start destination (`NavGraph.setStartDestination`, only when that tab is the
   stack's only entry; kept in saved state and re-applied when a recreation rebuilds the
   graph), so the bar's tab switch pops back to it instead of pushing.
5. **Menu back (shared D6).** The shell records the tab the Menu was pushed over and whether
   it was shown then. The Menu home's arrow (and system back there) opens the landing instead
   of popping only when that tab was shown and is hidden now, or is not shown while at most one
   tab is; otherwise it pops (Show me and reminders keep their place). Whenever the tab at the
   root of the back stack is hidden, the next switch to a shown tab (bar, Menu back, any
   holder; `NavPermissions.reRootsOnSwitch`) pops that root too and makes the target the start
   destination, so back never returns to the hidden tab. The tabs above the root are popped
   one by one, each saved under its own id, any saved state filed under the root's id is
   cleared, and the root is popped unsaved: a non-inclusive pop up to the root also files the
   popped tabs' state under the root's id (navigation's start-destination rule), so showing
   the root again would have restored another tab (found in review, e2e `TabChoiceReRoot*`).
   The bar reads the shown tabs and the selected tab from States inside its Scaffold slot.
   With the values captured by the slot lambda, the bar on device kept the first
   composition's `currentTab` (null), so the open tab showed unselected after a cold start;
   why the slot did not recompose was not established.
6. **UI** (`feature:menu`). Settings → Tabs row after Theme, present only with 2+ permitted
   modules: `settings.tabs.title` + `settings.tabs.summary` ("3 of 4 shown · opens on
   Expenses") or `summary_single`. It opens `menu_settings_tabs` (`TabsScreen`, Menu
   scaffold): `scope_device` line, `show_title` checkboxes for permitted modules only (bar
   labels and icons; last ticked disabled + `min_one`), `locked_hint` when some module is not
   permitted, then the `landing_title` radio list of shown tabs, replaced by `single_note`
   with one shown. No preview block. Menu search lists Tabs only when the row exists. A tick or a pick writes at once through
   `TabChoiceRules` inside the store's transaction (rule 3: a save never adds to a stale set,
   entries for unlisted modules are kept, unknown ids dropped). Accessible names
   `show_a11y`/`landing_a11y`. With fewer than two permitted modules the page closes itself.
7. **Help.** `HelpDeepLinkIds.MENU_SETTINGS_TABS` (`menu/settings/tabs`) lands on Tabs over
   Settings; the page reports the `settings` screen id. Menu search gains a Tabs entry (opened
   over Settings too). The guide task `settings.choose_tabs` ships in the shared commit.

**Tests.** Feature, not a defect: no red-first test. Unit: `TabChoiceRulesTest` (shown =
permitted − hidden, empty → all, gained module default-on, landing fallback, min one, stale
fallback untick sticks, unlisted kept, unknown dropped, hiding the landing clears it),
`TabPreferencesStoreTest` (keys, per business, sign-out wipe keeps device settings),
`TabsViewModelTest` (lists permitted only, per business, last locked, permission change live,
not offered below two), `NavPermissionsTest` (landing route, D6 matrix, module ids),
`BusinessSwitchingTest`/`MainViewModelSwitchTest` (switch applies the new business's choice,
reminder opens hidden Booking, Settings change reaches the shell live), Robolectric
`TabsScreenContentTest` (summary, summary_single, scope line, locked hint, lock, single note,
a11y names). e2e: `TabChoice*Test` (en/hi/hi-Latn: hide Inventory + land on Expenses →
relaunch opens Expenses, back from another tab returns there, the open tab is selected; one
tab → lock, note, no bar), `TabChoiceMenuBack*Test` (en/hi: Menu back and a bar tap away from
a hidden root), `TabChoiceReRoot*Test` (en/hi), `TabChoiceHiddenBookingReminder*Test` (en/hi),
`StableNavGraphStartTest`, `NavTabsSourceTest`. Mutation runs: forcing no re-root fails both
Menu-back tests; a single pop up to the root fails `TabChoiceReRoot`.
Known limits: a re-root drops the hidden root's own saved place (it is hidden). A switch to a
hidden target (a reminder, Show me) is a plain switch, so a hidden root stays below it until
the next switch to a shown tab. The re-root relies on `NavController.clearBackStack` and the
start-destination filing of saved state (navigation 2.8.5); both orders are e2e-covered
(`TabChoiceReRoot*`: removing the clear or the per-tab pops fails it). During cold start, before the session is read, the owner-mode default
(every module) applies, as before this change; a stored landing then picks which tab shows
first until the tab gate moves an unpermitted one (pre-existing window, feature gates still
hide the data).

## ADR-120 — Calendar sync and backups run only for accounts that may manage them (2026-12-09)

**Status:** accepted. Field report (kupraki, 2026-12-09). No frozen-contract change: one
`core:auth` helper, `PermissionGuard` injected into `CalendarSyncEngine` and `BackupEngine`,
a narrower toggle gate.
Web has no Google Calendar sync and never writes `business_settings` — nothing to mirror.

**Context.** A member who owns their own business (Google linked, calendar sync once on)
joined another business as a viewer. That business's owner has calendar sync on, so its
pulled `business_settings` row says `gcal_sync_enabled = true` and names the OWNER's
calendar. `CalendarPeriodicReconciler` schedules a pass for every local business with sync
on, and `CalendarSyncEngine.syncBusiness` checked only that flag. On the member's device
the owner's calendar is invisible to the member's token (404/403 → "gone"), so the engine
created a new calendar named after the business in the MEMBER's Google account, pushed the
business's bookings there, and queued the calendar registration as a whole-row
`business_settings` upsert. RLS allows that write only with `settings.manage_business`
(shared `002_rls.sql`; 015/016 do not touch it), so it failed with 42501 on every sync.
Disabling sync in the member's own business changes a different row. Discard (ADR-080)
re-pulls the owner's row, and the next booking change repeats the whole thing with yet
another calendar.

**Decision.** `MemberPermissions.mayRunCalendarSync()` (`core:auth`) = `settings.gcal_sync`
AND `settings.manage_business`; owners hold both (`PermissionMatrix.fullAccess`).
1. `CalendarSyncEngine.syncBusiness` returns before any Google call unless the account
   passes it for that business. The engine is the single choke point: the reconciler, both
   booking triggers and the worker all end there, so a member's periodic job is a free no-op.
   The reconciler is left unchanged on purpose: it runs at process start before the session
   restores, and a session-dependent gate there would cancel owners' periodic jobs.
2. The Settings toggle and `setGcalSyncEnabled` use the same predicate (was owner or
   `gcal_sync` alone). `gcal_sync` without `manage_business` could only queue a rejected
   write; no live member holds that mix (2026-12-09).
3. Same class, backups: `BackupEngine.backUpNow` fails unless the account owns the
   business. WorkManager jobs survive sign-out, so an owner's scheduled backup could run
   after another account (a member) signs in on the same phone: it exported the business
   into that account's Drive and queued a rejected `last_backup_at` write. The worker's
   bounded retries cover an owner whose session is still restoring.

**Not changed.** RLS (a migration letting `gcal_sync` write the calendar columns is a
separate, owner-approved change); the whole-row upsert (all tables push whole rows; the
columns are synced, none is device-local); Discard (already offered on the error row).

**Tests.** `MemberCalendarSyncTest` (real Room, repositories and `DefaultPermissionGuard`,
faked Calendar API): viewer device makes no calendar and queues nothing, before and after a
Discard re-pull; the owner device still registers its calendar. `SettingsViewModelTest`:
the toggle needs both keys. `MemberBackupTest`: no upload and no write for a business the
account does not own; the owner's backup still records `last_backup_at`.
