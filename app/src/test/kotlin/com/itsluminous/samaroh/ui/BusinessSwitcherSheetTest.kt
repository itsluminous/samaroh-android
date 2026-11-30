package com.itsluminous.samaroh.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.designsystem.component.SHEET_FOOTER_TEST_TAG
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.onboarding.ui.BUSINESS_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.CREATE_BUSINESS_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.INVITATIONS_HEADER_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.INVITATION_ROW_TEST_TAG
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ADR-116 switcher sheet: provider order, current marked, Create new business ALWAYS last. */
@RunWith(RobolectricTestRunner::class)
class BusinessSwitcherSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val three =
        listOf(
            BusinessChoice(Fixtures.business(id = "biz-a", name = "Krishna Vatika"), isOwner = true),
            BusinessChoice(Fixtures.business(id = "biz-b", name = "Shree Ganesh Marriage Hall"), isOwner = true),
            BusinessChoice(Fixtures.business(id = "biz-c", name = "Royal Banquet & Lawns"), isOwner = false),
        )

    private val selected = mutableListOf<String>()
    private var creates = 0
    private val accepted = mutableListOf<String>()

    private val invitation = PendingInvitation("inv-1", "biz-inv", "Mangalam Garden", "Ravi")

    private fun show(
        businesses: List<BusinessChoice>,
        current: String,
        invitations: List<PendingInvitation> = emptyList(),
        acceptingId: String? = null,
        failedId: String? = null,
    ) {
        compose.setContent {
            SamarohTheme {
                BusinessSwitcherSheet(
                    businesses = businesses,
                    currentBusinessId = current,
                    onSelect = { selected += it },
                    onCreate = { creates++ },
                    onDismiss = {},
                    invitations = invitations,
                    onAcceptInvitation = { accepted += it.memberId },
                    acceptingInvitationId = acceptingId,
                    failedInvitationId = failedId,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun assertCreateIsLast(rows: Int) {
        val rowNodes = compose.onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
        rowNodes.assertCountEquals(rows)
        val create = compose.onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
        // Pinned in the sheet footer, below every business row.
        create.assert(hasAnyAncestor(hasTestTag(SHEET_FOOTER_TEST_TAG)))
        val createTop = create.fetchSemanticsNode().boundsInRoot.top
        assertThat(rowNodes.fetchSemanticsNodes().map { it.boundsInRoot.bottom }.maxOrNull()!!).isAtMost(createTop)
    }

    private fun currentRows(): Int =
        compose.onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes().count {
            it.config.getOrElseNullable(SemanticsProperties.Selected) { null } == true
        }

    @Test
    fun `three businesses - current marked, Create new business last`() {
        show(three, current = "biz-b")
        compose.onNodeWithText(context.getString(R.string.business_switcher_title)).assertExists()
        assertCreateIsLast(rows = 3)
        compose.onNodeWithText("Shree Ganesh Marriage Hall", useUnmergedTree = true).assert(hasAnyAncestor(isSelected()))
        assertThat(currentRows()).isEqualTo(1)
        val roleCurrent =
            context.getString(R.string.business_switcher_role_current, context.getString(R.string.menu_members_owner_badge))
        compose.onNodeWithText(roleCurrent, useUnmergedTree = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.business_role_member), useUnmergedTree = true).assertExists()
    }

    @Test
    fun `one business - it plus Create new business`() {
        show(three.take(1), current = "biz-a")
        assertCreateIsLast(rows = 1)
        assertThat(currentRows()).isEqualTo(1)
        compose.onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).performClick()
        assertThat(creates).isEqualTo(1)
    }

    // ---- Pending invitations (ADR-117) ----

    @Test
    fun `invitations are listed after the businesses and Create new business stays last`() {
        show(three, current = "biz-b", invitations = listOf(invitation))
        assertCreateIsLast(rows = 3)
        val header = compose.onNodeWithTag(INVITATIONS_HEADER_TEST_TAG, useUnmergedTree = true)
        header.assertExists()
        compose.onNodeWithText(context.getString(R.string.business_invites_title), useUnmergedTree = true).assertExists()
        val rowsBottom =
            compose
                .onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .maxOf { it.boundsInRoot.bottom }
        assertThat(header.fetchSemanticsNode().boundsInRoot.top).isAtLeast(rowsBottom)
        val invitationRow = compose.onNodeWithTag(INVITATION_ROW_TEST_TAG, useUnmergedTree = true)
        val createTop =
            compose
                .onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertThat(invitationRow.fetchSemanticsNode().boundsInRoot.bottom).isAtMost(createTop)
        compose.onNodeWithText("Mangalam Garden", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.onboarding_join_invited_as, "Ravi"), useUnmergedTree = true).assertExists()

        compose.onNodeWithText(context.getString(R.string.onboarding_join_accept)).performScrollTo().performClick()
        assertThat(accepted).containsExactly("inv-1")
    }

    @Test
    fun `no invitations - no Invitations section`() {
        show(three, current = "biz-b")
        compose.onNodeWithTag(INVITATIONS_HEADER_TEST_TAG, useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithTag(INVITATION_ROW_TEST_TAG, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `while an invitation is accepted, businesses and Create do nothing`() {
        show(three, current = "biz-b", invitations = listOf(invitation), acceptingId = "inv-1")
        compose.onNodeWithText(context.getString(R.string.common_state_loading)).assertIsNotEnabled()
        compose.onNodeWithText("Royal Banquet & Lawns", useUnmergedTree = true).performClick()
        compose.onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).performClick()
        assertThat(selected).isEmpty()
        assertThat(creates).isEqualTo(0)
    }

    @Test
    fun `a failed accept shows the error on its row`() {
        show(three, current = "biz-b", invitations = listOf(invitation), failedId = "inv-1")
        compose.onNodeWithText(context.getString(R.string.onboarding_join_accept_failed), useUnmergedTree = true).assertExists()
    }

    @Test
    fun `without a business name the row says Invited as once`() {
        show(three, current = "biz-b", invitations = listOf(invitation.copy(businessName = null)))
        compose
            .onAllNodesWithText(context.getString(R.string.onboarding_join_invited_as, "Ravi"), useUnmergedTree = true)
            .assertCountEquals(1)
    }

    @Test
    fun `tapping a business reports its id`() {
        show(three, current = "biz-b")
        compose.onNodeWithText("Royal Banquet & Lawns", useUnmergedTree = true).performClick()
        assertThat(selected).containsExactly("biz-c")
    }
}
