package com.itsluminous.samaroh.core.auth

import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.data.sync.SyncScheduler
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** One pending invitation of the signed-in account to a business it cannot use yet (ADR-117). */
data class PendingInvitation(
    /** The invitee's own `business_members` row. */
    val memberId: String,
    val businessId: String,
    /** Null when the business row is not on this device (the invited-select policy not live). */
    val businessName: String?,
    /** The name the owner gave the invitee in that business. */
    val displayName: String,
)

/** Outcome of [PendingInvitations.load]. */
sealed interface InvitationsLoad {
    /** A fresh server read: the account's own pending invitations (possibly none). */
    data class Loaded(
        val invitations: List<PendingInvitation>,
    ) : InvitationsLoad

    /** No server read (offline, signed out, Supabase not configured, or the read failed). */
    data object Unavailable : InvitationsLoad
}

/** Outcome of [PendingInvitations.accept]. */
sealed interface InvitationAccept {
    /** Activated server-side, and [businessId] is now in the usable set: the caller may select it. */
    data class Accepted(
        val businessId: String,
    ) : InvitationAccept

    /** Not one of the account's own pending invitations any more, offline, or the server refused. */
    data object Failed : InvitationAccept
}

/**
 * Pending invitations for an account that may already have businesses (ADR-117, kupraki
 * 2026-12-01: "show pending invitations at sign in as well as in switcher"): the switcher
 * sheet, the first-sign-in picker and the after-sign-in invitations step.
 *
 * Invitations need the network: [load] always reads the server
 * ([MembershipRefresher.readMemberships], which replaces nothing in Room; the only write is
 * the insert-only repair of a joined business row) and never offers rows only cached on the
 * device. RLS is NOT a filter here: an owner reads every pending row of
 * its own business (002 `business_members_select`), and the self-activation guard exempts
 * owners, so a row is offered only when it names the caller the way migration 004 activates
 * (`user_id` = caller, or unclaimed and addressed to the caller's email) and its business is
 * not one the account can already use.
 */
@Singleton
class PendingInvitations
    @Inject
    constructor(
        private val membershipRefresher: MembershipRefresher,
        private val sessionHolder: SessionHolder,
        private val businessSelector: ActiveBusinessSelector,
        private val businessRepository: BusinessRepository,
        private val syncScheduler: SyncScheduler,
    ) {
        /**
         * Reads the server and returns the account's own pending invitations. Writes nothing
         * but a missing business row of the caller's own ACTIVE memberships (insert-only).
         */
        suspend fun load(): InvitationsLoad {
            val snapshot = membershipRefresher.readMemberships() ?: return InvitationsLoad.Unavailable
            repairJoinedBusinesses(snapshot.memberships)
            val read = snapshot.businesses.associateBy { it.id }
            return InvitationsLoad.Loaded(own(snapshot.memberships) { id -> read[id] ?: localBusiness(id) })
        }

        /**
         * The account's own pending invitations among [memberships] — rows a sign-in
         * [MembershipRefresher.refresh] just read and stored. Empty when signed out.
         */
        suspend fun ownPending(memberships: List<BusinessMember>): List<PendingInvitation> = own(memberships, ::localBusiness)

        /**
         * A membership activated while its business row could not be stored (the network
         * dropped after the activation) would stay unusable: the sync engine pulls businesses
         * by `updated_at`, which an activation does not change. Every read stores any such
         * missing business row (insert-only) and asks for a sync run for its data, so the joined
         * business appears once that run is done.
         */
        private suspend fun repairJoinedBusinesses(memberships: List<BusinessMember>) {
            val session = sessionHolder.session.first() ?: return
            val stored =
                memberships
                    .filter { it.userId == session.userId && it.status == MemberStatus.ACTIVE && it.deletedAt == null }
                    .map { it.businessId }
                    .distinct()
                    .filter { businessRepository.business(it) == null }
                    .count { membershipRefresher.pullBusinessIfMissing(it) }
            // Its bookings, members and the rest arrive with the business: a NEW sync run.
            if (stored > 0) syncScheduler.requestSyncOnLocalChange()
        }

        private suspend fun localBusiness(id: String): BusinessSummary? =
            businessRepository.business(id)?.let { BusinessSummary(it.id, it.name, deleted = it.deletedAt != null) }

        /** [businessOf]: the business as known (server read, else this device), or null when unknown. */
        private suspend fun own(
            memberships: List<BusinessMember>,
            businessOf: suspend (String) -> BusinessSummary?,
        ): List<PendingInvitation> {
            val session = sessionHolder.session.first() ?: return emptyList()
            val usable =
                businessSelector.usableBusinesses
                    .first()
                    .map { it.business.id }
                    .toSet()
            return memberships
                .filter { it.isOwnPendingInvitation(session) && it.businessId !in usable }
                .mapNotNull { member ->
                    val business = businessOf(member.businessId)
                    // A removed business is not offered.
                    if (business?.deleted == true) return@mapNotNull null
                    PendingInvitation(
                        memberId = member.id,
                        businessId = member.businessId,
                        businessName = business?.name?.ifBlank { null },
                        displayName = member.displayName,
                    )
                }.distinctBy { it.businessId }
        }

        /**
         * Accepts [memberId]: only when a fresh read still lists it among the account's own
         * pending invitations, activates it server-side ([MembershipRefresher.activateInvite],
         * which stores the activated row), asks for a sync run (the business's data), stores
         * the business row when the device has none (one retry when that fails, with another
         * sync run if it then stores), and waits until it is usable. Nothing is selected here:
         * the caller selects [InvitationAccept.Accepted.businessId] afterwards.
         * Activated but not usable in time (the business row could not be stored): Failed —
         * the invitation is no longer pending, and the next [load] stores the business row.
         */
        suspend fun accept(memberId: String): InvitationAccept {
            val current = load() as? InvitationsLoad.Loaded ?: return InvitationAccept.Failed
            val invitation = current.invitations.firstOrNull { it.memberId == memberId } ?: return InvitationAccept.Failed
            if (!membershipRefresher.activateInvite(invitation.memberId)) return InvitationAccept.Failed
            // A NEW run for the joined business's data: the sign-in sync may still be running
            // (it ran while the account was only invited), and requestImmediateSync keeps it.
            syncScheduler.requestSyncOnLocalChange()
            // The business row may fail to store once (network drop right after the
            // activation): one more pull before giving up, only while the row is missing.
            repeat(USABLE_ATTEMPTS) { attempt ->
                val wasMissing = businessRepository.business(invitation.businessId) == null
                val present = membershipRefresher.pullBusinessIfMissing(invitation.businessId)
                // Stored late: the run requested above may be over, so its data needs another.
                if (present && wasMissing && attempt > 0) syncScheduler.requestSyncOnLocalChange()
                val usable =
                    withTimeoutOrNull(USABLE_TIMEOUT_MS) {
                        businessSelector.usableBusinesses.first { list -> list.any { it.business.id == invitation.businessId } }
                    }
                if (usable != null) return InvitationAccept.Accepted(invitation.businessId)
                // The row is on the device, so another pull cannot change the outcome.
                if (present) return InvitationAccept.Failed
            }
            return InvitationAccept.Failed
        }

        private companion object {
            /** Upper bound for the activated membership to reach the usable set (local Room writes). */
            const val USABLE_TIMEOUT_MS = 5_000L

            /** Business-row pulls before an activated invitation counts as not usable here. */
            const val USABLE_ATTEMPTS = 2
        }
    }

/**
 * Whether this row is the caller's own pending invitation: INVITED, not an owner row, live,
 * and either claimed by the caller or unclaimed and addressed to the caller's non-blank
 * email (lower-case compare, not trimmed — like migration 004's `auth_email()`).
 */
internal fun BusinessMember.isOwnPendingInvitation(session: Session): Boolean =
    status == MemberStatus.INVITED &&
        !isOwner &&
        deletedAt == null &&
        (
            userId == session.userId ||
                (userId == null && session.email.isNotBlank() && invitedEmail.equals(session.email, ignoreCase = true))
        )
