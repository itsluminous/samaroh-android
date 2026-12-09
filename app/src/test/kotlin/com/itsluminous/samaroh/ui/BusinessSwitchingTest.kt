package com.itsluminous.samaroh.ui

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.navigation.NavTabs
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.feature.booking.BOOKING_ROUTE
import com.itsluminous.samaroh.feature.expenses.EXPENSES_ROUTE
import com.itsluminous.samaroh.feature.inventory.INVENTORY_ROUTE
import org.junit.Test

/** ADR-116: when a reminder switches business, and where the shell lands after a switch. */
class BusinessSwitchingTest {
    private val usable = listOf("biz-a", "biz-b")

    @Test
    fun `a reminder for another usable business switches`() {
        assertThat(BusinessSwitching.reminderNeedsSwitch("biz-b", "biz-a", usable)).isTrue()
    }

    @Test
    fun `a reminder for the active business, a legacy link or an unusable business never switches`() {
        assertThat(BusinessSwitching.reminderNeedsSwitch("biz-a", "biz-a", usable)).isFalse()
        assertThat(BusinessSwitching.reminderNeedsSwitch(null, "biz-a", usable)).isFalse()
        // Never select a business the account cannot use (pending invite, revoked, foreign).
        assertThat(BusinessSwitching.reminderNeedsSwitch("biz-pending", "biz-a", usable)).isFalse()
    }

    private fun tabs(
        permitted: List<String>,
        choice: TabChoice = TabChoice(),
    ) = NavTabs.of(permitted, choice)

    @Test
    fun `a switch lands on the first visible tab of the new business`() {
        assertThat(
            BusinessSwitching.landingRoute(tabs(listOf(EXPENSES_ROUTE, INVENTORY_ROUTE)), openingReminder = false),
        ).isEqualTo(EXPENSES_ROUTE)
        assertThat(BusinessSwitching.landingRoute(tabs(NavPermissions.allTabRoutes), openingReminder = false)).isEqualTo(BOOKING_ROUTE)
        // No module at all in the new business: the Menu.
        assertThat(BusinessSwitching.landingRoute(tabs(emptyList()), openingReminder = false)).isEqualTo(MENU_TAB_ROUTE)
    }

    @Test
    fun `a switch lands on the new business's chosen landing tab (ADR-119)`() {
        val chosen = tabs(NavPermissions.allTabRoutes, TabChoice(hidden = setOf(BOOKING_ROUTE), landing = INVENTORY_ROUTE))
        assertThat(BusinessSwitching.landingRoute(chosen, openingReminder = false)).isEqualTo(INVENTORY_ROUTE)
        // A stored landing that is hidden falls back to the first shown tab.
        val stale = tabs(NavPermissions.allTabRoutes, TabChoice(hidden = setOf(BOOKING_ROUTE, INVENTORY_ROUTE), landing = INVENTORY_ROUTE))
        assertThat(BusinessSwitching.landingRoute(stale, openingReminder = false)).isEqualTo(EXPENSES_ROUTE)
    }

    @Test
    fun `a switch for a reminder lands on Booking when the member can view it`() {
        assertThat(
            BusinessSwitching.landingRoute(tabs(listOf(EXPENSES_ROUTE, BOOKING_ROUTE)), openingReminder = true),
        ).isEqualTo(BOOKING_ROUTE)
        assertThat(BusinessSwitching.landingRoute(tabs(listOf(EXPENSES_ROUTE)), openingReminder = true)).isEqualTo(EXPENSES_ROUTE)
    }

    @Test
    fun `a reminder opens Booking even when Booking is hidden (hidden is not blocked)`() {
        val hiddenBooking = tabs(NavPermissions.allTabRoutes, TabChoice(hidden = setOf(BOOKING_ROUTE), landing = EXPENSES_ROUTE))
        assertThat(BusinessSwitching.landingRoute(hiddenBooking, openingReminder = true)).isEqualTo(BOOKING_ROUTE)
    }
}
