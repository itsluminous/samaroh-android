package com.itsluminous.samaroh.ui

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.navigation.HelpScreenIds
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.ExpensesPermissions
import com.itsluminous.samaroh.core.model.FilesPermissions
import com.itsluminous.samaroh.core.model.InventoryPermissions
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.NotesPermissions
import com.itsluminous.samaroh.feature.booking.BOOKING_ROUTE
import com.itsluminous.samaroh.feature.expenses.EXPENSES_ROUTE
import com.itsluminous.samaroh.feature.files.FILES_ROUTE
import com.itsluminous.samaroh.feature.inventory.INVENTORY_ROUTE
import com.itsluminous.samaroh.feature.menu.MENU_ROUTE
import com.itsluminous.samaroh.feature.menu.SYNC_STATUS_ROUTE
import com.itsluminous.samaroh.feature.notes.NOTES_ROUTE
import com.itsluminous.samaroh.feature.reports.REPORTS_ROUTE
import org.junit.Test

/**
 * Tab-level §3 gate: bottom-bar tabs by member `view` permissions. Since ADR-087 the
 * bar holds MODULES only (Files took the Menu's slot) and the Menu sits behind the
 * title-bar kebab, so a hidden module simply shortens the bar.
 */
class NavPermissionsTest {
    @Test
    fun `owner sees every module in canonical order and no menu tab`() {
        val tabs = NavPermissions.visibleTabRoutes(isOwner = true, permissions = MemberPermissions())
        assertThat(tabs).containsExactly(BOOKING_ROUTE, EXPENSES_ROUTE, INVENTORY_ROUTE, NOTES_ROUTE, FILES_ROUTE).inOrder()
        assertThat(tabs).doesNotContain(MENU_TAB_ROUTE)
    }

    @Test
    fun `files is the fifth bar tab for a full-permission owner (ADR-087)`() {
        val tabs = NavPermissions.visibleTabRoutes(isOwner = true, permissions = MemberPermissions())
        assertThat(tabs.last()).isEqualTo(FILES_ROUTE)
        assertThat(tabs).hasSize(5)
    }

    @Test
    fun `missing files view drops the files tab and nothing takes its place`() {
        val tabs =
            NavPermissions.visibleTabRoutes(
                isOwner = false,
                permissions =
                    MemberPermissions(
                        booking = BookingPermissions(view = true),
                        expenses = ExpensesPermissions(view = true),
                        inventory = InventoryPermissions(view = true),
                        notes = NotesPermissions(view = true),
                    ),
            )
        assertThat(tabs).containsExactly(BOOKING_ROUTE, EXPENSES_ROUTE, INVENTORY_ROUTE, NOTES_ROUTE).inOrder()
        assertThat(tabs).doesNotContain(MENU_TAB_ROUTE)
    }

    @Test
    fun `files view alone surfaces exactly the files tab but no bar (ADR-112)`() {
        val tabs =
            NavPermissions.visibleTabRoutes(
                isOwner = false,
                permissions = MemberPermissions(files = FilesPermissions(view = true)),
            )
        assertThat(tabs).containsExactly(FILES_ROUTE)
        assertThat(NavPermissions.startDestination(tabs)).isEqualTo(FILES_ROUTE)
        assertThat(NavPermissions.showsBottomBar(tabs)).isFalse()
    }

    @Test
    fun `any single visible module hides the bar, starts on it and keeps the menu kebab (ADR-112)`() {
        val singles =
            mapOf(
                BOOKING_ROUTE to MemberPermissions(booking = BookingPermissions(view = true)),
                EXPENSES_ROUTE to MemberPermissions(expenses = ExpensesPermissions(view = true)),
                INVENTORY_ROUTE to MemberPermissions(inventory = InventoryPermissions(view = true)),
                NOTES_ROUTE to MemberPermissions(notes = NotesPermissions(view = true)),
                FILES_ROUTE to MemberPermissions(files = FilesPermissions(view = true)),
            )
        for ((route, permissions) in singles) {
            val tabs = NavPermissions.visibleTabRoutes(isOwner = false, permissions = permissions)
            assertThat(tabs).containsExactly(route)
            assertThat(NavPermissions.showsBottomBar(tabs)).isFalse()
            assertThat(NavPermissions.startDestination(tabs)).isEqualTo(route)
            // The Menu stays reachable from the module: the kebab shows on the module's own
            // destination (it hides only inside the Menu graph).
            assertThat(NavPermissions.showsMenuKebab(listOf(route))).isTrue()
        }
    }

    @Test
    fun `menu back arrow pops when pushed over a tab`() {
        assertThat(NavPermissions.menuBack(hasParent = true, visibleTabs = listOf(BOOKING_ROUTE))).isEqualTo(MenuBack.Pop)
        assertThat(NavPermissions.menuBack(hasParent = true, visibleTabs = emptyList())).isEqualTo(MenuBack.Pop)
    }

    @Test
    fun `root menu gets no arrow without modules and opens the module once one appears (ADR-112)`() {
        assertThat(NavPermissions.menuBack(hasParent = false, visibleTabs = emptyList())).isNull()
        // 0 -> 1 live: no bar to tap, so the arrow is the way out.
        assertThat(NavPermissions.menuBack(hasParent = false, visibleTabs = listOf(FILES_ROUTE)))
            .isEqualTo(MenuBack.OpenTab(FILES_ROUTE))
        assertThat(NavPermissions.menuBack(hasParent = false, visibleTabs = listOf(EXPENSES_ROUTE, NOTES_ROUTE)))
            .isEqualTo(MenuBack.OpenTab(EXPENSES_ROUTE))
    }

    @Test
    fun `two or more visible modules keep the bar`() {
        assertThat(NavPermissions.showsBottomBar(listOf(BOOKING_ROUTE, FILES_ROUTE))).isTrue()
        assertThat(NavPermissions.showsBottomBar(NavPermissions.allTabRoutes)).isTrue()
        assertThat(NavPermissions.MIN_BAR_TABS).isEqualTo(2)
    }

    @Test
    fun `member with no permissions gets no bar and starts on the menu`() {
        val tabs = NavPermissions.visibleTabRoutes(isOwner = false, permissions = MemberPermissions())
        assertThat(tabs).isEmpty()
        assertThat(NavPermissions.showsBottomBar(tabs)).isFalse()
        assertThat(NavPermissions.startDestination(tabs)).isEqualTo(MENU_TAB_ROUTE)
    }

    @Test
    fun `viewer preset keeps every module`() {
        val tabs = NavPermissions.visibleTabRoutes(isOwner = false, permissions = MemberPermissions.viewer())
        assertThat(tabs).containsExactly(BOOKING_ROUTE, EXPENSES_ROUTE, INVENTORY_ROUTE, NOTES_ROUTE, FILES_ROUTE).inOrder()
    }

    @Test
    fun `missing booking view drops only the booking tab and moves the start destination`() {
        val tabs =
            NavPermissions.visibleTabRoutes(
                isOwner = false,
                permissions =
                    MemberPermissions(
                        expenses = ExpensesPermissions(view = true),
                        inventory = InventoryPermissions(view = true),
                        notes = NotesPermissions(view = true),
                    ),
            )
        assertThat(tabs).containsExactly(EXPENSES_ROUTE, INVENTORY_ROUTE, NOTES_ROUTE).inOrder()
        assertThat(NavPermissions.startDestination(tabs)).isEqualTo(EXPENSES_ROUTE)
    }

    @Test
    fun `missing expenses view drops only the expenses tab`() {
        val tabs =
            NavPermissions.visibleTabRoutes(
                isOwner = false,
                permissions =
                    MemberPermissions(
                        booking = BookingPermissions(view = true),
                        inventory = InventoryPermissions(view = true),
                    ),
            )
        assertThat(tabs).containsExactly(BOOKING_ROUTE, INVENTORY_ROUTE).inOrder()
    }

    @Test
    fun `missing inventory view drops only the inventory tab`() {
        val tabs =
            NavPermissions.visibleTabRoutes(
                isOwner = false,
                permissions =
                    MemberPermissions(
                        booking = BookingPermissions(view = true),
                        expenses = ExpensesPermissions(view = true),
                    ),
            )
        assertThat(tabs).containsExactly(BOOKING_ROUTE, EXPENSES_ROUTE).inOrder()
    }

    @Test
    fun `notes view alone surfaces exactly the notes tab (ADR-077)`() {
        val tabs =
            NavPermissions.visibleTabRoutes(
                isOwner = false,
                permissions = MemberPermissions(notes = NotesPermissions(view = true)),
            )
        assertThat(tabs).containsExactly(NOTES_ROUTE)
    }

    @Test
    fun `write permissions without view do not surface a tab`() {
        // A malformed grant (create/upload without view) must not leak the tab in.
        val tabs =
            NavPermissions.visibleTabRoutes(
                isOwner = false,
                permissions =
                    MemberPermissions(
                        booking = BookingPermissions(create = true),
                        notes = NotesPermissions(create = true),
                        files = FilesPermissions(upload = true),
                    ),
            )
        assertThat(tabs).isEmpty()
    }

    @Test
    fun `all tab routes are exactly the module routes`() {
        assertThat(NavPermissions.allTabRoutes).isEqualTo(NavPermissions.moduleRoutes)
        assertThat(NavPermissions.allTabRoutes).doesNotContain(MENU_TAB_ROUTE)
    }

    // ---- title-bar kebab (ADR-087): the Menu's only entry point ----

    @Test
    fun `kebab shows on every module tab`() {
        NavPermissions.moduleRoutes.forEach { route ->
            assertThat(NavPermissions.showsMenuKebab(listOf(route))).isTrue()
        }
    }

    @Test
    fun `kebab hides inside the menu graph and its subscreens`() {
        assertThat(NavPermissions.showsMenuKebab(listOf(MENU_ROUTE, MENU_TAB_ROUTE))).isFalse()
        assertThat(NavPermissions.showsMenuKebab(listOf(REPORTS_ROUTE, MENU_TAB_ROUTE))).isFalse()
        assertThat(NavPermissions.showsMenuKebab(listOf(SYNC_STATUS_ROUTE, MENU_TAB_ROUTE))).isFalse()
    }

    @Test
    fun `the kebab records the screen on display as the Menu's Help origin (ADR-115)`() {
        assertThat(NavPermissions.helpOriginForKebab(HelpScreenIds.BOOKING_CALENDAR)).isEqualTo(HelpScreenIds.BOOKING_CALENDAR)
        // An open sheet with its own guide page is what the user is looking at.
        assertThat(NavPermissions.helpOriginForKebab(HelpScreenIds.BOOKING_CARD)).isEqualTo(HelpScreenIds.BOOKING_CARD)
        assertThat(NavPermissions.helpOriginForKebab(HelpScreenIds.FILES)).isEqualTo(HelpScreenIds.FILES)
        // Nothing reported yet, a blank id, or the Help screen itself → Help opens at the top.
        assertThat(NavPermissions.helpOriginForKebab(null)).isNull()
        assertThat(NavPermissions.helpOriginForKebab("")).isNull()
        assertThat(NavPermissions.helpOriginForKebab(HelpScreenIds.HELP)).isNull()
    }
}
