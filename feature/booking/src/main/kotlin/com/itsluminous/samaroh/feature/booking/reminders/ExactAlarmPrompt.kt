package com.itsluminous.samaroh.feature.booking.reminders

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.itsluminous.samaroh.core.i18n.R
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure decision behind the one-time in-app exact-alarm rationale (ADR-111): show it only
 * when the engine says the permission is actually needed now (a timed booking inside the
 * planning horizon was armed inexactly), it is still missing, and this device has not
 * been asked before. Settings → Booking reminders remains the always-available fix.
 */
object ExactAlarmPromptPolicy {
    fun shouldPrompt(
        pending: Boolean,
        alreadyShown: Boolean,
        canScheduleExact: Boolean,
    ): Boolean = pending && !alreadyShown && !canScheduleExact
}

@HiltViewModel
class ExactAlarmPromptViewModel
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val prefs: BookingReminderPrefs,
    ) : ViewModel() {
        private val gate = ExactAlarmGate.system(context)

        val shouldPrompt =
            combine(prefs.exactPromptPending, prefs.exactPromptShown) { pending, shown ->
                ExactAlarmPromptPolicy.shouldPrompt(pending, shown, gate.canScheduleExact())
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

        /** Either button: the rationale was seen; it never auto-appears again on this device. */
        fun markShown() {
            viewModelScope.launch { prefs.markExactPromptShown() }
        }
    }

/**
 * Hosts the exact-alarm rationale dialog on the Booking tab (ADR-111 — the pre-event
 * reminder is ON by default, so the ask happens on first planning that needs it rather
 * than in Settings, which the user may never open). Allow deep-links to the system
 * "Alarms & reminders" screen; Cancel changes nothing (the reminder still fires, a few
 * minutes late at worst).
 */
@Composable
fun ExactAlarmPromptHost(viewModel: ExactAlarmPromptViewModel = hiltViewModel()) {
    val show by viewModel.shouldPrompt.collectAsStateWithLifecycle()
    if (!show) return
    val context = LocalContext.current
    ExactAlarmRationaleDialog(
        onAllow = {
            viewModel.markShown()
            context.openExactAlarmSettings()
        },
        onDismiss = viewModel::markShown,
    )
}

/** The rationale dialog itself; Settings → Booking reminders shows the same one on toggle-on. */
@Composable
fun ExactAlarmRationaleDialog(
    onAllow: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.booking_reminder_exact_alarm_title)) },
        text = { Text(stringResource(R.string.booking_reminder_exact_alarm_body)) },
        confirmButton = {
            TextButton(onClick = onAllow) { Text(stringResource(R.string.settings_reminders_permission_fix)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_action_cancel)) }
        },
    )
}

/** Opens the system "Alarms & reminders" page for this app (Android 12+; a no-op below). */
fun Context.openExactAlarmSettings() {
    if (Build.VERSION.SDK_INT < 31) return
    runCatching {
        startActivity(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                .setData(Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * Re-plans pre-event alarms as soon as the per-device setting changes (toggle, lead
 * minutes) instead of waiting for the next sync/09:00 pass (ADR-111). Started once per
 * process from [BookingReminderStartupInitializer]'s first ON_START (the Hilt graph exists
 * by then); the first emission is the current value and is skipped.
 */
@Singleton
class PreEventPrefsReplanner
    @Inject
    constructor(
        private val prefs: BookingReminderPrefs,
        private val engine: ReminderEngine,
    ) {
        private val started = AtomicBoolean(false)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun ensureStarted() {
            if (!started.compareAndSet(false, true)) return
            prefs.prefs
                .map { it.preEventEnabled to it.preEventLeadMinutes }
                .distinctUntilChanged()
                .drop(1)
                .onEach { runCatching { engine.runDailyPass() } }
                .launchIn(scope)
        }
    }
