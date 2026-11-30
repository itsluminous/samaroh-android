package com.itsluminous.samaroh.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.feature.booking.BOOKING_ROUTE
import com.itsluminous.samaroh.feature.expenses.EXPENSES_ROUTE
import com.itsluminous.samaroh.feature.files.FILES_ROUTE
import com.itsluminous.samaroh.feature.inventory.INVENTORY_ROUTE
import com.itsluminous.samaroh.feature.notes.NOTES_ROUTE

/** The module tabs (§0, ADR-085/087). Labels are catalog keys; icons are decorative duplicates of the label. */
private data class TopLevelDestination(
    val route: String,
    @StringRes val labelRes: Int,
    val icon: ImageVector,
)

private val topLevelDestinations =
    listOf(
        TopLevelDestination(BOOKING_ROUTE, R.string.common_nav_booking, Icons.Filled.CalendarMonth),
        TopLevelDestination(EXPENSES_ROUTE, R.string.common_nav_expenses, Icons.Filled.AccountBalanceWallet),
        TopLevelDestination(INVENTORY_ROUTE, R.string.common_nav_inventory, Icons.Filled.Inventory2),
        // NOTES tab (ADR-077): hidden without notes.view like every module tab.
        TopLevelDestination(NOTES_ROUTE, R.string.notes_nav_tab, Icons.AutoMirrored.Filled.StickyNote2),
        // FILES tab (ADR-085/087): fifth module — takes the bar slot the Menu used to
        // hold; the Menu itself lives behind the title-bar kebab now.
        TopLevelDestination(FILES_ROUTE, R.string.files_nav_tab, Icons.Filled.Folder),
    )

/**
 * The shell's bottom navigation bar (the Scaffold `bottomBar` slot): the member's visible
 * module tabs in canonical order, or NOTHING when [NavPermissions.showsBottomBar] says no
 * (fewer than two visible modules, ADR-112). Emitting nothing collapses the slot, so the
 * Scaffold's content padding falls back to the system navigation-bar inset alone — no
 * bar-height gap is left behind.
 *
 * @param currentTab the tab whose route is in the current destination's hierarchy
 *   ([NavTabSelection.selectedTab]); null inside the Menu graph selects nothing.
 */
@Composable
internal fun ShellBottomBar(
    visibleTabs: List<String>,
    currentTab: String?,
    onTabClick: (String) -> Unit,
) {
    if (!NavPermissions.showsBottomBar(visibleTabs)) return
    NavigationBar {
        topLevelDestinations.filter { it.route in visibleTabs }.forEach { destination ->
            val label = stringResource(destination.labelRes)
            NavigationBarItem(
                // Hierarchy-based selection (ADR-042): the tab highlights on every
                // destination nested under it, not just its own route; inside the Menu
                // graph nothing is selected.
                selected = currentTab == destination.route,
                onClick = { onTabClick(destination.route) },
                icon = { Icon(destination.icon, contentDescription = label) },
                label = { Text(label) },
            )
        }
    }
}
