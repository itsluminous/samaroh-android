package com.itsluminous.samaroh.feature.booking.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.itsluminous.samaroh.core.i18n.AmountFormatter
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.PaymentReminder
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds and posts the booking notifications (§4.1). Notifications are best-effort —
 * the in-app Pending-confirmations card is the reliable path; posting silently no-ops
 * when POST_NOTIFICATIONS is denied (§6: every permission optional).
 */
@Singleton
class BookingNotifier
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val takeover: FullScreenTakeover,
    ) {
        companion object {
            const val CHANNEL_PAYMENT = "booking_payment_reminders"
            const val CHANNEL_UPCOMING = "booking_upcoming_reminders"
            const val PAYMENT_NOTIFICATION_TAG = "booking_payment"
            const val UPCOMING_NOTIFICATION_TAG = "booking_upcoming"

            /** Pre-event notification id (ADR-111) — distinct from the upcoming reminder's `bookingId.hashCode()`. */
            fun preEventNotificationId(bookingId: String): Int = PreEventReminderAlarmReceiver.requestCode(bookingId)
        }

        private fun canNotify(): Boolean =
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

        /**
         * Channels are immutable after creation, so a user-chosen sound gets its own
         * channel id (standard workaround for per-setting sounds), and the ADR-073
         * default-sound change ships as the `_v2` generation: the base channel now
         * carries the SYSTEM DEFAULT notification sound EXPLICITLY (an unset
         * preference means "system default", never silence), and retired pre-v2
         * channels are deleted so system settings list only live ones. Payment and
         * follow-up reminders share the payment channel; [fullScreenSoundUri] (the
         * RESOLVED sound, never null for a full-screen post) only exists for the
         * full-screen (alarm) styles, which carry the user-picked ringtone (ADR-045).
         */
        private fun ensurePaymentChannel(fullScreenSoundUri: String? = null): String =
            ensureChannel(
                base = CHANNEL_PAYMENT,
                nameRes = R.string.booking_reminder_channel_payment,
                descriptionRes = R.string.booking_reminder_channel_payment_desc,
                fullScreenSoundUri = fullScreenSoundUri,
            )

        /** Upcoming-reminder channel — same v2 generation + sound rules as the payment one. */
        private fun ensureUpcomingChannel(fullScreenSoundUri: String?): String =
            ensureChannel(
                base = CHANNEL_UPCOMING,
                nameRes = R.string.booking_reminder_channel_upcoming,
                descriptionRes = R.string.booking_reminder_channel_upcoming_desc,
                fullScreenSoundUri = fullScreenSoundUri,
            )

        private fun ensureChannel(
            base: String,
            nameRes: Int,
            descriptionRes: Int,
            fullScreenSoundUri: String?,
        ): String {
            val id = ReminderSoundPolicy.channelId(base, fullScreenSoundUri)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return id
            ReminderSoundPolicy.deleteLegacyChannels(manager, CHANNEL_PAYMENT, CHANNEL_UPCOMING)
            manager.createNotificationChannel(
                NotificationChannel(
                    id,
                    context.getString(nameRes),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = context.getString(descriptionRes)
                    if (fullScreenSoundUri != null) {
                        // Full-screen (alarm) styles: the resolved sound on the alarm stream.
                        setSound(
                            Uri.parse(fullScreenSoundUri),
                            AudioAttributes
                                .Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .build(),
                        )
                    } else {
                        // Plain notifications: the system default, explicit (ADR-073).
                        setSound(
                            ReminderSoundPolicy.effectiveSoundUri(null),
                            AudioAttributes
                                .Builder()
                                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build(),
                        )
                    }
                },
            )
            return id
        }

        /**
         * "Did {customer} pay ₹{due} for {event}?" with Yes-full / Partial… / Not-yet
         * actions (§4.1). Honors the user-selected reminder style (ADR-045): with the
         * FULLSCREEN style the notification carries a full-screen intent (and the
         * chosen alarm sound), so it takes over a locked/off screen exactly like the
         * upcoming-event popup; the OS shows it as a heads-up while the device is in
         * use, and silently demotes it when the Android 14+ grant is off. Full-screen
         * styles repeat their sound until acknowledged (ADR-074).
         */
        @SuppressLint("MissingPermission") // guarded by canNotify()
        fun postPaymentReminder(
            reminder: PaymentReminder,
            booking: Booking,
            eventLabel: String,
            duePaise: Long,
            style: ReminderStyle,
            soundUri: String?,
            ledgerKey: ReminderLedgerKey? = null,
        ) {
            if (!canNotify()) return
            val path = takeover.pathFor(style)
            val fullScreen = path != FullScreenLaunchPolicy.LaunchPath.NOTIFICATION_ONLY
            val fullScreenSound =
                if (fullScreen) ReminderSoundPolicy.effectiveSoundUri(soundUri).toString() else null
            val channel = ensurePaymentChannel(fullScreenSoundUri = fullScreenSound)

            val question =
                context.getString(
                    R.string.booking_reminder_payment_question,
                    booking.customerName,
                    // Never masked: only members who may view amounts receive this (ADR-097).
                    AmountFormatter.format(duePaise),
                    eventLabel,
                )

            fun actionIntent(action: String): PendingIntent =
                PendingIntent.getBroadcast(
                    context,
                    (reminder.id + action).hashCode(),
                    Intent(context, PaymentReminderActionReceiver::class.java).apply {
                        this.action = action
                        putExtra(PaymentReminderActionReceiver.EXTRA_REMINDER_ID, reminder.id)
                        putExtra(PaymentReminderActionReceiver.EXTRA_BOOKING_ID, booking.id)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val popupIntent =
                FullScreenReminderActivity.intent(
                    context,
                    booking.id,
                    context.getString(R.string.booking_reminder_payment_title),
                    question,
                    soundUri = fullScreenSound,
                    notificationTag = PAYMENT_NOTIFICATION_TAG,
                    notificationId = reminder.id.hashCode(),
                    ledgerKey = ledgerKey,
                    businessId = booking.businessId,
                )
            val openBooking =
                openBookingIntent(booking.id, booking.businessId, ledgerKey, PAYMENT_NOTIFICATION_TAG, reminder.id.hashCode())
            // Three actions is the platform cap: Yes-full / Partial… / Not-yet stay —
            // "Not yet" IS this reminder's snooze (re-chains at +7 days); the popup
            // path still offers the short-term Snooze chooser (ADR-094).
            val notification =
                NotificationCompat
                    .Builder(context, channel)
                    .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                    .setContentTitle(context.getString(R.string.booking_reminder_payment_title))
                    .setContentText(question)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(question))
                    .setContentIntent(openBooking)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true) // a re-post (snooze re-fire) updates silently (ADR-024)
                    .applyAck(ledgerKey)
                    .addAction(
                        0,
                        context.getString(R.string.booking_reminder_action_yes_full),
                        actionIntent(PaymentReminderActionReceiver.ACTION_YES_FULL),
                    ).addAction(
                        0,
                        context.getString(R.string.booking_reminder_action_partial),
                        // Partial… opens the booking card (Record payment lives there);
                        // an action tap does not auto-cancel, so the open path acks + clears.
                        openBooking,
                    ).addAction(
                        0,
                        context.getString(R.string.booking_reminder_action_not_yet),
                        actionIntent(PaymentReminderActionReceiver.ACTION_NOT_YET),
                    ).applyFullScreenStyle(
                        enabled = fullScreen,
                        popupIntent = popupIntent,
                        requestCode = reminder.id.hashCode(),
                    ).build()
                    .applyInsistent(ReminderRepeatPolicy.insistent(style))

            NotificationManagerCompat.from(context).notify(PAYMENT_NOTIFICATION_TAG, reminder.id.hashCode(), notification)
            if (path == FullScreenLaunchPolicy.LaunchPath.DIRECT_ACTIVITY) {
                // ALWAYS style (ADR-072): take over even on an unlocked, in-use device.
                takeover.launch(popupIntent)
            }
        }

        fun cancelPaymentReminder(reminderId: String) {
            NotificationManagerCompat.from(context).cancel(PAYMENT_NOTIFICATION_TAG, reminderId.hashCode())
        }

        /**
         * "Follow up with {customer} about {event}" for a tentative booking (ADR-020).
         * Tap opens the app on the booking; Confirm/Cancel/Snooze live on the in-app
         * follow-up card — the reliable path, like payment confirmations. Honors the
         * selected reminder style like every other reminder kind (ADR-045).
         */
        @SuppressLint("MissingPermission") // guarded by canNotify()
        fun postFollowUpReminder(
            reminder: PaymentReminder,
            booking: Booking,
            eventLabel: String,
            style: ReminderStyle,
            soundUri: String?,
            ledgerKey: ReminderLedgerKey? = null,
        ) {
            if (!canNotify()) return
            val path = takeover.pathFor(style)
            val fullScreen = path != FullScreenLaunchPolicy.LaunchPath.NOTIFICATION_ONLY
            val fullScreenSound =
                if (fullScreen) ReminderSoundPolicy.effectiveSoundUri(soundUri).toString() else null
            val channel = ensurePaymentChannel(fullScreenSoundUri = fullScreenSound)
            val question =
                context.getString(
                    R.string.booking_reminder_follow_up_question,
                    booking.customerName,
                    eventLabel,
                )
            val popupIntent =
                FullScreenReminderActivity.intent(
                    context,
                    booking.id,
                    context.getString(R.string.booking_reminder_follow_up_title),
                    question,
                    soundUri = fullScreenSound,
                    notificationTag = PAYMENT_NOTIFICATION_TAG,
                    notificationId = reminder.id.hashCode(),
                    ledgerKey = ledgerKey,
                    businessId = booking.businessId,
                )
            val notification =
                NotificationCompat
                    .Builder(context, channel)
                    .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                    .setContentTitle(context.getString(R.string.booking_reminder_follow_up_title))
                    .setContentText(question)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(question))
                    .setContentIntent(
                        openBookingIntent(booking.id, booking.businessId, ledgerKey, PAYMENT_NOTIFICATION_TAG, reminder.id.hashCode()),
                    ).setAutoCancel(true)
                    .setOnlyAlertOnce(true) // a re-post (snooze re-fire) updates silently (ADR-024)
                    .applyAck(ledgerKey)
                    .applySnoozeAction(ledgerKey, PAYMENT_NOTIFICATION_TAG, reminder.id.hashCode())
                    .applyFullScreenStyle(
                        enabled = fullScreen,
                        popupIntent = popupIntent,
                        requestCode = reminder.id.hashCode(),
                    ).build()
                    .applyInsistent(ReminderRepeatPolicy.insistent(style))
            NotificationManagerCompat.from(context).notify(PAYMENT_NOTIFICATION_TAG, reminder.id.hashCode(), notification)
            if (path == FullScreenLaunchPolicy.LaunchPath.DIRECT_ACTIVITY) {
                takeover.launch(popupIntent)
            }
        }

        /** Simple upcoming-event notification: title line + "in {n} days" (§4.1). */
        @SuppressLint("MissingPermission") // guarded by canNotify()
        fun postUpcomingReminder(
            bookingId: String,
            title: String,
            daysAway: Int,
            ledgerKey: ReminderLedgerKey? = null,
            businessId: String? = null,
        ) {
            if (!canNotify()) return
            val notification =
                NotificationCompat
                    .Builder(context, ensureUpcomingChannel(fullScreenSoundUri = null))
                    .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                    .setContentTitle(title)
                    .setContentText(daysAwayText(daysAway))
                    .setContentIntent(openBookingIntent(bookingId, businessId, ledgerKey, UPCOMING_NOTIFICATION_TAG, bookingId.hashCode()))
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true) // a re-post (snooze re-fire) updates silently (ADR-024)
                    .applyAck(ledgerKey)
                    .applySnoozeAction(ledgerKey, UPCOMING_NOTIFICATION_TAG, bookingId.hashCode())
                    .build()
            NotificationManagerCompat.from(context).notify(UPCOMING_NOTIFICATION_TAG, bookingId.hashCode(), notification)
        }

        /**
         * Full-screen (alarm-style) upcoming reminder with the configured sound — posted
         * by the exact-alarm receiver when a full-screen style is selected (§4.1). With
         * the ALWAYS style (ADR-072) and an available launch exemption (overlay grant or
         * app foreground), the popup activity is ALSO started directly so it takes over
         * even on an unlocked, in-use device; the notification still posts for sound,
         * the shade record and the locked-screen takeover (singleInstance dedups).
         * The sound repeats until acknowledged (ADR-074): the notification loops via
         * FLAG_INSISTENT, and the popup — when shown — takes the loop over itself.
         */
        @SuppressLint("MissingPermission") // guarded by canNotify()
        fun postFullScreenUpcomingReminder(
            bookingId: String,
            title: String,
            daysAway: Int,
            soundUri: String?,
            style: ReminderStyle = ReminderStyle.FULLSCREEN,
            ledgerKey: ReminderLedgerKey? = null,
            businessId: String? = null,
        ) {
            if (!canNotify()) return
            val effectiveSound = ReminderSoundPolicy.effectiveSoundUri(soundUri).toString()
            val activityIntent =
                FullScreenReminderActivity.intent(
                    context,
                    bookingId,
                    title,
                    daysAway,
                    soundUri = effectiveSound,
                    notificationTag = UPCOMING_NOTIFICATION_TAG,
                    notificationId = bookingId.hashCode(),
                    ledgerKey = ledgerKey,
                    businessId = businessId,
                )
            val fullScreenIntent =
                PendingIntent.getActivity(
                    context,
                    bookingId.hashCode(),
                    activityIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val notification =
                NotificationCompat
                    .Builder(context, ensureUpcomingChannel(effectiveSound))
                    .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                    .setContentTitle(title)
                    .setContentText(daysAwayText(daysAway))
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setContentIntent(openBookingIntent(bookingId, businessId, ledgerKey, UPCOMING_NOTIFICATION_TAG, bookingId.hashCode()))
                    .setAutoCancel(true)
                    .applyAck(ledgerKey)
                    .applySnoozeAction(ledgerKey, UPCOMING_NOTIFICATION_TAG, bookingId.hashCode())
                    .setFullScreenIntent(fullScreenIntent, true)
                    .build()
                    .applyInsistent(ReminderRepeatPolicy.insistent(style))
            NotificationManagerCompat.from(context).notify(UPCOMING_NOTIFICATION_TAG, bookingId.hashCode(), notification)
            if (takeover.pathFor(style) == FullScreenLaunchPolicy.LaunchPath.DIRECT_ACTIVITY) {
                takeover.launch(activityIntent)
            }
        }

        /**
         * Pre-event reminder (ADR-111): "{event} - {customer}" / "Starts at {time}", rung by
         * [PreEventReminderAlarmReceiver] at `start − lead`. Travels the SAME style
         * pipeline as the upcoming-event reminder — plain notification, or the alarm-style
         * full-screen notification (+ direct takeover for the ALWAYS style) — on the
         * upcoming channel, with its own notification id so it can sit in the shade next
         * to the same booking's "in N days" reminder.
         */
        @SuppressLint("MissingPermission") // guarded by canNotify()
        fun postPreEventReminder(
            bookingId: String,
            title: String,
            body: String,
            soundUri: String?,
            style: ReminderStyle,
            ledgerKey: ReminderLedgerKey.PreEvent,
            businessId: String?,
        ) {
            if (!canNotify()) return
            val notificationId = preEventNotificationId(bookingId)
            val path = takeover.pathFor(style)
            val fullScreen = path != FullScreenLaunchPolicy.LaunchPath.NOTIFICATION_ONLY
            val fullScreenSound = if (fullScreen) ReminderSoundPolicy.effectiveSoundUri(soundUri).toString() else null
            val popupIntent =
                FullScreenReminderActivity.intent(
                    context,
                    bookingId,
                    title,
                    body,
                    soundUri = fullScreenSound,
                    notificationTag = UPCOMING_NOTIFICATION_TAG,
                    notificationId = notificationId,
                    ledgerKey = ledgerKey,
                    businessId = businessId,
                )
            val notification =
                NotificationCompat
                    .Builder(context, ensureUpcomingChannel(fullScreenSound))
                    .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setContentIntent(openBookingIntent(bookingId, businessId, ledgerKey, UPCOMING_NOTIFICATION_TAG, notificationId))
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true) // a re-post (snooze re-fire) updates silently (ADR-024)
                    .applyAck(ledgerKey)
                    .applySnoozeAction(ledgerKey, UPCOMING_NOTIFICATION_TAG, notificationId)
                    .applyFullScreenStyle(enabled = fullScreen, popupIntent = popupIntent, requestCode = notificationId)
                    .build()
                    .applyInsistent(ReminderRepeatPolicy.insistent(style))
            NotificationManagerCompat.from(context).notify(UPCOMING_NOTIFICATION_TAG, notificationId, notification)
            if (path == FullScreenLaunchPolicy.LaunchPath.DIRECT_ACTIVITY) {
                takeover.launch(popupIntent)
            }
        }

        fun cancelPreEventReminder(bookingId: String) {
            NotificationManagerCompat.from(context).cancel(UPCOMING_NOTIFICATION_TAG, preEventNotificationId(bookingId))
        }

        /** "in N days" — or "Today" when a snoozed reminder re-fires on the event day (ADR-094). */
        fun daysAwayText(daysAway: Int): String =
            if (daysAway <= 0) {
                context.getString(R.string.booking_reminder_upcoming_today)
            } else {
                context.resources.getQuantityString(R.plurals.booking_reminder_upcoming_days, daysAway, daysAway)
            }

        /**
         * Swipe-dismiss / clear-all / tap = acknowledged (ADR-094): the deleteIntent
         * marks the ledger key ACKED so no later planning pass re-posts this reminder.
         */
        private fun NotificationCompat.Builder.applyAck(ledgerKey: ReminderLedgerKey?): NotificationCompat.Builder {
            if (ledgerKey == null) return this
            val wire = ledgerKey.encode()
            return setDeleteIntent(
                PendingIntent.getBroadcast(
                    context,
                    (wire + ReminderAckReceiver.ACTION_ACK).hashCode(),
                    Intent(context, ReminderAckReceiver::class.java).apply {
                        action = ReminderAckReceiver.ACTION_ACK
                        putExtra(EXTRA_LEDGER_KEY, wire)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }

        /** Snooze action → the lightweight preset chooser dialog activity (ADR-094). */
        private fun NotificationCompat.Builder.applySnoozeAction(
            ledgerKey: ReminderLedgerKey?,
            notificationTag: String,
            notificationId: Int,
        ): NotificationCompat.Builder {
            if (ledgerKey == null) return this
            val wire = ledgerKey.encode()
            return addAction(
                0,
                context.getString(R.string.booking_reminder_snooze),
                PendingIntent.getActivity(
                    context,
                    (wire + SnoozeChooserActivity.ACTION_CHOOSE).hashCode(),
                    SnoozeChooserActivity.intent(context, ledgerKey, notificationTag, notificationId),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }

        /**
         * Adds the alarm-style full-screen treatment to a reminder notification
         * (ADR-045): a full-screen intent launching [FullScreenReminderActivity] via
         * [popupIntent], MAX priority and the ALARM category. The OS decides what
         * actually happens: full takeover on a locked/off screen, a heads-up banner
         * while the device is in use, and a silent demotion to a plain notification
         * when the Android 14+ full-screen-intent grant is off.
         */
        private fun NotificationCompat.Builder.applyFullScreenStyle(
            enabled: Boolean,
            popupIntent: Intent,
            requestCode: Int,
        ): NotificationCompat.Builder {
            if (!enabled) return this
            val fullScreenIntent =
                PendingIntent.getActivity(
                    context,
                    requestCode,
                    popupIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            return setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(fullScreenIntent, true)
        }

        /**
         * Repeat-until-acknowledged (ADR-074): loops the channel sound until the
         * notification is dismissed or opened. Applied for the full-screen styles only.
         */
        private fun Notification.applyInsistent(enabled: Boolean): Notification =
            apply { if (enabled) flags = flags or Notification.FLAG_INSISTENT }

        /**
         * Tap target of every reminder (ADR-098): opens the app on THIS booking's card —
         * the same [BookingDeepLink] the full-screen popup's View button sends. The
         * notification tag/id ride along so an action tap (no auto-cancel) can clear it.
         */
        private fun openBookingIntent(
            bookingId: String,
            businessId: String?,
            ledgerKey: ReminderLedgerKey?,
            notificationTag: String,
            notificationId: Int,
        ): PendingIntent =
            BookingDeepLinks.pendingIntent(
                context,
                BookingDeepLink(
                    bookingId = bookingId,
                    businessId = businessId,
                    ledgerKey = ledgerKey,
                    notificationTag = notificationTag,
                    notificationId = notificationId,
                ),
            )
    }
