package com.itsluminous.samaroh.feature.booking.reminders

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.lifecycleScope
import com.itsluminous.samaroh.core.designsystem.component.FitButton
import com.itsluminous.samaroh.core.designsystem.component.FitButtonRow
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import kotlinx.coroutines.launch
import java.time.ZonedDateTime

/**
 * Alarm-style full-screen upcoming-event reminder (§4.1 "full-screen popup" style).
 * Launched by the full-screen intent of the notification posted by
 * [UpcomingReminderAlarmReceiver]; shows the event card with Dismiss/View actions,
 * over the lock screen if needed (`showWhenLocked`/`turnScreenOn` in the manifest).
 *
 * Repeat-until-acknowledged (ADR-074): while visible, the popup is THE alert — it
 * cancels its paired notification (silencing that notification's insistent sound
 * loop) and plays its own LOOPING reminder sound until the user acts. Dismiss and
 * View acknowledge explicitly; leaving the popup any other way (home/back/screen
 * off) stops the loop too — a full-screen popup the user navigated away from has
 * been seen. Do Not Disturb keeps the popup visual-only ([ReminderRepeatPolicy]).
 *
 * Acknowledgement is PERSISTED (ADR-094): leaving the popup by any route marks its
 * ledger key ACKED so no planning pass re-posts it; Snooze opens the preset chooser
 * and records a one-shot re-fire instead.
 */
class FullScreenReminderActivity : ComponentActivity() {
    private var loopPlayer: MediaPlayer? = null
    private var ledgerKey: ReminderLedgerKey? = null
    private var ackHandled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val body = intent.getStringExtra(EXTRA_BODY)
        val daysAway = intent.getIntExtra(EXTRA_DAYS_AWAY, 1)
        val bookingId = intent.getStringExtra(EXTRA_BOOKING_ID)
        ledgerKey = ReminderLedgerKey.decode(intent.getStringExtra(EXTRA_LEDGER_KEY))

        setContent {
            SamarohTheme {
                var chooserOpen by remember { mutableStateOf(false) }
                if (chooserOpen) {
                    SnoozeChooserDialog(
                        onPick = { preset -> snooze(preset) },
                        onDismiss = { chooserOpen = false },
                    )
                }
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        // 16dp sides (32dp top/bottom) leave the action row room to stay one
                        // row at large font + display size before its labels shrink.
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineMedium,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            // Payment/follow-up popups carry their question as a plain
                            // body (ADR-045); upcoming-event popups keep the "in N days"
                            // plural resolved here so it renders in the app locale.
                            text =
                                body
                                    ?: if (daysAway <= 0) {
                                        stringResource(R.string.booking_reminder_upcoming_today)
                                    } else {
                                        pluralStringResource(R.plurals.booking_reminder_upcoming_days, daysAway, daysAway)
                                    },
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                        ReminderActionRow(
                            // Snooze needs a ledger key; the Settings Test sample has none.
                            showSnooze = ledgerKey != null,
                            onDismiss = {
                                acknowledge()
                                finish()
                            },
                            onSnooze = {
                                stopLoop()
                                chooserOpen = true
                            },
                            onView = { openBooking(bookingId) },
                            modifier = Modifier.padding(top = 48.dp),
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Take over as THE alert (ADR-074): silence the paired notification's
        // insistent loop, then own the looping sound while the popup is visible.
        cancelPairedNotification()
        startLoop()
    }

    override fun onStop() {
        stopLoop()
        // Navigating away (home/back/screen-off) counts as seeing it (ADR-074) — and
        // therefore as acknowledging it (ADR-094), unless Snooze already recorded itself.
        if (isFinishing || !isChangingConfigurations) acknowledge()
        super.onStop()
    }

    /** Persists the ACK for this popup's key once; later calls are no-ops. */
    private fun acknowledge() {
        val key = ledgerKey ?: return
        if (ackHandled) return
        ackHandled = true
        val deps = reminderDeps(this) ?: return
        deps.snoozer().cancel(key)
        lifecycleScope.launch { deps.ledger().ack(key, fallbackKeepUntil = defaultKeepUntil(key)) }
    }

    /** Snooze (ADR-094): acked now + a one-shot re-fire at the preset; cancels this popup's notification. */
    private fun snooze(preset: SnoozePreset) {
        val key = ledgerKey ?: return
        ackHandled = true
        stopLoop()
        val deps = reminderDeps(this) ?: return
        lifecycleScope.launch {
            val fireAt = deps.snoozer().snooze(key, preset, keepUntil = defaultKeepUntil(key))
            cancelPairedNotification()
            Toast
                .makeText(
                    this@FullScreenReminderActivity,
                    SnoozeFormatting.untilLabel(this@FullScreenReminderActivity, fireAt, ZonedDateTime.now()),
                    Toast.LENGTH_SHORT,
                ).show()
            finish()
        }
    }

    /**
     * Cancels the notification this popup was launched from. The full-screen intent
     * path and the direct-activity path both post one; with FLAG_INSISTENT its sound
     * would keep looping BEHIND the popup — the popup replaces it entirely.
     */
    private fun cancelPairedNotification() {
        val tag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG) ?: return
        NotificationManagerCompat
            .from(this)
            .cancel(tag, intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0))
    }

    /** Starts the looping reminder sound unless already playing or DND asks for quiet. */
    private fun startLoop() {
        if (loopPlayer != null) return
        val filter =
            getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
                ?: NotificationManager.INTERRUPTION_FILTER_ALL
        if (!ReminderRepeatPolicy.shouldLoopInPopup(filter)) {
            Log.i(TAG, "reminder loop skipped: DND (filter=$filter)")
            return
        }
        val soundUri = ReminderSoundPolicy.effectiveSoundUri(intent.getStringExtra(EXTRA_SOUND_URI))
        loopPlayer =
            runCatching {
                MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    setDataSource(this@FullScreenReminderActivity, soundUri)
                    isLooping = true
                    prepare()
                    start()
                }
            }.onSuccess { Log.i(TAG, "reminder loop started: $soundUri") }
                .onFailure { Log.w(TAG, "reminder loop failed to start", it) }
                .getOrNull()
    }

    /** Stops + releases the looping sound; safe to call repeatedly. */
    private fun stopLoop() {
        loopPlayer?.let { player ->
            runCatching { player.stop() }
            player.release()
            Log.i(TAG, "reminder loop stopped")
        }
        loopPlayer = null
    }

    /**
     * View (ADR-098): the SAME target as tapping the notification body — the shell opens
     * this booking's card on the Booking tab. The popup already acked and cancelled its
     * paired notification, so the link carries the key only for the (idempotent) shell ack.
     */
    private fun openBooking(bookingId: String?) {
        stopLoop()
        acknowledge()
        val link =
            bookingId?.let {
                BookingDeepLink(
                    bookingId = it,
                    businessId = intent.getStringExtra(EXTRA_BUSINESS_ID),
                    ledgerKey = ledgerKey,
                    notificationTag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG),
                    notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0),
                )
            }
        val launch =
            if (link != null) {
                BookingDeepLinks.launchIntent(this, link)
            } else {
                packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        launch?.let(::startActivity)
        finish()
    }

    companion object {
        private const val TAG = "FullScreenReminder"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_BODY = "body"
        private const val EXTRA_DAYS_AWAY = "days_away"
        private const val EXTRA_SOUND_URI = "sound_uri"
        private const val EXTRA_NOTIFICATION_TAG = "notification_tag"
        private const val EXTRA_NOTIFICATION_ID = "notification_id"

        /** Upcoming-event popup: title + localized "in N days" line. */
        fun intent(
            context: Context,
            bookingId: String,
            title: String,
            daysAway: Int,
            soundUri: String? = null,
            notificationTag: String? = null,
            notificationId: Int = 0,
            ledgerKey: ReminderLedgerKey? = null,
            businessId: String? = null,
        ): Intent =
            Intent(context, FullScreenReminderActivity::class.java).apply {
                putExtra(EXTRA_BOOKING_ID, bookingId)
                putExtra(EXTRA_BUSINESS_ID, businessId)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DAYS_AWAY, daysAway)
                putExtra(EXTRA_SOUND_URI, soundUri)
                putExtra(EXTRA_NOTIFICATION_TAG, notificationTag)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(EXTRA_LEDGER_KEY, ledgerKey?.encode())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        /** Payment/follow-up popup (ADR-045): title + the reminder question as body. */
        fun intent(
            context: Context,
            bookingId: String,
            title: String,
            body: String,
            soundUri: String? = null,
            notificationTag: String? = null,
            notificationId: Int = 0,
            ledgerKey: ReminderLedgerKey? = null,
            businessId: String? = null,
        ): Intent =
            Intent(context, FullScreenReminderActivity::class.java).apply {
                putExtra(EXTRA_BOOKING_ID, bookingId)
                putExtra(EXTRA_BUSINESS_ID, businessId)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_BODY, body)
                putExtra(EXTRA_SOUND_URI, soundUri)
                putExtra(EXTRA_NOTIFICATION_TAG, notificationTag)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(EXTRA_LEDGER_KEY, ledgerKey?.encode())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }
}

/**
 * The popup's Dismiss / Snooze / View action row: equal-width buttons whose labels share
 * one size and shrink together to stay on one line at large font scales / long labels
 * ([FitButtonRow]). A plain `Row` let the first buttons take their full width and left
 * the last (View) a sliver, so its label wrapped onto several lines.
 */
@Composable
internal fun ReminderActionRow(
    showSnooze: Boolean,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit,
    onView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismiss = stringResource(R.string.booking_reminder_dismiss)
    val snooze = stringResource(R.string.booking_reminder_snooze)
    val view = stringResource(R.string.booking_reminder_view)
    FitButtonRow(
        modifier = modifier,
        buttons =
            listOfNotNull(
                FitButton(dismiss) { m, padding, label ->
                    OutlinedButton(
                        onClick = onDismiss,
                        contentPadding = padding,
                        modifier = m.testTag(REMINDER_ACTION_DISMISS_TAG),
                    ) { label() }
                },
                if (showSnooze) {
                    FitButton(snooze) { m, padding, label ->
                        OutlinedButton(
                            onClick = onSnooze,
                            contentPadding = padding,
                            modifier = m.testTag(REMINDER_ACTION_SNOOZE_TAG),
                        ) { label() }
                    }
                } else {
                    null
                },
                FitButton(view) { m, padding, label ->
                    Button(onClick = onView, contentPadding = padding, modifier = m.testTag(REMINDER_ACTION_VIEW_TAG)) { label() }
                },
            ),
    )
}

internal const val REMINDER_ACTION_DISMISS_TAG = "reminder_action_dismiss"
internal const val REMINDER_ACTION_SNOOZE_TAG = "reminder_action_snooze"
internal const val REMINDER_ACTION_VIEW_TAG = "reminder_action_view"
