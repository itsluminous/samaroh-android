package com.itsluminous.samaroh.e2e

import com.itsluminous.samaroh.core.auth.MembershipRefreshResult
import com.itsluminous.samaroh.core.auth.MembershipRefresher
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.auth.SupabaseMembershipRefresher
import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.repository.MemberRepository
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberStatus
import kotlinx.coroutines.flow.first
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Test [MembershipRefresher]: the production [SupabaseMembershipRefresher] (a no-op with the
 * pinned null client) unless a test sets [server] — the only way the hermetic suite can hold
 * pending invitations (ADR-117). A scripted refresh writes the server's rows into Room like
 * the real one; a scripted activation flips the caller's own row to ACTIVE. [online] = false
 * fails both, as a device without network does. Fresh per test (Hilt builds a new graph).
 */
@Singleton
class TestMembershipRefresher
    @Inject
    constructor(
        private val real: SupabaseMembershipRefresher,
        private val sessionHolder: SessionHolder,
        private val businessRepository: BusinessRepository,
        private val memberRepository: MemberRepository,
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

        override suspend fun refresh(): MembershipRefreshResult {
            val current = server ?: return real.refresh()
            if (!online) return MembershipRefreshResult.Failed(IOException("offline"))
            current.businesses.forEach { businessRepository.saveBusiness(it) }
            current.members.forEach { memberRepository.saveMember(it) }
            return MembershipRefreshResult.Refreshed(current.members)
        }

        override suspend fun activateInvite(memberId: String): Boolean {
            val current = server ?: return real.activateInvite(memberId)
            val session = sessionHolder.session.first() ?: return false
            if (!online) return false
            val row = current.members.firstOrNull { it.id == memberId && it.status == MemberStatus.INVITED } ?: return false
            val active = row.copy(userId = session.userId, status = MemberStatus.ACTIVE)
            server = current.copy(members = current.members.map { if (it.id == memberId) active else it })
            memberRepository.saveMember(active)
            activated += memberId
            return true
        }
    }
