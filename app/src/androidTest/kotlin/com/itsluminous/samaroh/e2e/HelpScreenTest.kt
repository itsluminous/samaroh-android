package com.itsluminous.samaroh.e2e

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.MainActivity
import com.itsluminous.samaroh.core.data.navigation.CurrentScreenTracker
import com.itsluminous.samaroh.core.data.navigation.HelpScreenIds
import com.itsluminous.samaroh.core.help.HelpGuideSource
import com.itsluminous.samaroh.core.help.HelpScreen
import com.itsluminous.samaroh.core.help.HelpTask
import com.itsluminous.samaroh.core.i18n.R
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Test
import javax.inject.Inject

/**
 * ADR-108 in-app Help on the real shell: Menu → Help lists the guide in the run's language,
 * search narrows it, "Show me" lands on the task's screen (a tab's inner form, a Menu
 * subscreen). Help lives in the Menu (ADR-115): there is no app-bar help icon, and the
 * Menu's Help row opens the guide at the section of the screen the kebab was tapped on.
 */
abstract class HelpScreenTest(
    localeTag: String,
) : LocalizedE2eTest(localeTag) {
    @Inject lateinit var guideSource: HelpGuideSource

    override suspend fun seed() {
        seedOnboardedBusiness()
    }

    private fun screen(id: String): HelpScreen = guideSource.guide.forPlatform().first { it.id == id }

    private fun task(
        screenId: String,
        taskId: String,
    ): HelpTask = screen(screenId).tasks.first { it.id == taskId }

    private fun searchHelp(query: String) {
        compose
            .onNode(hasSetTextAction() and hasText(string(R.string.menu_help_search_placeholder)))
            .typeText(query)
        // The keyboard's Search key dismisses it (the owner's gesture too): the Show me
        // button at the bottom of the result must not be covered by the IME. Re-query:
        // the placeholder is gone once the field has text.
        compose.onNode(hasSetTextAction() and hasText(query)).performImeAction()
        compose.waitForIdle()
    }

    /**
     * Taps the first result's Show me through its click action: the soft keyboard the
     * search opened may still cover the bottom of the list on the emulator, where an
     * injected touch would land on the IME instead of the button.
     */
    private fun clickFirstShowMe() {
        compose
            .onAllNodesWithText(string(R.string.menu_help_show_me))
            .onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun openHelpFromMenu() {
        waitForContentDescription(string(R.string.common_nav_menu)).tap()
        waitForText(string(R.string.common_menu_help)).tap()
        waitForText(string(R.string.menu_help_search_placeholder))
    }

    @Test
    fun menuHelp_listsGuide_searchFinds_showMeOpensBookingForm() {
        waitForText(string(R.string.booking_summary_this_month))
        openHelpFromMenu()
        // Opened from the calendar: its section title renders in the run's language.
        waitForText(screen(HelpScreenIds.BOOKING_CALENDAR).title[localeTag])

        // Search by the add-booking task title → that task row appears; tap it → steps + Show me.
        val addBooking = task(HelpScreenIds.BOOKING_CALENDAR, "add_booking")
        searchHelp(addBooking.title[localeTag])
        waitForText(addBooking.title[localeTag]).tap()
        waitForText(addBooking.steps.first()[localeTag], substring = true)
        clickFirstShowMe()

        // Show me (booking/form): the Booking tab's add form.
        waitForText(string(R.string.booking_form_customer_name))
    }

    @Test
    fun showMe_menuTarget_landsOnLanguagePicker() {
        waitForText(string(R.string.booking_summary_this_month))
        openHelpFromMenu()
        val changeLanguage = task(HelpScreenIds.SETTINGS, "change_language")
        searchHelp(changeLanguage.title[localeTag])
        waitForText(changeLanguage.title[localeTag]).tap()
        clickFirstShowMe()
        // menu/settings/language → the language picker, over the Menu home.
        waitForText(string(R.string.settings_language_picker_title))
    }

    private fun assertNoContentDescription(label: String) {
        assertThat(
            compose
                .onAllNodesWithContentDescription(label, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        ).isTrue()
    }

    private fun openTab(
        @StringRes label: Int,
        screenId: String,
    ) {
        waitForText(string(label)).tap()
        compose.waitUntil(UI_TIMEOUT_MS) { CurrentScreenTracker.state.value.effective == screenId }
    }

    @Test
    fun noAppBarHelpIcon_menuHelpOpensAtTheScreenTheKebabWasTappedOn() {
        waitForText(string(R.string.booking_summary_this_month))
        // The title bar has no help icon any more (ADR-115): only sync + Menu kebab. No
        // icon names itself after the old button or after Help.
        assertNoContentDescription(string(R.string.menu_help_for_this_screen))
        assertNoContentDescription(string(R.string.common_menu_help))

        // Kebab on Notes → Menu → Help: pre-scrolled to the Notes section, far below the
        // first viewport, so the guide's top would not show it. (Not Files: that section's
        // title is also the bottom-bar label, which would match anywhere.)
        openTab(R.string.notes_nav_tab, HelpScreenIds.NOTES)
        openHelpFromMenu()
        waitForText(screen(HelpScreenIds.NOTES).title[localeTag]).assertIsDisplayed()

        // A bottom-bar tap from inside the Menu pops it and lands on the tab (ADR-087, fixed
        // in ADR-108: the Menu is popped WITHOUT being saved as the tab's state).
        openTab(R.string.common_nav_expenses, HelpScreenIds.EXPENSES_HOME)

        // From Expenses the same Help row opens the Expenses section instead.
        openHelpFromMenu()
        waitForText(screen(HelpScreenIds.EXPENSES_HOME).title[localeTag]).assertIsDisplayed()
    }

    @Test
    fun menuOrigin_survivesActivityRecreation() {
        waitForText(string(R.string.booking_summary_this_month))
        // Kebab on Notes → Menu; recreate the activity (what a language switch from Settings
        // does): the back stack AND the origin come back.
        openTab(R.string.notes_nav_tab, HelpScreenIds.NOTES)
        waitForContentDescription(string(R.string.common_nav_menu)).tap()
        waitForText(string(R.string.common_menu_help))
        scenario.recreate()
        waitForText(string(R.string.common_menu_help)).tap()
        waitForText(string(R.string.menu_help_search_placeholder))
        waitForText(screen(HelpScreenIds.NOTES).title[localeTag]).assertIsDisplayed()
    }

    @Test
    fun menuOpenedByAppLinkAfterTheKebabMenuClosed_opensHelpAtTheTop() {
        waitForText(string(R.string.booking_summary_this_month))
        // Kebab on Notes records it; leaving the Menu by a bar tap forgets it.
        openTab(R.string.notes_nav_tab, HelpScreenIds.NOTES)
        waitForContentDescription(string(R.string.common_nav_menu)).tap()
        waitForText(string(R.string.common_menu_help))
        openTab(R.string.common_nav_booking, HelpScreenIds.BOOKING_CALENDAR)

        // The Menu opened by an App Link (warm: singleTask → onNewIntent) has no origin.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://samaroh-web.vercel.app/$localeTag/menu"))
                .setClass(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        waitForText(string(R.string.common_menu_help)).tap()
        waitForText(string(R.string.menu_help_search_placeholder))
        // Help at the top: the first guide screen is on display, the Notes section is not.
        waitForText(screen(HelpScreenIds.APP_SHELL).title[localeTag]).assertIsDisplayed()
        assertThat(
            compose
                .onAllNodesWithText(screen(HelpScreenIds.NOTES).title[localeTag], useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        ).isTrue()
    }
}

@HiltAndroidTest
class HelpScreenEnTest : HelpScreenTest("en")

@HiltAndroidTest
class HelpScreenHiTest : HelpScreenTest("hi")

/** Hinglish (ADR-110): the guide's `hi-Latn` texts render, search and Show me in Hinglish. */
@HiltAndroidTest
class HelpScreenHiLatnTest : HelpScreenTest("hi-Latn")
