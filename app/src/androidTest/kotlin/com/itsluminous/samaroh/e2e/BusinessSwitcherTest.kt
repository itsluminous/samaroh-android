package com.itsluminous.samaroh.e2e

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.data.repository.MemberRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessProvider
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.ExpensesPermissions
import com.itsluminous.samaroh.core.model.InventoryPermissions
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.booking.reminders.BookingNotifier
import com.itsluminous.samaroh.feature.booking.reminders.ReminderLedgerKey
import com.itsluminous.samaroh.feature.onboarding.ui.BUSINESS_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.CREATE_BUSINESS_ROW_TEST_TAG
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.time.YearMonth
import javax.inject.Inject

/** Shared helpers of the multi-business e2e (ADR-116). */
abstract class MultiBusinessE2eTest(
    localeTag: String,
) : LocalizedE2eTest(localeTag) {
    @Inject lateinit var activeBusinessProvider: ActiveBusinessProvider

    protected suspend fun seedBusiness(
        id: String,
        name: String,
    ): Business {
        val business = Fixtures.business(id = id, name = name)
        businessRepository.saveBusiness(business)
        eventTypeRepository.seedDefaults(business.id)
        return business
    }

    /** Brand fallback palette (no wallpaper colours), light first: what the screenshots show. */
    protected suspend fun pinLightTheme() {
        settings.edit {
            it[stringPreferencesKey("theme_mode")] = "light"
            it[booleanPreferencesKey("dynamic_color")] = false
        }
    }

    protected fun setTheme(mode: String) {
        runBlocking { settings.edit { it[stringPreferencesKey("theme_mode")] = mode } }
        compose.waitForIdle()
    }

    protected fun openSwitcher(currentName: String) {
        waitForContentDescription(string(R.string.business_switcher_open, currentName)).tap()
        waitForText(string(R.string.business_switcher_title))
    }

    /**
     * Waits until the sheet lists [count] business rows and the Create new business row sits
     * BELOW all of them (pinned last), then checks the open business is the only marked one.
     */
    protected fun awaitRows(count: Int) {
        compose.waitUntil(UI_TIMEOUT_MS) {
            runCatching {
                val rows = compose.onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes()
                val create = compose.onAllNodesWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes()
                rows.size == count && create.size == 1 && rows.all { it.boundsInRoot.bottom <= create.single().boundsInRoot.top }
            }.getOrDefault(false)
        }
        val selected =
            compose.onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes().count {
                it.config.getOrElseNullable(SemanticsProperties.Selected) { null } == true
            }
        assertThat(selected).isEqualTo(1)
    }

    protected fun activeBusinessId(): String? = runBlocking { activeBusinessProvider.activeBusiness.first()?.id }

    /** Saves a PNG when the run passes `-e screenshotDir <name>` (evidence only; no assertion depends on it). */
    protected fun screenshot(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("screenshotDir") ?: return
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val app = ApplicationProvider.getApplicationContext<Context>()
        val out = File(app.getExternalFilesDir(null), dir).apply { mkdirs() }
        File(out, "$name-$localeTag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Light then dark screenshot of what is on screen, back to light afterwards. */
    protected fun screenshotBothThemes(name: String) {
        screenshot("$name-light")
        setTheme("dark")
        screenshot("$name-dark")
        setTheme("light")
    }
}

/**
 * ADR-116 switcher on the real shell (device-local owner mode: every local business is
 * usable): three businesses in provider order with the current one marked and Create new
 * business last; switching from another tab lands on the first tab of the new business.
 */
abstract class BusinessSwitcherTest(
    localeTag: String,
) : MultiBusinessE2eTest(localeTag) {
    override suspend fun seed() {
        pinLightTheme()
        seedOnboardedBusiness("Sunrise Gardens")
        seedBusiness("00000000-0000-0000-0000-00000000b002", "Alpha Lawn")
        seedBusiness("00000000-0000-0000-0000-00000000b003", "Zeta Hall")
    }

    @Test
    fun threeBusinesses_currentMarked_switchLandsOnFirstTabOfTheOther() {
        // Default order (owned first, then name): Alpha Lawn opens.
        waitForText("Alpha Lawn")
        // Leave the first tab, so the switch must pop back to it.
        waitForText(string(R.string.common_nav_expenses)).tap()
        waitForText(string(R.string.expenses_home_you_gave))

        openSwitcher("Alpha Lawn")
        awaitRows(3)
        // Provider order (all owned here): by name.
        val tops =
            listOf("Alpha Lawn", "Sunrise Gardens", "Zeta Hall").map { name ->
                compose
                    .onAllNodes(hasText(name) and hasAnyAncestor(hasTestTag(BUSINESS_ROW_TEST_TAG)), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .single()
                    .boundsInRoot.top
            }
        assertThat(tops).isInStrictOrder()
        val roleCurrent = string(R.string.business_switcher_role_current, string(R.string.menu_members_owner_badge))
        waitForText(roleCurrent)
        screenshotBothThemes("switcher-3")

        waitForText("Zeta Hall").tap()
        waitForText(string(R.string.business_switcher_switched, "Zeta Hall"))
        waitForContentDescription(string(R.string.business_switcher_open, "Zeta Hall"))
        // Back on the FIRST tab (Booking), not on Expenses.
        waitForContentDescription(string(R.string.booking_calendar_prev_month))
        assertThat(activeBusinessId()).isEqualTo("00000000-0000-0000-0000-00000000b003")
    }
}

/** ADR-116: a one-business account sees it plus Create new business; creating lands in the new one. */
abstract class CreateBusinessFromSwitcherTest(
    localeTag: String,
) : MultiBusinessE2eTest(localeTag) {
    override suspend fun seed() {
        pinLightTheme()
        seedOnboardedBusiness("Sunrise Gardens")
    }

    @Test
    fun oneBusiness_showsItPlusCreate_createLandsInTheNewBusiness() {
        openSwitcher("Sunrise Gardens")
        awaitRows(1)
        screenshotBothThemes("switcher-1")

        compose.onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).tap()
        // The create page: its own top bar, the onboarding create form.
        waitForText(string(R.string.business_switcher_create))
        waitForText(string(R.string.onboarding_create_name_label))
        screenshotBothThemes("create")
        compose.onNode(hasSetTextAction() and hasText(string(R.string.onboarding_create_name_label))).typeText("Naya Hall")
        compose.onNode(hasSetTextAction() and hasText(string(R.string.onboarding_create_owner_label))).typeText("Asha")
        compose.onNode(hasText(string(R.string.onboarding_create_submit))).tap()

        waitForText(string(R.string.business_switcher_switched, "Naya Hall"))
        waitForContentDescription(string(R.string.business_switcher_open, "Naya Hall"))
        waitForContentDescription(string(R.string.booking_calendar_prev_month))
        openSwitcher("Naya Hall")
        awaitRows(2)
    }
}

/**
 * ADR-116 wrong-business guard, signed in: the owner of Sunrise Gardens leaves a party ledger
 * as the SAVED state of the Expenses tab (by tapping Booking), then switches to Zeta Hall,
 * where they are a member who sees Expenses and Inventory only, so Expenses is the landing
 * tab. A later Inventory → Expenses tab switch (restoreState) must show Zeta's Expenses home,
 * never the old business's ledger.
 */
abstract class SwitchDropsOldBusinessScreensTest(
    localeTag: String,
) : MultiBusinessE2eTest(localeTag) {
    @Inject lateinit var memberRepository: MemberRepository

    @Inject lateinit var sessionHolder: TestSessionHolder

    override suspend fun seed() {
        seedOnboardedBusiness("Sunrise Gardens")
        val zeta = Fixtures.business(id = ZETA_ID, name = "Zeta Hall").copy(ownerUserId = "00000000-0000-0000-0000-0000000000aa")
        businessRepository.saveBusiness(zeta)
        eventTypeRepository.seedDefaults(zeta.id)
        memberRepository.saveMember(
            BusinessMember(
                id = "00000000-0000-0000-0000-0000000000c1",
                businessId = ZETA_ID,
                invitedEmail = "owner@example.com",
                userId = Fixtures.USER_ID,
                displayName = "Asha",
                status = MemberStatus.ACTIVE,
                permissions =
                    MemberPermissions(expenses = ExpensesPermissions(view = true), inventory = InventoryPermissions(view = true)),
                createdAt = Fixtures.NOW,
                updatedAt = Fixtures.NOW,
            ),
        )
        expensesRepository.saveParty(Fixtures.party(name = "Mahesh Caterers"))
        sessionHolder.override.value = Session(userId = Fixtures.USER_ID, email = "owner@example.com")
    }

    @Test
    fun savedLedgerOfTheOldBusiness_neverComesBackAfterTheSwitch() {
        waitForContentDescription(string(R.string.business_switcher_open, "Sunrise Gardens"))
        waitForText(string(R.string.common_nav_expenses)).tap()
        waitForText("Mahesh Caterers").tap()
        waitForText(string(R.string.expenses_ledger_net_balance_label))
        // Leave Expenses by its tab: the ledger is SAVED as the Expenses tab's state.
        waitForText(string(R.string.common_nav_booking)).tap()
        waitForContentDescription(string(R.string.booking_calendar_prev_month))

        openSwitcher("Sunrise Gardens")
        waitForText("Zeta Hall").tap()
        waitForContentDescription(string(R.string.business_switcher_open, "Zeta Hall"))
        // Zeta's member: Expenses is the first visible tab.
        waitForText(string(R.string.expenses_home_you_gave))

        waitForText(string(R.string.common_nav_inventory)).tap()
        waitUntilGone(string(R.string.expenses_home_you_gave))
        waitForText(string(R.string.common_nav_expenses)).tap()
        waitForText(string(R.string.expenses_home_you_gave))
        compose.waitForIdle()
        assertThat(compose.onAllNodes(hasText("Mahesh Caterers"), useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
        assertThat(
            compose.onAllNodes(hasText(string(R.string.expenses_ledger_net_balance_label)), useUnmergedTree = true).fetchSemanticsNodes(),
        ).isEmpty()
    }

    private companion object {
        const val ZETA_ID = "00000000-0000-0000-0000-00000000b003"
    }
}

/**
 * ADR-116 reminder path: a reminder for ANOTHER usable business selects that business
 * first, then opens the booking's card — through the real notification content intent.
 */
abstract class ReminderSwitchesBusinessTest(
    localeTag: String,
) : MultiBusinessE2eTest(localeTag) {
    @Inject lateinit var notifier: BookingNotifier

    private lateinit var sunrise: Business
    private lateinit var booking: Booking
    private val bookingDate = YearMonth.now().plusMonths(1).atDay(15)

    override suspend fun seed() {
        sunrise = seedOnboardedBusiness("Sunrise Gardens")
        seedBusiness("00000000-0000-0000-0000-00000000b002", "Alpha Lawn")
        booking = Fixtures.booking(startDate = bookingDate, totalAmountPaise = 2_00_000_00L).copy(customerName = "Meera")
        bookingRepository.saveBooking(booking)
    }

    @Test
    fun reminderForAnotherBusiness_selectsIt_thenOpensTheCard() {
        waitForContentDescription(string(R.string.business_switcher_open, "Alpha Lawn"))
        val key = ReminderLedgerKey.Upcoming(booking.id, daysAway = 1, startDate = bookingDate)
        notifier.postUpcomingReminder(booking.id, "Meera", 1, key, sunrise.id)
        awaitNotification(BookingNotifier.UPCOMING_NOTIFICATION_TAG, booking.id.hashCode()).notification.contentIntent.send()

        waitForContentDescription(string(R.string.business_switcher_open, "Sunrise Gardens"))
        waitForText(string(R.string.booking_card_payments_title))
        waitForText("Meera", substring = true)
        assertThat(activeBusinessId()).isEqualTo(sunrise.id)
    }
}

@HiltAndroidTest
class BusinessSwitcherEnTest : BusinessSwitcherTest("en")

@HiltAndroidTest
class BusinessSwitcherHiTest : BusinessSwitcherTest("hi")

@HiltAndroidTest
class BusinessSwitcherHiLatnTest : BusinessSwitcherTest("hi-Latn")

@HiltAndroidTest
class CreateBusinessFromSwitcherEnTest : CreateBusinessFromSwitcherTest("en")

@HiltAndroidTest
class CreateBusinessFromSwitcherHiTest : CreateBusinessFromSwitcherTest("hi")

@HiltAndroidTest
class CreateBusinessFromSwitcherHiLatnTest : CreateBusinessFromSwitcherTest("hi-Latn")

@HiltAndroidTest
class SwitchDropsOldBusinessScreensEnTest : SwitchDropsOldBusinessScreensTest("en")

@HiltAndroidTest
class SwitchDropsOldBusinessScreensHiTest : SwitchDropsOldBusinessScreensTest("hi")

@HiltAndroidTest
class ReminderSwitchesBusinessEnTest : ReminderSwitchesBusinessTest("en")

@HiltAndroidTest
class ReminderSwitchesBusinessHiTest : ReminderSwitchesBusinessTest("hi")
