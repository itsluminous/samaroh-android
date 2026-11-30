package com.itsluminous.samaroh.ui

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.MembershipRefreshResult
import com.itsluminous.samaroh.core.auth.MembershipRefresher
import com.itsluminous.samaroh.core.auth.MembershipSnapshot
import com.itsluminous.samaroh.core.auth.PendingInvitations
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.data.sync.SyncScheduler
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.BusinessSettings
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.core.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.Instant

/** ADR-117 switcher Invitations: fresh server read per open, offline shows none, accept reports only after activation. */
@OptIn(ExperimentalCoroutinesApi::class)
class BusinessInvitationsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val now: Instant = Instant.parse("2026-12-01T09:00:00Z")
    private val me = Session(userId = "me-uid", email = "ravi@example.com")
    private val usable = MutableStateFlow(listOf(BusinessChoice(Fixtures.business(id = "biz-own", name = "Sharma Palace"), isOwner = true)))
    private val refresher = Refresher()
    private var selectCalls = 0
    private var syncRequests = 0

    private val viewModel =
        BusinessInvitationsViewModel(
            PendingInvitations(
                membershipRefresher = refresher,
                sessionHolder =
                    object : SessionHolder {
                        override val session: Flow<Session?> = MutableStateFlow(me)

                        override suspend fun signOut() = Unit
                    },
                businessSelector =
                    object : ActiveBusinessSelector {
                        override val usableBusinesses: Flow<List<BusinessChoice>> = usable

                        override suspend fun select(businessId: String): Boolean {
                            selectCalls++
                            return true
                        }
                    },
                businessRepository =
                    object : BusinessRepository {
                        override fun businesses(): Flow<List<Business>> = MutableStateFlow(emptyList())

                        override suspend fun business(id: String): Business? =
                            if (id == "biz-inv") Fixtures.business(id = "biz-inv", name = "Mangalam Garden") else null

                        override suspend fun saveBusiness(business: Business) = Unit

                        override fun settings(businessId: String): Flow<BusinessSettings?> = MutableStateFlow(null)

                        override suspend fun saveSettings(settings: BusinessSettings) = Unit
                    },
                syncScheduler =
                    object : SyncScheduler {
                        override fun requestImmediateSync() = error("a kept run would drop the joined business's data")

                        override fun requestSyncOnLocalChange() {
                            syncRequests++
                        }

                        override fun ensurePeriodicSync() = Unit
                    },
            ),
        )

    private fun pending(
        id: String,
        businessId: String,
        email: String = me.email,
    ) = BusinessMember(
        id = id,
        businessId = businessId,
        invitedEmail = email,
        userId = null,
        displayName = "Ravi",
        isOwner = false,
        status = MemberStatus.INVITED,
        createdAt = now,
        updatedAt = now,
    )

    @Test
    fun `opening lists only the account's own invitations`() =
        runTest {
            refresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(
                        pending("inv-mine", "biz-inv"),
                        pending("inv-sita", "biz-own", email = "sita@example.com"),
                        // Not a business the caller uses: only the own-invitation rule can drop it.
                        pending("inv-other", "biz-elsewhere", email = "gita@example.com"),
                    ),
                )
            viewModel.onSheetShown()
            advanceUntilIdle()

            assertThat(
                viewModel.state.value.invitations
                    .map { it.memberId },
            ).containsExactly("inv-mine")
        }

    @Test
    fun `offline the sheet shows no invitations, not the ones read earlier`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(pending("inv-mine", "biz-inv")))
            viewModel.onSheetShown()
            advanceUntilIdle()
            assertThat(viewModel.state.value.invitations).hasSize(1)

            refresher.result = MembershipRefreshResult.Failed(RuntimeException("offline"))
            viewModel.onSheetHidden()
            viewModel.onSheetShown()
            advanceUntilIdle()
            assertThat(viewModel.state.value.invitations).isEmpty()
        }

    @Test
    fun `accept reports the business only after activation made it usable, and never selects`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(pending("inv-mine", "biz-inv")))
            refresher.onActivate = {
                assertThat(viewModel.state.value.acceptedBusinessId).isNull()
                usable.value = usable.value + BusinessChoice(Fixtures.business(id = "biz-inv", name = "Mangalam Garden"), isOwner = false)
            }
            viewModel.onSheetShown()
            advanceUntilIdle()
            viewModel.accept(
                viewModel.state.value.invitations
                    .single(),
            )
            advanceUntilIdle()

            assertThat(refresher.activated).containsExactly("inv-mine")
            assertThat(syncRequests).isEqualTo(1)
            assertThat(viewModel.state.value.acceptedBusinessId).isEqualTo("biz-inv")
            // Rows stay disabled while the shell switches.
            assertThat(viewModel.state.value.acceptingId).isEqualTo("inv-mine")
            assertThat(selectCalls).isEqualTo(0)

            viewModel.acceptedHandled()
            assertThat(viewModel.state.value.acceptedBusinessId).isNull()
        }

    @Test
    fun `a failed accept marks the row, reports nothing and keeps the row offline`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(pending("inv-mine", "biz-inv")))
            viewModel.onSheetShown()
            advanceUntilIdle()
            refresher.activateResult = false
            viewModel.accept(
                viewModel.state.value.invitations
                    .single(),
            )
            advanceUntilIdle()

            val state = viewModel.state.value
            assertThat(state.acceptedBusinessId).isNull()
            assertThat(state.acceptingId).isNull()
            assertThat(state.failedId).isEqualTo("inv-mine")
            assertThat(state.invitations).hasSize(1)

            // A rotation (shown again while open) keeps it; a fresh open clears it.
            viewModel.onSheetShown()
            assertThat(viewModel.state.value.failedId).isEqualTo("inv-mine")
            viewModel.onSheetHidden()
            viewModel.onSheetShown()
            advanceUntilIdle()
            assertThat(viewModel.state.value.failedId).isNull()
        }

    @Test
    fun `closing and reopening the sheet during an accept keeps the accept`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(pending("inv-mine", "biz-inv")))
            val gate = CompletableDeferred<Unit>()
            refresher.beforeActivate = { gate.await() }
            refresher.onActivate = {
                usable.value = usable.value + BusinessChoice(Fixtures.business(id = "biz-inv", name = "Mangalam Garden"), isOwner = false)
            }
            viewModel.onSheetShown()
            advanceUntilIdle()
            viewModel.accept(
                viewModel.state.value.invitations
                    .single(),
            )
            advanceUntilIdle()
            viewModel.onSheetHidden()
            viewModel.onSheetShown()
            assertThat(viewModel.state.value.acceptingId).isEqualTo("inv-mine")
            assertThat(viewModel.state.value.accepting).isTrue()

            gate.complete(Unit)
            advanceUntilIdle()
            assertThat(viewModel.state.value.acceptedBusinessId).isEqualTo("biz-inv")
        }

    @Test
    fun `an accept that finishes after the sheet closed is still reported for the switch`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(pending("inv-mine", "biz-inv")))
            val gate = CompletableDeferred<Unit>()
            refresher.beforeActivate = { gate.await() }
            refresher.onActivate = {
                usable.value = usable.value + BusinessChoice(Fixtures.business(id = "biz-inv", name = "Mangalam Garden"), isOwner = false)
            }
            viewModel.onSheetShown()
            advanceUntilIdle()
            viewModel.accept(
                viewModel.state.value.invitations
                    .single(),
            )
            advanceUntilIdle()
            viewModel.onSheetHidden()
            gate.complete(Unit)
            advanceUntilIdle()
            assertThat(viewModel.state.value.acceptedBusinessId).isEqualTo("biz-inv")

            // Closing again before the shell consumed it keeps it too.
            viewModel.onSheetHidden()
            assertThat(viewModel.state.value.acceptedBusinessId).isEqualTo("biz-inv")
            viewModel.acceptedHandled()
            assertThat(viewModel.state.value).isEqualTo(SwitcherInvitationsState())
        }

    private class Refresher : MembershipRefresher {
        var result: MembershipRefreshResult = MembershipRefreshResult.Refreshed(emptyList())
        var activateResult = true
        var onActivate: () -> Unit = {}
        val activated = mutableListOf<String>()
        var beforeActivate: suspend () -> Unit = {}

        override suspend fun refresh(): MembershipRefreshResult = error("the switcher must never replace local rows")

        override suspend fun readMemberships(): MembershipSnapshot? =
            (result as? MembershipRefreshResult.Refreshed)?.let { MembershipSnapshot(it.memberships, emptyList()) }

        override suspend fun pullBusinessIfMissing(businessId: String): Boolean = true

        override suspend fun activateInvite(memberId: String): Boolean {
            beforeActivate()
            activated += memberId
            if (activateResult) {
                flipActive(memberId)
                onActivate()
            }
            return activateResult
        }

        /** Like the server: a successful activation makes the row ACTIVE for the caller. */
        private fun flipActive(memberId: String) {
            val read = result as? MembershipRefreshResult.Refreshed ?: return
            result =
                MembershipRefreshResult.Refreshed(
                    read.memberships.map { if (it.id == memberId) it.copy(status = MemberStatus.ACTIVE, userId = "me-uid") else it },
                )
        }
    }
}
