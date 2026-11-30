package com.itsluminous.samaroh.core.auth

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.repository.MemberRepository
import com.itsluminous.samaroh.core.data.settings.ActiveBusinessSelectionStore
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.BusinessSettings
import com.itsluminous.samaroh.core.model.MemberStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

/**
 * Multi-business active-business resolution (ADR-113, supersedes ADR-017's "first live
 * business by name"): usable set, remembered choice, stale choice, sign-out, default order.
 */
class SessionActiveBusinessProviderTest {
    private val now: Instant = Instant.parse("2026-11-30T09:00:00Z")
    private val me = Session(userId = "me-uid", email = "me@example.com")

    private val sessionFlow = MutableStateFlow<Session?>(null)

    /** [SessionHolder.accountIdentity]: follows the session unless a test sets it apart. */
    private val identityFlow = MutableStateFlow<Session?>(null)
    private val businessesFlow = MutableStateFlow<List<Business>>(emptyList())
    private val membersFlow = MutableStateFlow<List<BusinessMember>>(emptyList())
    private val store = FakeSelectionStore()

    private val provider =
        SessionActiveBusinessProvider(
            businessRepository = FakeBusinessRepository(businessesFlow),
            memberRepository = FakeMembers(membersFlow),
            sessionHolder = FakeSession(sessionFlow, identityFlow),
            selectionStore = store,
        )

    private fun business(
        id: String,
        name: String,
        ownerUserId: String = "someone-else",
        deletedAt: Instant? = null,
    ) = Business(
        id = id,
        name = name,
        ownerName = "Owner",
        ownerUserId = ownerUserId,
        createdAt = now,
        updatedAt = now,
        deletedAt = deletedAt,
    )

    private fun member(
        businessId: String,
        status: MemberStatus,
        isOwner: Boolean = false,
        userId: String? = if (status == MemberStatus.INVITED) null else me.userId,
        email: String = me.email,
    ) = BusinessMember(
        id = "m-$businessId-$email",
        businessId = businessId,
        invitedEmail = email,
        userId = userId,
        displayName = "Me",
        isOwner = isOwner,
        status = status,
        createdAt = now,
        updatedAt = now,
    )

    /** Owned "Zzz", pending invite "Aaa", active membership "Mmm", revoked "Bbb". */
    private fun seedMixedAccount() {
        signIn(me)
        businessesFlow.value =
            listOf(
                business("b-aaa", "Aaa Hall"),
                business("b-bbb", "Bbb Hall"),
                business("b-mmm", "Mmm Hall"),
                business("b-zzz", "Zzz Hall", ownerUserId = me.userId),
            )
        membersFlow.value =
            listOf(
                member("b-aaa", MemberStatus.INVITED),
                member("b-bbb", MemberStatus.REVOKED),
                member("b-mmm", MemberStatus.ACTIVE),
                member("b-zzz", MemberStatus.ACTIVE, isOwner = true),
            )
    }

    private fun signIn(session: Session?) {
        sessionFlow.value = session
        identityFlow.value = session
    }

    private suspend fun activeId() = provider.activeBusiness.first()?.id

    private suspend fun usableIds() = provider.usableBusinesses.first().map { it.business.id }

    @Test
    fun `a pending-invite business is never the active business`() =
        runTest {
            signIn(me)
            // Room orders by name: the pending invite "Aaa" sorts before the owned "Zzz".
            businessesFlow.value =
                listOf(
                    business("b-aaa", "Aaa Hall"),
                    business("b-zzz", "Zzz Hall", ownerUserId = me.userId),
                )
            membersFlow.value =
                listOf(
                    member("b-aaa", MemberStatus.INVITED),
                    member("b-zzz", MemberStatus.ACTIVE, isOwner = true),
                )

            assertThat(activeId()).isEqualTo("b-zzz")
        }

    @Test
    fun `usable set is owned plus active memberships, pending and revoked excluded, default order`() =
        runTest {
            seedMixedAccount()

            val usable = provider.usableBusinesses.first()
            assertThat(usable.map { it.business.id }).containsExactly("b-zzz", "b-mmm").inOrder()
            assertThat(usable.map { it.isOwner }).containsExactly(true, false).inOrder()
        }

    @Test
    fun `default order is owned first, then name case-insensitive, then id`() =
        runTest {
            signIn(me)
            businessesFlow.value =
                listOf(
                    business("b-2", "alpha"),
                    business("b-1", "Alpha"),
                    business("b-own-b", "beta", ownerUserId = me.userId),
                    business("b-own-a", "Zed", ownerUserId = me.userId),
                    business("b-3", "Gamma"),
                )
            // The "Zed" ownership comes from the business row alone (no member row).
            membersFlow.value = listOf("b-1", "b-2", "b-3").map { member(it, MemberStatus.ACTIVE) }

            assertThat(usableIds()).containsExactly("b-own-b", "b-own-a", "b-1", "b-2", "b-3").inOrder()
            assertThat(activeId()).isEqualTo("b-own-b")
        }

    @Test
    fun `a stored choice that is still usable wins over the default`() =
        runTest {
            seedMixedAccount()
            store.id.value = "b-mmm"

            assertThat(activeId()).isEqualTo("b-mmm")
        }

    @Test
    fun `a stale stored choice falls back to the default`() =
        runTest {
            seedMixedAccount()
            store.id.value = "b-mmm"
            assertThat(activeId()).isEqualTo("b-mmm")

            // The membership is revoked by a later pull.
            membersFlow.value = membersFlow.value.map { if (it.businessId == "b-mmm") it.copy(status = MemberStatus.REVOKED) else it }
            assertThat(activeId()).isEqualTo("b-zzz")

            // A business id that no longer exists locally (tombstoned, or never synced).
            store.id.value = "b-gone"
            assertThat(activeId()).isEqualTo("b-zzz")
        }

    @Test
    fun `a tombstoned stored business is ignored`() =
        runTest {
            seedMixedAccount()
            store.id.value = "b-mmm"
            businessesFlow.value = businessesFlow.value.map { if (it.id == "b-mmm") it.copy(deletedAt = now) else it }

            assertThat(activeId()).isEqualTo("b-zzz")
        }

    @Test
    fun `a stored id of a pending-invite or revoked business is never honored`() =
        runTest {
            seedMixedAccount()
            store.id.value = "b-aaa"
            assertThat(activeId()).isEqualTo("b-zzz")
            store.id.value = "b-bbb"
            assertThat(activeId()).isEqualTo("b-zzz")
        }

    @Test
    fun `select remembers a usable business and refuses a non-usable one`() =
        runTest {
            seedMixedAccount()

            assertThat(provider.select("b-aaa")).isFalse()
            assertThat(provider.select("b-bbb")).isFalse()
            assertThat(provider.select("b-nope")).isFalse()
            assertThat(store.id.value).isNull()

            assertThat(provider.select("b-mmm")).isTrue()
            assertThat(store.id.value).isEqualTo("b-mmm")
            assertThat(activeId()).isEqualTo("b-mmm")
        }

    @Test
    fun `after sign-out the choice is wiped and the next business starts from the default`() =
        runTest {
            seedMixedAccount()
            provider.select("b-mmm")
            assertThat(activeId()).isEqualTo("b-mmm")

            // SignOutCleaner after SessionHolder.signOut(): no account, Room cleared, every
            // SessionScopedStore (this choice included) cleared.
            signIn(null)
            businessesFlow.value = emptyList()
            membersFlow.value = emptyList()
            store.clearForSignOut()
            assertThat(store.id.value).isNull()
            assertThat(activeId()).isNull()

            // The next account's businesses arrive: nothing remembered, default applies.
            signIn(Session(userId = "next-uid", email = "next@example.com"))
            businessesFlow.value =
                listOf(business("b-n1", "Beta", ownerUserId = "next-uid"), business("b-mmm", "Alpha", ownerUserId = "next-uid"))
            assertThat(activeId()).isEqualTo("b-mmm")
        }

    @Test
    fun `no account on the device, invite-only and revoked-only businesses are excluded`() =
        runTest {
            seedMixedAccount()
            signIn(null)

            assertThat(usableIds()).containsExactly("b-mmm", "b-zzz").inOrder()
            assertThat(provider.usableBusinesses.first().all { it.isOwner }).isTrue()
        }

    @Test
    fun `a lost session keeps the last account's rule, so a revoked business with an active owner row stays excluded`() =
        runTest {
            signIn(me)
            businessesFlow.value =
                listOf(
                    business("b-rev", "Aaa Revoked"),
                    business("b-zzz", "Zzz Hall", ownerUserId = me.userId),
                )
            membersFlow.value =
                listOf(
                    member("b-rev", MemberStatus.REVOKED),
                    member("b-rev", MemberStatus.ACTIVE, isOwner = true, userId = "boss-uid", email = "boss@example.com"),
                    member("b-zzz", MemberStatus.ACTIVE, isOwner = true),
                )
            store.id.value = "b-rev"

            // ADR-089 lost session: no live session, the marker still names the account.
            sessionFlow.value = null
            identityFlow.value = Session(userId = me.userId, email = "")

            assertThat(usableIds()).containsExactly("b-zzz")
            assertThat(activeId()).isEqualTo("b-zzz")
        }

    @Test
    fun `with nothing usable the pre-ADR-113 pick stays so the gates deny it, and select refuses`() =
        runTest {
            signIn(me)
            businessesFlow.value = listOf(business("b-aaa", "Aaa Hall"), business("b-bbb", "Bbb Hall"))
            membersFlow.value = listOf(member("b-aaa", MemberStatus.INVITED), member("b-bbb", MemberStatus.REVOKED))
            store.id.value = "b-bbb"

            assertThat(provider.usableBusinesses.first()).isEmpty()
            // First live by name, as before ADR-113; the stored id plays no part.
            assertThat(activeId()).isEqualTo("b-aaa")
            assertThat(provider.select("b-bbb")).isFalse()
        }

    @Test
    fun `an email match never claims a row bound to another user, and a blank email matches nothing`() =
        runTest {
            signIn(me)
            businessesFlow.value = listOf(business("b-x", "X Hall"), business("b-local", "Local Hall", ownerUserId = "local-1"))
            membersFlow.value =
                listOf(
                    member("b-x", MemberStatus.ACTIVE, userId = "other-uid", email = me.email),
                    member("b-local", MemberStatus.ACTIVE, isOwner = true, userId = "local-1", email = ""),
                )
            assertThat(provider.usableBusinesses.first()).isEmpty()

            signIn(Session(userId = "me-uid", email = ""))
            assertThat(provider.usableBusinesses.first()).isEmpty()
        }

    @Test
    fun `signed out, a device-local business with no member rows is usable`() =
        runTest {
            businessesFlow.value = listOf(business("b-local", "My Hall", ownerUserId = "local-123"))

            assertThat(activeId()).isEqualTo("b-local")
            assertThat(
                provider.usableBusinesses
                    .first()
                    .single()
                    .isOwner,
            ).isTrue()
        }

    @Test
    fun `an active row with no user id is not usable, as RLS requires user_id for members`() =
        runTest {
            signIn(me)
            businessesFlow.value = listOf(business("b-mail", "Mail Hall"))
            membersFlow.value = listOf(member("b-mail", MemberStatus.ACTIVE, userId = null, email = "ME@example.com"))

            assertThat(provider.usableBusinesses.first()).isEmpty()
        }

    @Test
    fun `start-up keeps the same business from the marker identity to the live session`() =
        runTest {
            seedMixedAccount()
            store.id.value = "b-mmm"
            // supabase Initializing: no live session yet, the marker names the account.
            sessionFlow.value = null
            identityFlow.value = Session(userId = me.userId, email = "")
            assertThat(activeId()).isEqualTo("b-mmm")
            assertThat(usableIds()).containsExactly("b-zzz", "b-mmm").inOrder()

            signIn(me)
            assertThat(activeId()).isEqualTo("b-mmm")
            assertThat(usableIds()).containsExactly("b-zzz", "b-mmm").inOrder()
        }

    @Test
    fun `another member's active row does not make a business usable`() =
        runTest {
            signIn(me)
            businessesFlow.value = listOf(business("b-x", "X Hall"))
            membersFlow.value =
                listOf(
                    member("b-x", MemberStatus.INVITED),
                    member("b-x", MemberStatus.ACTIVE, isOwner = true, userId = "someone-else", email = "boss@example.com"),
                )

            assertThat(provider.usableBusinesses.first()).isEmpty()
        }

    @Test
    fun `no business yet emits null`() =
        runTest {
            signIn(me)
            assertThat(activeId()).isNull()
        }

    private class FakeSelectionStore : ActiveBusinessSelectionStore {
        val id = MutableStateFlow<String?>(null)

        override val selectedBusinessId: Flow<String?> = id

        override suspend fun setSelectedBusinessId(businessId: String) {
            id.value = businessId
        }

        fun clearForSignOut() {
            id.value = null
        }
    }

    private class FakeSession(
        private val flow: MutableStateFlow<Session?>,
        identity: MutableStateFlow<Session?>,
    ) : SessionHolder {
        override val session: Flow<Session?> = flow
        override val accountIdentity: Flow<Session?> = identity

        override suspend fun signOut() {
            flow.value = null
        }
    }

    private class FakeMembers(
        private val members: MutableStateFlow<List<BusinessMember>>,
    ) : MemberRepository {
        override fun membersForBusiness(businessId: String): Flow<List<BusinessMember>> =
            members.map { list -> list.filter { it.businessId == businessId && it.deletedAt == null } }

        override suspend fun memberForUser(
            businessId: String,
            userId: String,
        ): BusinessMember? = members.value.firstOrNull { it.businessId == businessId && it.userId == userId }

        override suspend fun saveMember(member: BusinessMember) {
            members.value = members.value.filterNot { it.id == member.id } + member
        }
    }

    private class FakeBusinessRepository(
        private val list: MutableStateFlow<List<Business>>,
    ) : BusinessRepository {
        override fun businesses(): Flow<List<Business>> =
            list.map { all ->
                all.filter { it.deletedAt == null }.sortedBy { it.name.lowercase() }
            }

        override suspend fun business(id: String): Business? = list.value.firstOrNull { it.id == id }

        override suspend fun saveBusiness(business: Business) {
            list.value = list.value.filterNot { it.id == business.id } + business
        }

        override fun settings(businessId: String): Flow<BusinessSettings?> = MutableStateFlow(null)

        override suspend fun saveSettings(settings: BusinessSettings) = Unit
    }
}
