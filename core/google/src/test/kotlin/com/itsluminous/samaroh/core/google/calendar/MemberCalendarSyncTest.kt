package com.itsluminous.samaroh.core.google.calendar

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertWithMessage
import com.itsluminous.samaroh.core.auth.DefaultPermissionGuard
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.data.repository.RoomBookingRepository
import com.itsluminous.samaroh.core.data.repository.RoomBusinessRepository
import com.itsluminous.samaroh.core.data.repository.RoomMemberRepository
import com.itsluminous.samaroh.core.data.sync.OutboxOperation
import com.itsluminous.samaroh.core.data.sync.OutboxWriter
import com.itsluminous.samaroh.core.database.SamarohDatabase
import com.itsluminous.samaroh.core.database.dao.GoogleAccountLinkDao
import com.itsluminous.samaroh.core.database.entity.BusinessEntity
import com.itsluminous.samaroh.core.database.entity.BusinessMemberEntity
import com.itsluminous.samaroh.core.database.entity.BusinessSettingsEntity
import com.itsluminous.samaroh.core.database.entity.GoogleAccountLinkEntity
import com.itsluminous.samaroh.core.google.rest.GoogleApiException
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.core.testing.inMemoryDatabase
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

private const val OWN_BIZ = "bb90bab7-80c5-4102-b559-479526239cd6"
private const val JOINED_BIZ = "c1006dd8-db2d-40be-bd71-25ecb02e1443"
private const val MEMBER = "bf12a500-e75d-42f8-80eb-71800cd0a5b6"
private const val JOINED_OWNER = "115c57ba-7433-46a3-81f5-1b12bd1da2db"
private const val APP_CREATED = "https://www.googleapis.com/auth/calendar.app.created"
private const val EVENTS = "https://www.googleapis.com/auth/calendar.events"

/**
 * Calendar sync on a device whose account is only a MEMBER of the business (field report
 * 2026-12-09): the account owns its own business (Google linked, calendar sync once on) and
 * joined another business as a viewer whose OWNER has calendar sync on. Real Room,
 * repositories and permission guard; only Google Calendar is faked. The viewer's device
 * must not push the other business's bookings to the viewer's own Google account, and must
 * not queue a `business_settings` write the server rejects (RLS needs
 * `settings.manage_business`).
 */
@RunWith(RobolectricTestRunner::class)
class MemberCalendarSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db: SamarohDatabase = inMemoryDatabase(context)
    private val clock = Clock.fixed(Instant.parse("2026-12-07T23:29:00Z"), ZoneOffset.UTC)
    private val storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val stateFile = File.createTempFile("gcal_member_test", ".preferences_pb")
    private val stateStore = GcalSyncStateStore(PreferenceDataStoreFactory.create(scope = storeScope) { stateFile })

    @After
    fun tearDown() {
        storeScope.cancel()
        stateFile.delete()
        db.close()
    }

    /** Google Calendar as the MEMBER's token sees it: the owner's calendar is not visible. */
    private class MemberCalendarService : CalendarService {
        val calendars = mutableMapOf<String, String>()
        val inserts = mutableListOf<String>()
        var nextId = 1

        override suspend fun calendarSummary(calendarId: String): String? = calendars[calendarId]

        override suspend fun createCalendar(summary: String): String = "member-cal-${nextId++}".also { calendars[it] = summary }

        override suspend fun renameCalendar(
            calendarId: String,
            summary: String,
        ) {
            calendars[calendarId] = summary
        }

        override suspend fun insertEvent(
            calendarId: String,
            event: GcalEvent,
        ): String = "ev-${inserts.size + 1}".also { inserts += calendarId }

        override suspend fun updateEvent(
            calendarId: String,
            eventId: String,
            event: GcalEvent,
        ) = throw GoogleApiException(404, "gone")

        override suspend fun deleteEvent(
            calendarId: String,
            eventId: String,
        ) = Unit

        override suspend fun listEvents(
            calendarId: String,
            privateExtendedProperty: String?,
            timeMin: String?,
            timeMax: String?,
        ): List<GcalEventRef> = emptyList()

        override suspend fun moveEvent(
            sourceCalendarId: String,
            eventId: String,
            destinationCalendarId: String,
        ) = Unit
    }

    private class CapturingOutbox : OutboxWriter {
        val entries = mutableListOf<Triple<String, String, String>>() // table, id, payload

        override suspend fun enqueue(
            entityType: String,
            entityId: String,
            operation: OutboxOperation,
            payloadJson: String,
        ) {
            entries += Triple(entityType, entityId, payloadJson)
        }
    }

    private class MemberSession : SessionHolder {
        override val session: Flow<Session?> = flowOf(Session(userId = MEMBER, email = "member@example.com"))

        override suspend fun signOut() = Unit
    }

    private class OneLink(
        initial: GoogleAccountLinkEntity,
    ) : GoogleAccountLinkDao {
        val link = MutableStateFlow<GoogleAccountLinkEntity?>(initial)

        override suspend fun upsert(link: GoogleAccountLinkEntity) {
            this.link.value = link
        }

        override fun linkForUser(userId: String): Flow<GoogleAccountLinkEntity?> = link

        override suspend fun byId(userId: String): GoogleAccountLinkEntity? = link.value

        override suspend fun hasAnyLink(): Boolean = link.value != null

        override suspend fun unlink(userId: String) {
            link.value = null
        }
    }

    private val outbox = CapturingOutbox()
    private val businessRepository = RoomBusinessRepository(db.businessDao(), db.businessSettingsDao(), outbox)
    private val memberRepository = RoomMemberRepository(db.businessMemberDao(), outbox)
    private val bookingRepository =
        RoomBookingRepository(db.bookingDao(), db.bookingPaymentDao(), db.dateBlockDao(), db.paymentReminderDao(), outbox, clock)
    private val permissionGuard = DefaultPermissionGuard(MemberSession(), memberRepository, businessRepository)
    private val linkDao =
        OneLink(
            GoogleAccountLinkEntity(
                userId = MEMBER,
                email = "member@example.com",
                scopes = listOf(EVENTS, APP_CREATED),
                // ADR-046 legacy calendar, adopted by the member's own business.
                calendarId = "member-legacy-cal",
                updatedAt = Instant.EPOCH,
            ),
        )

    private fun engine(service: CalendarService) =
        CalendarSyncEngine(
            context = context,
            bookingRepository = bookingRepository,
            businessRepository = businessRepository,
            sessionHolder = MemberSession(),
            permissionGuard = permissionGuard,
            linkDao = linkDao,
            calendarService = service,
            stateStore = stateStore,
            outboxWriter = outbox,
            clock = clock,
        )

    private val ownerCalendarRow =
        BusinessSettingsEntity(
            businessId = JOINED_BIZ,
            gcalSyncEnabled = true,
            gcalCalendarId = "owner-cal",
            backupFrequency = "daily",
            lastBackupAt = Instant.parse("2026-09-11T12:56:02.702Z"),
            updatedAt = Instant.parse("2026-09-11T12:56:06.295Z"),
        )

    /** The member's device after joining: both businesses and their pulled rows in Room. */
    private suspend fun seedMemberDevice() {
        val t = Instant.parse("2026-09-06T15:00:00Z")
        db.businessDao().upsert(BusinessEntity(OWN_BIZ, "Test hall", ownerName = "m", ownerUserId = MEMBER, createdAt = t, updatedAt = t))
        db.businessDao().upsert(
            BusinessEntity(
                JOINED_BIZ,
                "Four Season Marriage Hall",
                ownerName = "o",
                ownerUserId = JOINED_OWNER,
                createdAt = t,
                updatedAt = t,
            ),
        )
        db.businessMemberDao().upsert(
            BusinessMemberEntity(
                id = "own-row",
                businessId = OWN_BIZ,
                invitedEmail = "member@example.com",
                userId = MEMBER,
                displayName = "m",
                isOwner = true,
                status = MemberStatus.ACTIVE,
                createdAt = t,
                updatedAt = t,
            ),
        )
        db.businessMemberDao().upsert(
            BusinessMemberEntity(
                id = "161d4770-8968-4f4a-aa45-a06ad8eeb901",
                businessId = JOINED_BIZ,
                invitedEmail = "member@example.com",
                userId = MEMBER,
                displayName = "m",
                status = MemberStatus.ACTIVE,
                permissions = MemberPermissions.viewer(),
                createdAt = t,
                updatedAt = t,
            ),
        )
        db.businessSettingsDao().upsert(
            BusinessSettingsEntity(OWN_BIZ, gcalSyncEnabled = false, gcalCalendarId = "member-legacy-cal", updatedAt = t),
        )
        db.businessSettingsDao().upsert(ownerCalendarRow)
        bookingRepository.saveBooking(Fixtures.booking(id = "b-joined", businessId = JOINED_BIZ, startDate = LocalDate.of(2026, 12, 20)))
        outbox.entries.clear()
    }

    private fun MemberCalendarService.describe() =
        "calendars created in the member's Google account=$calendars, events inserted=$inserts, " +
            "queued=${outbox.entries.map { it.first to it.second }}"

    @Test
    fun `viewer device never pushes the joined business to its own calendar nor queues its settings`() =
        runTest {
            seedMemberDevice()
            val service = MemberCalendarService()

            engine(service).syncBusiness(JOINED_BIZ).getOrThrow()
            outbox.entries.forEach { println("QUEUED ${it.first} ${it.second} ${it.third}") }
            println("PASS1 ${service.describe()}")

            assertWithMessage(service.describe()).that(service.calendars).isEmpty()
            assertWithMessage(service.describe()).that(service.inserts).isEmpty()
            assertWithMessage(service.describe()).that(outbox.entries.map { it.first }).doesNotContain("business_settings")
        }

    @Test
    fun `discarding the rejected change and re-pulling the owner row does not start it again`() =
        runTest {
            seedMemberDevice()
            val service = MemberCalendarService()
            engine(service).syncBusiness(JOINED_BIZ)
            // Sync status -> Discard change (ADR-080): the outbox row goes and the pull cursor
            // reset re-applies the server row, which still names the owner's calendar.
            outbox.entries.clear()
            db.businessSettingsDao().upsert(ownerCalendarRow)
            // The owner edits a booking later; the member's device pulls the change.
            bookingRepository.saveBooking(
                Fixtures.booking(id = "b-joined", businessId = JOINED_BIZ, startDate = LocalDate.of(2026, 12, 20), totalAmountPaise = 1L),
            )
            outbox.entries.clear()

            engine(service).syncBusiness(JOINED_BIZ).getOrThrow()
            println("PASS2 ${service.describe()}")

            assertWithMessage(service.describe()).that(service.calendars).isEmpty()
            assertWithMessage(service.describe()).that(outbox.entries.map { it.first }).doesNotContain("business_settings")
        }

    @Test
    fun `owner device still registers its own calendar`() =
        runTest {
            seedMemberDevice()
            val service = MemberCalendarService()
            db.businessSettingsDao().upsert(BusinessSettingsEntity(OWN_BIZ, gcalSyncEnabled = true, updatedAt = Instant.EPOCH))
            bookingRepository.saveBooking(Fixtures.booking(id = "b-own", businessId = OWN_BIZ, startDate = LocalDate.of(2026, 12, 21)))
            outbox.entries.clear()

            engine(service).syncBusiness(OWN_BIZ).getOrThrow()

            assertWithMessage(service.describe()).that(service.inserts).isNotEmpty()
            assertWithMessage(
                service.describe(),
            ).that(outbox.entries.map { it.first to it.second }).contains("business_settings" to OWN_BIZ)
        }
}
