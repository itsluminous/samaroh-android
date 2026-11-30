package com.itsluminous.samaroh.core.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.itsluminous.samaroh.core.data.session.SessionScopedStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The remembered active business id (ADR-113). Device-local, never synced, and wiped at
 * sign-out (ADR-040) so the next account never inherits the previous account's choice.
 * Holds only a pointer: the provider honors it only while the business is usable.
 */
interface ActiveBusinessSelectionStore {
    /** The last selected business id, or null when nothing was selected since sign-in. */
    val selectedBusinessId: Flow<String?>

    suspend fun setSelectedBusinessId(businessId: String)
}

/** [ActiveBusinessSelectionStore] in the shared settings DataStore, key `active_business_id`. */
@Singleton
class DataStoreActiveBusinessSelectionStore
    @Inject
    constructor(
        @SettingsDataStore private val dataStore: DataStore<Preferences>,
    ) : ActiveBusinessSelectionStore,
        SessionScopedStore {
        override val selectedBusinessId: Flow<String?> =
            dataStore.data.map { prefs -> prefs[KEY_ACTIVE_BUSINESS_ID]?.ifBlank { null } }.distinctUntilChanged()

        override suspend fun setSelectedBusinessId(businessId: String) {
            dataStore.edit { it[KEY_ACTIVE_BUSINESS_ID] = businessId }
        }

        override suspend fun clearForSignOut() {
            dataStore.edit { it.remove(KEY_ACTIVE_BUSINESS_ID) }
        }

        companion object {
            val KEY_ACTIVE_BUSINESS_ID = stringPreferencesKey("active_business_id")
        }
    }
