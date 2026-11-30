package com.itsluminous.samaroh.core.auth

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * [SupabaseAuthManager.identityOf] (ADR-113): whose data the device holds, without waiting
 * on the network — the live session, else the last signed-in account (start-up load or
 * lost session, ADR-089), else no account.
 */
class AccountIdentityMappingTest {
    private val live = Session(userId = "u-1", email = "u1@example.com")

    @Test
    fun `a live session is the identity`() {
        assertThat(SupabaseAuthManager.identityOf(live, lastSignedInUser = "u-1")).isEqualTo(live)
        assertThat(SupabaseAuthManager.identityOf(live, lastSignedInUser = null)).isEqualTo(live)
    }

    @Test
    fun `while loading or after a lost session the marker names the account`() {
        assertThat(SupabaseAuthManager.identityOf(null, lastSignedInUser = "u-1")).isEqualTo(Session(userId = "u-1", email = ""))
    }

    @Test
    fun `no session and no marker is no account`() {
        assertThat(SupabaseAuthManager.identityOf(null, lastSignedInUser = null)).isNull()
        assertThat(SupabaseAuthManager.identityOf(null, lastSignedInUser = " ")).isNull()
    }
}
