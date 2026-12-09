package com.itsluminous.samaroh.core.google.calendar

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.PermissionGuard
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.auth.permissions.PermissionMatrix
import com.itsluminous.samaroh.core.data.repository.BookingRepository
import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.sync.OutboxOperation
import com.itsluminous.samaroh.core.data.sync.OutboxWriter
import com.itsluminous.samaroh.core.database.dao.GoogleAccountLinkDao
import com.itsluminous.samaroh.core.database.entity.GoogleAccountLinkEntity
import com.itsluminous.samaroh.core.google.rest.GoogleApiException
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.BookingPayment
import com.itsluminous.samaroh.core.model.BookingStatus
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessSettings
import com.itsluminous.samaroh.core.model.DateBlock
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.PaymentReminder
import com.itsluminous.samaroh.core.testing.Fixtures
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private const val BIZ = Fixtures.BUSINESS_ID
private const val USER = Fixtures.USER_ID
private const val SCOPE_EVENTS = "https://www.googleapis.com/auth/calendar.events"
private const val SCOPE_APP_CREATED = "https://www.googleapis.com/auth/calendar.app.created"

/**
 * ADR-046 engine behavior: dedicated-calendar find-or-create, primary→dedicated
 * migration (move + fallback + stray cleanup), adopted-event updates (edit must PATCH,
 * never insert), 404-recreate, and the duplicate repair pass. Configuration gating
 * lives in [CalendarSyncWorker], so the engine stays testable without a BuildConfig id.
 */
@RunWith(RobolectricTestRunner::class)
class CalendarSyncEngineTest {
    private val clock = Clock.fixed(Instant.parse("2026-09-06T10:00:00Z"), ZoneOffset.UTC)

    private class FakeCalendarService : CalendarService {
        val calendars = mutableMapOf<String, String>() // id → summary
        val events = mutableMapOf<String, MutableMap<String, GcalEvent>>() // calendarId → (eventId → event)
        var nextEventId = 1
        var nextCalendarId = 1
        var rejectMoves = false
        val moves = mutableListOf<Triple<String, String, String>>()
        val updates = mutableListOf<Pair<String, String>>() // calendarId to eventId
        val inserts = mutableListOf<Pair<String, String>>()
        val deletes = mutableListOf<Pair<String, String>>()

        fun seedEvent(
            calendarId: String,
            eventId: String,
            event: GcalEvent,
        ) {
            events.getOrPut(calendarId) { mutableMapOf() }[eventId] = event
        }

        /** Programmable failure hook — simulates a fault (or cancellation) mid-insert. */
        var onInsert: (() -> Unit)? = null

        override suspend fun insertEvent(
            calendarId: String,
            event: GcalEvent,
        ): String {
            onInsert?.invoke()
            val id = "ev-${nextEventId++}"
            seedEvent(calendarId, id, event)
            inserts += calendarId to id
            return id
        }

        override suspend fun updateEvent(
            calendarId: String,
            eventId: String,
            event: GcalEvent,
        ) {
            val calendar = events.getOrPut(calendarId) { mutableMapOf() }
            if (eventId !in calendar) throw GoogleApiException(404, "not found")
            calendar[eventId] = event
            updates += calendarId to eventId
        }

        override suspend fun deleteEvent(
            calendarId: String,
            eventId: String,
        ) {
            events[calendarId]?.remove(eventId)
            deletes += calendarId to eventId
        }

        var rejectRenames = false
        val renames = mutableListOf<Pair<String, String>>() // calendarId to new summary

        override suspend fun calendarSummary(calendarId: String): String? = calendars[calendarId]

        override suspend fun renameCalendar(
            calendarId: String,
            summary: String,
        ) {
            if (rejectRenames) throw GoogleApiException(403, "rename forbidden")
            if (calendarId !in calendars) throw GoogleApiException(404, "gone")
            calendars[calendarId] = summary
            renames += calendarId to summary
        }

        override suspend fun createCalendar(summary: String): String {
            val id = "cal-${nextCalendarId++}"
            calendars[id] = summary
            return id
        }

        override suspend fun listEvents(
            calendarId: String,
            privateExtendedProperty: String?,
            timeMin: String?,
            timeMax: String?,
        ): List<GcalEventRef> =
            events[calendarId].orEmpty().mapNotNull { (id, event) ->
                val ref =
                    GcalEventRef(
                        id = id,
                        summary = event.summary,
                        description = event.description,
                        privateProperties = event.privateProperties,
                    )
                if (privateExtendedProperty != null) {
                    val (key, value) = privateExtendedProperty.split("=", limit = 2)
                    if (event.privateProperties[key] != value) return@mapNotNull null
                }
                ref
            }

        override suspend fun moveEvent(
            sourceCalendarId: String,
            eventId: String,
            destinationCalendarId: String,
        ) {
            if (rejectMoves) throw GoogleApiException(403, "move forbidden")
            val event = events[sourceCalendarId]?.remove(eventId) ?: throw GoogleApiException(404, "gone")
            seedEvent(destinationCalendarId, eventId, event)
            moves += Triple(sourceCalendarId, eventId, destinationCalendarId)
        }
    }

    private class FakeBookingRepository(
        bookings: List<Booking>,
    ) : BookingRepository {
        val bookingsById = bookings.associateBy { it.id }.toMutableMap()
        val saved = mutableListOf<Booking>()

        override fun bookingsBetween(
            businessId: String,
            from: LocalDate,
            to: LocalDate,
        ): Flow<List<Booking>> = flowOf(bookingsById.values.filter { it.businessId == businessId })

        override suspend fun bookingDateBounds(businessId: String): ClosedRange<LocalDate>? = null

        override suspend fun booking(id: String): Booking? = bookingsById[id]

        override suspend fun saveBooking(booking: Booking) {
            bookingsById[booking.id] = booking
            saved += booking
        }

        override suspend fun deleteBooking(id: String) = error("unused")

        override suspend fun countBookingsOn(
            businessId: String,
            date: LocalDate,
        ): Int = 0

        override fun paymentsForBooking(bookingId: String): Flow<List<BookingPayment>> = flowOf(emptyList())

        override fun paymentsForBookings(bookingIds: List<String>): Flow<List<BookingPayment>> = flowOf(emptyList())

        override suspend fun recordPayment(payment: BookingPayment) = error("unused")

        override suspend fun deletePayment(paymentId: String) = error("unused")

        override suspend fun totalPaidPaise(bookingId: String): Long = 0

        override fun dateBlocksBetween(
            businessId: String,
            from: LocalDate,
            to: LocalDate,
        ): Flow<List<DateBlock>> = flowOf(emptyList())

        override suspend fun saveDateBlock(block: DateBlock) = error("unused")

        override suspend fun deleteDateBlock(id: String) = error("unused")

        override fun duePendingReminders(
            businessId: String,
            onOrBefore: LocalDate,
        ): Flow<List<PaymentReminder>> = flowOf(emptyList())

        override suspend fun duePendingRemindersOnce(
            businessId: String,
            onOrBefore: LocalDate,
        ): List<PaymentReminder> = emptyList()

        override suspend fun remindersForBooking(bookingId: String): List<PaymentReminder> = emptyList()

        override suspend fun reminder(id: String): PaymentReminder? = null

        override suspend fun saveReminder(reminder: PaymentReminder) = error("unused")

        override suspend fun bookingsEndedBefore(
            businessId: String,
            date: LocalDate,
        ): List<Booking> = emptyList()

        override suspend fun bookingsStartingOn(
            businessId: String,
            date: LocalDate,
        ): List<Booking> = emptyList()

        override suspend fun invoiceNumberExists(
            businessId: String,
            invoiceNumber: String,
            excludingBookingId: String?,
        ): Boolean = false
    }

    private class FakeBusinessRepository(
        gcalEnabled: Boolean = true,
        businesses: List<Business> = emptyList(),
        settings: List<BusinessSettings> =
            listOf(BusinessSettings(businessId = BIZ, gcalSyncEnabled = gcalEnabled, updatedAt = Instant.EPOCH)),
    ) : BusinessRepository {
        val businessesById = businesses.associateBy { it.id }.toMutableMap()
        val settingsById = settings.associateBy { it.businessId }.toMutableMap()
        val savedSettings = mutableListOf<BusinessSettings>()

        override fun businesses(): Flow<List<Business>> = flowOf(businessesById.values.toList())

        override suspend fun business(id: String): Business? = businessesById[id]

        override suspend fun saveBusiness(business: Business) = error("unused")

        override fun settings(businessId: String): Flow<BusinessSettings?> = flowOf(settingsById[businessId])

        override suspend fun saveSettings(settings: BusinessSettings) {
            settingsById[settings.businessId] = settings
            savedSettings += settings
        }
    }

    private class FakeLinkDao(
        initial: GoogleAccountLinkEntity?,
    ) : GoogleAccountLinkDao {
        val link = MutableStateFlow(initial)

        override suspend fun upsert(link: GoogleAccountLinkEntity) {
            this.link.value = link
        }

        override fun linkForUser(userId: String): Flow<GoogleAccountLinkEntity?> = link

        override suspend fun byId(userId: String): GoogleAccountLinkEntity? = link.value?.takeIf { it.userId == userId }

        override suspend fun hasAnyLink(): Boolean = link.value != null

        override suspend fun unlink(userId: String) {
            link.value = null
        }
    }

    private class FakeSessionHolder : SessionHolder {
        override val session: Flow<Session?> = flowOf(Session(userId = USER, email = "owner@example.com"))

        override suspend fun signOut() = Unit
    }

    /** The device's account owns every business here (ADR-120 gate passes). */
    private class OwnerPermissionGuard : PermissionGuard {
        override fun permissions(businessId: String): Flow<MemberPermissions> = flowOf(PermissionMatrix.fullAccess())

        override fun isOwner(businessId: String): Flow<Boolean> = flowOf(true)
    }

    private class RecordingOutboxWriter : OutboxWriter {
        val enqueued = mutableListOf<Pair<String, String>>() // entityType to entityId

        override suspend fun enqueue(
            entityType: String,
            entityId: String,
            operation: OutboxOperation,
            payloadJson: String,
        ) {
            enqueued += entityType to entityId
        }
    }

    private val storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val stateFile = File.createTempFile("gcal_engine_test", ".preferences_pb")
    private val stateStore =
        GcalSyncStateStore(PreferenceDataStoreFactory.create(scope = storeScope) { stateFile })

    @After
    fun tearDown() {
        storeScope.cancel()
        stateFile.delete()
    }

    private fun link(
        scopes: List<String>,
        calendarId: String?,
    ) = GoogleAccountLinkEntity(
        userId = USER,
        email = "owner@example.com",
        scopes = scopes,
        calendarId = calendarId,
        updatedAt = Instant.EPOCH,
    )

    private fun engine(
        service: FakeCalendarService,
        bookings: FakeBookingRepository,
        linkDao: FakeLinkDao,
        outbox: RecordingOutboxWriter = RecordingOutboxWriter(),
        business: FakeBusinessRepository = FakeBusinessRepository(),
    ) = CalendarSyncEngine(
        context = ApplicationProvider.getApplicationContext(),
        bookingRepository = bookings,
        businessRepository = business,
        sessionHolder = FakeSessionHolder(),
        permissionGuard = OwnerPermissionGuard(),
        linkDao = linkDao,
        calendarService = service,
        stateStore = stateStore,
        outboxWriter = outbox,
        clock = clock,
    )

    // --- find-or-create ---

    @Test
    fun `first pass with app-created scope creates the dedicated calendar and stores its id`() =
        runTest {
            val service = FakeCalendarService()
            val bookings = FakeBookingRepository(listOf(Fixtures.booking(id = "b-1")))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = null))
            val outbox = RecordingOutboxWriter()

            engine(service, bookings, linkDao, outbox).syncBusiness(BIZ).getOrThrow()

            assertThat(service.calendars).hasSize(1)
            val calendarId = service.calendars.keys.single()
            assertThat(linkDao.link.value?.calendarId).isEqualTo(calendarId)
            // The id change syncs to other devices via the google_accounts outbox row.
            assertThat(outbox.enqueued).contains("google_accounts" to USER)
            // The booking's event landed on the dedicated calendar, not primary.
            assertThat(service.events[calendarId].orEmpty()).hasSize(1)
            assertThat(service.events["primary"].orEmpty()).isEmpty()
        }

    @Test
    fun `cached dedicated calendar is reused when it still exists`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-cached"] = "Samaroh"
            val bookings = FakeBookingRepository(listOf(Fixtures.booking(id = "b-1")))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-cached"))

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            assertThat(service.calendars.keys).containsExactly("cal-cached")
            assertThat(service.events["cal-cached"].orEmpty()).hasSize(1)
        }

    @Test
    fun `deleted dedicated calendar is recreated and events repushed`() =
        runTest {
            val service = FakeCalendarService() // cal-gone does NOT exist remotely
            val booking = Fixtures.booking(id = "b-1")
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-gone"))
            // A pending change makes the pass do work (a fully-idle pass stays offline by
            // design); target verification then notices the calendar is gone.
            stateStore.write(BIZ, mapOf("b-1" to SyncedEventState(eventId = "ev-old", fingerprint = "stale")))

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            val newCalendar = service.calendars.keys.single()
            assertThat(newCalendar).isNotEqualTo("cal-gone")
            assertThat(service.events[newCalendar].orEmpty()).hasSize(1)
            assertThat(stateStore.read(BIZ).keys).containsExactly("b-1")
        }

    @Test
    fun `without the app-created scope events keep landing on primary`() =
        runTest {
            val service = FakeCalendarService()
            val bookings = FakeBookingRepository(listOf(Fixtures.booking(id = "b-1")))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS), calendarId = null))

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            assertThat(service.calendars).isEmpty()
            assertThat(service.events["primary"].orEmpty()).hasSize(1)
            assertThat(linkDao.link.value?.calendarId).isEqualTo("primary")
        }

    // --- migration ---

    @Test
    fun `first pass after scope grant migrates recorded primary events and deletes strays`() =
        runTest {
            val service = FakeCalendarService()
            val booking = Fixtures.booking(id = "b-1")
            val fingerprint = GcalEventMapper.fingerprint(booking, 0)
            val managedDescription = "Total … \nManaged by Samaroh"
            service.seedEvent("primary", "ev-real", GcalEvent(summary = "real", description = managedDescription))
            // A stray duplicate created by the old bug — same managed marker, not recorded.
            service.seedEvent("primary", "ev-stray", GcalEvent(summary = "dup", description = managedDescription))
            // An unrelated personal event that must NEVER be touched.
            service.seedEvent("primary", "ev-personal", GcalEvent(summary = "dentist", description = "checkup"))
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "primary"))
            stateStore.write(BIZ, mapOf("b-1" to SyncedEventState(eventId = "ev-real", fingerprint = fingerprint)))

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            val newCalendar = service.calendars.keys.single()
            // Recorded event moved (same id), stray deleted, personal event untouched.
            assertThat(service.moves).containsExactly(Triple("primary", "ev-real", newCalendar))
            assertThat(service.events[newCalendar].orEmpty().keys).containsExactly("ev-real")
            assertThat(service.events["primary"].orEmpty().keys).containsExactly("ev-personal")
        }

    @Test
    fun `migration falls back to delete+recreate when move is rejected`() =
        runTest {
            val service = FakeCalendarService()
            service.rejectMoves = true
            val booking = Fixtures.booking(id = "b-1")
            val fingerprint = GcalEventMapper.fingerprint(booking, 0)
            service.seedEvent("primary", "ev-real", GcalEvent(summary = "real", description = "Managed by Samaroh"))
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "primary"))
            stateStore.write(BIZ, mapOf("b-1" to SyncedEventState(eventId = "ev-real", fingerprint = fingerprint)))

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            val newCalendar = service.calendars.keys.single()
            assertThat(service.moves).isEmpty()
            assertThat(service.events[newCalendar].orEmpty()).hasSize(1)
            assertThat(service.events["primary"].orEmpty()).isEmpty()
            val newEventId = service.events[newCalendar]!!.keys.single()
            assertThat(stateStore.read(BIZ)["b-1"]?.eventId).isEqualTo(newEventId)
            // The synced booking row records the replacement id.
            assertThat(bookings.bookingsById["b-1"]?.gcalEventId).isEqualTo(newEventId)
        }

    // --- edits must PATCH, never insert ---

    @Test
    fun `edited booking updates the existing event - event count unchanged`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-1"] = "Samaroh"
            val original = Fixtures.booking(id = "b-1")
            val edited = original.copy(customerName = "renamed")
            service.seedEvent("cal-1", "ev-1", GcalEvent(summary = "old", description = ""))
            val bookings = FakeBookingRepository(listOf(edited))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-1"))
            stateStore.write(
                BIZ,
                mapOf("b-1" to SyncedEventState(eventId = "ev-1", fingerprint = GcalEventMapper.fingerprint(original, 0))),
            )

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            assertThat(service.updates).containsExactly("cal-1" to "ev-1")
            assertThat(service.inserts).isEmpty()
            assertThat(service.events["cal-1"].orEmpty()).hasSize(1)
        }

    @Test
    fun `state miss with a recorded gcalEventId is adopted as an update, not a create`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-1"] = "Samaroh"
            service.seedEvent("cal-1", "ev-adopted", GcalEvent(summary = "old", description = ""))
            val booking = Fixtures.booking(id = "b-1").copy(gcalEventId = "ev-adopted")
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-1"))
            // Device-local state is EMPTY (reinstall / sign-out wipe / second device).

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            assertThat(service.updates).containsExactly("cal-1" to "ev-adopted")
            assertThat(service.events["cal-1"].orEmpty()).hasSize(1)
            assertThat(stateStore.read(BIZ)["b-1"]?.eventId).isEqualTo("ev-adopted")
        }

    @Test
    fun `update of a vanished event recreates it instead of failing`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-1"] = "Samaroh"
            // NO event seeded — update will 404.
            val original = Fixtures.booking(id = "b-1")
            val edited = original.copy(customerName = "renamed")
            val bookings = FakeBookingRepository(listOf(edited))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-1"))
            stateStore.write(
                BIZ,
                mapOf("b-1" to SyncedEventState(eventId = "ev-gone", fingerprint = GcalEventMapper.fingerprint(original, 0))),
            )

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            assertThat(service.events["cal-1"].orEmpty()).hasSize(1)
            val newId = service.events["cal-1"]!!.keys.single()
            assertThat(stateStore.read(BIZ)["b-1"]?.eventId).isEqualTo(newId)
        }

    // --- dedupe repair pass ---

    @Test
    fun `dedupe deletes a second managed event claiming the same booking`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-1"] = "Samaroh"
            val props =
                mapOf(
                    GcalEventMapper.PROP_BOOKING_ID to "b-1",
                    GcalEventMapper.PROP_MANAGED to GcalEventMapper.PROP_MANAGED_VALUE,
                )
            service.seedEvent("cal-1", "ev-stray", GcalEvent(summary = "dup", description = "", privateProperties = props))
            val booking = Fixtures.booking(id = "b-1") // new booking → create path → dedupe runs
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-1"))

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            val state = stateStore.read(BIZ)
            val recorded = state["b-1"]?.eventId
            assertThat(recorded).isNotNull()
            assertThat(service.events["cal-1"].orEmpty().keys).containsExactly(recorded)
            assertThat(service.deletes).contains("cal-1" to "ev-stray")
        }

    @Test
    fun `cancelled booking with only a synced gcalEventId still deletes its event`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-1"] = "Samaroh"
            service.seedEvent("cal-1", "ev-1", GcalEvent(summary = "old", description = ""))
            val booking = Fixtures.booking(id = "b-1", status = BookingStatus.CANCELLED).copy(gcalEventId = "ev-1")
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-1"))

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            assertThat(service.events["cal-1"].orEmpty()).isEmpty()
            assertThat(bookings.bookingsById["b-1"]?.gcalEventId).isNull()
        }

    // --- ADR-047: description-format migration + trigger-loop convergence ---

    @Test
    fun `fingerprint format bump re-pushes every recorded event exactly once as an update`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-1"] = "Samaroh"
            service.seedEvent("cal-1", "ev-1", GcalEvent(summary = "old", description = "single-line"))
            service.seedEvent("cal-1", "ev-2", GcalEvent(summary = "old", description = "single-line"))
            val b1 = Fixtures.booking(id = "b-1")
            val b2 = Fixtures.booking(id = "b-2")
            val bookings = FakeBookingRepository(listOf(b1, b2))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-1"))
            // Recorded state carries PRE-v2 fingerprints (as an older build left them).
            stateStore.write(
                BIZ,
                mapOf(
                    "b-1" to SyncedEventState(eventId = "ev-1", fingerprint = "legacy-1"),
                    "b-2" to SyncedEventState(eventId = "ev-2", fingerprint = "legacy-2"),
                ),
            )

            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()

            // Exactly one UPDATE per recorded event, no inserts → no duplicates.
            assertThat(service.updates).containsExactly("cal-1" to "ev-1", "cal-1" to "ev-2")
            assertThat(service.inserts).isEmpty()
            assertThat(service.events["cal-1"].orEmpty()).hasSize(2)
            // The re-pushed events carry the rich multi-line description.
            assertThat(service.events["cal-1"]!!["ev-1"]!!.description).contains("\n")

            // Second pass: fingerprints now current → true no-op (no HTTP at all).
            service.updates.clear()
            engine(service, bookings, linkDao).syncBusiness(BIZ).getOrThrow()
            assertThat(service.updates).isEmpty()
            assertThat(service.inserts).isEmpty()
        }

    @Test
    fun `gcal_event_id write cycle converges - bounded passes, final pass makes no calls`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-1"] = "Samaroh"
            // A remote pull just applied a brand-new booking (another member created it):
            // RemoteBookingCalendarTrigger requests the first pass.
            val booking = Fixtures.booking(id = "b-1")
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-1"))
            val eng = engine(service, bookings, linkDao)

            // Model BOTH re-trigger paths conservatively: ANY booking write by the engine
            // (recordEventId) re-fires a pass — locally via the outbox listener and again
            // via the pulled server echo. The loop must still terminate.
            var passes = 0
            var rerunRequested = true
            var callsInLastPass = -1
            while (rerunRequested) {
                assertThat(passes).isLessThan(MAX_CONVERGENCE_PASSES) // no infinite loop
                val savesBefore = bookings.saved.size
                val callsBefore = service.inserts.size + service.updates.size + service.deletes.size
                eng.syncBusiness(BIZ).getOrThrow()
                passes++
                callsInLastPass = service.inserts.size + service.updates.size + service.deletes.size - callsBefore
                // recordEventId wrote the booking → both triggers fire again (debounce
                // collapses them into ONE follow-up pass, modeled as one iteration).
                rerunRequested = bookings.saved.size > savesBefore
            }

            // Pass 1 creates the event + records its id; pass 2 (the echo) plans empty.
            assertThat(passes).isEqualTo(2)
            assertThat(callsInLastPass).isEqualTo(0)
            assertThat(service.events["cal-1"].orEmpty()).hasSize(1)
        }

    // --- ADR-048: per-business calendar named after the business ---

    @Test
    fun `calendar is created with the business name and registered on business_settings`() =
        runTest {
            val service = FakeCalendarService()
            val bookings = FakeBookingRepository(listOf(Fixtures.booking(id = "b-1")))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = null))
            val business =
                FakeBusinessRepository(businesses = listOf(Fixtures.business(name = "Four Season Marriage Hall")))

            engine(service, bookings, linkDao, business = business).syncBusiness(BIZ).getOrThrow()

            val calendarId = service.calendars.keys.single()
            assertThat(service.calendars[calendarId]).isEqualTo("Four Season Marriage Hall")
            // Registered on the SYNCED per-business settings row (ADR-048)…
            assertThat(business.settingsById[BIZ]?.gcalCalendarId).isEqualTo(calendarId)
            // …and mirrored into the legacy google_accounts slot for pre-alter servers.
            assertThat(linkDao.link.value?.calendarId).isEqualTo(calendarId)
        }

    @Test
    fun `legacy calendar is adopted and renamed to the business name - events stay put`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-legacy"] = "Samaroh"
            service.seedEvent("cal-legacy", "ev-1", GcalEvent(summary = "old", description = ""))
            val booking = Fixtures.booking(id = "b-1").copy(gcalEventId = "ev-1")
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-legacy"))
            val business =
                FakeBusinessRepository(businesses = listOf(Fixtures.business(name = "Four Season Marriage Hall")))
            stateStore.write(BIZ, mapOf("b-1" to SyncedEventState(eventId = "ev-1", fingerprint = "stale")))

            engine(service, bookings, linkDao, business = business).syncBusiness(BIZ).getOrThrow()

            // Adopted, not re-created: still exactly one calendar, renamed in place.
            assertThat(service.calendars.keys).containsExactly("cal-legacy")
            assertThat(service.renames).containsExactly("cal-legacy" to "Four Season Marriage Hall")
            assertThat(business.settingsById[BIZ]?.gcalCalendarId).isEqualTo("cal-legacy")
            assertThat(service.moves).isEmpty()
            assertThat(service.events["cal-legacy"].orEmpty().keys).containsExactly("ev-1")
        }

    @Test
    fun `business rename re-titles the calendar on an otherwise empty pass and converges`() =
        runTest {
            val service = FakeCalendarService()
            val bookings = FakeBookingRepository(listOf(Fixtures.booking(id = "b-1")))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = null))
            val business = FakeBusinessRepository(businesses = listOf(Fixtures.business(name = "Old Name")))
            val eng = engine(service, bookings, linkDao, business = business)
            eng.syncBusiness(BIZ).getOrThrow()
            val calendarId = service.calendars.keys.single()
            assertThat(service.calendars[calendarId]).isEqualTo("Old Name")

            // The owner renames the business → the businesses-table trigger fires a pass.
            business.businessesById[BIZ] = Fixtures.business(name = "Four Season Marriage Hall")
            val callsBefore = service.inserts.size + service.updates.size + service.deletes.size
            eng.syncBusiness(BIZ).getOrThrow()

            assertThat(service.calendars[calendarId]).isEqualTo("Four Season Marriage Hall")
            assertThat(service.renames).containsExactly(calendarId to "Four Season Marriage Hall")
            // No event traffic on the rename pass…
            assertThat(service.inserts.size + service.updates.size + service.deletes.size).isEqualTo(callsBefore)

            // …and the echo pass is completely free (name cache converged).
            eng.syncBusiness(BIZ).getOrThrow()
            assertThat(service.renames).hasSize(1)
        }

    @Test
    fun `rejected rename falls back to create-new and migrates the events`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-legacy"] = "Samaroh"
            service.rejectRenames = true
            service.seedEvent("cal-legacy", "ev-1", GcalEvent(summary = "old", description = ""))
            val booking = Fixtures.booking(id = "b-1").copy(gcalEventId = "ev-1")
            val bookings = FakeBookingRepository(listOf(booking))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-legacy"))
            val business =
                FakeBusinessRepository(businesses = listOf(Fixtures.business(name = "Four Season Marriage Hall")))
            stateStore.write(BIZ, mapOf("b-1" to SyncedEventState(eventId = "ev-1", fingerprint = "stale")))

            engine(service, bookings, linkDao, business = business).syncBusiness(BIZ).getOrThrow()

            val created = service.calendars.keys.single { it != "cal-legacy" }
            assertThat(service.calendars[created]).isEqualTo("Four Season Marriage Hall")
            assertThat(business.settingsById[BIZ]?.gcalCalendarId).isEqualTo(created)
            // The recorded event moved over (id preserved) — never duplicated.
            assertThat(service.events[created].orEmpty().keys).containsExactly("ev-1")
            assertThat(service.events["cal-legacy"].orEmpty()).isEmpty()
        }

    @Test
    fun `second business does not steal a claimed legacy calendar - it gets its own`() =
        runTest {
            val service = FakeCalendarService()
            service.calendars["cal-legacy"] = "Hall A"
            service.seedEvent("cal-legacy", "ev-a", GcalEvent(summary = "a", description = ""))
            service.seedEvent("cal-legacy", "ev-b", GcalEvent(summary = "b", description = ""))
            val bookingB = Fixtures.booking(id = "b-B").copy(businessId = "biz-B", gcalEventId = "ev-b")
            val bookings = FakeBookingRepository(listOf(bookingB))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS, SCOPE_APP_CREATED), calendarId = "cal-legacy"))
            val business =
                FakeBusinessRepository(
                    businesses =
                        listOf(
                            Fixtures.business(id = BIZ, name = "Hall A"),
                            Fixtures.business(id = "biz-B", name = "Hall B"),
                        ),
                    settings =
                        listOf(
                            // Business A already adopted the legacy calendar.
                            BusinessSettings(
                                businessId = BIZ,
                                gcalSyncEnabled = true,
                                gcalCalendarId = "cal-legacy",
                                updatedAt = Instant.EPOCH,
                            ),
                            BusinessSettings(businessId = "biz-B", gcalSyncEnabled = true, updatedAt = Instant.EPOCH),
                        ),
                )
            stateStore.write("biz-B", mapOf("b-B" to SyncedEventState(eventId = "ev-b", fingerprint = "stale")))

            engine(service, bookings, linkDao, business = business).syncBusiness("biz-B").getOrThrow()

            val created = service.calendars.keys.single { it != "cal-legacy" }
            assertThat(service.calendars[created]).isEqualTo("Hall B")
            assertThat(business.settingsById["biz-B"]?.gcalCalendarId).isEqualTo(created)
            assertThat(business.settingsById[BIZ]?.gcalCalendarId).isEqualTo("cal-legacy")
            // B's event moved to B's calendar; A's event untouched (no stray cleanup on a
            // shared legacy source).
            assertThat(service.events[created].orEmpty().keys).containsExactly("ev-b")
            assertThat(service.events["cal-legacy"].orEmpty().keys).containsExactly("ev-a")
        }

    @Test
    fun `worker cancellation propagates - never captured into the Result`() =
        runTest {
            // ADR-051: runCatching used to swallow the cancelled coroutine's
            // CancellationException into Result.failure, which the worker WARN-logged
            // and retried as a failed pass. It must propagate per structured concurrency.
            val service = FakeCalendarService()
            service.onInsert = { throw CancellationException("worker replaced mid-pass") }
            val bookings = FakeBookingRepository(listOf(Fixtures.booking(id = "b-1")))
            val linkDao = FakeLinkDao(link(scopes = listOf(SCOPE_EVENTS), calendarId = null))

            val thrown = runCatching { engine(service, bookings, linkDao).syncBusiness(BIZ) }.exceptionOrNull()

            assertThat(thrown).isInstanceOf(CancellationException::class.java)
        }

    private companion object {
        /** Convergence bound: pass 1 mutates, pass 2 must no-op; anything above 4 is a loop. */
        const val MAX_CONVERGENCE_PASSES = 4
    }
}
