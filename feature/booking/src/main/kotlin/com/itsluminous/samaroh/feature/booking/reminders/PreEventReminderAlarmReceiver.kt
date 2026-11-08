package com.itsluminous.samaroh.feature.booking.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Whether `AlarmManager.setExactAndAllowWhileIdle` is currently permitted (Android 12+
 * `SCHEDULE_EXACT_ALARM`; always on below). A function type so the engine's planning
 * decision (exact vs inexact, "prompt the user") is unit-testable without a device.
 */
fun interface ExactAlarmGate {
    fun canScheduleExact(): Boolean

    companion object {
        fun system(context: Context): ExactAlarmGate =
            ExactAlarmGate {
                Build.VERSION.SDK_INT < 31 ||
                    context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
            }
    }
}

/**
 * Rings the pre-event reminder (ADR-111): the planning pass arms ONE alarm per booking at
 * `start − lead` via [schedule]; at fire time [ReminderEngine.firePreEvent] re-validates
 * the booking against CURRENT state (exists, live, same start date-time, not started,
 * reminder still enabled, member still has `booking.view`) and posts through the selected
 * style pipeline. Only the ledger key travels in the intent — style, sound and text are
 * resolved when it rings, because the alarm may have been armed days earlier.
 *
 * The PendingIntent request code is per BOOKING (not per key): an edited start time or
 * a changed lead re-arms the same PendingIntent with the new key (`FLAG_UPDATE_CURRENT`
 * replaces the extras, `set*` replaces the trigger), so a stale alarm can never ring
 * next to the fresh one.
 */
class PreEventReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val key = ReminderLedgerKey.decode(intent.getStringExtra(EXTRA_LEDGER_KEY)) as? ReminderLedgerKey.PreEvent ?: return
        val deps = reminderDeps(context) ?: return
        runAsync { deps.engine().firePreEvent(key) }
    }

    companion object {
        const val ACTION_FIRE = "com.itsluminous.samaroh.booking.action.PRE_EVENT_FIRE"

        /** Arms (or re-arms) the booking's single pre-event alarm; exact when permitted, else inexact (§6). */
        fun schedule(
            context: Context,
            key: ReminderLedgerKey.PreEvent,
            triggerAtMillis: Long,
        ) {
            val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
            alarmManager.setExactOrInexact(triggerAtMillis, pendingIntent(context, key.bookingId, key))
        }

        /** Drops the booking's armed pre-event alarm (cancelled/deleted/un-timed booking, reminder switched off). */
        fun cancel(
            context: Context,
            bookingId: String,
        ) {
            context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context, bookingId, key = null))
        }

        /** Stable per-booking request code — distinct from the 09:00 upcoming alarm's `bookingId.hashCode()`. */
        fun requestCode(bookingId: String): Int = ("preevent:$bookingId").hashCode()

        private fun pendingIntent(
            context: Context,
            bookingId: String,
            key: ReminderLedgerKey.PreEvent?,
        ): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode(bookingId),
                Intent(context, PreEventReminderAlarmReceiver::class.java).apply {
                    action = ACTION_FIRE
                    if (key != null) putExtra(EXTRA_LEDGER_KEY, key.encode())
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}

/**
 * The user toggled "Alarms & reminders" for the app in system settings (Android 12+
 * `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`, delivered only when the grant
 * becomes available). Re-run the planning pass so every SCHEDULED pre-event entry is
 * re-armed EXACTLY instead of waiting for the next sync/09:00 pass (ADR-111).
 */
class ExactAlarmPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (Build.VERSION.SDK_INT < 31 || intent.action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) return
        val deps = reminderDeps(context) ?: return
        runAsync { deps.engine().runDailyPass() }
    }
}
