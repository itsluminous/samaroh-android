package com.itsluminous.samaroh.core.auth

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.data.sync.SyncScheduler
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.BusinessSettings
import com.itsluminous.samaroh.core.model.MemberStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

/**
 * ADR-117: only the account's OWN pending invitations are offered (an owner reads every
 * pending row of its own business under RLS), they come from a server read only, and an
 * accept selects nothing: it activates first and reports the business once it is usable.
 */
class PendingInvitationsTest {
    private val now: Instant = Instant.parse("2026-12-01T09:00:00Z")
    private val me = Session(userId = "me-uid", email = "ravi@example.com")

    private val session = MutableStateFlow<Session?>(me)
    private val usable = MutableStateFlow<List<BusinessChoice>>(emptyList())
    private val businesses = mutableMapOf<String, Business>()
    private val refresher = ScriptedRefresher()
    private var syncRequests = 0
    private var immediateRequests = 0

    private val invitations =
        PendingInvitations(
            membershipRefresher = refresher,
            sessionHolder =
                object : SessionHolder {
                    override val session: Flow<Session?> = this@PendingInvitationsTest.session

                    override suspend fun signOut() {
                        this@PendingInvitationsTest.session.value = null
                    }
                },
            businessSelector =
                object : ActiveBusinessSelector {
                    override val usableBusinesses: Flow<List<BusinessChoice>> = usable

                    override suspend fun select(businessId: String): Boolean = error("PendingInvitations must never select")
                },
            businessRepository =
                object : BusinessRepository {
                    override fun businesses(): Flow<List<Business>> = MutableStateFlow(businesses.values.toList())

                    override suspend fun business(id: String): Business? = businesses[id]

                    override suspend fun saveBusiness(business: Business) {
                        businesses[business.id] = business
                    }

                    override fun settings(businessId: String): Flow<BusinessSettings?> = MutableStateFlow(null)

                    override suspend fun saveSettings(settings: BusinessSettings) = Unit
                },
            syncScheduler =
                object : SyncScheduler {
                    override fun requestImmediateSync() {
                        immediateRequests++
                    }

                    override fun requestSyncOnLocalChange() {
                        syncRequests++
                    }

                    override fun ensurePeriodicSync() = Unit
                },
        )

    private fun business(
        id: String,
        name: String = "Biz $id",
        deletedAt: Instant? = null,
    ) = Business(
        id = id,
        name = name,
        ownerName = "Owner",
        ownerUserId = "owner-$id",
        createdAt = now,
        updatedAt = now,
        deletedAt = deletedAt,
    )

    private fun row(
        id: String,
        businessId: String,
        email: String = me.email,
        userId: String? = null,
        status: MemberStatus = MemberStatus.INVITED,
        isOwner: Boolean = false,
        deletedAt: Instant? = null,
    ) = BusinessMember(
        id = id,
        businessId = businessId,
        invitedEmail = email,
        userId = userId,
        displayName = "Ravi",
        isOwner = isOwner,
        status = status,
        createdAt = now,
        updatedAt = now,
        deletedAt = deletedAt,
    )

    @Test
    fun `only rows that name the caller, like migration 004, are offered`() =
        runTest {
            listOf("b1", "b2", "b3", "b4", "b5", "b6", "b7", "b8", "b9").forEach { businesses[it] = business(it) }
            refresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(
                        row("by-email", "b1", email = "Ravi@Example.com"),
                        row("by-id", "b2", email = "old@example.com", userId = me.userId),
                        // Read only because the caller OWNS b3 (002 RLS): someone else's invitation.
                        row("someone-else", "b3", email = "sita@example.com"),
                        row("claimed-by-other", "b4", userId = "other-uid"),
                        // 004 compares without trimming: a row the server would refuse is never offered.
                        row("untrimmed", "b5", email = "ravi@example.com "),
                        row("active", "b6", userId = me.userId, status = MemberStatus.ACTIVE),
                        row("revoked", "b7", status = MemberStatus.REVOKED),
                        row("owner-row", "b8", isOwner = true),
                        row("deleted", "b9", deletedAt = now),
                    ),
                )

            val load = invitations.load()

            assertThat(load).isInstanceOf(InvitationsLoad.Loaded::class.java)
            assertThat((load as InvitationsLoad.Loaded).invitations.map { it.memberId }).containsExactly("by-email", "by-id")
            assertThat(load.invitations.first()).isEqualTo(PendingInvitation("by-email", "b1", "Biz b1", "Ravi"))
        }

    @Test
    fun `a usable business, a removed business and a blank email are never offered`() =
        runTest {
            businesses["b1"] = business("b1")
            businesses["b2"] = business("b2", deletedAt = now)
            usable.value = listOf(BusinessChoice(business("b1"), isOwner = false))
            refresher.result = MembershipRefreshResult.Refreshed(listOf(row("m1", "b1"), row("m2", "b2"), row("m3", "b3")))

            assertThat((invitations.load() as InvitationsLoad.Loaded).invitations.map { it.memberId }).containsExactly("m3")

            session.value = me.copy(email = "")
            assertThat((invitations.load() as InvitationsLoad.Loaded).invitations).isEmpty()
        }

    @Test
    fun `offline, signed out or not configured is Unavailable, never cached rows`() =
        runTest {
            refresher.result = MembershipRefreshResult.Failed(RuntimeException("offline"))
            assertThat(invitations.load()).isEqualTo(InvitationsLoad.Unavailable)
            refresher.result = MembershipRefreshResult.SignedOut
            assertThat(invitations.load()).isEqualTo(InvitationsLoad.Unavailable)
            refresher.result = MembershipRefreshResult.NotConfigured
            assertThat(invitations.load()).isEqualTo(InvitationsLoad.Unavailable)
        }

    @Test
    fun `accept activates, then reports the business once it is usable`() =
        runTest {
            businesses["b1"] = business("b1")
            refresher.result = MembershipRefreshResult.Refreshed(listOf(row("m1", "b1")))
            refresher.onActivate = { usable.value = listOf(BusinessChoice(business("b1"), isOwner = false)) }

            assertThat(invitations.accept("m1")).isEqualTo(InvitationAccept.Accepted("b1"))
            assertThat(refresher.activated).containsExactly("m1")
            assertThat(refresher.pulled).containsExactly("b1")
            // A NEW run (the sign-in run may still be going; an immediate request would be kept).
            assertThat(syncRequests).isEqualTo(1)
            assertThat(immediateRequests).isEqualTo(0)
            // Read-only: nothing local was replaced (M1).
            assertThat(refresher.refreshes).isEqualTo(0)
        }

    @Test
    fun `load is read-only and names a business the device does not have from the read`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(row("m1", "b-new")))
            refresher.readBusinesses = listOf(BusinessSummary("b-new", "Mangalam Garden", deleted = false))

            val load = invitations.load() as InvitationsLoad.Loaded

            assertThat(load.invitations.single().businessName).isEqualTo("Mangalam Garden")
            assertThat(refresher.refreshes).isEqualTo(0)
            refresher.readBusinesses = listOf(BusinessSummary("b-new", "Mangalam Garden", deleted = true))
            assertThat((invitations.load() as InvitationsLoad.Loaded).invitations).isEmpty()
        }

    @Test
    fun `accept never activates another person's invitation`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(row("sita", "b3", email = "sita@example.com")))

            assertThat(invitations.accept("sita")).isEqualTo(InvitationAccept.Failed)
            assertThat(refresher.activated).isEmpty()
        }

    @Test
    fun `accept fails offline, on a refused activation, or when the business never becomes usable`() =
        runTest {
            refresher.result = MembershipRefreshResult.Failed(RuntimeException("offline"))
            assertThat(invitations.accept("m1")).isEqualTo(InvitationAccept.Failed)
            assertThat(refresher.activated).isEmpty()

            refresher.result = MembershipRefreshResult.Refreshed(listOf(row("m1", "b1")))
            refresher.activateResult = false
            assertThat(invitations.accept("m1")).isEqualTo(InvitationAccept.Failed)

            refresher.activateResult = true
            // Activated, but the business never becomes usable on this device.
            assertThat(invitations.accept("m1")).isEqualTo(InvitationAccept.Failed)
            assertThat(refresher.activated).containsExactly("m1", "m1")
        }

    @Test
    fun `a read stores the missing business of an own active membership, insert-only`() =
        runTest {
            businesses["b-have"] = business("b-have")
            refresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(
                        row("joined", "b-missing", userId = me.userId, status = MemberStatus.ACTIVE),
                        row("joined-2", "b-have", userId = me.userId, status = MemberStatus.ACTIVE),
                        row("other", "b-other", email = "sita@example.com", userId = "sita-uid", status = MemberStatus.ACTIVE),
                        row("revoked", "b-revoked", userId = me.userId, status = MemberStatus.REVOKED),
                        row("left", "b-left", userId = me.userId, status = MemberStatus.ACTIVE, deletedAt = now),
                        row("pending", "b-pending", userId = me.userId),
                    ),
                )

            val load = invitations.load() as InvitationsLoad.Loaded

            assertThat(refresher.pulled).containsExactly("b-missing")
            // The repaired business arrives with its data: a new sync run.
            assertThat(syncRequests).isEqualTo(1)
            // It is a membership, not an invitation; only the pending row is offered.
            assertThat(load.invitations.map { it.memberId }).containsExactly("pending")
        }

    @Test
    fun `a failed repair asks for no sync`() =
        runTest {
            refresher.pullResult = false
            refresher.result =
                MembershipRefreshResult.Refreshed(listOf(row("joined", "b-missing", userId = me.userId, status = MemberStatus.ACTIVE)))

            invitations.load()

            assertThat(refresher.pulled).containsExactly("b-missing")
            assertThat(syncRequests).isEqualTo(0)
        }

    @Test
    fun `an accept whose first business pull fails retries once, then syncs the stored row`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(row("m1", "b1")))
            var pulls = 0
            refresher.pullAnswer = {
                pulls++
                if (pulls == 2) {
                    businesses["b1"] = business("b1")
                    usable.value = listOf(BusinessChoice(business("b1"), isOwner = false))
                }
                pulls == 2
            }

            assertThat(invitations.accept("m1")).isEqualTo(InvitationAccept.Accepted("b1"))
            assertThat(pulls).isEqualTo(2)
            // One run after the activation, one more for the row stored late.
            assertThat(syncRequests).isEqualTo(2)
        }

    @Test
    fun `an accept pulls at most twice, and not again once the row is on the device`() =
        runTest {
            refresher.result = MembershipRefreshResult.Refreshed(listOf(row("m1", "b1"), row("m2", "b2")))
            var pulls = 0
            refresher.pullAnswer = {
                pulls++
                false
            }
            assertThat(invitations.accept("m1")).isEqualTo(InvitationAccept.Failed)
            assertThat(pulls).isEqualTo(2)

            pulls = 0
            refresher.pullAnswer = { id ->
                if (id == "b2") pulls++
                true
            }
            assertThat(invitations.accept("m2")).isEqualTo(InvitationAccept.Failed)
            assertThat(pulls).isEqualTo(1)
        }

    private class ScriptedRefresher : MembershipRefresher {
        var result: MembershipRefreshResult = MembershipRefreshResult.Refreshed(emptyList())
        var activateResult = true
        var onActivate: () -> Unit = {}
        val activated = mutableListOf<String>()
        val pulled = mutableListOf<String>()
        var refreshes = 0

        /** Businesses the read returns (names the device may not have yet). */
        var readBusinesses: List<BusinessSummary> = emptyList()

        override suspend fun refresh(): MembershipRefreshResult {
            refreshes++
            return result
        }

        override suspend fun readMemberships(): MembershipSnapshot? =
            (result as? MembershipRefreshResult.Refreshed)?.let { MembershipSnapshot(it.memberships, readBusinesses) }

        var pullResult = true
        var pullAnswer: (String) -> Boolean = { pullResult }

        override suspend fun pullBusinessIfMissing(businessId: String): Boolean {
            pulled += businessId
            return pullAnswer(businessId)
        }

        override suspend fun activateInvite(memberId: String): Boolean {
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
