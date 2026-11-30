package com.itsluminous.samaroh.core.auth

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.database.dao.BusinessDao
import com.itsluminous.samaroh.core.database.dao.BusinessMemberDao
import com.itsluminous.samaroh.core.database.entity.BusinessEntity
import com.itsluminous.samaroh.core.database.entity.BusinessMemberEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

/**
 * ADR-117 contract of the real refresher's new calls, without a server (null client, as an
 * unconfigured build): the invitations read is unavailable and writes nothing; the business
 * pull never replaces a local row.
 */
class SupabaseMembershipRefresherReadTest {
    private val now: Instant = Instant.parse("2026-12-01T09:00:00Z")
    private val businesses = mutableMapOf<String, BusinessEntity>()
    private var businessWrites = 0
    private var memberWrites = 0

    private val refresher =
        SupabaseMembershipRefresher(
            client = null,
            sessionHolder =
                object : SessionHolder {
                    override val session: Flow<Session?> = MutableStateFlow(Session("me-uid", "me@example.com"))

                    override suspend fun signOut() = Unit
                },
            businessDao =
                object : BusinessDao {
                    override suspend fun upsert(business: BusinessEntity) {
                        businessWrites++
                        businesses[business.id] = business
                    }

                    override suspend fun byId(id: String): BusinessEntity? = businesses[id]

                    override fun allBusinesses(): Flow<List<BusinessEntity>> = flowOf(businesses.values.toList())

                    override suspend fun tombstone(
                        id: String,
                        at: Instant,
                    ) = Unit
                },
            memberDao =
                object : BusinessMemberDao {
                    override suspend fun upsert(member: BusinessMemberEntity) {
                        memberWrites++
                    }

                    override fun membersForBusiness(businessId: String): Flow<List<BusinessMemberEntity>> = flowOf(emptyList())

                    override suspend fun memberForUser(
                        businessId: String,
                        userId: String,
                    ): BusinessMemberEntity? = null

                    override suspend fun byId(id: String): BusinessMemberEntity? = null

                    override suspend fun tombstone(
                        id: String,
                        at: Instant,
                    ) = Unit
                },
        )

    @Test
    fun `without a server the read is unavailable and writes nothing`() =
        runTest {
            assertThat(refresher.readMemberships()).isNull()
            assertThat(businessWrites).isEqualTo(0)
            assertThat(memberWrites).isEqualTo(0)
        }

    @Test
    fun `a local business row is never replaced by the pull`() =
        runTest {
            val local =
                BusinessEntity(
                    id = "b1",
                    name = "Local name",
                    ownerName = "Owner",
                    invoiceCounter = 88,
                    ownerUserId = "o",
                    createdAt = now,
                    updatedAt = now,
                )
            businesses["b1"] = local

            assertThat(refresher.pullBusinessIfMissing("b1")).isTrue()
            assertThat(businessWrites).isEqualTo(0)
            assertThat(businesses["b1"]).isEqualTo(local)
        }

    @Test
    fun `a missing business without a server is reported missing and nothing is written`() =
        runTest {
            assertThat(refresher.pullBusinessIfMissing("b2")).isFalse()
            assertThat(businessWrites).isEqualTo(0)
        }
}
