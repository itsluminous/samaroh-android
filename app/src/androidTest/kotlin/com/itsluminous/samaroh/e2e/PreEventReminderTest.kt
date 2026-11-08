package com.itsluminous.samaroh.e2e

import android.app.AlarmManager
import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.i18n.FormatLocale
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.booking.reminders.BookingNotifier
import com.itsluminous.samaroh.feature.booking.reminders.BookingReminderPrefs
import com.itsluminous.samaroh.feature.booking.reminders.ReminderEngine
import com.itsluminous.samaroh.feature.booking.reminders.ReminderFireState
import com.itsluminous.samaroh.feature.booking.reminders.ReminderLedger
import com.itsluminous.samaroh.feature.booking.reminders.ReminderLedgerKey
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

/**
 * ADR-111: a booking with a start time gets a reminder `lead` minutes before it — through
 * the REAL path: the engine's planning pass arms the AlarmManager alarm (lead chosen so the
 * window has already begun → rings in ~1 s), the alarm receiver re-validates and posts the
 * notification, and tapping it opens THAT booking's card (ADR-098).
 */
abstract class PreEventReminderTest(
    localeTag: String,
) : LocalizedE2eTest(localeTag) {
    @Inject lateinit var engine: ReminderEngine

    @Inject lateinit var ledger: ReminderLedger

    @Inject lateinit var reminderPrefs: BookingReminderPrefs

    private lateinit var business: Business
    private lateinit var booking: Booking

    /** Today, 2 h from now, rounded to the minute — inside the lead window with a 3 h lead. */
    private val startTime: LocalTime =
        LocalTime
            .now()
            .plusHours(2)
            .withSecond(0)
            .withNano(0)
    private val bookingDate: LocalDate = LocalDate.now()

    override suspend fun seed() {
        business = seedOnboardedBusiness()
        booking =
            Fixtures
                .booking(startDate = bookingDate, endDate = bookingDate, totalAmountPaise = 2_00_000_00L)
                .copy(customerName = "Meera", startTime = startTime)
        bookingRepository.saveBooking(booking)
        // 3 h lead → start − lead is already past → the planner arms for now + 1 s.
        settings.edit { it[intPreferencesKey("booking_pre_event_lead_minutes")] = 180 }
        // The rationale dialog must not sit over the calendar during this test.
        reminderPrefs.markExactPromptShown()
        grantExactAlarms()
    }

    /**
     * Android 14+ denies SCHEDULE_EXACT_ALARM by default; an inexact `set()` may take
     * minutes on the emulator. Granting the app-op makes the real alarm path deterministic.
     */
    private fun grantExactAlarms() {
        if (Build.VERSION.SDK_INT < 31) return
        val app = ApplicationProvider.getApplicationContext<Context>()
        InstrumentationRegistry
            .getInstrumentation()
            .uiAutomation
            .executeShellCommand("appops set ${app.packageName} SCHEDULE_EXACT_ALARM allow")
            .close()
    }

    private fun ledgerKey() = ReminderLedgerKey.PreEvent(booking.id, bookingDate.atTime(startTime), 180)

    private fun monthHeader(date: LocalDate): String = YearMonth.from(date).format(DateTimeFormatter.ofPattern("MMMM yyyy", testLocale))

    @Test
    fun timedBooking_preEventAlarmFires_andTapOpensBookingCard() {
        waitForText(monthHeader(LocalDate.now()))
        val app = ApplicationProvider.getApplicationContext<Context>()
        val canExact =
            Build.VERSION.SDK_INT < 31 || app.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

        // The planning pass (what every sync pull / 09:00 run / boot does) arms the alarm.
        runBlocking { engine.runDailyPass() }
        assertThat(runBlocking { ledger.state(ledgerKey()) }).isEqualTo(ReminderFireState.SCHEDULED)

        // The alarm rings (exact: ~1 s; the receiver re-validates and posts). Without the
        // grant an inexact alarm may be deferred, so the receiver path is driven directly.
        if (!canExact) runBlocking { engine.firePreEvent(ledgerKey()) }
        val posted =
            awaitNotification(
                BookingNotifier.UPCOMING_NOTIFICATION_TAG,
                BookingNotifier.preEventNotificationId(booking.id),
                timeoutMillis = 30_000L,
            )
        val expectedTime = startTime.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(FormatLocale.of(testLocale)))
        assertThat(posted.notification.extras.getString(android.app.Notification.EXTRA_TEXT))
            .isEqualTo(string(R.string.booking_reminder_pre_event_starts_at, expectedTime))
        assertThat(posted.notification.extras.getString(android.app.Notification.EXTRA_TITLE)).contains("Meera")
        assertThat(runBlocking { ledger.state(ledgerKey()) }).isEqualTo(ReminderFireState.FIRED)

        // Tap = the content PendingIntent the shade fires (singleTask → onNewIntent).
        posted.notification.contentIntent.send()

        waitForText(string(R.string.booking_card_payments_title))
        waitForText("Meera", substring = true)
        // Tap acknowledged the delivery (ADR-098 §5): the planner never re-posts it.
        waitFor("pre-event key ACKED") { runBlocking { ledger.state(ledgerKey()) } == ReminderFireState.ACKED }
    }

    @Test
    fun bookingWithoutStartTime_getsNoPreEventReminder() {
        waitForText(monthHeader(LocalDate.now()))
        val untimed =
            Fixtures
                .booking(startDate = bookingDate, endDate = bookingDate)
                .copy(customerName = "Ravi", startTime = null)
        runBlocking {
            bookingRepository.saveBooking(untimed)
            engine.runDailyPass()
        }
        val entries = runBlocking { ledger.all() }
        assertThat(entries.keys.filterIsInstance<ReminderLedgerKey.PreEvent>().map { it.bookingId }).containsExactly(booking.id)
    }
}

@HiltAndroidTest
class PreEventReminderEnTest : PreEventReminderTest("en")

@HiltAndroidTest
class PreEventReminderHiTest : PreEventReminderTest("hi")
