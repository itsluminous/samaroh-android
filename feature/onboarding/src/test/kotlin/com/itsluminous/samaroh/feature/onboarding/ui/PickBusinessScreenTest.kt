package com.itsluminous.samaroh.feature.onboarding.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.testing.Fixtures
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ADR-116 first-sign-in picker: the given order, no current marker, Create new business last. */
@RunWith(RobolectricTestRunner::class)
class PickBusinessScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val choices =
        listOf(
            BusinessChoice(Fixtures.business(id = "biz-a", name = "Krishna Vatika"), isOwner = true),
            BusinessChoice(Fixtures.business(id = "biz-b", name = "Shree Ganesh Marriage Hall"), isOwner = true),
            BusinessChoice(Fixtures.business(id = "biz-c", name = "Royal Banquet & Lawns"), isOwner = false),
        )

    @Test
    fun `lists the businesses in order, none marked current, Create new business last`() {
        val picked = mutableListOf<String>()
        var creates = 0
        compose.setContent {
            SamarohTheme { PickBusinessScreen(businesses = choices, onPick = { picked += it }, onCreate = { creates++ }) }
        }
        compose.onNodeWithText(context.getString(R.string.business_picker_title)).assertExists()
        val rows = compose.onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
        rows.assertCountEquals(3)
        val nodes = rows.fetchSemanticsNodes()
        assertThat(nodes.none { it.config.getOrElseNullable(SemanticsProperties.Selected) { null } == true }).isTrue()
        val tops = nodes.map { it.boundsInRoot.top }
        assertThat(tops).isInOrder()
        val createTop =
            compose
                .onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertThat(createTop).isGreaterThan(tops.last())

        compose.onNodeWithText("Royal Banquet & Lawns", useUnmergedTree = true).performClick()
        assertThat(picked).containsExactly("biz-c")
        compose.onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).performClick()
        assertThat(creates).isEqualTo(1)
    }

    @Test
    fun `invitations come after the businesses and before Create new business`() {
        val accepted = mutableListOf<String>()
        compose.setContent {
            SamarohTheme {
                PickBusinessScreen(
                    businesses = choices,
                    onPick = {},
                    onCreate = {},
                    invitations = listOf(PendingInvitation("inv-1", "biz-inv", "Mangalam Garden", "Ravi")),
                    onAcceptInvitation = { accepted += it.memberId },
                )
            }
        }
        val lastBusiness =
            compose
                .onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .maxOf { it.boundsInRoot.bottom }
        val header = compose.onNodeWithTag(INVITATIONS_HEADER_TEST_TAG, useUnmergedTree = true).fetchSemanticsNode()
        val row = compose.onNodeWithTag(INVITATION_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNode()
        val createTop =
            compose
                .onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertThat(header.boundsInRoot.top).isAtLeast(lastBusiness)
        assertThat(row.boundsInRoot.bottom).isAtMost(createTop)
        compose.onNodeWithText(context.getString(R.string.onboarding_join_accept)).performClick()
        assertThat(accepted).containsExactly("inv-1")
    }

    @Test
    fun `initials take the first grapheme of the first two words`() {
        assertThat(businessInitials("Shree Ganesh Marriage Hall")).isEqualTo("SG")
        assertThat(businessInitials("  krishna  ")).isEqualTo("K")
        // A Devanagari consonant keeps its vowel sign (one grapheme).
        assertThat(businessInitials("गणेश हॉल")).isEqualTo("गहॉ")
        assertThat(businessInitials("")).isEmpty()
    }
}
