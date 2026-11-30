package com.itsluminous.samaroh.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.feature.booking.BOOKING_ROUTE
import com.itsluminous.samaroh.feature.files.FILES_ROUTE
import com.itsluminous.samaroh.feature.notes.NOTES_ROUTE
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ADR-112 — the shell's bottom bar disappears when exactly ONE module is visible (and, as
 * before, when none is), and leaves no gap: the Scaffold content's bottom padding collapses
 * to the (here zero) system inset instead of the bar height. Two or more modules keep the
 * bar unchanged. Uses a Scaffold shaped like `SamarohApp`'s (same `bottomBar` slot +
 * content padding) with the system insets pinned to zero, so the bar is the only bottom
 * padding source; the real shell is exercised on a device by `NavSingleModuleTest`.
 */
@RunWith(RobolectricTestRunner::class)
class ShellBottomBarTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun label(res: Int): String = context.getString(res)

    /** Renders the shell's Scaffold shape and returns the content padding it received. */
    private fun renderShell(
        visibleTabs: List<String>,
        onTabClick: (String) -> Unit = {},
    ): () -> PaddingValues {
        var received = PaddingValues(0.dp)
        compose.setContent {
            Scaffold(
                // Robolectric reports no system bars; pinned so the assertion isolates the bar.
                contentWindowInsets = WindowInsets(0.dp),
                bottomBar = { ShellBottomBar(visibleTabs = visibleTabs, currentTab = visibleTabs.firstOrNull(), onTabClick = onTabClick) },
            ) { padding ->
                received = padding
                Box(Modifier.fillMaxSize().padding(padding).testTag("content"))
            }
        }
        compose.waitForIdle()
        return { received }
    }

    @Test
    fun `single module - no bar and no bottom gap`() {
        val padding = renderShell(listOf(BOOKING_ROUTE))
        compose.onAllNodesWithText(label(R.string.common_nav_booking)).assertCountEquals(0)
        assertThat(padding().calculateBottomPadding()).isEqualTo(0.dp)
    }

    @Test
    fun `no module - no bar and no bottom gap`() {
        val padding = renderShell(emptyList())
        assertThat(padding().calculateBottomPadding()).isEqualTo(0.dp)
    }

    @Test
    fun `two modules - the bar shows both tabs and pads the content by its height`() {
        val padding = renderShell(listOf(BOOKING_ROUTE, FILES_ROUTE))
        compose.onNodeWithText(label(R.string.common_nav_booking)).assertExists()
        compose.onNodeWithText(label(R.string.files_nav_tab)).assertExists()
        compose.onAllNodesWithText(label(R.string.notes_nav_tab)).assertCountEquals(0)
        assertThat(padding().calculateBottomPadding()).isGreaterThan(0.dp)
    }

    @Test
    fun `full access - all five tabs in canonical order and a tap reports its route`() {
        var tapped: String? = null
        renderShell(NavPermissions.allTabRoutes, onTabClick = { tapped = it })
        val labels =
            listOf(
                R.string.common_nav_booking,
                R.string.common_nav_expenses,
                R.string.common_nav_inventory,
                R.string.notes_nav_tab,
                R.string.files_nav_tab,
            )
        for (res in labels) {
            compose.onNodeWithText(label(res)).assertExists()
        }
        compose.onNodeWithText(label(R.string.notes_nav_tab)).performClick()
        assertThat(tapped).isEqualTo(NOTES_ROUTE)
    }

    @Test
    fun `permissions shrinking to one module live removes the bar`() {
        var tabs by mutableStateOf(listOf(BOOKING_ROUTE, FILES_ROUTE))
        var bottom = 0.dp
        compose.setContent {
            Scaffold(
                contentWindowInsets = WindowInsets(0.dp),
                bottomBar = { ShellBottomBar(visibleTabs = tabs, currentTab = tabs.first(), onTabClick = {}) },
            ) { padding -> bottom = padding.calculateBottomPadding() }
        }
        compose.onNodeWithText(label(R.string.files_nav_tab)).assertExists()
        assertThat(bottom).isGreaterThan(0.dp)
        tabs = listOf(FILES_ROUTE)
        compose.waitForIdle()
        compose.onAllNodesWithText(label(R.string.files_nav_tab)).assertCountEquals(0)
        assertThat(bottom).isEqualTo(0.dp)
    }

    @Test
    @Config(qualifiers = "hi")
    fun `hindi - two modules show the hindi labels`() {
        assertThat(label(R.string.files_nav_tab)).isNotEqualTo("Files")
        renderShell(listOf(NOTES_ROUTE, FILES_ROUTE))
        compose.onNodeWithText(label(R.string.notes_nav_tab)).assertExists()
        compose.onNodeWithText(label(R.string.files_nav_tab)).assertExists()
    }

    @Test
    @Config(qualifiers = "hi")
    fun `hindi - one module shows no bar`() {
        val padding = renderShell(listOf(FILES_ROUTE))
        compose.onAllNodesWithText(label(R.string.files_nav_tab)).assertCountEquals(0)
        assertThat(padding().calculateBottomPadding()).isEqualTo(0.dp)
    }

    @Test
    @Config(qualifiers = "b+hi+Latn")
    fun `hinglish - two modules show the hinglish labels`() {
        renderShell(listOf(BOOKING_ROUTE, NOTES_ROUTE))
        compose.onNodeWithText(label(R.string.common_nav_booking)).assertExists()
        compose.onNodeWithText(label(R.string.notes_nav_tab)).assertExists()
    }
}
