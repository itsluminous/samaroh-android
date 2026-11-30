package com.itsluminous.samaroh.feature.onboarding.ui

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ADR-117 after-sign-in invitations step: cards, Accept & join, Not now, Check again. */
@RunWith(RobolectricTestRunner::class)
class InvitationsStepScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val invitation = PendingInvitation("inv-1", "biz-inv", "Mangalam Garden", "Ravi")

    private val calls = mutableListOf<String>()

    private fun show(
        acceptingId: String? = null,
        failedId: String? = null,
        enabled: Boolean = true,
    ) {
        compose.setContent {
            SamarohTheme {
                InvitationsStepScreen(
                    invitations = listOf(invitation),
                    onAccept = { calls += "accept:${it.memberId}" },
                    onNotNow = { calls += "not_now" },
                    onCheckAgain = { calls += "check_again" },
                    acceptingInvitationId = acceptingId,
                    failedInvitationId = failedId,
                    enabled = enabled,
                )
            }
        }
    }

    @Test
    fun `shows the invitation with Accept and join, Not now and Check again`() {
        show()
        compose.onNodeWithText(context.getString(R.string.onboarding_join_title)).assertExists()
        compose.onNodeWithText(context.getString(R.string.business_invites_sign_in_subtitle)).assertExists()
        compose.onAllNodesWithTag(INVITATION_CARD_TEST_TAG).assertCountEquals(1)
        compose.onNodeWithText("Mangalam Garden").assertExists()
        compose.onNodeWithText(context.getString(R.string.onboarding_join_invited_as, "Ravi")).assertExists()

        compose.onNodeWithText(context.getString(R.string.onboarding_join_accept)).performClick()
        compose.onNodeWithText(context.getString(R.string.business_invites_not_now)).performClick()
        compose.onNodeWithText(context.getString(R.string.onboarding_join_refresh)).performClick()
        assertThat(calls).containsExactly("accept:inv-1", "not_now", "check_again").inOrder()
    }

    @Test
    fun `while accepting, the button reads Loading and nothing else can be tapped`() {
        show(acceptingId = "inv-1", enabled = false)
        compose.onNodeWithText(context.getString(R.string.common_state_loading)).assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.business_invites_not_now)).assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.onboarding_join_refresh)).assertIsNotEnabled()
    }

    @Test
    fun `a failed accept shows the error on its card`() {
        show(failedId = "inv-1")
        compose.onNodeWithText(context.getString(R.string.onboarding_join_accept_failed)).assertExists()
    }
}
