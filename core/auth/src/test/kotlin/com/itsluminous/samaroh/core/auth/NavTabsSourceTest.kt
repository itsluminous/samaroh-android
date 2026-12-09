package com.itsluminous.samaroh.core.auth

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.core.data.settings.TabPreferencesStore
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.ExpensesPermissions
import com.itsluminous.samaroh.core.model.MemberPermissions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

/** ADR-119: the tabs of a business = permissions (or owner mode) + the device's choice for it. */
class NavTabsSourceTest {
    private val member = MemberPermissions(booking = BookingPermissions(view = true), expenses = ExpensesPermissions(view = true))
    private val guard =
        object : PermissionGuard {
            override fun permissions(businessId: String): Flow<MemberPermissions> = flowOf(member)

            override fun isOwner(businessId: String): Flow<Boolean> = flowOf(false)
        }
    private val store =
        object : TabPreferencesStore {
            override fun choice(businessId: String): Flow<TabChoice> =
                flowOf(TabChoice(hidden = setOf(NavModuleIds.BOOKING, NavModuleIds.FILES), landing = NavModuleIds.FILES))

            override suspend fun update(
                businessId: String,
                transform: (TabChoice) -> TabChoice,
            ) = Unit
        }
    private val source = NavTabsSource(guard, store)
    private val business =
        Business(
            id = "biz-a",
            name = "Alpha Lawn",
            ownerName = "Owner",
            ownerUserId = "owner-1",
            createdAt = Instant.EPOCH,
            updatedAt = Instant.EPOCH,
        )

    @Test
    fun `a member's tabs are their permitted modules minus the hidden ones`() =
        runTest {
            val tabs = source.tabs("user-1", business).first()

            assertThat(tabs.permitted).containsExactly(NavModuleIds.BOOKING, NavModuleIds.EXPENSES).inOrder()
            assertThat(tabs.shown).containsExactly(NavModuleIds.EXPENSES)
            // Files is hidden and the stored landing, but not permitted: never the landing.
            assertThat(tabs.landing).isEqualTo(NavModuleIds.EXPENSES)
        }

    @Test
    fun `without a session every module is permitted and the business's choice applies`() =
        runTest {
            val tabs = source.tabs(null, business).first()

            assertThat(tabs.permitted).isEqualTo(NavModuleIds.all)
            assertThat(tabs.shown).containsExactly(NavModuleIds.EXPENSES, NavModuleIds.INVENTORY, NavModuleIds.NOTES).inOrder()
            assertThat(tabs.landing).isEqualTo(NavModuleIds.EXPENSES)
        }

    @Test
    fun `without a business every module shows and there is no choice`() =
        runTest {
            val tabs = source.tabs("user-1", null).first()

            assertThat(tabs.shown).isEqualTo(NavModuleIds.all)
            assertThat(tabs.landing).isEqualTo(NavModuleIds.BOOKING)
        }
}
