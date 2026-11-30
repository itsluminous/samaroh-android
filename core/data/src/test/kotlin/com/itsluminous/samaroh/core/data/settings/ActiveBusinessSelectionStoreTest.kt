package com.itsluminous.samaroh.core.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Remembered active business (ADR-113): the exact `active_business_id` key, round-trip,
 * and the sign-out wipe (ADR-040) that removes only this key.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActiveBusinessSelectionStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val testScope = TestScope(dispatcher)
    private val storeScope = CoroutineScope(dispatcher + Job())

    private val dataStore by lazy {
        PreferenceDataStoreFactory.create(scope = storeScope) {
            File(tmp.root, "settings.preferences_pb")
        }
    }
    private val store by lazy { DataStoreActiveBusinessSelectionStore(dataStore) }

    @After
    fun tearDown() {
        storeScope.cancel()
    }

    @Test
    fun `unset means no remembered business`() =
        testScope.runTest {
            assertThat(store.selectedBusinessId.first()).isNull()
        }

    @Test
    fun `selection round-trips under the active_business_id key`() =
        testScope.runTest {
            store.setSelectedBusinessId("b-1")

            assertThat(store.selectedBusinessId.first()).isEqualTo("b-1")
            assertThat(dataStore.data.first()[stringPreferencesKey("active_business_id")]).isEqualTo("b-1")
        }

    @Test
    fun `sign-out wipes the selection and keeps device settings`() =
        testScope.runTest {
            dataStore.edit { it[stringPreferencesKey("theme_mode")] = "dark" }
            store.setSelectedBusinessId("b-1")

            store.clearForSignOut()

            assertThat(store.selectedBusinessId.first()).isNull()
            assertThat(dataStore.data.first()[stringPreferencesKey("theme_mode")]).isEqualTo("dark")
        }

    @Test
    fun `a blank stored value reads as no selection`() =
        testScope.runTest {
            dataStore.edit { it[DataStoreActiveBusinessSelectionStore.KEY_ACTIVE_BUSINESS_ID] = "" }

            assertThat(store.selectedBusinessId.first()).isNull()
        }
}
