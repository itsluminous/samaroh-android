package com.itsluminous.samaroh.core.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.navigation.TabChoice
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

/** Tab choice per business (ADR-119): exact keys, per-business isolation, sign-out wipe. */
@OptIn(ExperimentalCoroutinesApi::class)
class TabPreferencesStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val testScope = TestScope(dispatcher)
    private val storeScope = CoroutineScope(dispatcher + Job())

    private val dataStore by lazy {
        PreferenceDataStoreFactory.create(scope = storeScope) {
            File(tmp.root, "settings.preferences_pb")
        }
    }
    private val store by lazy { DataStoreTabPreferencesStore(dataStore) }

    @After
    fun tearDown() {
        storeScope.cancel()
    }

    @Test
    fun `no choice reads as empty`() =
        testScope.runTest {
            assertThat(store.choice("b-1").first()).isEqualTo(TabChoice())
        }

    @Test
    fun `a choice round-trips under the nav_tabs keys`() =
        testScope.runTest {
            store.update("b-1") { TabChoice(hidden = setOf("inventory"), landing = "expenses") }

            assertThat(store.choice("b-1").first()).isEqualTo(TabChoice(hidden = setOf("inventory"), landing = "expenses"))
            val prefs = dataStore.data.first()
            assertThat(prefs[DataStoreTabPreferencesStore.hiddenKey("b-1")]).containsExactly("inventory")
            assertThat(prefs[stringPreferencesKey("nav_tabs.b-1.landing")]).isEqualTo("expenses")
        }

    @Test
    fun `each business keeps its own choice`() =
        testScope.runTest {
            store.update("b-1") { TabChoice(hidden = setOf("notes")) }
            store.update("b-2") { TabChoice(landing = "files") }

            assertThat(store.choice("b-1").first()).isEqualTo(TabChoice(hidden = setOf("notes")))
            assertThat(store.choice("b-2").first()).isEqualTo(TabChoice(landing = "files"))
        }

    @Test
    fun `update transforms the stored value and an empty choice removes the keys`() =
        testScope.runTest {
            store.update("b-1") { TabChoice(hidden = setOf("notes"), landing = "booking") }
            store.update("b-1") { stored -> stored.copy(hidden = stored.hidden + "files") }
            assertThat(store.choice("b-1").first().hidden).containsExactly("notes", "files")

            store.update("b-1") { TabChoice() }

            val prefs = dataStore.data.first()
            assertThat(
                prefs
                    .asMap()
                    .keys
                    .map { it.name }
                    .filter { it.startsWith("nav_tabs.") },
            ).isEmpty()
        }

    @Test
    fun `sign-out wipes every business's choice and keeps device settings`() =
        testScope.runTest {
            dataStore.edit { it[stringPreferencesKey("theme_mode")] = "dark" }
            store.update("b-1") { TabChoice(hidden = setOf("notes")) }
            store.update("b-2") { TabChoice(landing = "files") }

            store.clearForSignOut()

            assertThat(store.choice("b-1").first()).isEqualTo(TabChoice())
            assertThat(store.choice("b-2").first()).isEqualTo(TabChoice())
            assertThat(dataStore.data.first()[stringPreferencesKey("theme_mode")]).isEqualTo("dark")
        }
}
