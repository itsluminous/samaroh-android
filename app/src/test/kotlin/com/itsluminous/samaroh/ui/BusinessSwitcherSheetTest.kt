package com.itsluminous.samaroh.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.designsystem.component.SHEET_FOOTER_TEST_TAG
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.onboarding.ui.BUSINESS_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.CREATE_BUSINESS_ROW_TEST_TAG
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

    private fun show(
        businesses: List<BusinessChoice>,
        current: String,
    ) {
        compose.setContent {
            SamarohTheme {
                BusinessSwitcherSheet(
                    businesses = businesses,
                    currentBusinessId = current,
                    onSelect = { selected += it },
                    onCreate = { creates++ },
                    onDismiss = {},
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

    @Test
    fun `tapping a business reports its id`() {
        show(three, current = "biz-b")
        compose.onNodeWithText("Royal Banquet & Lawns", useUnmergedTree = true).performClick()
        assertThat(selected).containsExactly("biz-c")
    }
}
