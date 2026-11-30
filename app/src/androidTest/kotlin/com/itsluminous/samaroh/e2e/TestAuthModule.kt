package com.itsluminous.samaroh.e2e

import com.itsluminous.samaroh.core.auth.AuthConfig
import com.itsluminous.samaroh.core.auth.AuthRepository
import com.itsluminous.samaroh.core.auth.DefaultPermissionGuard
import com.itsluminous.samaroh.core.auth.MembershipRefresher
import com.itsluminous.samaroh.core.auth.PermissionGuard
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.auth.SessionActiveBusinessProvider
import com.itsluminous.samaroh.core.auth.SessionCurrentUserProvider
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.auth.SupabaseAuthManager
import com.itsluminous.samaroh.core.auth.SupabaseMembershipRefresher
import com.itsluminous.samaroh.core.auth.di.AuthModule
import com.itsluminous.samaroh.core.data.session.ActiveBusinessProvider
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.data.session.CurrentUserProvider
import com.itsluminous.samaroh.core.data.sync.SyncAuthGate
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import io.github.jan.supabase.SupabaseClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mirrors the production [AuthModule] EXCEPT the configuration, which is pinned to
 * "Supabase unconfigured" (null client): the developer machine's `local.properties`
 * may carry real credentials AND the emulator may hold a persisted signed-in session —
 * without this pin the session's user id makes [SessionCurrentUserProvider] resolve a
 * NON-owner against the fixture business (view-only, no FAB) and the suite flakes by
 * machine. Pinned, every test runs the documented offline-first owner-mode default,
 * identical to CI (which has no secrets).
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [AuthModule::class])
abstract class TestAuthModule {
    /**
     * Same session as production ([SupabaseAuthManager], always signed out with the null
     * client) unless a test sets [TestSessionHolder.override] — the only way the suite can
     * act as a NON-owner member (ADR-112 single-module shell).
     */
    @Binds abstract fun bindSessionHolder(impl: TestSessionHolder): SessionHolder

    @Binds abstract fun bindAuthRepository(impl: SupabaseAuthManager): AuthRepository

    /**
     * Sync pre-flight (ADR-089). Same impl as production: with the null client pinned
     * below it settles to [com.itsluminous.samaroh.core.data.sync.SyncAuthState.NOT_CONFIGURED],
     * so the engine is an offline no-op and no lost-session banner ever shows — exactly
     * the hermetic default the suite asserts against.
     */
    @Binds abstract fun bindSyncAuthGate(impl: SupabaseAuthManager): SyncAuthGate

    @Binds abstract fun bindPermissionGuard(impl: DefaultPermissionGuard): PermissionGuard

    /**
     * Production [SupabaseMembershipRefresher] (no-op with the null client) unless a test
     * scripts a server ([TestMembershipRefresher.server]) — pending invitations, ADR-117.
     */
    @Binds abstract fun bindMembershipRefresher(impl: TestMembershipRefresher): MembershipRefresher

    @Binds abstract fun bindActiveBusinessProvider(impl: SessionActiveBusinessProvider): ActiveBusinessProvider

    /** Mirrors production (ADR-113): selector and provider are the same singleton. */
    @Binds abstract fun bindActiveBusinessSelector(impl: SessionActiveBusinessProvider): ActiveBusinessSelector

    @Binds abstract fun bindCurrentUserProvider(impl: SessionCurrentUserProvider): CurrentUserProvider

    companion object {
        /** Blank values = unconfigured; every consumer degrades to offline-only. */
        @Provides
        @Singleton
        fun provideAuthConfig(): AuthConfig = AuthConfig(supabaseUrl = "", supabaseAnonKey = "", googleWebClientId = "")

        @Provides
        @Singleton
        fun provideSupabaseClient(): SupabaseClient? = null
    }
}

/**
 * Test [SessionHolder]: emits the production [SupabaseAuthManager] session (null in this
 * hermetic suite) unless [override] holds a session. A fresh instance per test (Hilt builds
 * a new SingletonComponent per test), so an override never leaks into the next test.
 */
@Singleton
class TestSessionHolder
    @Inject
    constructor(
        private val real: SupabaseAuthManager,
    ) : SessionHolder {
        /** Session to report instead of the real one; null = behave exactly like production. */
        val override = MutableStateFlow<Session?>(null)

        override val session: Flow<Session?> = combine(real.session, override) { actual, forced -> forced ?: actual }

        override suspend fun signOut() {
            override.value = null
            real.signOut()
        }
    }
