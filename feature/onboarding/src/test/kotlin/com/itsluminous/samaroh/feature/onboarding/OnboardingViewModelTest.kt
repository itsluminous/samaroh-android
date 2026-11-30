package com.itsluminous.samaroh.feature.onboarding

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.AuthConfig
import com.itsluminous.samaroh.core.auth.AuthFailureKind
import com.itsluminous.samaroh.core.auth.AuthRepository
import com.itsluminous.samaroh.core.auth.AuthResult
import com.itsluminous.samaroh.core.auth.GoogleIdTokenFetcher
import com.itsluminous.samaroh.core.auth.GoogleSignInOutcome
import com.itsluminous.samaroh.core.auth.MembershipRefreshResult
import com.itsluminous.samaroh.core.auth.MembershipRefresher
import com.itsluminous.samaroh.core.auth.MembershipSnapshot
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.auth.PendingInvitations
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.auth.SessionActiveBusinessProvider
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.repository.EventTypeRepository
import com.itsluminous.samaroh.core.data.repository.MemberRepository
import com.itsluminous.samaroh.core.data.settings.ActiveBusinessSelectionStore
import com.itsluminous.samaroh.core.data.sync.SyncAuthGate
import com.itsluminous.samaroh.core.data.sync.SyncAuthState
import com.itsluminous.samaroh.core.data.sync.SyncScheduler
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.BusinessSettings
import com.itsluminous.samaroh.core.model.EventType
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.testing.MainDispatcherRule
import com.itsluminous.samaroh.feature.onboarding.logo.LogoProcessor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** §4.0 flow state machine: language → welcome → sign-in → fork → create/join → link Google → done. */
@RunWith(RobolectricTestRunner::class)
class OnboardingViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val now: Instant = Instant.parse("2026-08-25T09:00:00Z")
    private val session = Session(userId = "uid-1", email = "user@example.com")

    private val fakeAuth = FakeAuthRepository()
    private val fakeSessionHolder = FakeSessionHolder()
    private val fakeRefresher = FakeMembershipRefresher()
    private val fakeBusinessRepo = FakeBusinessRepository()
    private val fakeEventTypeRepo = FakeEventTypeRepository()
    private val fakeMemberRepo = FakeMemberRepository()
    private val fakeSyncScheduler = FakeSyncScheduler()
    private val fakeLocale = FakeLocaleApplier()

    private val fakeAuthGate = FakeSyncAuthGate()
    private val selectionStore = FakeSelectionStore()

    /** The REAL usable-set provider (ADR-113) over the fakes: the picker sees what the shell sees. */
    private val selector by lazy {
        SessionActiveBusinessProvider(fakeBusinessRepo, fakeMemberRepo, fakeSessionHolder, selectionStore)
    }

    private fun viewModel(
        supabaseConfigured: Boolean = true,
        googleConfigured: Boolean = true,
        startAtSignIn: Boolean = false,
        createOnly: Boolean = false,
    ): OnboardingViewModel {
        val config =
            AuthConfig(
                supabaseUrl = if (supabaseConfigured) "https://example.supabase.co" else "",
                supabaseAnonKey = if (supabaseConfigured) "anon-key" else "",
                googleWebClientId = if (googleConfigured) "client-id" else "",
            )
        return OnboardingViewModel(
            authRepository = fakeAuth,
            sessionHolder = fakeSessionHolder,
            membershipRefresher = fakeRefresher,
            businessRepository = fakeBusinessRepo,
            memberRepository = fakeMemberRepo,
            eventTypeRepository = fakeEventTypeRepo,
            syncScheduler = fakeSyncScheduler,
            localeApplier = fakeLocale,
            logoProcessor = LogoProcessor(ApplicationProvider.getApplicationContext()),
            googleIdTokenFetcher = GoogleIdTokenFetcher(config),
            authConfig = config,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            savedStateHandle =
                SavedStateHandle(mapOf(ONBOARDING_ARG_START_AT_SIGN_IN to startAtSignIn, ONBOARDING_ARG_CREATE_ONLY to createOnly)),
            syncAuthGate = fakeAuthGate,
            businessSelector = selector,
            selectionStore = selectionStore,
            pendingInvitations = PendingInvitations(fakeRefresher, fakeSessionHolder, selector, fakeBusinessRepo, fakeSyncScheduler),
        )
    }

    // ---- Re-sign-in after a lost session (ADR-089) ----

    @Test
    fun `lost session shows the signed-out notice on the sign-in step`() =
        runTest {
            fakeAuthGate.state.value = SyncAuthState.SIGNED_OUT
            val vm = viewModel(startAtSignIn = true)
            assertThat(vm.uiState.value.signedOutNotice).isTrue()
        }

    @Test
    fun `plain post-sign-out landing shows no notice`() =
        runTest {
            fakeAuthGate.state.value = SyncAuthState.NO_ACCOUNT
            val vm = viewModel(startAtSignIn = true)
            assertThat(vm.uiState.value.signedOutNotice).isFalse()
        }

    @Test
    fun `entered at sign-in, back leaves the flow instead of replaying welcome`() {
        val vm = viewModel(startAtSignIn = true)
        assertThat(vm.canGoBack()).isFalse()
        assertThat(vm.goBack()).isFalse()
        assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.SIGN_IN)

        val fresh = viewModel()
        fresh.continueFromLanguage()
        fresh.finishWelcome()
        assertThat(fresh.canGoBack()).isTrue()
        assertThat(fresh.goBack()).isTrue()
        assertThat(fresh.uiState.value.step).isEqualTo(OnboardingStep.WELCOME)
    }

    @Test
    fun `continue without account with an existing business returns to the app, not the fork`() =
        runTest {
            fakeBusinessRepo.saveBusiness(business("biz-local", "Singh Garden", ownerUserId = "local-1"))
            val vm = viewModel(startAtSignIn = true)
            vm.continueWithoutAccount()
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
        }

    @Test
    fun `continue without account on a fresh device still forks`() =
        runTest {
            val vm = viewModel(startAtSignIn = true)
            vm.continueWithoutAccount()
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.FORK)
        }

    // ---- Post-sign-out re-entry (ADR-040) ----

    @Test
    fun `startAtSignIn arg opens the flow directly at the sign-in step`() {
        val vm = viewModel(startAtSignIn = true)
        assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.SIGN_IN)
    }

    @Test
    fun `without the arg the flow starts at the language step`() {
        val vm = viewModel()
        assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.LANGUAGE)
    }

    private fun invitedMember(businessId: String = "biz-9") =
        BusinessMember(
            id = "member-1",
            businessId = businessId,
            invitedEmail = session.email,
            userId = session.userId,
            displayName = "Ramu Kaka",
            isOwner = false,
            status = MemberStatus.ACTIVE,
            createdAt = now,
            updatedAt = now,
        )

    @Test
    fun `flow starts at the language step`() {
        assertThat(viewModel().uiState.value.step).isEqualTo(OnboardingStep.LANGUAGE)
    }

    @Test
    fun `selecting a language applies it and continue advances to welcome`() {
        val vm = viewModel()
        vm.selectLanguage("hi")

        assertThat(fakeLocale.applied).containsExactly("hi")
        assertThat(vm.uiState.value.selectedLanguage).isEqualTo("hi")
        assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.LANGUAGE)

        vm.continueFromLanguage()
        assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.WELCOME)
    }

    @Test
    fun `the picker offers Hinglish as the third language and selecting it keeps the script tag`() {
        val vm = viewModel()
        assertThat(vm.uiState.value.supportedLocales).containsExactly("en", "hi", "hi-Latn").inOrder()

        vm.selectLanguage("hi-Latn")

        assertThat(fakeLocale.applied).containsExactly("hi-Latn")
        assertThat(vm.uiState.value.selectedLanguage).isEqualTo("hi-Latn")
        assertThat(vm.uiState.value.selectedLanguage).isNotEqualTo("hi")
    }

    @Test
    fun `a stored Hinglish locale pre-selects Hinglish, a stored regional Hindi pre-selects Hindi`() {
        fakeLocale.apply("hi-Latn")
        assertThat(viewModel().uiState.value.selectedLanguage).isEqualTo("hi-Latn")

        fakeLocale.apply("hi-IN")
        assertThat(viewModel().uiState.value.selectedLanguage).isEqualTo("hi")

        fakeLocale.apply("en-US")
        assertThat(viewModel().uiState.value.selectedLanguage).isEqualTo("en")
    }

    @Test
    fun `welcome carousel is skippable to sign-in`() {
        val vm = viewModel()
        vm.continueFromLanguage()
        vm.finishWelcome()
        assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.SIGN_IN)
    }

    @Test
    fun `successful email sign-in advances to fork with no invites`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            val state = vm.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.FORK)
            assertThat(state.invites).isEmpty()
            assertThat(fakeAuth.signInCalls).containsExactly("user@example.com")
        }

    @Test
    fun `sign-up mode calls signUp and rejected sign-up surfaces the error`() =
        runTest {
            fakeAuth.nextResult = AuthResult.Failure(AuthFailureKind.REJECTED)
            val vm = viewModel()
            vm.setAuthMode(AuthFormMode.SIGN_UP)
            vm.submitEmailAuth("user@example.com", "pw")

            val state = vm.uiState.value
            assertThat(fakeAuth.signUpCalls).containsExactly("user@example.com")
            assertThat(state.step).isEqualTo(OnboardingStep.LANGUAGE)
            assertThat(state.authError).isEqualTo(AuthFailureKind.REJECTED)
            assertThat(state.isBusy).isFalse()
        }

    @Test
    fun `pending invite is auto-detected after sign-in`() =
        runTest {
            fakeSessionHolder.flow.value = session
            fakeBusinessRepo.saveBusiness(business("biz-9", "Sharma Palace", ownerUserId = "someone-else"))
            fakeRefresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(invitedMember("biz-9").copy(status = MemberStatus.INVITED, userId = null)),
                )
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            val state = vm.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.FORK)
            assertThat(state.invites).hasSize(1)
            assertThat(state.invites.first().businessId).isEqualTo("biz-9")
            assertThat(state.invites.first().businessName).isEqualTo("Sharma Palace")
        }

    @Test
    fun `own or revoked memberships are not invites`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.chooseJoin()

            // "Check again" on the join screen re-pulls; none of these may surface.
            fakeRefresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(
                        invitedMember("biz-own").copy(id = "m-own", isOwner = true),
                        invitedMember("biz-revoked").copy(id = "m-rev", status = MemberStatus.REVOKED),
                        invitedMember("biz-other").copy(
                            id = "m-other",
                            status = MemberStatus.INVITED,
                            userId = null,
                            invitedEmail = "other@example.com",
                        ),
                    ),
                )
            vm.refreshInvites()

            assertThat(vm.uiState.value.invites).isEmpty()
        }

    @Test
    fun `accepting an invite activates it server-side and moves to link-google`() =
        runTest {
            fakeSessionHolder.flow.value = session
            fakeRefresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(invitedMember("biz-9").copy(status = MemberStatus.INVITED, userId = null)),
                )
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.chooseJoin()
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.JOIN)

            val invite =
                vm.uiState.value.invites
                    .first()
            vm.acceptInvite(invite)
            assertThat(fakeRefresher.activatedMemberIds).containsExactly(invite.memberId)
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.LINK_GOOGLE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-9")
            assertThat(vm.uiState.value.acceptFailed).isFalse()
        }

    @Test
    fun `a refused activation keeps the join screen and surfaces the error`() =
        runTest {
            fakeSessionHolder.flow.value = session
            fakeRefresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(invitedMember("biz-9").copy(status = MemberStatus.INVITED, userId = null)),
                )
            fakeRefresher.activateResult = false
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.chooseJoin()

            vm.acceptInvite(
                vm.uiState.value.invites
                    .first(),
            )
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.JOIN)
            assertThat(vm.uiState.value.acceptFailed).isTrue()
            assertThat(vm.uiState.value.activeBusinessId).isNull()

            // "Check again" clears the error.
            vm.refreshInvites()
            assertThat(vm.uiState.value.acceptFailed).isFalse()
        }

    // ---- §8 sync-on-sign-in: the session becoming active must trigger an expedited run ----

    @Test
    fun `successful sign-in requests an expedited sync and ensures the periodic schedule`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            assertThat(fakeSyncScheduler.immediateRequests).isEqualTo(1)
            assertThat(fakeSyncScheduler.periodicEnsures).isEqualTo(1)
        }

    @Test
    fun `google sign-in also triggers the expedited sync`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel()
            vm.onGoogleSignInOutcome(GoogleSignInOutcome.IdToken("token-1"))

            assertThat(fakeSyncScheduler.immediateRequests).isEqualTo(1)
        }

    @Test
    fun `failed sign-in does not trigger a sync`() =
        runTest {
            fakeAuth.nextResult = AuthResult.Failure(AuthFailureKind.REJECTED)
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "pw")

            assertThat(fakeSyncScheduler.immediateRequests).isEqualTo(0)
            assertThat(fakeSyncScheduler.periodicEnsures).isEqualTo(0)
        }

    // ---- Returning-user fast path: an account that already has a business skips create/join ----

    @Test
    fun `sign-in with an active membership skips create-join and completes onboarding`() =
        runTest {
            fakeSessionHolder.flow.value = session
            fakeRefresher.result = MembershipRefreshResult.Refreshed(listOf(invitedMember("biz-9")))
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            val state = vm.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.DONE)
            assertThat(state.activeBusinessId).isEqualTo("biz-9")
        }

    @Test
    fun `sign-in as owner of an existing business skips create-join and completes onboarding`() =
        runTest {
            fakeSessionHolder.flow.value = session
            fakeRefresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(invitedMember("biz-own").copy(id = "m-own", isOwner = true)),
                )
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            val state = vm.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.DONE)
            assertThat(state.activeBusinessId).isEqualTo("biz-own")
        }

    @Test
    fun `sign-in with an owned business but no membership rows skips create-join`() =
        runTest {
            // The refresher upserts pulled businesses into Room even when the membership
            // select comes back empty — the owned business alone completes onboarding.
            fakeSessionHolder.flow.value = session
            fakeBusinessRepo.saveBusiness(business("biz-mine", "Singh Garden", ownerUserId = session.userId))
            fakeRefresher.result = MembershipRefreshResult.Refreshed(emptyList())
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            val state = vm.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.DONE)
            assertThat(state.activeBusinessId).isEqualTo("biz-mine")
        }

    @Test
    fun `revoked membership and deleted or foreign businesses do not skip the fork`() =
        runTest {
            fakeSessionHolder.flow.value = session
            fakeBusinessRepo.saveBusiness(business("biz-other", "Not Mine", ownerUserId = "someone-else"))
            fakeBusinessRepo.saveBusiness(
                business("biz-dead", "Gone", ownerUserId = session.userId).copy(deletedAt = now),
            )
            fakeRefresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(invitedMember("biz-rev").copy(status = MemberStatus.REVOKED)),
                )
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.FORK)
        }

    // ---- First-sign-in business picker (ADR-116) ----

    private suspend fun seedOwned(vararg names: String) {
        names.forEachIndexed { index, name -> fakeBusinessRepo.saveBusiness(business("biz-$index", name, ownerUserId = session.userId)) }
    }

    @Test
    fun `two or more usable businesses and nothing remembered show the picker`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Zeta Hall", "Alpha Lawn", "Moti Bagh")
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.PICK_BUSINESS)
            assertThat(vm.usableBusinesses.first { it.size == 3 }.map { it.business.name })
                .containsExactly("Alpha Lawn", "Moti Bagh", "Zeta Hall")
                .inOrder()
            assertThat(selectionStore.id.value).isNull()
            // First sign-in: nothing before the picker; back leaves the app as on any first screen.
            assertThat(vm.canGoBack()).isFalse()
        }

    @Test
    fun `exactly one usable business loads it without the picker`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Only Hall")
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(selectionStore.id.value).isEqualTo("biz-0")
        }

    @Test
    fun `a usable remembered business skips the picker`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Alpha Lawn", "Zeta Hall")
            selectionStore.id.value = "biz-1"
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-1")
        }

    @Test
    fun `a remembered business that is no longer usable still shows the picker`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Alpha Lawn", "Zeta Hall")
            selectionStore.id.value = "biz-gone"
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.PICK_BUSINESS)
        }

    @Test
    fun `picking a business selects it and finishes`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Alpha Lawn", "Zeta Hall")
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.pickBusiness("biz-1")

            assertThat(selectionStore.id.value).isEqualTo("biz-1")
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-1")
        }

    @Test
    fun `picking a business the account cannot use is refused and the picker stays`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Alpha Lawn", "Zeta Hall")
            fakeBusinessRepo.saveBusiness(business("biz-foreign", "Not Mine", ownerUserId = "someone-else"))
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.pickBusiness("biz-foreign")

            assertThat(selectionStore.id.value).isNull()
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.PICK_BUSINESS)
        }

    @Test
    fun `create from the picker returns to the picker on back and selects the new business`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Alpha Lawn", "Zeta Hall")
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.createFromPicker()
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.CREATE_BUSINESS)
            assertThat(vm.goBack()).isTrue()
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.PICK_BUSINESS)

            vm.createFromPicker()
            vm.updateForm(CreateBusinessForm(name = "New Vatika", ownerName = "Asha"))
            vm.submitCreateBusiness()

            val created = fakeBusinessRepo.saved.single { it.name == "New Vatika" }
            assertThat(selectionStore.id.value).isEqualTo(created.id)
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.LINK_GOOGLE)
        }

    @Test
    fun `create-only mode opens the form, back leaves it and success ends without the Google step`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Alpha Lawn")
            val vm = viewModel(createOnly = true)
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.CREATE_BUSINESS)
            assertThat(vm.canGoBack()).isFalse()
            assertThat(vm.goBack()).isFalse()

            vm.updateForm(CreateBusinessForm(name = "Second Hall", ownerName = "Asha"))
            vm.submitCreateBusiness()

            val created = fakeBusinessRepo.saved.single { it.name == "Second Hall" }
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo(created.id)
            // The shell selects it (one switch path); usable for this account right away.
            assertThat(selector.usableBusinesses.first().map { it.business.id }).contains(created.id)
        }

    @Test
    fun `create-only mode - a second submit after success creates no second business`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel(createOnly = true)
            vm.updateForm(CreateBusinessForm(name = "Second Hall", ownerName = "Asha"))
            vm.submitCreateBusiness()
            vm.submitCreateBusiness()

            assertThat(fakeBusinessRepo.saved.count { it.name == "Second Hall" }).isEqualTo(1)
            // Spent form: still busy until the shell lands in the new business (back is held too).
            assertThat(vm.uiState.value.isBusy).isTrue()
        }

    @Test
    fun `a re-sign-in with the one usable business already remembered writes nothing`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Only Hall")
            selectionStore.id.value = "biz-0"
            val vm = viewModel(startAtSignIn = true)
            vm.submitEmailAuth("user@example.com", "secret123")
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(selectionStore.writes).isEqualTo(0)
        }

    @Test
    fun `create-only mode with a lost session owns the business as the device's account`() =
        runTest {
            fakeSessionHolder.identity.value = Session(userId = "uid-last", email = "")
            val vm = viewModel(createOnly = true)
            vm.updateForm(CreateBusinessForm(name = "Offline Hall", ownerName = "Asha"))
            vm.submitCreateBusiness()

            val created = fakeBusinessRepo.saved.single()
            assertThat(created.ownerUserId).isEqualTo("uid-last")
            assertThat(fakeMemberRepo.saved.single().userId).isEqualTo("uid-last")
        }

    @Test
    fun `create business validates required name and owner`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel()
            vm.chooseCreate()
            vm.submitCreateBusiness()

            val state = vm.uiState.value
            assertThat(state.nameMissing).isTrue()
            assertThat(state.ownerNameMissing).isTrue()
            assertThat(fakeBusinessRepo.saved).isEmpty()
        }

    @Test
    fun `create business saves business plus active owner member and advances`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel()
            vm.chooseCreate()
            vm.updateForm(CreateBusinessForm(name = "Sharma Palace", ownerName = "Sharma ji", address = "Patna"))
            vm.submitCreateBusiness()

            val state = vm.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.LINK_GOOGLE)
            assertThat(state.activeBusinessId).isNotNull()

            val business = fakeBusinessRepo.saved.single()
            assertThat(business.name).isEqualTo("Sharma Palace")
            assertThat(business.ownerName).isEqualTo("Sharma ji")
            assertThat(business.ownerUserId).isEqualTo(session.userId)
            // Blank type falls back to the model's canonical default.
            assertThat(business.businessType).isEqualTo("Marriage Hall")

            val member = fakeMemberRepo.saved.single()
            assertThat(member.businessId).isEqualTo(business.id)
            assertThat(member.isOwner).isTrue()
            assertThat(member.status).isEqualTo(MemberStatus.ACTIVE)
            assertThat(member.invitedEmail).isEqualTo(session.email)
            assertThat(member.userId).isEqualTo(session.userId)
        }

    @Test
    fun `do it later finishes onboarding`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel()
            vm.chooseCreate()
            vm.updateForm(CreateBusinessForm(name = "Hall", ownerName = "Owner"))
            vm.submitCreateBusiness()

            vm.finishOnboarding()
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
        }

    @Test
    fun `google button state degrades gracefully when client id is empty`() {
        val vm = viewModel(googleConfigured = false)
        assertThat(vm.uiState.value.googleSignInConfigured).isFalse()
        // The fetcher itself also refuses without touching Credential Manager.
        runTest {
            val fetcher = GoogleIdTokenFetcher(AuthConfig("url", "key", ""))
            assertThat(fetcher(ApplicationProvider.getApplicationContext()))
                .isEqualTo(GoogleSignInOutcome.NotConfigured)
        }
    }

    @Test
    fun `missing supabase config is exposed so the ui shows the localized state`() {
        val vm = viewModel(supabaseConfigured = false)
        assertThat(vm.uiState.value.supabaseConfigured).isFalse()
    }

    @Test
    fun `google id token outcome signs in and cancellation is a no-op`() =
        runTest {
            fakeSessionHolder.flow.value = session
            val vm = viewModel()
            vm.onGoogleSignInOutcome(GoogleSignInOutcome.Cancelled)
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.LANGUAGE)
            assertThat(vm.uiState.value.authError).isNull()

            vm.onGoogleSignInOutcome(GoogleSignInOutcome.IdToken("token-1"))
            assertThat(fakeAuth.googleTokens).containsExactly("token-1")
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.FORK)
        }

    @Test
    fun `back navigation walks the flow backwards`() {
        val vm = viewModel()
        vm.continueFromLanguage()
        vm.finishWelcome()
        assertThat(vm.goBack()).isTrue()
        assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.WELCOME)
        assertThat(vm.goBack()).isTrue()
        assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.LANGUAGE)
        assertThat(vm.goBack()).isFalse()
    }

    // ---- Pending invitations for an account that already has a business (ADR-117) ----

    /** A pending invitation row: unclaimed, addressed to [email]. */
    private fun pendingRow(
        businessId: String,
        id: String = "inv-$businessId",
        email: String = session.email,
        userId: String? = null,
    ) = BusinessMember(
        id = id,
        businessId = businessId,
        invitedEmail = email,
        userId = userId,
        displayName = "Ravi",
        isOwner = false,
        status = MemberStatus.INVITED,
        createdAt = now,
        updatedAt = now,
    )

    /**
     * Owns "Sharma Palace" (biz-0); invited to "Mangalam Garden" (biz-inv); and, as the owner,
     * reads Sita's pending invitation to its own business (RLS lets an owner see it).
     */
    private suspend fun seedOwnerWithInvitation(vararg extraOwned: String) {
        fakeSessionHolder.flow.value = session
        seedOwned("Sharma Palace", *extraOwned)
        fakeBusinessRepo.saveBusiness(business("biz-inv", "Mangalam Garden", ownerUserId = "owner-2"))
        fakeRefresher.result =
            MembershipRefreshResult.Refreshed(
                listOf(
                    pendingRow("biz-inv"),
                    pendingRow("biz-0", id = "inv-sita", email = "sita@example.com"),
                    // Another person's row in a business the caller does NOT use: only the
                    // own-invitation rule can drop it.
                    pendingRow("biz-elsewhere", id = "inv-gita", email = "gita@example.com"),
                ),
            )
        // The server activation makes the membership usable (what the real refresh pulls).
        fakeRefresher.onActivate = { memberId ->
            fakeRefresher.selectionAtActivation = selectionStore.id.value
            if (memberId == "inv-biz-inv") {
                fakeMemberRepo.saveMember(pendingRow("biz-inv").copy(status = MemberStatus.ACTIVE, userId = session.userId))
            }
        }
    }

    @Test
    fun `one business and an own invitation show the invitations step with only that invitation`() =
        runTest {
            seedOwnerWithInvitation()
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            val state = vm.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.INVITES)
            assertThat(state.pendingInvitations)
                .containsExactly(PendingInvitation("inv-biz-inv", "biz-inv", "Mangalam Garden", "Ravi"))
            assertThat(vm.canGoBack()).isFalse()
        }

    @Test
    fun `an owner never sees the pending invitations of their own business`() =
        runTest {
            fakeSessionHolder.flow.value = session
            seedOwned("Sharma Palace")
            fakeRefresher.result =
                MembershipRefreshResult.Refreshed(
                    listOf(
                        pendingRow("biz-0", id = "inv-sita", email = "sita@example.com"),
                        // Addressed to my email but claimed by another account: not mine.
                        pendingRow("biz-x", id = "inv-claimed", userId = "other-uid"),
                    ),
                )
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.pendingInvitations).isEmpty()
        }

    @Test
    fun `offline sign-in skips the invitations step`() =
        runTest {
            seedOwnerWithInvitation()
            fakeRefresher.result = MembershipRefreshResult.Failed(RuntimeException("offline"))
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-0")
        }

    @Test
    fun `Not now with one business goes into it and accepts nothing`() =
        runTest {
            seedOwnerWithInvitation()
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.skipInvitations()

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-0")
            assertThat(fakeRefresher.activatedMemberIds).isEmpty()
        }

    @Test
    fun `Not now with two businesses and nothing remembered goes to the picker, which lists the invitation`() =
        runTest {
            seedOwnerWithInvitation("Zeta Hall")
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.skipInvitations()

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.PICK_BUSINESS)
            assertThat(
                vm.uiState.value.pendingInvitations
                    .map { it.businessId },
            ).containsExactly("biz-inv")
        }

    @Test
    fun `Accept and join activates first, then selects the business and opens it`() =
        runTest {
            seedOwnerWithInvitation()
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.acceptPendingInvitation(
                vm.uiState.value.pendingInvitations
                    .single(),
            )

            assertThat(fakeRefresher.activatedMemberIds).containsExactly("inv-biz-inv")
            // Nothing was selected for the invited business before the activation ran.
            assertThat(fakeRefresher.selectionAtActivation).isNotEqualTo("biz-inv")
            assertThat(selectionStore.id.value).isEqualTo("biz-inv")
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-inv")
        }

    @Test
    fun `Accept and join from the picker opens the invited business`() =
        runTest {
            seedOwnerWithInvitation("Zeta Hall")
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.skipInvitations()
            vm.acceptPendingInvitation(
                vm.uiState.value.pendingInvitations
                    .single(),
            )

            assertThat(selectionStore.id.value).isEqualTo("biz-inv")
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
        }

    @Test
    fun `a refused activation selects nothing and marks the row`() =
        runTest {
            seedOwnerWithInvitation()
            fakeRefresher.activateResult = false
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.acceptPendingInvitation(
                vm.uiState.value.pendingInvitations
                    .single(),
            )

            val state = vm.uiState.value
            assertThat(state.step).isEqualTo(OnboardingStep.INVITES)
            assertThat(state.failedInvitationId).isEqualTo("inv-biz-inv")
            assertThat(state.acceptingInvitationId).isNull()
            assertThat(state.isBusy).isFalse()
            assertThat(selectionStore.id.value).isNotEqualTo("biz-inv")
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an activation whose business never becomes usable selects nothing`() =
        runTest {
            seedOwnerWithInvitation()
            fakeRefresher.onActivate = {} // activated, but the business never reaches the usable set
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.acceptPendingInvitation(
                vm.uiState.value.pendingInvitations
                    .single(),
            )
            // The accept waits (bounded) for the business to become usable; let that time pass.
            advanceUntilIdle()

            assertThat(fakeRefresher.activatedMemberIds).containsExactly("inv-biz-inv")
            assertThat(selectionStore.id.value).isNotEqualTo("biz-inv")
            // Activated on the server, so no longer pending: the step goes on into the business
            // already open; the joined one appears after the next sync.
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-0")
        }

    @Test
    fun `another person's invitation is never activated, even when asked for it`() =
        runTest {
            seedOwnerWithInvitation()
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.acceptPendingInvitation(PendingInvitation("inv-sita", "biz-0", "Sharma Palace", "Sita"))

            assertThat(fakeRefresher.activatedMemberIds).isEmpty()
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.INVITES)
            assertThat(
                vm.uiState.value.pendingInvitations
                    .map { it.memberId },
            ).containsExactly("inv-biz-inv")
        }

    @Test
    fun `Not now after a failed accept still goes into the business`() =
        runTest {
            seedOwnerWithInvitation()
            fakeRefresher.activateResult = false
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            vm.acceptPendingInvitation(
                vm.uiState.value.pendingInvitations
                    .single(),
            )
            vm.skipInvitations()

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-0")
            assertThat(selectionStore.id.value).isNotEqualTo("biz-inv")
        }

    @Test
    fun `Check again with no invitations left continues into the app`() =
        runTest {
            seedOwnerWithInvitation()
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            // Accepted on another device meanwhile: no pending row any more.
            fakeRefresher.result = MembershipRefreshResult.Refreshed(emptyList())
            vm.recheckInvitations()

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.DONE)
            assertThat(vm.uiState.value.activeBusinessId).isEqualTo("biz-0")
        }

    @Test
    fun `Check again offline keeps the invitations shown`() =
        runTest {
            seedOwnerWithInvitation()
            val vm = viewModel()
            vm.submitEmailAuth("user@example.com", "secret123")
            fakeRefresher.result = MembershipRefreshResult.Failed(RuntimeException("offline"))
            vm.recheckInvitations()

            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.INVITES)
            assertThat(vm.uiState.value.pendingInvitations).hasSize(1)
            assertThat(vm.uiState.value.isBusy).isFalse()
        }

    private fun business(
        id: String,
        name: String,
        ownerUserId: String,
    ) = Business(
        id = id,
        name = name,
        ownerName = "Owner",
        ownerUserId = ownerUserId,
        createdAt = now,
        updatedAt = now,
    )
}

// ---- fakes ----

private class FakeSyncAuthGate : SyncAuthGate {
    val state = MutableStateFlow(SyncAuthState.SIGNED_IN)
    override val authState: Flow<SyncAuthState> = state

    override suspend fun awaitAuthState(): SyncAuthState = state.value
}

private class FakeAuthRepository : AuthRepository {
    var nextResult: AuthResult = AuthResult.Success
    val signInCalls = mutableListOf<String>()
    val signUpCalls = mutableListOf<String>()
    val googleTokens = mutableListOf<String>()

    override val isConfigured: Boolean = true

    override suspend fun signInWithEmail(
        email: String,
        password: String,
    ): AuthResult {
        signInCalls += email
        return nextResult
    }

    override suspend fun signUpWithEmail(
        email: String,
        password: String,
    ): AuthResult {
        signUpCalls += email
        return nextResult
    }

    override suspend fun signInWithGoogleIdToken(idToken: String): AuthResult {
        googleTokens += idToken
        return nextResult
    }
}

private class FakeSessionHolder : SessionHolder {
    val flow = MutableStateFlow<Session?>(null)
    override val session: Flow<Session?> = flow

    /** Account identity while the session is loading or lost (ADR-113); null = follow [session]. */
    val identity = MutableStateFlow<Session?>(null)
    override val accountIdentity: Flow<Session?> = kotlinx.coroutines.flow.combine(flow, identity) { live, last -> live ?: last }

    override suspend fun signOut() {
        flow.value = null
    }
}

private class FakeMembershipRefresher : MembershipRefresher {
    var result: MembershipRefreshResult = MembershipRefreshResult.Refreshed(emptyList())
    var activateResult: Boolean = true
    val activatedMemberIds = mutableListOf<String>()

    /** Runs on a successful activation (ADR-117 tests: writes the now-active membership). */
    var onActivate: suspend (String) -> Unit = {}

    /** The remembered business when the activation ran. */
    var selectionAtActivation: String? = null

    override suspend fun refresh(): MembershipRefreshResult = result

    override suspend fun readMemberships(): MembershipSnapshot? =
        (result as? MembershipRefreshResult.Refreshed)?.let { MembershipSnapshot(it.memberships, emptyList()) }

    override suspend fun pullBusinessIfMissing(businessId: String): Boolean = true

    override suspend fun activateInvite(memberId: String): Boolean {
        activatedMemberIds += memberId
        if (activateResult) {
            flipActive(memberId)
            onActivate(memberId)
        }
        return activateResult
    }

    /** Like the server: a successful activation makes the row ACTIVE for the caller. */
    private fun flipActive(memberId: String) {
        val read = result as? MembershipRefreshResult.Refreshed ?: return
        result =
            MembershipRefreshResult.Refreshed(
                read.memberships.map { if (it.id == memberId) it.copy(status = MemberStatus.ACTIVE, userId = "uid-1") else it },
            )
    }
}

private class FakeSyncScheduler : SyncScheduler {
    var immediateRequests = 0
    var periodicEnsures = 0

    override fun requestImmediateSync() {
        immediateRequests++
    }

    override fun ensurePeriodicSync() {
        periodicEnsures++
    }
}

private class FakeEventTypeRepository : EventTypeRepository {
    val seededBusinessIds = mutableListOf<String>()

    override fun presets(businessId: String): Flow<List<EventType>> = flowOf(emptyList())

    override suspend fun presetsOnce(businessId: String): List<EventType> = emptyList()

    override suspend fun preset(id: String): EventType? = null

    override suspend fun savePreset(preset: EventType) = Unit

    override suspend fun deletePreset(id: String) = Unit

    override suspend fun labelInUse(
        businessId: String,
        label: String,
        excludingId: String?,
    ): Boolean = false

    override suspend fun seedDefaults(businessId: String) {
        seededBusinessIds += businessId
    }
}

private class FakeBusinessRepository : BusinessRepository {
    val saved = mutableListOf<Business>()

    override fun businesses(): Flow<List<Business>> = MutableStateFlow(saved.toList())

    override suspend fun business(id: String): Business? = saved.firstOrNull { it.id == id }

    override suspend fun saveBusiness(business: Business) {
        saved += business
    }

    override fun settings(businessId: String): Flow<BusinessSettings?> = MutableStateFlow(null)

    override suspend fun saveSettings(settings: BusinessSettings) = Unit
}

private class FakeMemberRepository : MemberRepository {
    val saved = mutableListOf<BusinessMember>()

    override fun membersForBusiness(businessId: String): Flow<List<BusinessMember>> =
        MutableStateFlow(saved.filter { it.businessId == businessId })

    override suspend fun memberForUser(
        businessId: String,
        userId: String,
    ): BusinessMember? = saved.firstOrNull { it.businessId == businessId && it.userId == userId }

    override suspend fun saveMember(member: BusinessMember) {
        saved += member
    }
}

private class FakeLocaleApplier : LocaleApplier {
    val applied = mutableListOf<String>()
    override val supportedLocales: List<String> = listOf("en", "hi", "hi-Latn")

    override fun apply(languageTag: String) {
        applied += languageTag
    }

    override fun current(): String? = applied.lastOrNull()
}

private class FakeSelectionStore : ActiveBusinessSelectionStore {
    val id = MutableStateFlow<String?>(null)
    override val selectedBusinessId: Flow<String?> = id

    var writes = 0

    override suspend fun setSelectedBusinessId(businessId: String) {
        writes++
        id.value = businessId
    }
}
