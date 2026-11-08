package com.itsluminous.samaroh.feature.booking.reminders

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleInitializer
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.startup.Initializer

/**
 * App-launch reminder-worker registration (ADR-024): every process ON_START (cold start
 * and each background→foreground transition) re-ensures the daily 09:00
 * [BookingReminderWorker] schedule. Before this, the worker was only scheduled on
 * Booking-tab entry — a fresh install whose user never opened the tab (or an OEM that
 * wiped WorkManager jobs) got NO reminder notifications at all.
 *
 * Registered via androidx.startup from this module's manifest — no `:app` wiring needed.
 * [BookingReminderWorker.ensureScheduled] is idempotent (KEEP policy) and cheap.
 */
class BookingReminderStartupInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val appContext = context.applicationContext
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            reminderScheduleObserver { BookingReminderWorker.ensureScheduled(appContext) },
        )
        // Pre-event settings watcher (ADR-111): foreground-only. ON_START runs after
        // Application.onCreate, so the Hilt graph exists here (unlike this initializer's own
        // create(), a ContentProvider-time call); the CURRENT graph's replanner is started and
        // the one started last is stopped on ON_STOP.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                private var active: PreEventPrefsReplanner? = null

                override fun onStart(owner: LifecycleOwner) {
                    active?.stop()
                    active = runCatching { reminderDeps(appContext)?.preEventReplanner() }.getOrNull()?.also { it.start() }
                }

                override fun onStop(owner: LifecycleOwner) {
                    active?.stop()
                    active = null
                }
            },
        )
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = listOf(ProcessLifecycleInitializer::class.java)
}

/**
 * The foreground registration trigger, isolated for unit tests: every ON_START invokes
 * [ensureScheduled]; failures (WorkManager not initialized in bare test hosts) are
 * swallowed so app start never crashes over a reminder schedule.
 */
internal fun reminderScheduleObserver(ensureScheduled: () -> Unit): DefaultLifecycleObserver =
    object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            runCatching(ensureScheduled)
        }
    }
