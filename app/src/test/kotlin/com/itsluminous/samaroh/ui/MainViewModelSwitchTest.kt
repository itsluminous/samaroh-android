package com.itsluminous.samaroh.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.NavTabsSource
import com.itsluminous.samaroh.core.auth.PermissionGuard
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.core.data.repository.BookingRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessProvider
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.data.session.CurrentUserProvider
import com.itsluminous.samaroh.core.data.settings.TabPreferencesStore
import com.itsluminous.samaroh.core.data.sync.SyncAuthState
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.ExpensesPermissions
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.core.testing.MainDispatcherRule
import com.itsluminous.samaroh.feature.booking.BOOKING_ROUTE
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLink
import com.itsluminous.samaroh.feature.expenses.EXPENSES_ROUTE
import com.itsluminous.samaroh.feature.inventory.INVENTORY_ROUTE
import com.itsluminous.samaroh.feature.notes.NOTES_ROUTE
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * ADR-116 switch in the shell ViewModel: `select()` decides (never a non-usable business),
 * the outcome carries the NEW business's tabs, a reminder switches only for a booking OF
 * that business, and reminder routing stays held until the shell applied the outcome.
 */
class MainViewModelSwitchTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val alpha = Fixtures.business(id = "biz-a", name = "Alpha Lawn")
    private val zeta = Fixtures.business(id = "biz-z", name = "Zeta Hall")
    private val foreign = Fixtures.business(id = "biz-x", name = "Not Mine")

    private val active = MutableStateFlow<Business?>(alpha)
    private val usable = MutableStateFlow(listOf(BusinessChoice(alpha, isOwner = true), BusinessChoice(zeta, isOwner = false)))
    private val selections = mutableListOf<String>()
    private val bookings = mutableMapOf<String, Booking>()

    /** Zeta's member may view Expenses only; Alpha is owned. */
    private val guard =
        object : PermissionGuard {
            override fun permissions(businessId: String): Flow<MemberPermissions> =
                flowOf(if (businessId == zeta.id) MemberPermissions(expenses = ExpensesPermissions(view = true)) else MemberPermissions())

            override fun isOwner(businessId: String): Flow<Boolean> = flowOf(businessId == alpha.id)
        }

    private val selector =
        object : ActiveBusinessSelector {
            override val usableBusinesses: Flow<List<BusinessChoice>> = usable

            override suspend fun select(businessId: String): Boolean {
                val choice = usable.value.firstOrNull { it.business.id == businessId } ?: return false
                selections += businessId
                active.value = choice.business
                return true
            }
        }

    /** The device's tab choice per business (ADR-119). */
    private val choices = MutableStateFlow<Map<String, TabChoice>>(emptyMap())
    private val tabChoices =
        object : TabPreferencesStore {
            override fun choice(businessId: String): Flow<TabChoice> = choices.map { it[businessId] ?: TabChoice() }

            override suspend fun update(
                businessId: String,
                transform: (TabChoice) -> TabChoice,
            ) {
                choices.value = choices.value + (businessId to transform(choices.value[businessId] ?: TabChoice()))
            }
        }

    private fun viewModel() =
        MainViewModel(
            settings = FakePreferencesStore,
            syncStatus = stub(),
            permissionGuard = guard,
            googleAccountLinker = stub(),
            activeBusinessProvider =
                object : ActiveBusinessProvider {
                    override val activeBusiness: Flow<Business?> = active
                },
            currentUserProvider =
                object : CurrentUserProvider {
                    override val currentUserId: Flow<String?> = flowOf("user-1")
                },
            businessSelector = selector,
            bookingRepository = bookingRepository(),
            navTabsSource = NavTabsSource(guard, tabChoices),
        )

    @Test
    fun `switching to a usable business selects it and reports that member's tabs`() =
        runTest {
            val vm = viewModel()
            vm.switchBusiness(zeta.id)

            val event = vm.pendingSwitch.first { it != null } as BusinessSwitchEvent.Switched
            assertThat(selections).containsExactly(zeta.id)
            assertThat(event.businessName).isEqualTo("Zeta Hall")
            // The NEW business's tabs, so the shell lands on its first visible tab.
            assertThat(event.tabs.permitted).containsExactly(EXPENSES_ROUTE)
            assertThat(BusinessSwitching.landingRoute(event.tabs, openingReminder = false)).isEqualTo(EXPENSES_ROUTE)
            // Reminder routing is held until the shell applied the reset.
            assertThat(vm.switchInFlight.value).isTrue()
            vm.switchApplied(event)
            assertThat(vm.pendingSwitch.value).isNull()
            assertThat(vm.switchInFlight.first { !it }).isFalse()
        }

    @Test
    fun `a switch applies the new business's own tab choice and leaves the old one alone`() =
        runTest {
            // Alpha (owned) hides Booking and opens on Inventory; Zeta has no choice.
            choices.value = mapOf(alpha.id to TabChoice(hidden = setOf(BOOKING_ROUTE), landing = INVENTORY_ROUTE))
            val vm = viewModel()
            val alphaTabs = vm.navTabs.first { it != null }!!
            assertThat(alphaTabs.shown).doesNotContain(BOOKING_ROUTE)
            assertThat(alphaTabs.permitted).contains(BOOKING_ROUTE)
            assertThat(NavPermissions.landingRoute(alphaTabs)).isEqualTo(INVENTORY_ROUTE)

            vm.switchBusiness(zeta.id)
            val event = vm.pendingSwitch.first { it != null } as BusinessSwitchEvent.Switched
            assertThat(event.tabs.shown).containsExactly(EXPENSES_ROUTE)
            assertThat(BusinessSwitching.landingRoute(event.tabs, openingReminder = false)).isEqualTo(EXPENSES_ROUTE)
            assertThat(vm.navTabs.first { it?.permitted == listOf(EXPENSES_ROUTE) }!!.landing).isEqualTo(EXPENSES_ROUTE)
            // Alpha keeps its own choice for when it is opened again.
            assertThat(choices.value[alpha.id]).isEqualTo(TabChoice(hidden = setOf(BOOKING_ROUTE), landing = INVENTORY_ROUTE))
        }

    @Test
    fun `a change in Settings - Tabs reaches the shell live`() =
        runTest {
            val vm = viewModel()
            assertThat(vm.navTabs.first { it != null }!!.shown).contains(NOTES_ROUTE)

            tabChoices.update(alpha.id) { TabChoice(hidden = setOf(NOTES_ROUTE)) }

            assertThat(vm.navTabs.first { it != null && NOTES_ROUTE !in it.shown }!!.permitted).contains(NOTES_ROUTE)
        }

    @Test
    fun `a business the account cannot use is refused and nothing changes`() =
        runTest {
            val vm = viewModel()
            vm.switchBusiness(foreign.id)

            assertThat(vm.pendingSwitch.first { it != null }).isEqualTo(BusinessSwitchEvent.Refused(foreign.id))
            assertThat(selections).isEmpty()
            assertThat(active.value).isEqualTo(alpha)
        }

    @Test
    fun `a reminder switches only for a booking of that business`() =
        runTest {
            bookings["bk-z"] = Fixtures.booking(id = "bk-z", businessId = zeta.id)
            bookings["bk-a"] = Fixtures.booking(id = "bk-a", businessId = alpha.id)
            val vm = viewModel()

            // A link naming Zeta but carrying another business's booking (stale or crafted): refused.
            val crafted = BookingDeepLink("bk-a", zeta.id)
            vm.switchBusiness(zeta.id, reminder = crafted)
            assertThat(vm.pendingSwitch.first { it != null }).isEqualTo(BusinessSwitchEvent.Refused(zeta.id, crafted))
            assertThat(selections).isEmpty()
            vm.switchApplied(vm.pendingSwitch.value!!)

            // An unknown booking id: refused too.
            vm.switchBusiness(zeta.id, reminder = BookingDeepLink("ghost", zeta.id))
            assertThat(vm.pendingSwitch.first { it != null }).isInstanceOf(BusinessSwitchEvent.Refused::class.java)
            vm.switchApplied(vm.pendingSwitch.value!!)
            assertThat(selections).isEmpty()

            // Its own booking: switched, and the outcome carries the reminder for the new calendar.
            val real = BookingDeepLink("bk-z", zeta.id)
            vm.switchBusiness(zeta.id, reminder = real)
            val event = vm.pendingSwitch.first { it is BusinessSwitchEvent.Switched } as BusinessSwitchEvent.Switched
            assertThat(event.reminder).isEqualTo(real)
            assertThat(selections).containsExactly(zeta.id)
            // Zeta's member cannot view Booking: the shell lands on Expenses and drops the link.
            assertThat(BusinessSwitching.landingRoute(event.tabs, openingReminder = BOOKING_ROUTE in event.tabs.permitted))
                .isEqualTo(EXPENSES_ROUTE)
        }

    @Test
    fun `a selection the provider does not follow is a refusal, not a false switch`() =
        runTest {
            val stubborn =
                object : ActiveBusinessSelector {
                    override val usableBusinesses: Flow<List<BusinessChoice>> = usable

                    override suspend fun select(businessId: String): Boolean = true
                }
            val vm =
                MainViewModel(
                    settings = FakePreferencesStore,
                    syncStatus = stub(),
                    permissionGuard = guard,
                    googleAccountLinker = stub(),
                    activeBusinessProvider =
                        object : ActiveBusinessProvider {
                            override val activeBusiness: Flow<Business?> = active
                        },
                    currentUserProvider =
                        object : CurrentUserProvider {
                            override val currentUserId: Flow<String?> = flowOf("user-1")
                        },
                    businessSelector = stubborn,
                    bookingRepository = bookingRepository(),
                    navTabsSource = NavTabsSource(guard, tabChoices),
                )
            vm.switchBusiness(zeta.id)
            assertThat(vm.pendingSwitch.first { it != null }).isEqualTo(BusinessSwitchEvent.Refused(zeta.id))
        }

    @Test
    fun `a business that became active by itself is adopted silently`() =
        runTest {
            val vm = viewModel()
            active.value = zeta
            vm.adoptActiveBusiness(zeta.id)
            val event = vm.pendingSwitch.first { it != null } as BusinessSwitchEvent.Switched
            assertThat(event.businessId).isEqualTo(zeta.id)
            assertThat(event.announce).isFalse()
            assertThat(event.tabs.permitted).containsExactly(EXPENSES_ROUTE)
            assertThat(selections).isEmpty()
        }

    @Test
    fun `routing state waits for both the active business and the usable set`() =
        runTest {
            val vm = viewModel()
            val routing = vm.businessRouting.first { it != null }!!
            assertThat(routing.activeBusinessId).isEqualTo(alpha.id)
            assertThat(routing.usableBusinessIds).containsExactly(alpha.id, zeta.id)
            assertThat(vm.businessRouting.map { it?.activeBusinessId }.first()).isEqualTo(alpha.id)
        }

    private fun bookingRepository(): BookingRepository =
        Proxy.newProxyInstance(BookingRepository::class.java.classLoader, arrayOf(BookingRepository::class.java)) { _, method, args ->
            when (method.name) {
                "booking" -> bookings[args[0] as String]
                else -> throw UnsupportedOperationException(method.name)
            }
        } as BookingRepository

    /** A stand-in for wide interfaces the switch never touches: flows emit defaults, calls fail. */
    private inline fun <reified T> stub(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            when (method.name) {
                "getPendingCount" -> flowOf(0)
                "getItemErrors", "getPendingItems", "getConflictLog" -> flowOf(emptyList<Any>())
                "isSyncing", "getHasUnacknowledgedConflicts" -> flowOf(false)
                "getAuthState" -> flowOf(SyncAuthState.NO_ACCOUNT)
                "getLastSyncTime" -> flowOf(null)
                "getLinkState" -> flowOf(null)
                else -> throw UnsupportedOperationException(method.name)
            }
        } as T

    private object FakePreferencesStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = transform(emptyPreferences())
    }
}
