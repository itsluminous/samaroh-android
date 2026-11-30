package com.itsluminous.samaroh.ui

import com.google.common.truth.Truth.assertThat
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

    @Test
    fun `a switch lands on the first visible tab of the new business`() {
        assertThat(
            BusinessSwitching.landingRoute(listOf(EXPENSES_ROUTE, INVENTORY_ROUTE), openingReminder = false),
        ).isEqualTo(EXPENSES_ROUTE)
        assertThat(BusinessSwitching.landingRoute(NavPermissions.allTabRoutes, openingReminder = false)).isEqualTo(BOOKING_ROUTE)
        // No module at all in the new business: the Menu.
        assertThat(BusinessSwitching.landingRoute(emptyList(), openingReminder = false)).isEqualTo(MENU_TAB_ROUTE)
    }

    @Test
    fun `a switch for a reminder lands on Booking when the member can view it`() {
        assertThat(BusinessSwitching.landingRoute(listOf(EXPENSES_ROUTE, BOOKING_ROUTE), openingReminder = true)).isEqualTo(BOOKING_ROUTE)
        assertThat(BusinessSwitching.landingRoute(listOf(EXPENSES_ROUTE), openingReminder = true)).isEqualTo(EXPENSES_ROUTE)
    }
}
