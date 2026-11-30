package com.itsluminous.samaroh.core.auth

import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.repository.MemberRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessProvider
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.data.session.CurrentUserProvider
import com.itsluminous.samaroh.core.data.settings.ActiveBusinessSelectionStore
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ActiveBusinessProvider] + [ActiveBusinessSelector] on top of [SessionHolder.accountIdentity]
 * (docs/decisions.md ADR-113, superseding ADR-017's "first live business by name").
 *
 * - Usable set, with an account (live session, or the account last signed in here while
 *   its session loads or after it was lost — ADR-089): live businesses it owns
 *   (`owner_user_id`) or holds an ACTIVE membership in ([memberFor], shared with
 *   [DefaultPermissionGuard]). Pending invites and revoked memberships are excluded even
 *   though their business rows can sit in Room.
 * - Usable set, no account on this device (device-local owner mode, ADR-017 default kept):
 *   every live local business except invite-only ones (member rows present, none ACTIVE).
 * - Active business: the remembered id when it is in the usable set, else the first of
 *   the usable set in default order (owned first, then name case-insensitive, then id).
 *   A remembered id that is no longer usable is ignored, never honored. With an empty
 *   usable set the pre-ADR-113 pick stays ([legacyFallback]) so the gates deny it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class SessionActiveBusinessProvider
    @Inject
    constructor(
        private val businessRepository: BusinessRepository,
        private val memberRepository: MemberRepository,
        sessionHolder: SessionHolder,
        private val selectionStore: ActiveBusinessSelectionStore,
    ) : ActiveBusinessProvider,
        ActiveBusinessSelector {
        /** One resolution pass: usable set + the live businesses in Room order (for the fallback). */
        private data class Snapshot(
            val usable: List<BusinessChoice>,
            val live: List<Business>,
        )

        private val snapshot: Flow<Snapshot> =
            sessionHolder.accountIdentity
                .distinctUntilChanged()
                .flatMapLatest { session ->
                    businessesWithMembers().map { rows -> Snapshot(usableChoices(session, rows), rows.map { it.first }) }
                }

        override val usableBusinesses: Flow<List<BusinessChoice>> = snapshot.map { it.usable }.distinctUntilChanged()

        override val activeBusiness: Flow<Business?> =
            combine(snapshot, selectionStore.selectedBusinessId) { snap, storedId ->
                resolveActive(snap.usable, storedId) ?: legacyFallback(snap.live)
            }.distinctUntilChanged()

        override suspend fun select(businessId: String): Boolean {
            if (usableBusinesses.first().none { it.business.id == businessId }) return false
            selectionStore.setSelectedBusinessId(businessId)
            return true
        }

        private fun businessesWithMembers(): Flow<List<Pair<Business, List<BusinessMember>>>> =
            businessRepository.businesses().flatMapLatest { businesses ->
                val live = businesses.filter { it.deletedAt == null }
                if (live.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    combine(live.map { memberRepository.membersForBusiness(it.id) }) { members ->
                        live.mapIndexed { index, business -> business to members[index] }
                    }
                }
            }

        internal companion object {
            /** Default order (ADR-113): owned first, then name case-insensitive, then id. */
            val DEFAULT_ORDER: Comparator<BusinessChoice> =
                compareByDescending<BusinessChoice> { it.isOwner }
                    .thenBy { it.business.name.lowercase(Locale.ROOT) }
                    .thenBy { it.business.id }

            fun usableChoices(
                session: Session?,
                rows: List<Pair<Business, List<BusinessMember>>>,
            ): List<BusinessChoice> =
                rows
                    .mapNotNull { (business, members) ->
                        if (session == null) {
                            val inviteOnly = members.isNotEmpty() && members.none { it.status == MemberStatus.ACTIVE }
                            if (inviteOnly) null else BusinessChoice(business, isOwner = true)
                        } else {
                            val member = members.memberFor(session)
                            val active = member?.status == MemberStatus.ACTIVE
                            val owner = business.ownerUserId == session.userId || (active && member?.isOwner == true)
                            if (owner || active) BusinessChoice(business, isOwner = owner) else null
                        }
                    }.sortedWith(DEFAULT_ORDER)

            fun resolveActive(
                usable: List<BusinessChoice>,
                storedId: String?,
            ): Business? = (storedId?.let { id -> usable.firstOrNull { it.business.id == id } } ?: usable.firstOrNull())?.business

            /**
             * Nothing usable but live local businesses exist (every membership pending or
             * revoked, or a business created signed out before this sign-in): keep the
             * pre-ADR-113 pick, the first live business by name, instead of emitting null,
             * which consumers read as "no business yet". With a live session the permission
             * gates deny it (only Menu shows), exactly as before; without one the consumers'
             * owner-mode default applies, also as before (ADR-017/ADR-089). The stored id
             * plays no part, and the business is NOT in [usableBusinesses].
             */
            fun legacyFallback(all: List<Business>): Business? = all.firstOrNull { it.deletedAt == null }
        }
    }

@Singleton
class SessionCurrentUserProvider
    @Inject
    constructor(
        sessionHolder: SessionHolder,
    ) : CurrentUserProvider {
        override val currentUserId: Flow<String?> = sessionHolder.session.map { it?.userId }
    }
