package com.itsluminous.samaroh.feature.booking.domain

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.booking.FakeCurrentUserProvider
import com.itsluminous.samaroh.feature.booking.FakeMemberRepository
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Only an ACTIVE membership carries its booking grants (ADR-113, as RLS `has_perm`). */
class SessionBookingActorProviderTest {
    private val business = Fixtures.business()
    private val grants = MemberPermissions(booking = BookingPermissions(view = true, create = true, edit = true))

    private fun member(status: MemberStatus) =
        BusinessMember(
            id = "m-staff",
            businessId = business.id,
            invitedEmail = "staff@example.com",
            userId = "staff-uid",
            displayName = "Staff",
            status = status,
            permissions = grants,
            createdAt = Fixtures.NOW,
            updatedAt = Fixtures.NOW,
        )

    private fun provider(status: MemberStatus): SessionBookingActorProvider {
        val members = FakeMemberRepository(listOf(member(status)))
        return SessionBookingActorProvider(members, FakeCurrentUserProvider("staff-uid"), OwnerBookingActorProvider(members))
    }

    @Test
    fun `an active member gets the granted booking permissions`() =
        runTest {
            assertThat(provider(MemberStatus.ACTIVE).actorFor(business).permissions.create).isTrue()
        }

    @Test
    fun `a revoked or pending member gets view-only, whatever the stored grants`() =
        runTest {
            for (status in listOf(MemberStatus.REVOKED, MemberStatus.INVITED)) {
                val permissions = provider(status).actorFor(business).permissions
                assertThat(permissions.create).isFalse()
                assertThat(permissions.edit).isFalse()
            }
        }
}
