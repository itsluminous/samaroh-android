package com.itsluminous.samaroh.e2e

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.data.repository.MemberRepository
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import javax.inject.Inject

/** Signed-in member who is NOT the fixture business's owner. */
private const val MEMBER_USER_ID = "00000000-0000-0000-0000-0000000000ab"

/**
 * ADR-112 on the real shell: a member who can view exactly ONE module (Booking) gets no
 * bottom bar; the title-bar Menu kebab opens the Menu, whose back arrow returns to the
 * module; dropping the member session (owner-mode default, all five modules) brings the
 * bar back live. Runs per locale; labels come from the app's resources under the run's locale.
 *
 * Pass `-e screenshotDir <name>` to also save PNGs under the app's external files dir
 * (evidence capture only; the assertions do not depend on it).
 */
abstract class NavSingleModuleTest(
    localeTag: String,
) : LocalizedE2eTest(localeTag) {
    @Inject lateinit var memberRepository: MemberRepository

    @Inject lateinit var sessionHolder: TestSessionHolder

    override suspend fun seed() {
        seedOnboardedBusiness()
        memberRepository.saveMember(
            BusinessMember(
                id = "00000000-0000-0000-0000-0000000000cd",
                businessId = Fixtures.BUSINESS_ID,
                invitedEmail = "member@example.com",
                userId = MEMBER_USER_ID,
                displayName = "Member",
                status = MemberStatus.ACTIVE,
                permissions = MemberPermissions(booking = BookingPermissions(view = true)),
                createdAt = Fixtures.NOW,
                updatedAt = Fixtures.NOW,
            ),
        )
        sessionHolder.override.value = Session(userId = MEMBER_USER_ID, email = "member@example.com")
    }

    private fun countText(text: String): Int = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun screenshot(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("screenshotDir") ?: return
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val app = ApplicationProvider.getApplicationContext<Context>()
        val out = File(app.getExternalFilesDir(null), dir).apply { mkdirs() }
        File(out, "$name-$localeTag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun singleModule_noBottomBar_kebabOpensMenu_backReturns() {
        // The kebab is there once the shell resolved the member's tabs (it waits for them).
        val kebab = waitForContentDescription(string(R.string.common_nav_menu))
        // No bottom bar: none of the module tab labels is on screen — not even Booking's.
        val hidden =
            listOf(
                R.string.common_nav_booking,
                R.string.common_nav_expenses,
                R.string.common_nav_inventory,
                R.string.files_nav_tab,
                R.string.notes_nav_tab,
            )
        for (res in hidden) {
            assertThat(countText(string(res))).isEqualTo(0)
        }
        screenshot("nav-single-booking")

        kebab.tap()
        waitForText(string(R.string.menu_home_title))
        screenshot("nav-single-menu")
        // The Menu is pushed over the module, so its home offers the back arrow.
        waitForContentDescription(string(R.string.common_action_close)).tap()
        waitUntilGone(string(R.string.menu_home_title))
        waitForContentDescription(string(R.string.common_nav_menu))
        assertThat(countText(string(R.string.common_nav_booking))).isEqualTo(0)

        // Control, live: dropping the member session falls back to the owner-mode default
        // (all five modules) and the bar comes back without a relaunch.
        sessionHolder.override.value = null
        waitForText(string(R.string.files_nav_tab))
        val shown =
            listOf(
                R.string.common_nav_booking,
                R.string.common_nav_expenses,
                R.string.common_nav_inventory,
                R.string.notes_nav_tab,
            )
        for (res in shown) {
            waitForText(string(res))
        }
        screenshot("nav-multi-booking")
    }
}

/**
 * ADR-112, root-Menu leg: a member with NO module starts on the Menu (no bar, no back arrow).
 * When a sync grants exactly one module live there is still no bar, so the Menu home's back
 * arrow appears and opens that module.
 */
abstract class NavRootMenuGainsModuleTest(
    localeTag: String,
) : LocalizedE2eTest(localeTag) {
    @Inject lateinit var memberRepository: MemberRepository

    @Inject lateinit var sessionHolder: TestSessionHolder

    private fun member(permissions: MemberPermissions) =
        BusinessMember(
            id = "00000000-0000-0000-0000-0000000000ce",
            businessId = Fixtures.BUSINESS_ID,
            invitedEmail = "member@example.com",
            userId = MEMBER_USER_ID,
            displayName = "Member",
            status = MemberStatus.ACTIVE,
            permissions = permissions,
            createdAt = Fixtures.NOW,
            updatedAt = Fixtures.NOW,
        )

    override suspend fun seed() {
        seedOnboardedBusiness()
        memberRepository.saveMember(member(MemberPermissions()))
        sessionHolder.override.value = Session(userId = MEMBER_USER_ID, email = "member@example.com")
    }

    private fun count(description: String): Int =
        compose.onAllNodesWithContentDescription(description, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun rootMenu_gainsOneModuleLive_backArrowOpensIt() {
        waitForText(string(R.string.menu_home_title))
        assertThat(count(string(R.string.common_action_close))).isEqualTo(0)

        runBlocking { memberRepository.saveMember(member(MemberPermissions(booking = BookingPermissions(view = true)))) }
        waitForContentDescription(string(R.string.common_action_close)).tap()

        // The Booking calendar is open (its month navigation is on screen).
        waitForContentDescription(string(R.string.booking_calendar_prev_month))
        waitForContentDescription(string(R.string.common_nav_menu))
        assertThat(compose.onAllNodesWithText(string(R.string.common_nav_booking), useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
    }
}

@HiltAndroidTest
class NavRootMenuGainsModuleEnTest : NavRootMenuGainsModuleTest("en")

@HiltAndroidTest
class NavRootMenuGainsModuleHiTest : NavRootMenuGainsModuleTest("hi")

@HiltAndroidTest
class NavSingleModuleEnTest : NavSingleModuleTest("en")

@HiltAndroidTest
class NavSingleModuleHiTest : NavSingleModuleTest("hi")

@HiltAndroidTest
class NavSingleModuleHiLatnTest : NavSingleModuleTest("hi-Latn")
