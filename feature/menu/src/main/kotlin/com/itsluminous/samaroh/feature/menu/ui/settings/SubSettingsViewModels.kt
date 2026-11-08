package com.itsluminous.samaroh.feature.menu.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.itsluminous.samaroh.core.data.reminders.ReminderTestFirer
import com.itsluminous.samaroh.core.data.sync.SyncAuthState
import com.itsluminous.samaroh.core.data.sync.SyncConflictEntry
import com.itsluminous.samaroh.core.data.sync.SyncStatus
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.feature.menu.data.ReminderStyle
import com.itsluminous.samaroh.feature.menu.data.SettingsPreferencesDataSource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Booking-reminder preferences screen (§4.4: lead times, style, sound). */
@HiltViewModel
class ReminderSettingsViewModel
    @Inject
    constructor(
        private val preferences: SettingsPreferencesDataSource,
        private val reminderTestFirer: ReminderTestFirer,
    ) : ViewModel() {
        val settings =
            preferences.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

        /**
         * Fires a SAMPLE reminder through the real reminder pipeline with the chosen
         * style + sound (ADR-045). The screen gates this behind the full-screen-intent
         * check — a missing grant surfaces the fix-it dialog instead of a silently
         * demoted test.
         */
        fun fireTestReminder() {
            viewModelScope.launch { reminderTestFirer.fireSample() }
        }

        fun toggleLeadDay(day: Int) {
            viewModelScope.launch {
                val current = preferences.settings.first().reminderLeadDays
                val updated = if (day in current) current - day else current + day
                // At least one lead time must stay selected — reminders can't be "on with no time".
                if (updated.isNotEmpty()) preferences.setReminderLeadDays(updated)
            }
        }

        fun addCustomLeadDay(day: Int) {
            if (day < 1) return
            viewModelScope.launch {
                val current = preferences.settings.first().reminderLeadDays
                preferences.setReminderLeadDays(current + day)
            }
        }

        fun setStyle(style: ReminderStyle) {
            viewModelScope.launch { preferences.setReminderStyle(style) }
        }

        /** Pre-event reminder on/off (ADR-111) — per device like every other reminder pref. */
        fun setPreEventReminderEnabled(enabled: Boolean) {
            viewModelScope.launch { preferences.setPreEventReminderEnabled(enabled) }
        }

        /** Lead minutes before the start time; out-of-range values are ignored (1..24 h). */
        fun setPreEventLeadMinutes(minutes: Int) {
            if (minutes < 1 || minutes > SettingsPreferencesDataSource.MAX_PRE_EVENT_LEAD_MINUTES) return
            viewModelScope.launch { preferences.setPreEventLeadMinutes(minutes) }
        }

        fun setSoundUri(uri: String?) {
            viewModelScope.launch { preferences.setReminderSoundUri(uri) }
        }
    }

/** One queued change resolved for display: human line + technical detail on expand. */
data class PendingSyncRow(
    val outboxId: Long,
    val display: SyncEntryDisplay,
    val entityType: String,
    val operationWire: String,
    val entityId: String,
    val queuedAt: java.time.Instant,
)

/** One failed sync item resolved for display; keeps its sanitized error message. */
data class SyncErrorRow(
    val outboxId: Long,
    val display: SyncEntryDisplay,
    val message: String,
    val entityType: String,
    val operationWire: String,
    val entityId: String,
)

/** Sync-status screen state (§4.4/§4.5) assembled from the `core:data` [SyncStatus] flows. */
data class SyncStatusUiState(
    val pending: List<PendingSyncRow>,
    val errors: List<SyncErrorRow>,
    val conflicts: List<SyncConflictEntry>,
    val lastSyncAt: java.time.Instant?,
    /** ADR-089: anything but SIGNED_IN means the queue is held — the screen says why. */
    val authState: SyncAuthState = SyncAuthState.SIGNED_IN,
) {
    val pendingCount: Int get() = pending.size

    /** Show the sign-in banner: a lost session always; offline mode once changes are queued. */
    val needsSignIn: Boolean
        get() =
            authState == SyncAuthState.SIGNED_OUT ||
                (authState == SyncAuthState.NO_ACCOUNT && pending.isNotEmpty())
}

/** Sync status screen (§4.4/§4.5): pending list, per-item errors, conflict log, last sync, Sync now. */
@HiltViewModel
class SyncStatusViewModel
    @Inject
    constructor(
        private val syncStatus: SyncStatus,
        private val displayResolver: SyncEntryDisplayResolver,
    ) : ViewModel() {
        /** One-shot snackbar message (string resource id) — e.g. "Change discarded" (ADR-080). */
        private val _message = MutableStateFlow<Int?>(null)
        val message: StateFlow<Int?> = _message

        fun onMessageShown() {
            _message.value = null
        }

        val status: StateFlow<SyncStatusUiState?> =
            combine(
                syncStatus.pendingItems,
                syncStatus.itemErrors,
                syncStatus.conflictLog,
                syncStatus.lastSyncTime,
                syncStatus.authState,
            ) { pending, errors, conflicts, lastSync, authState ->
                SyncStatusUiState(
                    authState = authState,
                    pending =
                        pending.map { item ->
                            PendingSyncRow(
                                outboxId = item.outboxId,
                                display = displayResolver.resolve(item.entityType, item.operation, item.payloadJson, item.entityId),
                                entityType = item.entityType,
                                operationWire = item.operation.wire,
                                entityId = item.entityId,
                                queuedAt = item.queuedAt,
                            )
                        },
                    errors =
                        errors.map { error ->
                            SyncErrorRow(
                                outboxId = error.outboxId,
                                display = displayResolver.resolve(error.entityType, error.operation, error.payloadJson, error.entityId),
                                message = error.message,
                                entityType = error.entityType,
                                operationWire = error.operation.wire,
                                entityId = error.entityId,
                            )
                        },
                    conflicts = conflicts,
                    lastSyncAt = lastSync,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

        fun syncNow() {
            syncStatus.syncNow()
        }

        fun acknowledgeConflict(id: Long) {
            viewModelScope.launch { syncStatus.acknowledgeConflict(id) }
        }

        /**
         * "Discard change" on a failed item (ADR-080): removes the queued op; the sync
         * engine resets the table's pull cursor so the server's version re-pulls over
         * the diverged local row. Confirmed in the UI before this is called.
         */
        fun discardError(outboxId: Long) {
            viewModelScope.launch {
                syncStatus.discardItem(outboxId)
                _message.value = R.string.settings_sync_discarded
            }
        }
    }
