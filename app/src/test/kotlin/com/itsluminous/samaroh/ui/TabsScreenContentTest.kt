package com.itsluminous.samaroh.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.BOOKING
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.EXPENSES
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.INVENTORY
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.NOTES
import com.itsluminous.samaroh.core.data.navigation.NavTabs
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.core.data.navigation.TabChoiceRules
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.feature.menu.ui.settings.SETTINGS_TABS_ROW_TAG
import com.itsluminous.samaroh.feature.menu.ui.settings.TabsContent
import com.itsluminous.samaroh.feature.menu.ui.settings.TabsScreenTags
import com.itsluminous.samaroh.feature.menu.ui.settings.TabsSettingsRow
import com.itsluminous.samaroh.feature.menu.ui.settings.TabsUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Settings → Tabs UI (ADR-119, "Option B without the preview"): the row's summary, the
 * checkbox list with the last one locked, the landing radio list and the single-tab note.
 * Lives in `:app` because it has the Compose test harness; `feature:menu` exports the UI.
 */
@RunWith(RobolectricTestRunner::class)
class TabsScreenContentTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun s(
        res: Int,
        vararg args: Any,
    ): String = context.getString(res, *args)

    private fun state(
        permitted: List<String>,
        choice: TabChoice = TabChoice(),
    ): TabsUiState {
        val tabs = NavTabs.of(permitted, choice)
        return TabsUiState(
            loaded = true,
            businessId = "biz-a",
            businessName = "Alpha Lawn",
            permitted = tabs.permitted,
            shown = tabs.shown,
            landing = tabs.landing,
        )
    }

    /** Renders the page wired to the real rules, like the ViewModel. */
    private fun renderPage(initial: TabsUiState): () -> TabsUiState {
        var stored = TabChoice()
        var current by mutableStateOf(initial)

        fun apply(next: TabChoice) {
            stored = next
            current = state(initial.permitted, stored)
        }
        compose.setContent {
            TabsContent(
                state = current,
                onShow = { module, show -> apply(TabChoiceRules.toggle(current.permitted, stored, module, show)) },
                onLanding = { module -> apply(TabChoiceRules.pickLanding(current.permitted, stored, module)) },
            )
        }
        return { current }
    }

    @Test
    fun `the row summarises shown tabs and the landing`() {
        compose.setContent {
            TabsSettingsRow(
                state = state(listOf(BOOKING, EXPENSES, INVENTORY, NOTES), TabChoice(hidden = setOf(NOTES), landing = EXPENSES)),
                onClick = {},
            )
        }
        compose.onNodeWithText(s(R.string.settings_tabs_title)).assertExists()
        compose.onNodeWithText(s(R.string.settings_tabs_summary, "3", "4", s(R.string.common_nav_expenses))).assertExists()
    }

    @Test
    fun `with one tab shown the row names no landing`() {
        compose.setContent {
            TabsSettingsRow(
                state = state(listOf(BOOKING, EXPENSES, INVENTORY), TabChoice(hidden = setOf(BOOKING, INVENTORY))),
                onClick = {},
            )
        }
        compose.onNodeWithText(s(R.string.settings_tabs_summary_single, "3")).assertExists()
    }

    @Test
    fun `the page lists permitted tabs with the scope line, the locked hint and the landing list`() {
        renderPage(state(listOf(BOOKING, EXPENSES, INVENTORY, NOTES)))

        compose.onNodeWithText(s(R.string.settings_tabs_scope_device, "Alpha Lawn")).assertExists()
        compose.onNodeWithText(s(R.string.settings_tabs_show_title)).assertExists()
        compose.onNodeWithText(s(R.string.settings_tabs_locked_hint)).assertExists()
        compose.onNodeWithText(s(R.string.settings_tabs_landing_title)).assertExists()
        // Files is not permitted: not listed at all (hide, not grey).
        compose.onNodeWithTag(TabsScreenTags.show(NavModuleIds.FILES)).assertDoesNotExist()
        compose.onNodeWithTag(TabsScreenTags.landing(BOOKING)).assertIsSelected()
        compose.onNodeWithText(s(R.string.settings_tabs_single_note)).assertDoesNotExist()
    }

    @Test
    fun `an owner sees no locked hint`() {
        renderPage(state(NavModuleIds.all))
        compose.onNodeWithText(s(R.string.settings_tabs_locked_hint)).assertDoesNotExist()
    }

    @Test
    fun `unticking removes the tab from the landing list and picking moves the landing`() {
        val current = renderPage(state(listOf(BOOKING, EXPENSES, INVENTORY)))

        compose.onNodeWithTag(TabsScreenTags.show(INVENTORY)).performClick()
        compose.onNodeWithTag(TabsScreenTags.show(INVENTORY)).assertIsOff()
        compose.onNodeWithTag(TabsScreenTags.landing(INVENTORY)).assertDoesNotExist()

        compose.onNodeWithTag(TabsScreenTags.landing(EXPENSES)).performClick()
        compose.onNodeWithTag(TabsScreenTags.landing(EXPENSES)).assertIsSelected()
        assertThat(current().landing).isEqualTo(EXPENSES)
        // Accessible names name the tab.
        val expenses = s(R.string.common_nav_expenses)
        compose.onNodeWithContentDescription(s(R.string.settings_tabs_show_a11y, expenses)).assertExists()
        compose.onNodeWithContentDescription(s(R.string.settings_tabs_landing_a11y, expenses)).assertExists()
    }

    @Test
    fun `the last tab is locked on and the single-tab note replaces the landing list`() {
        renderPage(state(listOf(BOOKING, EXPENSES)))

        compose.onNodeWithTag(TabsScreenTags.show(BOOKING)).performClick()

        compose.onNodeWithTag(TabsScreenTags.show(EXPENSES)).assertIsOn().assertIsNotEnabled()
        compose.onNodeWithText(s(R.string.settings_tabs_min_one)).assertExists()
        compose.onNodeWithText(s(R.string.settings_tabs_single_note)).assertExists()
        compose.onNodeWithText(s(R.string.settings_tabs_landing_title)).assertDoesNotExist()
    }

    @Test
    fun `the row is tagged for the e2e suite`() {
        compose.setContent { TabsSettingsRow(state = state(NavModuleIds.all), onClick = {}) }
        compose.onNodeWithTag(SETTINGS_TABS_ROW_TAG).assertExists()
    }
}
