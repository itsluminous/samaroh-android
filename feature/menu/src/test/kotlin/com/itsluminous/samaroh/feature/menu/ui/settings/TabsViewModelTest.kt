package com.itsluminous.samaroh.feature.menu.ui.settings

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.NavTabsSource
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.BOOKING
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.EXPENSES
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.FILES
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.INVENTORY
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.NOTES
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.core.data.session.ActiveBusinessProvider
import com.itsluminous.samaroh.core.data.session.CurrentUserProvider
import com.itsluminous.samaroh.core.data.settings.TabPreferencesStore
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.ExpensesPermissions
import com.itsluminous.samaroh.core.model.InventoryPermissions
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.core.testing.MainDispatcherRule
import com.itsluminous.samaroh.feature.menu.fakes.FakePermissionGuard
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Settings → Tabs (ADR-119): what the page lists, and what a tick or a pick stores. */
@OptIn(ExperimentalCoroutinesApi::class)
class TabsViewModelTest {
    @get:Rule val dispatcherRule = MainDispatcherRule()

    private val alpha = Fixtures.business(id = "biz-a", name = "Alpha Lawn")
    private val zeta = Fixtures.business(id = "biz-z", name = "Zeta Hall")
    private val active = MutableStateFlow<Business?>(alpha)
    private val user = MutableStateFlow<String?>("user-1")
    private val guard = FakePermissionGuard(ownerFlow = MutableStateFlow(true))
    private val choices = MutableStateFlow<Map<String, TabChoice>>(emptyMap())
    private val store =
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
        TabsViewModel(
            currentUserProvider =
                object : CurrentUserProvider {
                    override val currentUserId: Flow<String?> = user
                },
            activeBusinessProvider =
                object : ActiveBusinessProvider {
                    override val activeBusiness: Flow<Business?> = active
                },
            navTabsSource = NavTabsSource(guard, store),
            tabPreferences = store,
        )

    private fun TestScope.collecting(viewModel: TabsViewModel): Job = launch { viewModel.uiState.collect {} }.also { runCurrent() }

    @Test
    fun `an owner sees every module ticked and Booking as the landing`() =
        runTest {
            val vm = viewModel()
            val job = collecting(vm)

            val state = vm.uiState.value
            assertThat(state.available).isTrue()
            assertThat(state.businessName).isEqualTo("Alpha Lawn")
            assertThat(state.permitted).containsExactly(BOOKING, EXPENSES, INVENTORY, NOTES, FILES).inOrder()
            assertThat(state.shown).isEqualTo(state.permitted)
            assertThat(state.landing).isEqualTo(BOOKING)
            assertThat(state.someLocked).isFalse()
            job.cancel()
        }

    @Test
    fun `unticking hides the tab for this business only and picking sets the landing`() =
        runTest {
            val vm = viewModel()
            val job = collecting(vm)

            vm.setShown(INVENTORY, show = false)
            runCurrent()
            vm.setLanding(EXPENSES)
            runCurrent()

            assertThat(vm.uiState.value.shown).containsExactly(BOOKING, EXPENSES, NOTES, FILES).inOrder()
            assertThat(vm.uiState.value.landing).isEqualTo(EXPENSES)
            assertThat(choices.value).containsExactly(alpha.id, TabChoice(hidden = setOf(INVENTORY), landing = EXPENSES))

            // Another business keeps its own (empty) choice.
            active.value = zeta
            runCurrent()
            assertThat(vm.uiState.value.shown).hasSize(5)
            assertThat(vm.uiState.value.landing).isEqualTo(BOOKING)
            job.cancel()
        }

    @Test
    fun `the last ticked tab stays on`() =
        runTest {
            choices.value = mapOf(alpha.id to TabChoice(hidden = setOf(BOOKING, INVENTORY, NOTES, FILES)))
            val vm = viewModel()
            val job = collecting(vm)

            vm.setShown(EXPENSES, show = false)
            runCurrent()

            assertThat(vm.uiState.value.shown).containsExactly(EXPENSES)
            job.cancel()
        }

    @Test
    fun `a member lists only the modules they may open, with the locked hint`() =
        runTest {
            guard.ownerFlow.value = false
            guard.permissionsFlow.value =
                MemberPermissions(
                    booking = BookingPermissions(view = true),
                    expenses = ExpensesPermissions(view = true),
                    inventory = InventoryPermissions(view = true),
                )
            val vm = viewModel()
            val job = collecting(vm)

            assertThat(vm.uiState.value.permitted).containsExactly(BOOKING, EXPENSES, INVENTORY).inOrder()
            assertThat(vm.uiState.value.someLocked).isTrue()
            // A module the member cannot open cannot be ticked or picked.
            vm.setLanding(FILES)
            vm.setShown(FILES, show = false)
            runCurrent()
            assertThat(choices.value[alpha.id] ?: TabChoice()).isEqualTo(TabChoice())
            job.cancel()
        }

    @Test
    fun `with fewer than two modules to choose from the setting is not offered`() =
        runTest {
            guard.ownerFlow.value = false
            guard.permissionsFlow.value = MemberPermissions(booking = BookingPermissions(view = true))
            val vm = viewModel()
            val job = collecting(vm)

            assertThat(vm.uiState.value.loaded).isTrue()
            assertThat(vm.uiState.value.available).isFalse()
            vm.setShown(BOOKING, show = false)
            runCurrent()
            assertThat(choices.value).isEmpty()
            job.cancel()
        }

    @Test
    fun `a permission change updates the page live and keeps the stored choice`() =
        runTest {
            choices.value = mapOf(alpha.id to TabChoice(hidden = setOf(FILES)))
            val vm = viewModel()
            val job = collecting(vm)
            assertThat(vm.uiState.value.shown).doesNotContain(FILES)

            guard.ownerFlow.value = false
            guard.permissionsFlow.value =
                MemberPermissions(booking = BookingPermissions(view = true), expenses = ExpensesPermissions(view = true))
            runCurrent()
            assertThat(vm.uiState.value.permitted).containsExactly(BOOKING, EXPENSES).inOrder()

            vm.setShown(BOOKING, show = false)
            runCurrent()
            // Files was not listed; its hidden entry is kept for when it comes back.
            assertThat(choices.value[alpha.id]!!.hidden).containsExactly(BOOKING, FILES)
            job.cancel()
        }

    @Test
    fun `no business offers nothing`() =
        runTest {
            active.value = null
            val vm = viewModel()
            val job = collecting(vm)

            assertThat(vm.uiState.value.loaded).isTrue()
            assertThat(vm.uiState.value.available).isFalse()
            job.cancel()
        }
}
