package com.itsluminous.samaroh.feature.booking.domain

import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.BookingStatus
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Pure logic for the pre-event reminder (ADR-111): "N minutes before a booking's START
 * TIME". Only bookings that carry a `start_time` qualify — a date-only booking has no
 * minute to be reminded at. Marker event types (Lagan/Tilak) are included: a marker is a
 * day worth being reminded of, consistent with the upcoming-event reminder.
 *
 * Wall-clock math is in the DEVICE zone (the injected engine `Clock` is UTC — ADR-094 §3).
 */
object PreEventReminderPlanner {
    /** Lead-time presets offered in Settings (minutes). Any positive custom value is allowed too. */
    val PRESET_LEAD_MINUTES: List<Int> = listOf(15, 30, 60, 120, 180)

    /** Largest lead a user may type in the custom dialog (one day). */
    const val MAX_LEAD_MINUTES = 24 * 60

    /**
     * How far ahead a pass arms alarms. Every pass (09:00 worker, each sync pull, boot,
     * settings change) re-walks the horizon, so an alarm is armed at least a day before it
     * is due even if nothing else happens; the window is also what decides whether the
     * exact-alarm permission is worth asking for (ADR-111: never nag on install).
     */
    const val HORIZON_DAYS = 7L

    /** Minimum gap between "now" and an alarm armed for a lead window that has already begun. */
    val IMMEDIATE_DELAY: Duration = Duration.ofSeconds(1)

    data class PreEventReminder(
        val booking: Booking,
        /** The start the reminder is for — together with the lead it identifies the ledger key. */
        val startDateTime: LocalDateTime,
        val leadMinutes: Int,
        /** Epoch millis the alarm must ring at (already clamped to ≥ now + [IMMEDIATE_DELAY]). */
        val triggerAtMillis: Long,
    )

    /** The dates a planning pass must fetch bookings for: today .. today + [HORIZON_DAYS] − 1. */
    fun horizonDates(today: LocalDate): List<LocalDate> = (0 until HORIZON_DAYS).map { today.plusDays(it) }

    /** The booking's start as a wall-clock date-time, or null when it has no start time. */
    fun startDateTime(booking: Booking): LocalDateTime? = booking.startTime?.let { booking.startDate.atTime(it) }

    /**
     * Builds the alarm plan for [bookings] (already fetched for the horizon, live and
     * non-cancelled). Skips bookings without a start time and bookings that have already
     * started; a booking whose lead window has already begun (start − lead ≤ now, start >
     * now) rings right away — the user still has until the start.
     */
    fun plan(
        bookings: List<Booking>,
        leadMinutes: Int,
        now: Instant,
        zone: ZoneId,
    ): List<PreEventReminder> =
        bookings
            .mapNotNull { booking ->
                val start = startDateTime(booking) ?: return@mapNotNull null
                val startInstant = start.atZone(zone).toInstant()
                if (!startInstant.isAfter(now)) return@mapNotNull null
                PreEventReminder(
                    booking = booking,
                    startDateTime = start,
                    leadMinutes = leadMinutes,
                    triggerAtMillis = triggerAt(startInstant, leadMinutes, now).toEpochMilli(),
                )
            }.sortedBy { it.triggerAtMillis }

    /** `start − lead`, never earlier than `now + 1 s` (a lead window already under way rings at once). */
    fun triggerAt(
        start: Instant,
        leadMinutes: Int,
        now: Instant,
    ): Instant = maxOf(start.minus(Duration.ofMinutes(leadMinutes.toLong())), now.plus(IMMEDIATE_DELAY))

    /**
     * Fire-time / snooze-time re-validation (mirrors `SnoozePolicy`): the booking must
     * still exist, be live and non-cancelled, still carry the SAME start date-time the key
     * was planned for (a date/time edit re-keys — the stale alarm must not ring), and must
     * not have started yet. The lead is not re-checked here: a changed lead setting is a
     * new key and the planner's reconcile step cancels the stale alarm.
     */
    fun stillRelevant(
        booking: Booking?,
        plannedStart: LocalDateTime,
        now: Instant,
        zone: ZoneId,
    ): Boolean {
        if (booking == null || booking.deletedAt != null || booking.status == BookingStatus.CANCELLED) return false
        val start = startDateTime(booking) ?: return false
        if (start != plannedStart) return false
        return start.atZone(zone).toInstant().isAfter(now)
    }

    /**
     * Whether a timed booking exists inside the horizon — the condition under which the
     * exact-alarm permission is actually needed and therefore worth asking for (ADR-111).
     */
    fun needsExactAlarms(
        bookings: List<Booking>,
        now: Instant,
        zone: ZoneId,
    ): Boolean = bookings.any { b -> startDateTime(b)?.atZone(zone)?.toInstant()?.isAfter(now) == true }
}
