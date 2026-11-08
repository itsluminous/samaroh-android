package com.itsluminous.samaroh.feature.booking.reminders

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.itsluminous.samaroh.core.data.settings.SettingsDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-device upcoming-reminder preferences (§4.1/§4.4), stored in the SHARED settings
 * DataStore (single Hilt-provided instance from `core:data` — two instances on the same
 * file crash at runtime) under the agreed keys so the Settings screen reads/writes the
 * SAME values:
 * - `booking_reminder_lead_days`: Set<String> of day counts (e.g. "1","3","7");
 * - `booking_reminder_style`: "notification" | "fullscreen" | "fullscreen_always";
 * - `booking_reminder_sound_uri`: ringtone uri for the full-screen style;
 * - `booking_pre_event_enabled`: Boolean, the "N minutes before the start time" reminder
 *   (ADR-111; default ON);
 * - `booking_pre_event_lead_minutes`: Int minutes before the start time (default 60).
 */
enum class ReminderStyle(
    val wire: String,
) {
    NOTIFICATION("notification"),

    /** Full-screen popup when the screen is locked/off; a banner otherwise (OS design). */
    FULLSCREEN("fullscreen"),

    /**
     * Takes over even while the device is unlocked/in use (ADR-072) — needs the
     * "display over other apps" grant (or the app foreground) for the direct start.
     */
    FULLSCREEN_ALWAYS("fullscreen_always"),
    ;

    companion object {
        /**
         * Wire-tolerant decode: the two original values map unchanged, the new
         * "fullscreen_always" decodes on updated builds, and anything unknown (a
         * FUTURE style, or "fullscreen_always" read by an OLDER build — where this
         * branch doesn't exist and the enum lookup misses) degrades to NOTIFICATION.
         */
        fun fromWire(value: String?): ReminderStyle = entries.firstOrNull { it.wire == value } ?: NOTIFICATION
    }
}

data class UpcomingReminderPrefs(
    val leadDays: Set<Int>,
    val style: ReminderStyle,
    val soundUri: String?,
    /** Pre-event reminder (ADR-111): fires [preEventLeadMinutes] before a timed booking's start. */
    val preEventEnabled: Boolean = DEFAULT_PRE_EVENT_ENABLED,
    val preEventLeadMinutes: Int = DEFAULT_PRE_EVENT_LEAD_MINUTES,
) {
    companion object {
        const val DEFAULT_PRE_EVENT_ENABLED = true
        const val DEFAULT_PRE_EVENT_LEAD_MINUTES = 60

        /** Default: remind 1 day before, as a simple notification (§4.1); 1 h before a timed start (ADR-111). */
        val DEFAULT = UpcomingReminderPrefs(leadDays = setOf(1), style = ReminderStyle.NOTIFICATION, soundUri = null)
    }
}

@Singleton
class BookingReminderPrefs
    @Inject
    constructor(
        @SettingsDataStore private val dataStore: DataStore<Preferences>,
    ) {
        private val leadDaysKey = stringSetPreferencesKey("booking_reminder_lead_days")
        private val styleKey = stringPreferencesKey("booking_reminder_style")
        private val soundUriKey = stringPreferencesKey("booking_reminder_sound_uri")
        private val preEventEnabledKey = booleanPreferencesKey("booking_pre_event_enabled")
        private val preEventLeadKey = intPreferencesKey("booking_pre_event_lead_minutes")

        val prefs: Flow<UpcomingReminderPrefs> =
            dataStore.data.map { store ->
                UpcomingReminderPrefs(
                    leadDays =
                        store[leadDaysKey]
                            ?.mapNotNull { it.toIntOrNull() }
                            ?.toSet()
                            ?: UpcomingReminderPrefs.DEFAULT.leadDays,
                    style = ReminderStyle.fromWire(store[styleKey]),
                    soundUri = store[soundUriKey]?.ifBlank { null },
                    preEventEnabled = store[preEventEnabledKey] ?: UpcomingReminderPrefs.DEFAULT_PRE_EVENT_ENABLED,
                    preEventLeadMinutes =
                        store[preEventLeadKey]
                            ?.takeIf { it > 0 }
                            ?: UpcomingReminderPrefs.DEFAULT_PRE_EVENT_LEAD_MINUTES,
                )
            }

        suspend fun current(): UpcomingReminderPrefs = prefs.first()

        /**
         * Exact-alarm rationale state (ADR-111). The engine raises [exactPromptPending]
         * when it had to arm a pre-event alarm INEXACTLY (Android 12+ grant missing) for
         * a timed booking inside the planning horizon — i.e. the permission is now
         * actually needed — and clears it once exact alarms are permitted. The in-app
         * prompt host shows the rationale dialog ONCE per device (then
         * [markExactPromptShown]); Settings → Booking reminders keeps offering the fix.
         */
        val exactPromptPending: Flow<Boolean> = dataStore.data.map { it[EXACT_PROMPT_PENDING] ?: false }

        val exactPromptShown: Flow<Boolean> = dataStore.data.map { it[EXACT_PROMPT_SHOWN] ?: false }

        suspend fun setExactPromptPending(pending: Boolean) {
            if (dataStore.data.first()[EXACT_PROMPT_PENDING] == pending) return
            dataStore.edit { it[EXACT_PROMPT_PENDING] = pending }
        }

        suspend fun markExactPromptShown() {
            dataStore.edit { it[EXACT_PROMPT_SHOWN] = true }
        }

        companion object {
            val EXACT_PROMPT_PENDING = booleanPreferencesKey("booking_pre_event_exact_prompt_pending")
            val EXACT_PROMPT_SHOWN = booleanPreferencesKey("booking_pre_event_exact_prompt_shown")
        }
    }
