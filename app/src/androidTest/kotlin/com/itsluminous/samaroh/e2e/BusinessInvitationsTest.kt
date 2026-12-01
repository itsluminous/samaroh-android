package com.itsluminous.samaroh.e2e

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.LocaleList
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.onboarding.ui.BUSINESS_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.CREATE_BUSINESS_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.INVITATIONS_HEADER_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.INVITATION_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.InvitationsStepScreen
import com.itsluminous.samaroh.feature.onboarding.ui.PickBusinessScreen
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.inject.Inject

/** The account and server of the invitation e2e (ADR-117). */
private object InvitationFixture {
    const val MANGALAM_ID = "00000000-0000-0000-0000-00000000b0b1"
    const val MY_INVITE_ID = "00000000-0000-0000-0000-0000000000d1"
    const val SITA_INVITE_ID = "00000000-0000-0000-0000-0000000000d2"
    const val GITA_INVITE_ID = "00000000-0000-0000-0000-0000000000d3"
    const val ELSEWHERE_ID = "00000000-0000-0000-0000-00000000b0b2"
    const val MY_EMAIL = "owner@example.com"

    val me = Session(userId = Fixtures.USER_ID, email = MY_EMAIL)

    fun invited(
        id: String,
        businessId: String,
        email: String,
        displayName: String,
    ) = BusinessMember(
        id = id,
        businessId = businessId,
        invitedEmail = email,
        userId = null,
        displayName = displayName,
        status = MemberStatus.INVITED,
        createdAt = Fixtures.NOW,
        updatedAt = Fixtures.NOW,
    )

    /**
     * The signed-in account owns Sunrise Gardens and is invited to Mangalam Garden. As the
     * owner it also reads Sita's pending invitation to Sunrise Gardens (002 RLS) — which must
     * never be offered to it.
     */
    fun server(): TestMembershipRefresher.Server =
        TestMembershipRefresher.Server(
            businesses =
                listOf(
                    Fixtures
                        .business(
                            id = MANGALAM_ID,
                            name = "Mangalam Garden",
                        ).copy(ownerUserId = "00000000-0000-0000-0000-0000000000ee"),
                ),
            members =
                listOf(
                    // The owner lets Asha see bookings: accepting lands on Mangalam's calendar.
                    invited(MY_INVITE_ID, MANGALAM_ID, MY_EMAIL, "Asha")
                        .copy(permissions = MemberPermissions(booking = BookingPermissions(view = true))),
                    invited(SITA_INVITE_ID, Fixtures.BUSINESS_ID, "sita@example.com", "Sita"),
                    // Another person's invitation to a business this account does NOT use: only
                    // the own-invitation rule (not the usable-set filter) can drop it.
                    invited(GITA_INVITE_ID, ELSEWHERE_ID, "gita@example.com", "Gita"),
                ),
        )
}

/** Waits until [refresher] finished a read after [before] reads, then lets the UI settle. */
private fun LocalizedE2eTest.awaitReadOf(
    refresher: TestMembershipRefresher,
    before: Int,
) {
    compose.waitUntil(UI_TIMEOUT_MS) { refresher.reads.get() > before }
    compose.waitForIdle()
}

/**
 * ADR-117 on the real shell: the switcher lists ONLY the account's own pending invitation,
 * after the businesses and before Create new business (still last); Accept & join activates
 * it and lands in that business.
 */
abstract class SwitcherInvitationsTest(
    localeTag: String,
) : MultiBusinessE2eTest(localeTag) {
    @Inject lateinit var sessionHolder: TestSessionHolder

    @Inject lateinit var refresher: TestMembershipRefresher

    private fun awaitRead(before: Int) = awaitReadOf(refresher, before)

    override suspend fun seed() {
        pinLightTheme()
        seedOnboardedBusiness("Sunrise Gardens")
        refresher.server = InvitationFixture.server()
        sessionHolder.override.value = InvitationFixture.me
    }

    @Test
    fun ownInvitationListed_acceptActivatesThenOpensIt() {
        openSwitcher("Sunrise Gardens")
        awaitRows(1)
        waitForText(string(R.string.business_invites_title))
        waitForText("Mangalam Garden")
        waitForText(string(R.string.onboarding_join_invited_as, "Asha"))
        // Sita's invitation to the business this account owns is never offered.
        assertThat(compose.onAllNodesWithTag(INVITATION_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes()).hasSize(1)
        for (name in listOf("Sita", "Gita")) {
            assertThat(
                compose.onAllNodesWithText(string(R.string.onboarding_join_invited_as, name), useUnmergedTree = true).fetchSemanticsNodes(),
            ).isEmpty()
        }
        val invitationBottom =
            compose
                .onNodeWithTag(INVITATION_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.bottom
        val createTop =
            compose
                .onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertThat(invitationBottom).isAtMost(createTop)
        screenshotBothThemes("invites-switcher")

        waitForText(string(R.string.onboarding_join_accept)).tap()
        waitForContentDescription(string(R.string.business_switcher_open, "Mangalam Garden"))
        assertThat(refresher.activated).containsExactly(InvitationFixture.MY_INVITE_ID)
        assertThat(activeBusinessId()).isEqualTo(InvitationFixture.MANGALAM_ID)
        waitForContentDescription(string(R.string.booking_calendar_prev_month))
        screenshotBothThemes("invites-accepted")

        // The joined business is now a usable business, not an invitation.
        val readsBefore = refresher.reads.get()
        openSwitcher("Mangalam Garden")
        awaitRows(2)
        awaitRead(readsBefore)
        assertThat(compose.onAllNodesWithTag(INVITATIONS_HEADER_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
    }
}

/** ADR-117 offline: invitations need the network, so the switcher shows none (as web), and nothing is activated. */
abstract class SwitcherInvitationsOfflineTest(
    localeTag: String,
) : MultiBusinessE2eTest(localeTag) {
    @Inject lateinit var sessionHolder: TestSessionHolder

    @Inject lateinit var refresher: TestMembershipRefresher

    private fun awaitRead(before: Int) = awaitReadOf(refresher, before)

    override suspend fun seed() {
        pinLightTheme()
        seedOnboardedBusiness("Sunrise Gardens")
        refresher.server = InvitationFixture.server()
        refresher.online = false
        sessionHolder.override.value = InvitationFixture.me
    }

    @Test
    fun offline_noInvitationsSection_createStillLast() {
        openSwitcher("Sunrise Gardens")
        awaitRows(1)
        // Absence only counts once the (failed) read has finished.
        awaitRead(0)
        assertThat(compose.onAllNodesWithTag(INVITATIONS_HEADER_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
        assertThat(compose.onAllNodesWithText("Mangalam Garden", useUnmergedTree = true).fetchSemanticsNodes()).isEmpty()
        assertThat(refresher.activated).isEmpty()
        screenshot("invites-switcher-offline-light")
    }
}

/**
 * ADR-117 sign-in surfaces on a device, per locale and theme. The hermetic suite pins
 * Supabase unconfigured (no real sign-in), so the step that decides to show them is covered
 * by `OnboardingViewModelTest`; this renders what it shows: the picker with an Invitations
 * section (Create still last) and the after-sign-in invitations step.
 */
abstract class InvitationScreensDeviceTest(
    private val localeTag: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val localized: Context by lazy {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(app.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(localeTag))) }
        app.createConfigurationContext(config)
    }

    private val invitation = PendingInvitation(InvitationFixture.MY_INVITE_ID, InvitationFixture.MANGALAM_ID, "Mangalam Garden", "Asha")

    private val choices =
        listOf(
            BusinessChoice(Fixtures.business(id = "biz-a", name = "Krishna Vatika"), isOwner = true),
            BusinessChoice(Fixtures.business(id = "biz-b", name = "Shree Ganesh Marriage Hall"), isOwner = false),
        )

    private var dark by mutableStateOf(false)

    private fun screenshot(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("screenshotDir") ?: return
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val app = ApplicationProvider.getApplicationContext<Context>()
        val out = File(app.getExternalFilesDir(null), dir).apply { mkdirs() }
        File(out, "$name-$localeTag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides localized.resources.configuration) {
                SamarohTheme(darkTheme = dark, dynamicColor = false) {
                    // A Surface, as the app's scaffold: it sets the content colour unstyled text uses.
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.safeDrawingPadding()) { content() }
                    }
                }
            }
        }
    }

    @Test
    fun picker_listsInvitationAfterBusinesses_createLast() {
        show {
            PickBusinessScreen(
                businesses = choices,
                onPick = {},
                onCreate = {},
                invitations = listOf(invitation),
            )
        }
        compose.waitUntil(UI_TIMEOUT_MS) {
            compose.onAllNodesWithTag(INVITATION_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText(localized.getString(R.string.business_invites_title)).assertExists()
        val lastBusiness =
            compose
                .onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .maxOf { it.boundsInRoot.bottom }
        val row = compose.onNodeWithTag(INVITATION_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val createTop =
            compose
                .onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertThat(row.top).isAtLeast(lastBusiness)
        assertThat(row.bottom).isAtMost(createTop)
        screenshot("invites-picker-light")
        dark = true
        screenshot("invites-picker-dark")
        // Tapping is covered by the Robolectric screen tests (ADR-109: no bare clicks here).
        compose.onNodeWithText(localized.getString(R.string.onboarding_join_accept)).assertExists()
    }

    @Test
    fun signInStep_showsAcceptNotNowCheckAgain() {
        show {
            InvitationsStepScreen(
                invitations = listOf(invitation),
                onAccept = {},
                onNotNow = {},
                onCheckAgain = {},
            )
        }
        compose.waitUntil(UI_TIMEOUT_MS) {
            compose.onAllNodesWithText("Mangalam Garden").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(localized.getString(R.string.onboarding_join_title)).assertExists()
        compose.onNodeWithText(localized.getString(R.string.business_invites_sign_in_subtitle)).assertExists()
        screenshot("invites-signin-light")
        dark = true
        screenshot("invites-signin-dark")
        compose.onNodeWithText(localized.getString(R.string.onboarding_join_accept)).assertExists()
        compose.onNodeWithText(localized.getString(R.string.business_invites_not_now)).assertExists()
        compose.onNodeWithText(localized.getString(R.string.onboarding_join_refresh)).assertExists()
    }
}

@HiltAndroidTest
class SwitcherInvitationsEnTest : SwitcherInvitationsTest("en")

@HiltAndroidTest
class SwitcherInvitationsHiTest : SwitcherInvitationsTest("hi")

@HiltAndroidTest
class SwitcherInvitationsHiLatnTest : SwitcherInvitationsTest("hi-Latn")

@HiltAndroidTest
class SwitcherInvitationsOfflineEnTest : SwitcherInvitationsOfflineTest("en")

@HiltAndroidTest
class SwitcherInvitationsOfflineHiTest : SwitcherInvitationsOfflineTest("hi")

class InvitationScreensEnDeviceTest : InvitationScreensDeviceTest("en")

class InvitationScreensHiDeviceTest : InvitationScreensDeviceTest("hi")

class InvitationScreensHiLatnDeviceTest : InvitationScreensDeviceTest("hi-Latn")
