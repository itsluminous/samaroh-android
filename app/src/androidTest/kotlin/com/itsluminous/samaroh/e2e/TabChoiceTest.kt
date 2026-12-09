package com.itsluminous.samaroh.e2e

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.MainActivity
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.core.data.settings.TabPreferencesStore
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLink
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLinks
import com.itsluminous.samaroh.feature.booking.reminders.ReminderLedgerKey
import com.itsluminous.samaroh.feature.menu.ui.settings.SETTINGS_TABS_ROW_TAG
import com.itsluminous.samaroh.feature.menu.ui.settings.TabsScreenTags
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

/**
 * ADR-119 on the real shell: Settings → Tabs hides tabs and picks the landing tab for the open
 * business (device only), a relaunch lands there and the bar switch pops back to it, one tab
 * on means no bar, and hidden is not blocked. Owner mode (no session): all five modules.
 *
 * Pass `-e screenshotDir <name>` (and `-e theme dark`) to also save PNGs under the app's
 * external files dir (evidence only; the assertions do not depend on it).
 */
abstract class TabChoiceE2eBase(
    localeTag: String,
) : LocalizedE2eTest(localeTag) {
    override suspend fun seed() {
        seedOnboardedBusiness()
        InstrumentationRegistry.getArguments().getString("theme")?.let { theme ->
            settings.edit { it[stringPreferencesKey("theme_mode")] = theme }
        }
    }

    protected fun countText(text: String): Int = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size

    protected fun screenshot(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("screenshotDir") ?: return
        val theme = InstrumentationRegistry.getArguments().getString("theme") ?: "light"
        compose.waitForIdle()
        Thread.sleep(SCREENSHOT_SETTLE_MS)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val app = ApplicationProvider.getApplicationContext<Context>()
        val out = File(app.getExternalFilesDir(null), dir).apply { mkdirs() }
        File(out, "$name-$theme-$localeTag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    protected fun openTabsPage() {
        waitForContentDescription(string(R.string.common_nav_menu)).tap()
        waitForText(string(R.string.menu_section_settings)).tap()
        waitForText(string(R.string.settings_tabs_title))
        compose.onNodeWithTag(SETTINGS_TABS_ROW_TAG).tap()
        waitForText(string(R.string.settings_tabs_show_title))
    }

    /** Back arrow of the current Menu screen (Tabs → Settings → Menu home → the tab). */
    protected fun backArrow() {
        compose.waitForIdle()
        waitForContentDescription(string(R.string.common_action_close)).tap()
        compose.waitForIdle()
    }

    protected fun systemBack() {
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    protected fun waitForExpensesHome() {
        waitForText(string(R.string.expenses_home_you_gave))
    }

    /**
     * Taps the Tabs page's checkbox row for [module] and waits until the stored choice came back
     * as its new state (the write runs through DataStore, which Compose idling does not track).
     */
    protected fun toggleShown(module: String) {
        val tag = TabsScreenTags.show(module)
        val before = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.ToggleableState]
        compose.onNodeWithTag(tag).tap()
        compose.waitUntil(UI_WAIT_MS) {
            compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.ToggleableState] != before
        }
    }

    /** Picks [module] in the landing list and waits until it is the selected radio. */
    protected fun pickLanding(module: String) {
        val tag = TabsScreenTags.landing(module)
        compose.onNodeWithTag(tag).tap()
        compose.waitUntil(UI_WAIT_MS) {
            compose.onAllNodes(hasTestTag(tag) and isSelected()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Taps the bottom-bar item labelled [label] (not a same-named row on the page). */
    protected fun tapBarItem(label: String) {
        val barItem = hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodes(barItem).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(barItem).onFirst().tap()
    }

    /** The bar item labelled [label] is the selected one (hierarchy selection, ADR-042). */
    protected fun waitForSelectedBarItem(label: String) {
        val selectedBarItem = hasText(label) and isSelected() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodes(selectedBarItem).fetchSemanticsNodes().isNotEmpty() }
    }

    protected fun waitForBookingCalendar() {
        waitForContentDescription(string(R.string.booking_calendar_prev_month))
    }

    private companion object {
        const val SCREENSHOT_SETTLE_MS = 600L
        const val UI_WAIT_MS = 10_000L
    }
}

abstract class TabChoiceTest(
    localeTag: String,
) : TabChoiceE2eBase(localeTag) {
    @Test
    fun hideTab_setLanding_relaunchLandsThere_backReturnsToLanding() {
        waitForBookingCalendar()
        waitForSelectedBarItem(string(R.string.common_nav_booking))
        openTabsPage()
        screenshot("tabs-several")
        toggleShown(NavModuleIds.INVENTORY)
        compose.onNodeWithTag(TabsScreenTags.show(NavModuleIds.INVENTORY)).assertIsOff()
        pickLanding(NavModuleIds.EXPENSES)
        backArrow()

        // The row says what is on and where the app opens.
        waitForText(string(R.string.settings_tabs_summary, "4", "5", string(R.string.common_nav_expenses)))
        screenshot("settings-row")
        backArrow()
        backArrow()

        // Back on Booking: the bar has no Inventory item.
        waitForBookingCalendar()
        waitForText(string(R.string.files_nav_tab))
        assertThat(countText(string(R.string.common_nav_inventory))).isEqualTo(0)

        // Relaunch: the app opens on Expenses.
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitForExpensesHome()
        waitForSelectedBarItem(string(R.string.common_nav_expenses))
        screenshot("app-tab-hidden")
        assertThat(countText(string(R.string.common_nav_inventory))).isEqualTo(0)

        // Expenses is the start destination: Notes, then Booking, then back returns to Expenses.
        tapBarItem(string(R.string.notes_nav_tab))
        tapBarItem(string(R.string.common_nav_booking))
        waitForBookingCalendar()
        systemBack()
        waitForExpensesHome()
    }

    @Test
    fun oneTabOn_lastLocked_noteShown_noBar() {
        waitForBookingCalendar()
        openTabsPage()
        for (module in listOf(NavModuleIds.EXPENSES, NavModuleIds.INVENTORY, NavModuleIds.NOTES, NavModuleIds.FILES)) {
            toggleShown(module)
        }
        compose.onNodeWithTag(TabsScreenTags.show(NavModuleIds.BOOKING)).assertIsNotEnabled()
        waitForText(string(R.string.settings_tabs_min_one))
        waitForText(string(R.string.settings_tabs_single_note))
        assertThat(countText(string(R.string.settings_tabs_landing_title))).isEqualTo(0)
        screenshot("tabs-one")
        backArrow()
        waitForText(string(R.string.settings_tabs_summary_single, "5"))
        backArrow()
        backArrow()

        // One tab shown: no bar at all (ADR-112 behaviour), Booking stays open, kebab remains.
        waitForBookingCalendar()
        waitForContentDescription(string(R.string.common_nav_menu))
        for (res in listOf(R.string.common_nav_booking, R.string.common_nav_expenses, R.string.files_nav_tab)) {
            assertThat(countText(string(res))).isEqualTo(0)
        }
        screenshot("app-one-tab")
    }
}

/**
 * ADR-119 rule 6: hiding the tab the Menu was opened over sends Menu back to the landing tab
 * (and the landing becomes the start destination, so later tab switches pop back to it).
 */
abstract class TabChoiceMenuBackTest(
    localeTag: String,
) : TabChoiceE2eBase(localeTag) {
    @Test
    fun hideTheTabUnderTheMenu_menuBackOpensTheLanding() {
        waitForBookingCalendar()
        openTabsPage()
        toggleShown(NavModuleIds.BOOKING)
        backArrow()
        backArrow()
        // Menu home: its back arrow now opens the landing (Expenses), not the hidden Booking.
        backArrow()
        waitForExpensesHome()
        assertThat(countText(string(R.string.common_nav_booking))).isEqualTo(0)

        tapBarItem(string(R.string.common_nav_inventory))
        compose.waitForIdle()
        systemBack()
        waitForExpensesHome()
    }

    @Test
    fun hideTheTabUnderTheMenu_leaveByTheBar_backNeverReturnsToIt() {
        waitForBookingCalendar()
        openTabsPage()
        toggleShown(NavModuleIds.BOOKING)
        // Leave the Menu straight from the bar under the Tabs page.
        tapBarItem(string(R.string.notes_nav_tab))
        waitForSelectedBarItem(string(R.string.notes_nav_tab))
        // Notes became the root (start): from another tab, back returns to Notes, not Booking.
        tapBarItem(string(R.string.common_nav_expenses))
        waitForExpensesHome()
        systemBack()
        waitForSelectedBarItem(string(R.string.notes_nav_tab))
        assertThat(
            compose
                .onAllNodesWithContentDescription(string(R.string.booking_calendar_prev_month), useUnmergedTree = true)
                .fetchSemanticsNodes(),
        ).isEmpty()
    }
}

/**
 * ADR-119 re-root with a second tab above the hidden root: each left tab keeps its own saved
 * place, so showing the hidden tab again and tapping it opens that tab, not the other one.
 */
abstract class TabChoiceReRootTest(
    localeTag: String,
) : TabChoiceE2eBase(localeTag) {
    @Test
    fun hideRootUnderAnotherTab_switch_showAgain_itsTapOpensIt() {
        waitForBookingCalendar()
        tapBarItem(string(R.string.notes_nav_tab))
        waitForSelectedBarItem(string(R.string.notes_nav_tab))
        openTabsPage()
        toggleShown(NavModuleIds.BOOKING)
        tapBarItem(string(R.string.common_nav_expenses))
        waitForExpensesHome()

        openTabsPage()
        toggleShown(NavModuleIds.BOOKING)
        tapBarItem(string(R.string.common_nav_booking))
        waitForBookingCalendar()
        waitForSelectedBarItem(string(R.string.common_nav_booking))
    }

    /**
     * Review round 3: a saved stack is already filed under the root's id (the root was the
     * start while Notes was left for Expenses) when the root is hidden and the member switches.
     * The stack must never empty, the target opens selected, and back and the hidden tab shown
     * again behave.
     */
    @Test
    fun hideRootWithAStackFiledUnderIt_switch_backAndShowAgainBehave() {
        waitForBookingCalendar()
        tapBarItem(string(R.string.notes_nav_tab))
        waitForText(string(R.string.notes_home_search_placeholder))
        tapBarItem(string(R.string.common_nav_expenses))
        waitForExpensesHome()
        openTabsPage()
        toggleShown(NavModuleIds.BOOKING)
        tapBarItem(string(R.string.files_nav_tab))
        waitForText(string(R.string.files_home_search_placeholder))
        waitForSelectedBarItem(string(R.string.files_nav_tab))

        // Files is the start now: from Notes, back returns to Files.
        tapBarItem(string(R.string.notes_nav_tab))
        waitForText(string(R.string.notes_home_search_placeholder))
        systemBack()
        waitForSelectedBarItem(string(R.string.files_nav_tab))

        // Show Booking again: its tap opens Booking, not a tab filed under its id.
        openTabsPage()
        toggleShown(NavModuleIds.BOOKING)
        tapBarItem(string(R.string.common_nav_booking))
        waitForBookingCalendar()
        waitForSelectedBarItem(string(R.string.common_nav_booking))
    }
}

/**
 * Hidden is not blocked (ADR-119 rule 6): with Booking hidden the app opens on Expenses, and a
 * booking reminder still opens that booking's card on the Booking calendar.
 */
abstract class TabChoiceHiddenBookingReminderTest(
    localeTag: String,
) : LocalizedE2eTest(localeTag) {
    @Inject lateinit var tabPreferences: TabPreferencesStore

    private lateinit var business: Business
    private lateinit var booking: Booking
    private val bookingDate: LocalDate = YearMonth.now().plusMonths(1).atDay(15)

    override suspend fun seed() {
        business = seedOnboardedBusiness()
        booking = Fixtures.booking(startDate = bookingDate, totalAmountPaise = 2_00_000_00L).copy(customerName = "Meera")
        bookingRepository.saveBooking(booking)
        tabPreferences.update(business.id) { TabChoice(hidden = setOf(NavModuleIds.BOOKING)) }
        check(tabPreferences.choice(business.id).first().hidden == setOf(NavModuleIds.BOOKING))
    }

    @Test
    fun reminderOpensTheCardOfAHiddenBookingTab() {
        // Booking is hidden: the app opens on the first shown tab.
        waitForText(string(R.string.expenses_home_you_gave))
        assertThat(compose.onAllNodesWithText(string(R.string.common_nav_booking), useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()

        val app = ApplicationProvider.getApplicationContext<Context>()
        val key = ReminderLedgerKey.Upcoming(booking.id, daysAway = 1, startDate = bookingDate)
        BookingDeepLinks.pendingIntent(app, BookingDeepLink(booking.id, business.id, key)).send()

        waitForText(string(R.string.booking_card_payments_title))
        waitForText("Meera", substring = true)
    }
}

@HiltAndroidTest
class TabChoiceEnTest : TabChoiceTest("en")

@HiltAndroidTest
class TabChoiceHiTest : TabChoiceTest("hi")

@HiltAndroidTest
class TabChoiceHiLatnTest : TabChoiceTest("hi-Latn")

@HiltAndroidTest
class TabChoiceMenuBackEnTest : TabChoiceMenuBackTest("en")

@HiltAndroidTest
class TabChoiceMenuBackHiTest : TabChoiceMenuBackTest("hi")

@HiltAndroidTest
class TabChoiceReRootEnTest : TabChoiceReRootTest("en")

@HiltAndroidTest
class TabChoiceReRootHiTest : TabChoiceReRootTest("hi")

@HiltAndroidTest
class TabChoiceHiddenBookingReminderEnTest : TabChoiceHiddenBookingReminderTest("en")

@HiltAndroidTest
class TabChoiceHiddenBookingReminderHiTest : TabChoiceHiddenBookingReminderTest("hi")
