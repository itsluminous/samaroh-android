package com.itsluminous.samaroh.feature.booking.domain

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.model.BookingStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Pure math of the pre-event reminder (ADR-111): key, trigger time, who qualifies. */
class PreEventReminderPlannerTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 9, 10)

    // 09:00 IST on the event day.
    private val now: Instant = today.atTime(9, 0).atZone(zone).toInstant()

    private fun timed(
        date: LocalDate = today,
        time: LocalTime? = LocalTime.of(17, 30),
        status: BookingStatus = BookingStatus.CONFIRMED,
    ) = Fixtures.booking(startDate = date, endDate = date, status = status).copy(startTime = time)

    @Test
    fun `fires exactly lead minutes before the start time`() {
        val plan = PreEventReminderPlanner.plan(listOf(timed()), leadMinutes = 60, now = now, zone = zone)
        val item = plan.single()
        assertThat(item.startDateTime).isEqualTo(today.atTime(17, 30))
        assertThat(item.leadMinutes).isEqualTo(60)
        assertThat(Instant.ofEpochMilli(item.triggerAtMillis)).isEqualTo(today.atTime(16, 30).atZone(zone).toInstant())
    }

    @Test
    fun `every preset lead lands on start minus lead`() {
        for (lead in PreEventReminderPlanner.PRESET_LEAD_MINUTES) {
            val item = PreEventReminderPlanner.plan(listOf(timed()), lead, now, zone).single()
            val expected =
                today
                    .atTime(17, 30)
                    .minusMinutes(lead.toLong())
                    .atZone(zone)
                    .toInstant()
            assertThat(Instant.ofEpochMilli(item.triggerAtMillis)).isEqualTo(expected)
        }
        assertThat(PreEventReminderPlanner.PRESET_LEAD_MINUTES).containsExactly(15, 30, 60, 120, 180).inOrder()
    }

    @Test
    fun `bookings without a start time are skipped`() {
        val plan = PreEventReminderPlanner.plan(listOf(timed(time = null)), 60, now, zone)
        assertThat(plan).isEmpty()
        assertThat(PreEventReminderPlanner.startDateTime(timed(time = null))).isNull()
    }

    @Test
    fun `a booking that already started is skipped`() {
        val late = today.atTime(18, 0).atZone(zone).toInstant()
        assertThat(PreEventReminderPlanner.plan(listOf(timed()), 60, late, zone)).isEmpty()
    }

    @Test
    fun `a lead window already under way rings right away, never in the past`() {
        val inWindow = today.atTime(17, 0).atZone(zone).toInstant() // 30 min before a 17:30 start, lead 60
        val item = PreEventReminderPlanner.plan(listOf(timed()), 60, inWindow, zone).single()
        assertThat(Instant.ofEpochMilli(item.triggerAtMillis)).isEqualTo(inWindow.plus(PreEventReminderPlanner.IMMEDIATE_DELAY))
    }

    @Test
    fun `horizon is seven days starting today`() {
        val dates = PreEventReminderPlanner.horizonDates(today)
        assertThat(dates).hasSize(7)
        assertThat(dates.first()).isEqualTo(today)
        assertThat(dates.last()).isEqualTo(today.plusDays(6))
    }

    @Test
    fun `plan is sorted by trigger time across days`() {
        val tomorrow = timed(date = today.plusDays(1), time = LocalTime.of(8, 0))
        val tonight = timed(time = LocalTime.of(21, 0))
        val plan = PreEventReminderPlanner.plan(listOf(tomorrow, tonight), 60, now, zone)
        assertThat(plan.map { it.booking.id }).containsExactly(tonight.id, tomorrow.id).inOrder()
    }

    @Test
    fun `stillRelevant drops cancelled, deleted, un-timed, re-timed and started bookings`() {
        val planned = today.atTime(17, 30)
        val live = timed()
        assertThat(PreEventReminderPlanner.stillRelevant(live, planned, now, zone)).isTrue()
        assertThat(PreEventReminderPlanner.stillRelevant(null, planned, now, zone)).isFalse()
        assertThat(PreEventReminderPlanner.stillRelevant(timed(status = BookingStatus.CANCELLED), planned, now, zone)).isFalse()
        assertThat(PreEventReminderPlanner.stillRelevant(live.copy(deletedAt = now), planned, now, zone)).isFalse()
        assertThat(PreEventReminderPlanner.stillRelevant(timed(time = null), planned, now, zone)).isFalse()
        // Edited to 18:00 — the 17:30 key is stale and must not ring.
        assertThat(PreEventReminderPlanner.stillRelevant(timed(time = LocalTime.of(18, 0)), planned, now, zone)).isFalse()
        val afterStart = now.plus(Duration.ofHours(9))
        assertThat(PreEventReminderPlanner.stillRelevant(live, planned, afterStart, zone)).isFalse()
    }

    @Test
    fun `exact alarms are needed only when a future timed booking is in the window`() {
        assertThat(PreEventReminderPlanner.needsExactAlarms(emptyList(), now, zone)).isFalse()
        assertThat(PreEventReminderPlanner.needsExactAlarms(listOf(timed(time = null)), now, zone)).isFalse()
        assertThat(PreEventReminderPlanner.needsExactAlarms(listOf(timed()), now, zone)).isTrue()
        val started = today.atTime(18, 0).atZone(zone).toInstant()
        assertThat(PreEventReminderPlanner.needsExactAlarms(listOf(timed()), started, zone)).isFalse()
    }
}
