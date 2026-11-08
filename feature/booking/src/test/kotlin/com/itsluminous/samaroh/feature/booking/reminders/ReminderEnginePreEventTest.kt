package com.itsluminous.samaroh.feature.booking.reminders

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.sync.ReplicaIntegrity
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.BookingStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.booking.FakeActorProvider
import com.itsluminous.samaroh.feature.booking.FakeBookingRepository
import com.itsluminous.samaroh.feature.booking.FakeBusinessRepository
import com.itsluminous.samaroh.feature.booking.FakeCurrentUserProvider
import com.itsluminous.samaroh.feature.booking.FakeEventTypeRepository
import com.itsluminous.samaroh.feature.booking.domain.BookingActor
import com.itsluminous.samaroh.feature.booking.domain.BuiltInEventType
import com.itsluminous.samaroh.feature.booking.domain.EventTypeCatalog
import com.itsluminous.samaroh.feature.booking.seededPresetFixtures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * ADR-111 — the pre-event reminder: one alarm per timed booking at `start − lead`, armed
 * exactly when permitted and inexactly otherwise, idempotent across passes, re-keyed by
 * edits, dropped on cancel/delete/switch-off, re-validated at fire time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ReminderEnginePreEventTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.systemDefault()

    // 09:00 local on the fixture day — the morning pass.
    private val today: LocalDate = LocalDate.of(2026, 9, 10)
    private val now: Instant = today.atTime(9, 0).atZone(zone).toInstant()
    private val clock = Clock.fixed(now, zone)
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val dispatcher = UnconfinedTestDispatcher()
    private val storeScope = CoroutineScope(dispatcher + Job())
    private val emptyCatalog =
        object : EventTypeCatalog {
            override val eventTypes: List<BuiltInEventType> = emptyList()
        }

    private val bookingRepository = FakeBookingRepository()
    private val businessRepository = FakeBusinessRepository(listOf(Fixtures.business()))
    private val dataStore: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = storeScope) { File(tmp.root, "settings.preferences_pb") }
    private val prefs = BookingReminderPrefs(dataStore)
    private val ledger = ReminderLedger(dataStore, FakeCurrentUserProvider())
    private val snoozer = ReminderSnoozer(context, ledger, clock)

    private var canExact = true
    private val actorProvider = FakeActorProvider()

    private fun engine(): ReminderEngine =
        ReminderEngine(
            context = context,
            bookingRepository = bookingRepository,
            businessRepository = businessRepository,
            eventTypeRepository = FakeEventTypeRepository(seededPresetFixtures()),
            eventTypes = emptyCatalog,
            notifier = BookingNotifier(context, FullScreenTakeover(context)),
            prefs = prefs,
            replicaIntegrity = ReplicaIntegrity { true },
            ledger = ledger,
            snoozer = snoozer,
            actorProvider = actorProvider,
            clock = clock,
            exactAlarms = ExactAlarmGate { canExact },
        )

    @After
    fun tearDown() {
        storeScope.cancel()
    }

    private val alarmManager: AlarmManager get() = context.getSystemService(AlarmManager::class.java)
    private val shadowAlarms: ShadowAlarmManager get() = shadowOf(alarmManager)
    private val notificationManager get() = shadowOf(context.getSystemService(NotificationManager::class.java))

    /** Only the pre-event alarms (the 09:00 upcoming popup and snoozes use other receivers). */
    private fun preEventAlarms(): List<ShadowAlarmManager.ScheduledAlarm> =
        shadowAlarms.scheduledAlarms.filter {
            shadowOf(it.operation).savedIntent.component?.className == PreEventReminderAlarmReceiver::class.java.name
        }

    /** The OS delivered (or dropped) every armed alarm — the shadow keeps fired alarms otherwise. */
    private fun drainAlarms() {
        while (shadowAlarms.nextScheduledAlarm != null) {
            // getNextScheduledAlarm() polls one alarm off the shadow's list.
        }
    }

    private fun keyOf(alarm: ShadowAlarmManager.ScheduledAlarm): ReminderLedgerKey.PreEvent? =
        ReminderLedgerKey.decode(shadowOf(alarm.operation).savedIntent.getStringExtra(EXTRA_LEDGER_KEY)) as? ReminderLedgerKey.PreEvent

    private suspend fun timedBooking(
        date: LocalDate = today,
        time: LocalTime? = LocalTime.of(17, 30),
    ): Booking =
        Fixtures
            .booking(startDate = date, endDate = date)
            .copy(startTime = time)
            .also { bookingRepository.saveBooking(it) }

    private fun keyFor(
        booking: Booking,
        lead: Int = 60,
    ) = ReminderLedgerKey.PreEvent(booking.id, booking.startDate.atTime(checkNotNull(booking.startTime)), lead)

    private fun at(
        date: LocalDate,
        time: LocalTime,
    ): Long =
        date
            .atTime(time)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private suspend fun setLead(minutes: Int) = dataStore.edit { it[intPreferencesKey("booking_pre_event_lead_minutes")] = minutes }

    private suspend fun setEnabled(enabled: Boolean) = dataStore.edit { it[booleanPreferencesKey("booking_pre_event_enabled")] = enabled }

    private suspend fun selectStyle(style: ReminderStyle) =
        dataStore.edit { it[stringPreferencesKey("booking_reminder_style")] = style.wire }

    // ---- arming ----

    @Test
    fun `timed booking arms ONE exact alarm at start minus one hour by default`() =
        runTest(dispatcher) {
            val booking = timedBooking()

            engine().runDailyPass()

            val alarm = preEventAlarms().single()
            assertThat(alarm.triggerAtTime).isEqualTo(at(today, LocalTime.of(16, 30)))
            assertThat(alarm.type).isEqualTo(AlarmManager.RTC_WAKEUP)
            assertThat(alarm.allowWhileIdle).isTrue()
            assertThat(keyOf(alarm)).isEqualTo(keyFor(booking))
            assertThat(ledger.state(keyFor(booking))).isEqualTo(ReminderFireState.SCHEDULED)
            // Nothing is POSTED by the pass itself — the alarm receiver posts at fire time.
            assertThat(notificationManager.allNotifications).isEmpty()
            assertThat(prefs.exactPromptPending.first()).isFalse()
        }

    @Test
    fun `lead preset moves the trigger - the old key is cancelled and the new one armed`() =
        runTest(dispatcher) {
            val booking = timedBooking()
            engine().runDailyPass()
            assertThat(ledger.state(keyFor(booking, 60))).isEqualTo(ReminderFireState.SCHEDULED)

            setLead(15)
            engine().runDailyPass()

            val alarm = preEventAlarms().single()
            assertThat(alarm.triggerAtTime).isEqualTo(at(today, LocalTime.of(17, 15)))
            assertThat(keyOf(alarm)).isEqualTo(keyFor(booking, 15))
            assertThat(ledger.state(keyFor(booking, 60))).isNull()
            assertThat(ledger.state(keyFor(booking, 15))).isEqualTo(ReminderFireState.SCHEDULED)
        }

    @Test
    fun `bookings without a start time get no pre-event alarm`() =
        runTest(dispatcher) {
            timedBooking(time = null)
            engine().runDailyPass()
            assertThat(preEventAlarms()).isEmpty()
            assertThat(ledger.all()).isEmpty()
        }

    @Test
    fun `bookings beyond the 7-day horizon wait for a later pass, inside it they are armed`() =
        runTest(dispatcher) {
            val inWindow = timedBooking(date = today.plusDays(6))
            timedBooking(date = today.plusDays(7))
            engine().runDailyPass()
            assertThat(preEventAlarms().mapNotNull(::keyOf).map { it.bookingId }).containsExactly(inWindow.id)
        }

    @Test
    fun `marker events are reminded like any other timed booking`() =
        runTest(dispatcher) {
            val marker = Fixtures.booking(startDate = today, endDate = today).copy(eventType = "Lagan", startTime = LocalTime.of(11, 0))
            bookingRepository.saveBooking(marker)
            engine().runDailyPass()
            assertThat(preEventAlarms().mapNotNull(::keyOf).map { it.bookingId }).containsExactly(marker.id)
        }

    // ---- idempotence ----

    @Test
    fun `repeated passes re-arm the same PendingIntent and never duplicate`() =
        runTest(dispatcher) {
            val booking = timedBooking()
            engine().runDailyPass()
            engine().runDailyPass()
            engine().runDailyPass()
            assertThat(preEventAlarms()).hasSize(1)
            assertThat(ledger.state(keyFor(booking))).isEqualTo(ReminderFireState.SCHEDULED)
        }

    @Test
    fun `a FIRED or ACKED key is never re-armed`() =
        runTest(dispatcher) {
            val booking = timedBooking()
            engine().runDailyPass()
            drainAlarms()

            ledger.mark(keyFor(booking), ReminderFireState.FIRED, keepUntil = today)
            engine().runDailyPass()
            assertThat(preEventAlarms()).isEmpty()

            ledger.ack(keyFor(booking), fallbackKeepUntil = today)
            engine().runDailyPass()
            assertThat(preEventAlarms()).isEmpty()
        }

    // ---- cancellation ----

    @Test
    fun `cancelled or deleted booking disarms the alarm and drops the ledger entry`() =
        runTest(dispatcher) {
            val cancelled = timedBooking(time = LocalTime.of(12, 0))
            val deleted = timedBooking(time = LocalTime.of(13, 0))
            engine().runDailyPass()
            assertThat(preEventAlarms()).hasSize(2)

            bookingRepository.saveBooking(cancelled.copy(status = BookingStatus.CANCELLED))
            bookingRepository.deleteBooking(deleted.id)
            engine().runDailyPass()

            assertThat(preEventAlarms()).isEmpty()
            assertThat(ledger.all()).isEmpty()
        }

    @Test
    fun `switching the reminder off disarms every pre-event alarm - on again re-arms`() =
        runTest(dispatcher) {
            val booking = timedBooking()
            engine().runDailyPass()
            assertThat(preEventAlarms()).hasSize(1)

            setEnabled(false)
            engine().runDailyPass()
            assertThat(preEventAlarms()).isEmpty()
            assertThat(ledger.state(keyFor(booking))).isNull()

            setEnabled(true)
            engine().runDailyPass()
            assertThat(preEventAlarms()).hasSize(1)
        }

    @Test
    fun `editing the start time re-keys - stale alarm replaced, new one armed`() =
        runTest(dispatcher) {
            val booking = timedBooking()
            engine().runDailyPass()

            val edited = booking.copy(startTime = LocalTime.of(19, 0))
            bookingRepository.saveBooking(edited)
            engine().runDailyPass()

            val alarm = preEventAlarms().single()
            assertThat(alarm.triggerAtTime).isEqualTo(at(today, LocalTime.of(18, 0)))
            assertThat(keyOf(alarm)).isEqualTo(keyFor(edited))
            assertThat(ledger.state(keyFor(booking))).isNull()
            assertThat(ledger.state(keyFor(edited))).isEqualTo(ReminderFireState.SCHEDULED)
        }

    @Test
    fun `member without booking view gets no pre-event alarm`() =
        runTest(dispatcher) {
            actorProvider.actor =
                BookingActor(userId = "member-1", displayName = "Prakash", isOwner = false, permissions = BookingPermissions(view = false))
            timedBooking()
            engine().runDailyPass()
            assertThat(preEventAlarms()).isEmpty()
        }

    // ---- exact vs inexact ----

    @Test
    fun `without the exact-alarm grant the alarm is inexact and the rationale is flagged`() =
        runTest(dispatcher) {
            canExact = false
            timedBooking()

            engine().runDailyPass()

            val alarm = preEventAlarms().single()
            assertThat(alarm.triggerAtTime).isEqualTo(at(today, LocalTime.of(16, 30)))
            assertThat(prefs.exactPromptPending.first()).isTrue()
        }

    @Test
    fun `no timed booking in the window - never nag for the permission`() =
        runTest(dispatcher) {
            canExact = false
            timedBooking(time = null)
            timedBooking(date = today.plusDays(10))
            engine().runDailyPass()
            assertThat(prefs.exactPromptPending.first()).isFalse()
        }

    @Test
    fun `permission granted later - the state-changed pass clears the flag and re-arms exactly`() =
        runTest(dispatcher) {
            canExact = false
            val booking = timedBooking()
            engine().runDailyPass()
            assertThat(prefs.exactPromptPending.first()).isTrue()

            // ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED → ExactAlarmPermissionReceiver → runDailyPass().
            canExact = true
            engine().runDailyPass()

            assertThat(prefs.exactPromptPending.first()).isFalse()
            assertThat(preEventAlarms().single().allowWhileIdle).isTrue()
            assertThat(ledger.state(keyFor(booking))).isEqualTo(ReminderFireState.SCHEDULED)
        }

    @Test
    fun `permission receiver ignores other actions`() {
        val receiver = ExactAlarmPermissionReceiver()
        // No Hilt graph in this host: a foreign action must return before touching deps.
        receiver.onReceive(context, Intent("some.other.ACTION"))
    }

    // ---- fire time ----

    @Test
    fun `alarm fire posts the reminder once through the notification style and records FIRED`() =
        runTest(dispatcher) {
            selectStyle(ReminderStyle.NOTIFICATION)
            val booking = timedBooking()
            engine().runDailyPass()

            engine().firePreEvent(keyFor(booking))

            val posted = notificationManager.allNotifications.single()
            assertThat(posted.extras.getString(android.app.Notification.EXTRA_TEXT)).contains("5:30")
            assertThat(ledger.state(keyFor(booking))).isEqualTo(ReminderFireState.FIRED)

            // A second delivery of the same alarm (or a later pass) never re-posts.
            engine().firePreEvent(keyFor(booking))
            engine().runDailyPass()
            assertThat(notificationManager.allNotifications).hasSize(1)
        }

    @Test
    fun `alarm fire with a full-screen style posts the full-screen-intent notification`() =
        runTest(dispatcher) {
            selectStyle(ReminderStyle.FULLSCREEN)
            val booking = timedBooking()
            engine().runDailyPass()

            engine().firePreEvent(keyFor(booking))

            val posted = notificationManager.allNotifications.single()
            assertThat(posted.fullScreenIntent).isNotNull()
            assertThat(posted.flags and android.app.Notification.FLAG_INSISTENT).isNotEqualTo(0)
        }

    @Test
    fun `stale alarm is swallowed - booking cancelled, re-timed, reminder off, lead changed`() =
        runTest(dispatcher) {
            val booking = timedBooking()
            val key = keyFor(booking)
            engine().runDailyPass()

            bookingRepository.saveBooking(booking.copy(status = BookingStatus.CANCELLED))
            engine().firePreEvent(key)
            assertThat(notificationManager.allNotifications).isEmpty()
            assertThat(ledger.state(key)).isNull()

            bookingRepository.saveBooking(booking.copy(startTime = LocalTime.of(18, 0)))
            engine().firePreEvent(key)
            assertThat(notificationManager.allNotifications).isEmpty()

            bookingRepository.saveBooking(booking)
            setEnabled(false)
            engine().firePreEvent(key)
            assertThat(notificationManager.allNotifications).isEmpty()

            setEnabled(true)
            setLead(30)
            engine().firePreEvent(key)
            assertThat(notificationManager.allNotifications).isEmpty()
        }

    @Test
    fun `snoozed pre-event reminder re-fires once while the event is still ahead, drops after it started`() =
        runTest(dispatcher) {
            val booking = timedBooking()
            val key = keyFor(booking)
            engine().runDailyPass()
            engine().firePreEvent(key)
            drainAlarms()
            context.getSystemService(NotificationManager::class.java).cancelAll()

            snoozer.snooze(key, SnoozePreset.TEN_MINUTES, keepUntil = today)
            assertThat(ledger.state(key)).isEqualTo(ReminderFireState.SNOOZED)
            engine().runDailyPass() // planning leaves a snoozed key alone
            assertThat(preEventAlarms()).isEmpty()

            engine().refire(key)
            assertThat(notificationManager.allNotifications).hasSize(1)
            assertThat(ledger.state(key)).isEqualTo(ReminderFireState.FIRED)

            // Started since → a re-fire posts nothing and forgets the key.
            context.getSystemService(NotificationManager::class.java).cancelAll()
            val started = Clock.fixed(today.atTime(18, 0).atZone(zone).toInstant(), zone)
            ReminderEngine(
                context = context,
                bookingRepository = bookingRepository,
                businessRepository = businessRepository,
                eventTypeRepository = FakeEventTypeRepository(seededPresetFixtures()),
                eventTypes = emptyCatalog,
                notifier = BookingNotifier(context, FullScreenTakeover(context)),
                prefs = prefs,
                replicaIntegrity = ReplicaIntegrity { true },
                ledger = ledger,
                snoozer = snoozer,
                actorProvider = actorProvider,
                clock = started,
                exactAlarms = ExactAlarmGate { canExact },
            ).refire(key)
            assertThat(notificationManager.allNotifications).isEmpty()
            assertThat(ledger.state(key)).isNull()
        }

    @Test
    fun `lead window already under way arms for right now, not the past`() =
        runTest(dispatcher) {
            timedBooking(time = LocalTime.of(9, 30)) // starts in 30 min; lead is 60
            engine().runDailyPass()
            assertThat(preEventAlarms().single().triggerAtTime).isEqualTo(now.toEpochMilli() + 1_000)
        }
}
