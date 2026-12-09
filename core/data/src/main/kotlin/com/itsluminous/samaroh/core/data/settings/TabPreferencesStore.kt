package com.itsluminous.samaroh.core.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.core.data.session.SessionScopedStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The member's tab choice per business (ADR-119): which tabs they hid and which one the app
 * opens on. Device-only, never synced, wiped at sign-out (ADR-040), like the remembered
 * business (ADR-113). It only hides tabs; it never grants access.
 */
interface TabPreferencesStore {
    /** The stored choice for [businessId]; empty when none was made. */
    fun choice(businessId: String): Flow<TabChoice>

    /** Replaces the choice for [businessId] with [transform] of the stored one, atomically. */
    suspend fun update(
        businessId: String,
        transform: (TabChoice) -> TabChoice,
    )
}

/**
 * [TabPreferencesStore] in the shared settings DataStore: keys
 * `nav_tabs.<businessId>.hidden` (string set of module ids) and
 * `nav_tabs.<businessId>.landing` (module id), the same dynamic-key pattern as
 * `reminder_ledger.<scope>.*`.
 */
@Singleton
class DataStoreTabPreferencesStore
    @Inject
    constructor(
        @SettingsDataStore private val dataStore: DataStore<Preferences>,
    ) : TabPreferencesStore,
        SessionScopedStore {
        override fun choice(businessId: String): Flow<TabChoice> =
            dataStore.data
                .map { prefs ->
                    TabChoice(
                        hidden = prefs[hiddenKey(businessId)].orEmpty(),
                        landing = prefs[landingKey(businessId)]?.ifBlank { null },
                    )
                }.distinctUntilChanged()

        override suspend fun update(
            businessId: String,
            transform: (TabChoice) -> TabChoice,
        ) {
            dataStore.edit { prefs ->
                val stored =
                    TabChoice(
                        hidden = prefs[hiddenKey(businessId)].orEmpty(),
                        landing = prefs[landingKey(businessId)]?.ifBlank { null },
                    )
                val next = transform(stored)
                if (next.hidden.isEmpty()) prefs.remove(hiddenKey(businessId)) else prefs[hiddenKey(businessId)] = next.hidden
                val landing = next.landing
                if (landing == null) prefs.remove(landingKey(businessId)) else prefs[landingKey(businessId)] = landing
            }
        }

        override suspend fun clearForSignOut() {
            dataStore.edit { prefs ->
                prefs
                    .asMap()
                    .keys
                    .filter { it.name.startsWith(PREFIX) }
                    .forEach { prefs.remove(it) }
            }
        }

        companion object {
            /** Every key of this store starts with this prefix (sign-out removes them all). */
            const val PREFIX = "nav_tabs."

            fun hiddenKey(businessId: String) = stringSetPreferencesKey("$PREFIX$businessId.hidden")

            fun landingKey(businessId: String) = stringPreferencesKey("$PREFIX$businessId.landing")
        }
    }
