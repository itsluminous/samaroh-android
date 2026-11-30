package com.itsluminous.samaroh.e2e

import com.itsluminous.samaroh.core.auth.BusinessSummary
import com.itsluminous.samaroh.core.auth.MembershipRefreshResult
import com.itsluminous.samaroh.core.auth.MembershipRefresher
import com.itsluminous.samaroh.core.auth.MembershipSnapshot
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.auth.SupabaseMembershipRefresher
import com.itsluminous.samaroh.core.database.dao.BusinessDao
import com.itsluminous.samaroh.core.database.dao.BusinessMemberDao
import com.itsluminous.samaroh.core.database.entity.BusinessEntity
import com.itsluminous.samaroh.core.database.entity.BusinessMemberEntity
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberStatus
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Test [MembershipRefresher]: the production [SupabaseMembershipRefresher] (a no-op with the
 * pinned null client) unless a test sets [server] — the only way the hermetic suite can hold
 * pending invitations (ADR-117). Like the real one it writes the DAOs directly (no outbox):
 * [refresh] replaces local rows, [readMemberships] writes nothing, [activateInvite] stores the
 * caller's activated row, [pullBusinessIfMissing] inserts a business only when absent.
 * [online] = false fails every call, as a device without network does. Fresh per test.
 */
@Singleton
class TestMembershipRefresher
    @Inject
    constructor(
        private val real: SupabaseMembershipRefresher,
        private val sessionHolder: SessionHolder,
        private val businessDao: BusinessDao,
        private val memberDao: BusinessMemberDao,
    ) : MembershipRefresher {
        /** What the server holds: the rows RLS lets the caller read. Null = behave like production. */
        data class Server(
            val businesses: List<Business>,
            val members: List<BusinessMember>,
        )

        @Volatile var server: Server? = null

        @Volatile var online: Boolean = true

        /** Member ids activated through [activateInvite], in order. */
        val activated: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

        /** Completed [readMemberships] calls (online or not): a test waits on it before asserting absence. */
        val reads = AtomicInteger(0)

        override suspend fun refresh(): MembershipRefreshResult {
            val current = server ?: return real.refresh()
            if (!online) return MembershipRefreshResult.Failed(IOException("offline"))
            current.businesses.forEach { businessDao.upsert(it.entity()) }
            current.members.forEach { memberDao.upsert(it.entity()) }
            return MembershipRefreshResult.Refreshed(current.members)
        }

        override suspend fun readMemberships(): MembershipSnapshot? {
            val current = server ?: return real.readMemberships()
            try {
                if (!online) return null
                return MembershipSnapshot(
                    memberships = current.members,
                    businesses = current.businesses.map { BusinessSummary(it.id, it.name, deleted = it.deletedAt != null) },
                )
            } finally {
                reads.incrementAndGet()
            }
        }

        override suspend fun pullBusinessIfMissing(businessId: String): Boolean {
            val current = server ?: return real.pullBusinessIfMissing(businessId)
            if (businessDao.byId(businessId) != null) return true
            if (!online) return false
            val business = current.businesses.firstOrNull { it.id == businessId } ?: return false
            businessDao.upsert(business.entity())
            return true
        }

        override suspend fun activateInvite(memberId: String): Boolean {
            val current = server ?: return real.activateInvite(memberId)
            val session = sessionHolder.session.first() ?: return false
            if (!online) return false
            val row = current.members.firstOrNull { it.id == memberId && it.status == MemberStatus.INVITED } ?: return false
            val active = row.copy(userId = session.userId, status = MemberStatus.ACTIVE)
            server = current.copy(members = current.members.map { if (it.id == memberId) active else it })
            memberDao.upsert(active.entity())
            activated += memberId
            return true
        }

        private fun Business.entity() =
            BusinessEntity(
                id = id,
                name = name,
                businessType = businessType,
                address = address,
                ownerName = ownerName,
                logoPath = logoPath,
                currency = currency,
                invoicePrefix = invoicePrefix,
                invoiceCounter = invoiceCounter,
                ownerUserId = ownerUserId,
                createdAt = createdAt,
                updatedAt = updatedAt,
                deletedAt = deletedAt,
            )

        private fun BusinessMember.entity() =
            BusinessMemberEntity(
                id = id,
                businessId = businessId,
                invitedEmail = invitedEmail,
                userId = userId,
                displayName = displayName,
                isOwner = isOwner,
                status = status,
                permissions = permissions,
                createdAt = createdAt,
                updatedAt = updatedAt,
                deletedAt = deletedAt,
            )
    }
