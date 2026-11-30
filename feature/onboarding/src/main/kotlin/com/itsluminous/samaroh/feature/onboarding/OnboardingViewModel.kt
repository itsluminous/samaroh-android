package com.itsluminous.samaroh.feature.onboarding

import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.itsluminous.samaroh.core.auth.AuthConfig
import com.itsluminous.samaroh.core.auth.AuthFailureKind
import com.itsluminous.samaroh.core.auth.AuthRepository
import com.itsluminous.samaroh.core.auth.AuthResult
import com.itsluminous.samaroh.core.auth.GoogleIdTokenFetcher
import com.itsluminous.samaroh.core.auth.GoogleSignInOutcome
import com.itsluminous.samaroh.core.auth.InvitationAccept
import com.itsluminous.samaroh.core.auth.InvitationsLoad
import com.itsluminous.samaroh.core.auth.MembershipRefreshResult
import com.itsluminous.samaroh.core.auth.MembershipRefresher
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.auth.PendingInvitations
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.data.repository.EventTypeRepository
import com.itsluminous.samaroh.core.data.repository.MemberRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.data.settings.ActiveBusinessSelectionStore
import com.itsluminous.samaroh.core.data.sync.SyncAuthGate
import com.itsluminous.samaroh.core.data.sync.SyncAuthState
import com.itsluminous.samaroh.core.data.sync.SyncScheduler
import com.itsluminous.samaroh.core.i18n.LocaleManager
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.feature.onboarding.logo.LogoProcessor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

/** The onboarding flow's step machine (§4.0, in order). */
enum class OnboardingStep {
    LANGUAGE,
    WELCOME,
    SIGN_IN,

    /**
     * After-sign-in invitations (ADR-117): the account can already use a business AND has
     * pending invitations. Accept & join, Not now (continues as without them), Check again.
     */
    INVITES,

    /** First-sign-in business picker (ADR-116): 2+ usable businesses, none remembered. */
    PICK_BUSINESS,
    FORK,
    JOIN,
    CREATE_BUSINESS,
    LINK_GOOGLE,
    DONE,
}

enum class AuthFormMode { SIGN_IN, SIGN_UP }

/** A pending/accepted invitation auto-detected after sign-in (§4.0 step 4). */
data class InviteSummary(
    val memberId: String,
    val businessId: String,
    val businessName: String?,
    val displayName: String,
)

/** Create-business form fields (§4.0 step 5). `name` and `ownerName` are required. */
data class CreateBusinessForm(
    val name: String = "",
    val businessType: String = "",
    val address: String = "",
    val ownerName: String = "",
    val logoPath: String? = null,
)

data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.LANGUAGE,
    val selectedLanguage: String? = null,
    val supportedLocales: List<String> = emptyList(),
    val authMode: AuthFormMode = AuthFormMode.SIGN_IN,
    val isBusy: Boolean = false,
    /** False when this build carries no Supabase URL/key — auth is unavailable. */
    val supabaseConfigured: Boolean = true,
    /** False when `GOOGLE_WEB_CLIENT_ID` is empty — the Google button shows the localized "not configured" state. */
    val googleSignInConfigured: Boolean = true,
    val authError: AuthFailureKind? = null,
    val invites: List<InviteSummary> = emptyList(),
    /** True when the last invite-accept attempt failed (offline or server refused). */
    val acceptFailed: Boolean = false,
    val form: CreateBusinessForm = CreateBusinessForm(),
    val nameMissing: Boolean = false,
    val ownerNameMissing: Boolean = false,
    val createFailed: Boolean = false,
    /** The business the user created or joined; set before LINK_GOOGLE. */
    val activeBusinessId: String? = null,
    /**
     * Where back from CREATE_BUSINESS returns (ADR-116): the fork, or the first-sign-in
     * picker when Create new business was tapped there.
     */
    val createReturnStep: OnboardingStep = OnboardingStep.FORK,
    /**
     * ADR-089: the flow was entered from the signed-out banner / identity row after the
     * device LOST its session — the sign-in screen explains the visit and reassures that
     * queued changes sync automatically after signing back in.
     */
    val signedOutNotice: Boolean = false,
    /**
     * ADR-117: the account's own pending invitations for an account that can already use a
     * business — the INVITES step and the picker's Invitations section. From a server read
     * only (empty offline); never another person's invitation.
     */
    val pendingInvitations: List<PendingInvitation> = emptyList(),
    /** The invitation being accepted (its button reads Loading…; every other row waits). */
    val acceptingInvitationId: String? = null,
    /** The invitation whose last accept failed (onboarding.join.accept_failed on that row). */
    val failedInvitationId: String? = null,
)

@HiltViewModel
class OnboardingViewModel
    @Inject
    constructor(
        private val authRepository: AuthRepository,
        private val sessionHolder: SessionHolder,
        private val membershipRefresher: MembershipRefresher,
        private val businessRepository: BusinessRepository,
        private val memberRepository: MemberRepository,
        private val eventTypeRepository: EventTypeRepository,
        private val syncScheduler: SyncScheduler,
        private val localeApplier: LocaleApplier,
        private val logoProcessor: LogoProcessor,
        private val googleIdTokenFetcher: GoogleIdTokenFetcher,
        authConfig: AuthConfig,
        private val clock: Clock,
        savedStateHandle: SavedStateHandle,
        syncAuthGate: SyncAuthGate,
        private val businessSelector: ActiveBusinessSelector,
        private val selectionStore: ActiveBusinessSelectionStore,
        private val pendingInvitations: PendingInvitations,
    ) : ViewModel() {
        /** Entered directly at sign-in (post-sign-out landing, ADR-040; re-sign-in, ADR-089). */
        private val startedAtSignIn = savedStateHandle.get<Boolean>(ONBOARDING_ARG_START_AT_SIGN_IN) == true

        /**
         * Create-only mode (ADR-116): the switcher's Create new business page. The flow is
         * just the create form; on success it ends (DONE) without the Google step and the
         * shell switches to the new business.
         */
        val createOnly: Boolean = savedStateHandle.get<Boolean>(ONBOARDING_ARG_CREATE_ONLY) == true

        private val _uiState =
            MutableStateFlow(
                OnboardingUiState(
                    // Post-sign-out re-entry (ADR-040): the device already has a chosen
                    // language, so the flow starts directly at the sign-in step.
                    step =
                        when {
                            createOnly -> OnboardingStep.CREATE_BUSINESS
                            startedAtSignIn -> OnboardingStep.SIGN_IN
                            else -> OnboardingStep.LANGUAGE
                        },
                    supportedLocales = localeApplier.supportedLocales,
                    // Normalised to a supported tag (exact language + script, ADR-110): a
                    // stored "hi-Latn" must tick Hinglish, not Hindi.
                    selectedLanguage = LocaleManager.supportedTagOf(localeApplier.current()),
                    supabaseConfigured = authConfig.isSupabaseConfigured,
                    googleSignInConfigured = authConfig.isGoogleSignInConfigured,
                ),
            )
        val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

        /** The businesses this account may open (ADR-113 usable set, default order) — the picker list. */
        val usableBusinesses: StateFlow<List<BusinessChoice>> =
            businessSelector.usableBusinesses.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

        init {
            // ADR-089: a lost session (not the user's own sign-out) gets the explanatory
            // notice on the sign-in screen. Read once — the state only changes by signing in.
            if (startedAtSignIn) {
                viewModelScope.launch {
                    if (syncAuthGate.authState.first() == SyncAuthState.SIGNED_OUT) {
                        _uiState.value = _uiState.value.copy(signedOutNotice = true)
                    }
                }
            }
        }

        // ---- Language (step 1: FIRST screen, before anything else) ----

        fun selectLanguage(languageTag: String) {
            localeApplier.apply(languageTag)
            _uiState.value = _uiState.value.copy(selectedLanguage = languageTag)
        }

        fun continueFromLanguage() {
            _uiState.value = _uiState.value.copy(step = OnboardingStep.WELCOME)
        }

        // ---- Welcome carousel (step 2: 3 slides, skippable) ----

        fun finishWelcome() {
            _uiState.value = _uiState.value.copy(step = OnboardingStep.SIGN_IN)
        }

        // ---- Sign in (step 3: Google primary, email+password) ----

        fun setAuthMode(mode: AuthFormMode) {
            _uiState.value = _uiState.value.copy(authMode = mode, authError = null)
        }

        fun submitEmailAuth(
            email: String,
            password: String,
        ) {
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(isBusy = true, authError = null)
                val result =
                    when (_uiState.value.authMode) {
                        AuthFormMode.SIGN_IN -> authRepository.signInWithEmail(email.trim(), password)
                        AuthFormMode.SIGN_UP -> authRepository.signUpWithEmail(email.trim(), password)
                    }
                when (result) {
                    is AuthResult.Success -> onSignedIn()
                    is AuthResult.Failure ->
                        _uiState.value = _uiState.value.copy(isBusy = false, authError = result.kind)
                }
            }
        }

        /** Starts Credential Manager Google sign-in. [activityContext] must be an Activity context. */
        fun signInWithGoogle(activityContext: android.content.Context) {
            viewModelScope.launch {
                onGoogleSignInOutcome(googleIdTokenFetcher(activityContext))
            }
        }

        fun onGoogleSignInOutcome(outcome: GoogleSignInOutcome) {
            when (outcome) {
                is GoogleSignInOutcome.IdToken ->
                    viewModelScope.launch {
                        _uiState.value = _uiState.value.copy(isBusy = true, authError = null)
                        when (val result = authRepository.signInWithGoogleIdToken(outcome.token)) {
                            is AuthResult.Success -> onSignedIn()
                            is AuthResult.Failure ->
                                _uiState.value = _uiState.value.copy(isBusy = false, authError = result.kind)
                        }
                    }
                is GoogleSignInOutcome.Cancelled -> Unit
                is GoogleSignInOutcome.NotConfigured -> Unit // Button already shows the localized disabled state.
                is GoogleSignInOutcome.Failed ->
                    _uiState.value = _uiState.value.copy(authError = AuthFailureKind.NETWORK)
            }
        }

        /**
         * Offline-first escape hatch (§5: the app never blocks on network): proceeds to
         * the create/join fork without a session — device-local owner mode (ADR-017
         * signed-out default). Data syncs after a later sign-in.
         */
        fun continueWithoutAccount() {
            viewModelScope.launch {
                // ADR-089: re-entering sign-in from a signed-out device that already has a
                // business must NOT fork the data into a second business — go straight back.
                val hasBusiness = businessRepository.businesses().first().any { it.deletedAt == null }
                val next = if (hasBusiness) OnboardingStep.DONE else OnboardingStep.FORK
                _uiState.value = _uiState.value.copy(isBusy = false, authError = null, step = next)
            }
        }

        // ---- Fork (step 4: create vs join, pending-invite auto-detect) ----

        private suspend fun onSignedIn() {
            val session = sessionHolder.session.first()
            val memberships = refreshMemberships()
            // The session just became active: request an expedited engine run NOW so this
            // account's bookings/payments/etc. land before the user reaches the calendar
            // (§8 — sync on sign-in; the ON_START trigger fired pre-auth and pulled
            // nothing). The refresher above already wrote the businesses into Room, and
            // the engine re-enumerates mid-run arrivals, so one pass fetches everything.
            syncScheduler.ensurePeriodicSync()
            syncScheduler.requestImmediateSync()
            // Returning-user fast path: the account already belongs to a business — an
            // ACTIVE membership, or a business it owns that the refresh just pulled into
            // Room. Showing create/join again would fork the user's data into a second
            // business, so skip straight to done (the shell lands on the calendar and the
            // sync engine backfills the rest).
            val existingBusinessId = session?.let { existingBusinessId(it, memberships) }
            signInBusinessId = existingBusinessId
            val usable = if (session != null) businessSelector.usableBusinesses.first() else emptyList()
            if (existingBusinessId != null || usable.isNotEmpty()) {
                // ADR-117: the account's own pending invitations first, from the rows the
                // refresh above just read (none offline: the refresh failed).
                val invitations = pendingInvitations.ownPending(memberships)
                if (invitations.isNotEmpty()) {
                    _uiState.value =
                        _uiState.value.copy(
                            isBusy = false,
                            step = OnboardingStep.INVITES,
                            pendingInvitations = invitations,
                            acceptingInvitationId = null,
                            failedInvitationId = null,
                        )
                    return
                }
                continueIntoApp()
                return
            }
            val invites = invitesFrom(session, memberships)
            _uiState.value = _uiState.value.copy(isBusy = false, step = OnboardingStep.FORK, invites = invites)
        }

        /** The business found at sign-in (an active membership or an owned business), for [continueIntoApp]. */
        private var signInBusinessId: String? = null

        /**
         * Into the app for an account that can use a business (ADR-116): with two or more
         * usable businesses and no usable remembered choice on this device, ask which one to
         * open; exactly one is loaded (and remembered).
         */
        private suspend fun continueIntoApp() {
            val usable = businessSelector.usableBusinesses.first()
            val storedId = selectionStore.selectedBusinessId.first()
            val storedUsable = usable.any { it.business.id == storedId }
            if (usable.size >= 2 && !storedUsable) {
                _uiState.value = _uiState.value.copy(isBusy = false, step = OnboardingStep.PICK_BUSINESS)
                return
            }
            // Exactly one: remember it, unless a usable choice is remembered already.
            val single =
                usable
                    .takeUnless { storedUsable }
                    ?.singleOrNull()
                    ?.business
                    ?.id
                    ?.takeIf { businessSelector.select(it) }
            val opened = if (storedUsable) storedId else single ?: signInBusinessId
            _uiState.value =
                _uiState.value.copy(isBusy = false, activeBusinessId = opened, step = OnboardingStep.DONE)
        }

        // ---- Invitations for an account that already has a business (ADR-117) ----

        /** Not now on the invitations step: continue as without invitations (they stay in the switcher). */
        fun skipInvitations() {
            if (_uiState.value.isBusy) return
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(isBusy = true, failedInvitationId = null)
                continueIntoApp()
            }
        }

        /** Check again on the invitations step: re-reads them (offline keeps the list shown). */
        fun recheckInvitations() {
            if (_uiState.value.isBusy) return
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(isBusy = true, failedInvitationId = null)
                val load = pendingInvitations.load() as? InvitationsLoad.Loaded
                showInvitationsOrContinue(load?.invitations ?: _uiState.value.pendingInvitations)
            }
        }

        /**
         * After a re-read: the invitations step with [invitations], or — none left (accepted
         * elsewhere, withdrawn) — on into the app as Not now would. Other steps just update.
         */
        private suspend fun showInvitationsOrContinue(
            invitations: List<PendingInvitation>,
            failedInvitationId: String? = null,
        ) {
            _uiState.value =
                _uiState.value.copy(
                    isBusy = false,
                    acceptingInvitationId = null,
                    failedInvitationId = failedInvitationId?.takeIf { id -> invitations.any { it.memberId == id } },
                    pendingInvitations = invitations,
                )
            if (_uiState.value.step == OnboardingStep.INVITES && invitations.isEmpty()) {
                _uiState.value = _uiState.value.copy(isBusy = true)
                continueIntoApp()
            }
        }

        /**
         * Accept & join on the invitations step or the picker: activates the invitation
         * server-side (only one of the account's own, re-checked by [PendingInvitations.accept]),
         * then selects that business — never before it is activated and usable — and opens it.
         * A failure marks the row and re-reads the list.
         */
        fun acceptPendingInvitation(invitation: PendingInvitation) {
            val state = _uiState.value
            if (state.isBusy || state.acceptingInvitationId != null) return
            _uiState.value = state.copy(isBusy = true, acceptingInvitationId = invitation.memberId, failedInvitationId = null)
            viewModelScope.launch {
                val accepted = pendingInvitations.accept(invitation.memberId) as? InvitationAccept.Accepted
                if (accepted != null && businessSelector.select(accepted.businessId)) {
                    // PendingInvitations.accept already asked for the sync of its data.
                    _uiState.value =
                        _uiState.value.copy(
                            isBusy = false,
                            activeBusinessId = accepted.businessId,
                            step = OnboardingStep.DONE,
                        )
                    return@launch
                }
                // It may have been withdrawn or accepted elsewhere: re-read (offline keeps the list).
                val reload = pendingInvitations.load() as? InvitationsLoad.Loaded
                showInvitationsOrContinue(reload?.invitations ?: _uiState.value.pendingInvitations, invitation.memberId)
            }
        }

        /** Pulls memberships + their businesses from the server into Room (no-op offline). */
        private suspend fun refreshMemberships(): List<BusinessMember> =
            when (val result = membershipRefresher.refresh()) {
                is MembershipRefreshResult.Refreshed -> result.memberships
                else -> emptyList()
            }

        /**
         * The business this account is already associated with, or null for a genuinely
         * new user: an ACTIVE, live membership (owner rows included — matched by user id
         * or invited email), else a live business owned by this user that the refresh
         * upserted into Room.
         */
        private suspend fun existingBusinessId(
            session: Session,
            memberships: List<BusinessMember>,
        ): String? {
            val activeMembership =
                memberships.firstOrNull { member ->
                    member.deletedAt == null &&
                        member.status == MemberStatus.ACTIVE &&
                        (
                            member.userId == session.userId ||
                                member.invitedEmail.equals(session.email, ignoreCase = true)
                        )
                }
            if (activeMembership != null) return activeMembership.businessId
            return businessRepository
                .businesses()
                .first()
                .firstOrNull { it.deletedAt == null && it.ownerUserId == session.userId }
                ?.id
        }

        /**
         * Invite acceptance is server-side (§3: a trigger auto-activates the membership on
         * sign-in); this is the client refresh path making the result visible immediately.
         */
        private suspend fun detectInvites(): List<InviteSummary> {
            val session = sessionHolder.session.first() ?: return emptyList()
            return invitesFrom(session, refreshMemberships())
        }

        private suspend fun invitesFrom(
            session: Session?,
            memberships: List<BusinessMember>,
        ): List<InviteSummary> {
            session ?: return emptyList()
            return memberships
                .filter { member ->
                    !member.isOwner &&
                        member.deletedAt == null &&
                        member.status != MemberStatus.REVOKED &&
                        member.invitedEmail.equals(session.email, ignoreCase = true)
                }.map { member ->
                    InviteSummary(
                        memberId = member.id,
                        businessId = member.businessId,
                        businessName = businessRepository.business(member.businessId)?.name,
                        displayName = member.displayName,
                    )
                }
        }

        // ---- Business picker (ADR-116: first sign-in with 2+ usable businesses) ----

        /** Opens [businessId]; a business that is no longer usable is refused and the list stays. */
        fun pickBusiness(businessId: String) {
            if (_uiState.value.isBusy) return
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(isBusy = true)
                val selected = businessSelector.select(businessId)
                _uiState.value =
                    if (selected) {
                        _uiState.value.copy(
                            isBusy = false,
                            activeBusinessId = businessId,
                            step = OnboardingStep.DONE,
                        )
                    } else {
                        _uiState.value.copy(isBusy = false)
                    }
            }
        }

        /** Create new business from the picker: the create form, whose back returns here. */
        fun createFromPicker() {
            _uiState.value =
                _uiState.value.copy(step = OnboardingStep.CREATE_BUSINESS, createReturnStep = OnboardingStep.PICK_BUSINESS)
        }

        fun chooseCreate() {
            _uiState.value = _uiState.value.copy(step = OnboardingStep.CREATE_BUSINESS, createReturnStep = OnboardingStep.FORK)
        }

        fun chooseJoin() {
            _uiState.value = _uiState.value.copy(step = OnboardingStep.JOIN)
        }

        /** "Check again" on the join screen — re-pulls memberships from the server. */
        fun refreshInvites() {
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(isBusy = true, acceptFailed = false)
                val invites = detectInvites()
                _uiState.value = _uiState.value.copy(isBusy = false, invites = invites)
            }
        }

        /**
         * Accepts an invitation: activates the membership SERVER-side first (the
         * self-activation policy scopes it to the caller's own pending row — ADR-037);
         * only a confirmed activation enters the business, because RLS would otherwise
         * keep every business table invisible and the app would look empty.
         */
        fun acceptInvite(invite: InviteSummary) {
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(isBusy = true, acceptFailed = false)
                val activated = membershipRefresher.activateInvite(invite.memberId)
                if (!activated) {
                    _uiState.value = _uiState.value.copy(isBusy = false, acceptFailed = true)
                    return@launch
                }
                // Membership is active: the business row (and its data) just became
                // visible under RLS — pull it now and kick the engine so the calendar
                // is populated when the user lands on it.
                refreshMemberships()
                syncScheduler.requestImmediateSync()
                _uiState.value =
                    _uiState.value.copy(
                        isBusy = false,
                        activeBusinessId = invite.businessId,
                        step = OnboardingStep.LINK_GOOGLE,
                    )
            }
        }

        // ---- Create business (step 5) ----

        fun updateForm(form: CreateBusinessForm) {
            _uiState.value = _uiState.value.copy(form = form, nameMissing = false, ownerNameMissing = false, createFailed = false)
        }

        /** Stores the square bitmap confirmed in the interactive cropper (WebP ≤320px). */
        fun onLogoCropped(bitmap: Bitmap) {
            viewModelScope.launch {
                val path = logoProcessor.process(bitmap)
                _uiState.value = _uiState.value.copy(form = _uiState.value.form.copy(logoPath = path))
            }
        }

        fun submitCreateBusiness() {
            // One tap, one business: ignore a submit while one is saving or after it succeeded.
            if (_uiState.value.isBusy || _uiState.value.step == OnboardingStep.DONE) return
            val form = _uiState.value.form
            val nameMissing = form.name.isBlank()
            val ownerNameMissing = form.ownerName.isBlank()
            if (nameMissing || ownerNameMissing) {
                _uiState.value = _uiState.value.copy(nameMissing = nameMissing, ownerNameMissing = ownerNameMissing)
                return
            }
            _uiState.value = _uiState.value.copy(isBusy = true, createFailed = false)
            viewModelScope.launch {
                // Offline-first (§5): a missing session (signed out, or email-confirmation
                // still pending after sign-up) must NOT block business creation — fall back
                // to a device-local owner identity; the app runs in owner-mode on the first
                // local business until a real session lands (ADR-017 default).
                // Create-only (the switcher, ADR-116) runs inside an onboarded app: while the
                // session is still loading or was lost (ADR-089) the business is owned by the
                // account this device belongs to, so it is usable and syncs after sign-in
                // instead of staying a `local-…` orphan.
                val session = sessionHolder.session.first() ?: if (createOnly) sessionHolder.accountIdentity.first() else null
                try {
                    val now = clock.instant()
                    val businessId = UUID.randomUUID().toString()
                    val ownerUserId = session?.userId ?: "local-${UUID.randomUUID()}"
                    val trimmedType = form.businessType.trim()
                    // A blank type keeps the model's canonical default (mirrors the Postgres column default).
                    val business =
                        Business(
                            id = businessId,
                            name = form.name.trim(),
                            address = form.address.trim().ifBlank { null },
                            ownerName = form.ownerName.trim(),
                            logoPath = form.logoPath,
                            ownerUserId = ownerUserId,
                            createdAt = now,
                            updatedAt = now,
                        ).let { if (trimmedType.isBlank()) it else it.copy(businessType = trimmedType) }
                    val ownerMember =
                        BusinessMember(
                            id = UUID.randomUUID().toString(),
                            businessId = businessId,
                            invitedEmail = session?.email.orEmpty(),
                            userId = ownerUserId,
                            displayName = form.ownerName.trim(),
                            isOwner = true,
                            status = MemberStatus.ACTIVE,
                            createdAt = now,
                            updatedAt = now,
                        )
                    // The three writes finish together even if the page is closed meanwhile:
                    // never a business without its owner row or presets (ADR-116).
                    withContext(NonCancellable) {
                        businessRepository.saveBusiness(business)
                        memberRepository.saveMember(ownerMember)
                        // Client-side preset seeding for NEW businesses (ADR-032): server
                        // migration 006 only seeded businesses that existed when it ran.
                        eventTypeRepository.seedDefaults(businessId)
                    }
                    if (createOnly) {
                        // The shell selects it and lands in it (one switch path, ADR-116). Stays
                        // busy: the form is spent, and the page closes on the switch.
                        _uiState.value = _uiState.value.copy(isBusy = true, activeBusinessId = businessId, step = OnboardingStep.DONE)
                        return@launch
                    }
                    // The new business opens, whatever was remembered before (ADR-116).
                    businessSelector.select(businessId)
                    _uiState.value =
                        _uiState.value.copy(isBusy = false, activeBusinessId = businessId, step = OnboardingStep.LINK_GOOGLE)
                } catch (e: Exception) {
                    _uiState.value = _uiState.value.copy(isBusy = false, createFailed = true)
                }
            }
        }

        // ---- Link Google (step 6: prominent "Do it later") + finish (step 7) ----

        /** Both "Connect" (after the W1-F link flow) and "Do it later" end here — land on Booking. */
        fun finishOnboarding() {
            _uiState.value = _uiState.value.copy(step = OnboardingStep.DONE)
        }

        // ---- Back navigation within the flow ----

        /** Whether the in-flow back handler owns the back press on the current step. */
        fun canGoBack(): Boolean =
            when (_uiState.value.step) {
                OnboardingStep.LANGUAGE, OnboardingStep.DONE -> false
                // Signed in already: nothing before the picker to return to. Leaving it over the
                // running app (ADR-089) keeps the provider's default; the shell adopts it.
                OnboardingStep.PICK_BUSINESS, OnboardingStep.INVITES -> false
                // Create-only: back leaves the page (the route pops it).
                OnboardingStep.CREATE_BUSINESS -> !createOnly
                // Entered at sign-in: back leaves the flow (pops to the caller) instead of
                // replaying the welcome carousel (ADR-040/089).
                OnboardingStep.SIGN_IN -> !startedAtSignIn
                else -> true
            }

        fun goBack(): Boolean {
            val previous =
                when (_uiState.value.step) {
                    OnboardingStep.WELCOME -> OnboardingStep.LANGUAGE
                    OnboardingStep.SIGN_IN -> if (startedAtSignIn) return false else OnboardingStep.WELCOME
                    OnboardingStep.JOIN -> OnboardingStep.FORK
                    OnboardingStep.CREATE_BUSINESS -> if (createOnly) return false else _uiState.value.createReturnStep
                    else -> return false
                }
            _uiState.value = _uiState.value.copy(step = previous)
            return true
        }
    }
