package com.itsluminous.samaroh.feature.menu.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.itsluminous.samaroh.core.data.settings.SettingsDataStore
import com.itsluminous.samaroh.core.designsystem.component.CalendarDayCrossfade
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Theme selection (§4.4): System / Light / Dark. */
enum class ThemeMode(
    val wire: String,
) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        fun fromWire(value: String?): ThemeMode = entries.firstOrNull { it.wire == value } ?: SYSTEM
    }
}

/** Upcoming-booking reminder style (§4.1/§4.4). Wire values are the DataStore contract. */
enum class ReminderStyle(
    val wire: String,
) {
    /** A normal banner notification only. */
    NOTIFICATION("notification"),

    /** Full-screen popup on a locked/off screen; a banner otherwise (OS design). */
    FULLSCREEN("fullscreen"),

    /**
     * Takes over even while the phone is unlocked/in use (ADR-072). Needs the
     * "display over other apps" grant for the direct launch when the app is background.
     */
    FULLSCREEN_ALWAYS("fullscreen_always"),
    ;

    companion object {
        /**
         * Wire-tolerant: the two original stored values decode unchanged; anything
         * unknown (a future style, or the new value read by an older build where the
         * entry doesn't exist) degrades to NOTIFICATION.
         */
        fun fromWire(value: String?): ReminderStyle = entries.firstOrNull { it.wire == value } ?: NOTIFICATION
    }
}

/** Device-local settings snapshot (§4.4 "Stored per device in DataStore"). */
data class DeviceSettings(
    val themeMode: ThemeMode,
    val dynamicColor: Boolean,
    /** Days before an event to remind, e.g. {1, 3, 7} — sorted ascending. */
    val reminderLeadDays: Set<Int>,
    val reminderStyle: ReminderStyle,
    /** Ringtone URI for the full-screen popup, or null for the system default. */
    val reminderSoundUri: String?,
    /** Pre-event reminder (ADR-111): N minutes before a timed booking's start; on by default. */
    val preEventReminderEnabled: Boolean,
    val preEventLeadMinutes: Int,
    /** Booking-form optional fields (ADR-020): deposit hidden by default. */
    val bookingFormShowDeposit: Boolean,
    val bookingFormShowSource: Boolean,
    val bookingFormShowTimes: Boolean,
    /** Watermark opacity of day-cell event icons on the booking calendar (0.15–0.9). */
    val bookingCalendarIconAlpha: Float,
)

/**
 * The device-settings DataStore (preferences file `"settings"`).
 *
 * CONTRACT (shared with `feature:booking`'s reminder engine — keys are frozen):
 * - `booking_reminder_lead_days`: Set<String> of day counts
 * - `booking_reminder_style`: String — `notification` | `fullscreen` | `fullscreen_always`
 * - `booking_reminder_sound_uri`: String — ringtone URI
 * - `booking_pre_event_enabled`: Boolean — "N minutes before the start time" reminder (ADR-111)
 * - `booking_pre_event_lead_minutes`: Int — the N
 *
 * Theme keys (`theme_mode`, `dynamic_color`) are menu-owned.
 */
@Singleton
class SettingsPreferencesDataSource
    @Inject
    constructor(
        @SettingsDataStore private val dataStore: DataStore<Preferences>,
    ) {
        val settings: Flow<DeviceSettings> =
            dataStore.data.map { prefs ->
                DeviceSettings(
                    themeMode = ThemeMode.fromWire(prefs[KEY_THEME_MODE]),
                    dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: true,
                    reminderLeadDays =
                        prefs[KEY_REMINDER_LEAD_DAYS]
                            ?.mapNotNull(String::toIntOrNull)
                            ?.toSortedSet()
                            ?: DEFAULT_LEAD_DAYS,
                    reminderStyle = ReminderStyle.fromWire(prefs[KEY_REMINDER_STYLE]),
                    reminderSoundUri = prefs[KEY_REMINDER_SOUND_URI]?.ifEmpty { null },
                    preEventReminderEnabled = prefs[KEY_PRE_EVENT_ENABLED] ?: DEFAULT_PRE_EVENT_ENABLED,
                    preEventLeadMinutes = prefs[KEY_PRE_EVENT_LEAD_MINUTES]?.takeIf { it > 0 } ?: DEFAULT_PRE_EVENT_LEAD_MINUTES,
                    bookingFormShowDeposit = prefs[KEY_BOOKING_FORM_SHOW_DEPOSIT] ?: false,
                    bookingFormShowSource = prefs[KEY_BOOKING_FORM_SHOW_SOURCE] ?: true,
                    bookingFormShowTimes = prefs[KEY_BOOKING_FORM_SHOW_TIMES] ?: true,
                    bookingCalendarIconAlpha =
                        (prefs[KEY_BOOKING_CALENDAR_ICON_ALPHA] ?: DEFAULT_CALENDAR_ICON_ALPHA)
                            .coerceIn(CALENDAR_ICON_ALPHA_MIN, CALENDAR_ICON_ALPHA_MAX),
                )
            }

        suspend fun setThemeMode(mode: ThemeMode) {
            dataStore.edit { it[KEY_THEME_MODE] = mode.wire }
        }

        suspend fun setDynamicColor(enabled: Boolean) {
            dataStore.edit { it[KEY_DYNAMIC_COLOR] = enabled }
        }

        suspend fun setReminderLeadDays(days: Set<Int>) {
            dataStore.edit { it[KEY_REMINDER_LEAD_DAYS] = days.map(Int::toString).toSet() }
        }

        suspend fun setReminderStyle(style: ReminderStyle) {
            dataStore.edit { it[KEY_REMINDER_STYLE] = style.wire }
        }

        suspend fun setReminderSoundUri(uri: String?) {
            dataStore.edit { prefs ->
                if (uri.isNullOrEmpty()) prefs.remove(KEY_REMINDER_SOUND_URI) else prefs[KEY_REMINDER_SOUND_URI] = uri
            }
        }

        suspend fun setPreEventReminderEnabled(enabled: Boolean) {
            dataStore.edit { it[KEY_PRE_EVENT_ENABLED] = enabled }
        }

        suspend fun setPreEventLeadMinutes(minutes: Int) {
            dataStore.edit { it[KEY_PRE_EVENT_LEAD_MINUTES] = minutes }
        }

        suspend fun setBookingFormShowDeposit(show: Boolean) {
            dataStore.edit { it[KEY_BOOKING_FORM_SHOW_DEPOSIT] = show }
        }

        suspend fun setBookingFormShowSource(show: Boolean) {
            dataStore.edit { it[KEY_BOOKING_FORM_SHOW_SOURCE] = show }
        }

        suspend fun setBookingFormShowTimes(show: Boolean) {
            dataStore.edit { it[KEY_BOOKING_FORM_SHOW_TIMES] = show }
        }

        suspend fun setBookingCalendarIconAlpha(alpha: Float) {
            dataStore.edit {
                it[KEY_BOOKING_CALENDAR_ICON_ALPHA] = alpha.coerceIn(CALENDAR_ICON_ALPHA_MIN, CALENDAR_ICON_ALPHA_MAX)
            }
        }

        companion object {
            /** DataStore preferences file name — the cross-feature contract. */
            const val FILE_NAME = "settings"

            val KEY_REMINDER_LEAD_DAYS = stringSetPreferencesKey("booking_reminder_lead_days")
            val KEY_REMINDER_STYLE = stringPreferencesKey("booking_reminder_style")
            val KEY_REMINDER_SOUND_URI = stringPreferencesKey("booking_reminder_sound_uri")
            val KEY_PRE_EVENT_ENABLED = booleanPreferencesKey("booking_pre_event_enabled")
            val KEY_PRE_EVENT_LEAD_MINUTES = intPreferencesKey("booking_pre_event_lead_minutes")
            val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
            val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")

            // Booking-form field visibility (ADR-020) — read by feature:booking's form.
            val KEY_BOOKING_FORM_SHOW_DEPOSIT = booleanPreferencesKey("booking_form_show_security_deposit")
            val KEY_BOOKING_FORM_SHOW_SOURCE = booleanPreferencesKey("booking_form_show_source")
            val KEY_BOOKING_FORM_SHOW_TIMES = booleanPreferencesKey("booking_form_show_times")

            // Calendar-icon watermark opacity — read by feature:booking's day cells.
            val KEY_BOOKING_CALENDAR_ICON_ALPHA = floatPreferencesKey("booking_calendar_icon_alpha")

            val DEFAULT_LEAD_DAYS: Set<Int> = sortedSetOf(1, 3)

            /** ADR-111: on by default, 1 hour before — the owner's requested default. */
            const val DEFAULT_PRE_EVENT_ENABLED = true
            const val DEFAULT_PRE_EVENT_LEAD_MINUTES = 60

            /** Settings chips for the pre-event lead (minutes); Custom… accepts 1..[MAX_PRE_EVENT_LEAD_MINUTES]. */
            val PRE_EVENT_LEAD_PRESETS: List<Int> = listOf(15, 30, 60, 120, 180)
            const val MAX_PRE_EVENT_LEAD_MINUTES = 24 * 60

            /** Default (original watermark look): below the crossfade's date-fade start. */
            const val DEFAULT_CALENDAR_ICON_ALPHA = CalendarDayCrossfade.SLIDER_DEFAULT

            /** Slider bounds — the date ↔ icon crossfade mapping lives in [CalendarDayCrossfade]. */
            const val CALENDAR_ICON_ALPHA_MIN = CalendarDayCrossfade.SLIDER_MIN
            const val CALENDAR_ICON_ALPHA_MAX = CalendarDayCrossfade.SLIDER_MAX
        }
    }
