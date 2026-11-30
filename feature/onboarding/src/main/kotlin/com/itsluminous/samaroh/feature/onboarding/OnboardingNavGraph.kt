package com.itsluminous.samaroh.feature.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.itsluminous.samaroh.core.data.navigation.CurrentScreenTracker
import com.itsluminous.samaroh.core.data.navigation.HelpScreenIds
import com.itsluminous.samaroh.core.designsystem.component.ExplainableIcon
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.feature.onboarding.ui.CreateBusinessScreen
import com.itsluminous.samaroh.feature.onboarding.ui.ForkScreen
import com.itsluminous.samaroh.feature.onboarding.ui.InvitationsStepScreen
import com.itsluminous.samaroh.feature.onboarding.ui.JoinScreen
import com.itsluminous.samaroh.feature.onboarding.ui.LanguageScreen
import com.itsluminous.samaroh.feature.onboarding.ui.LinkGoogleScreen
import com.itsluminous.samaroh.feature.onboarding.ui.PickBusinessScreen
import com.itsluminous.samaroh.feature.onboarding.ui.SignInScreen
import com.itsluminous.samaroh.feature.onboarding.ui.WelcomeScreen

/** Nav argument: start the flow at the sign-in step (post-sign-out re-entry, ADR-040). */
internal const val ONBOARDING_ARG_START_AT_SIGN_IN = "startAtSignIn"

/** Nav argument: run only the create-business form (the switcher's Create new business, ADR-116). */
internal const val ONBOARDING_ARG_CREATE_ONLY = "createOnly"

/**
 * The switcher's Create new business page (ADR-116): the onboarding create form under a
 * top bar titled Create new business, back closes it. Not part of the onboarding flow
 * (no Google step); [onboardingGraph]'s `onBusinessCreated` hands the new id to the shell.
 */
const val CREATE_BUSINESS_ROUTE = "business/new?$ONBOARDING_ARG_CREATE_ONLY={$ONBOARDING_ARG_CREATE_ONLY}"

/** Navigation target for [CREATE_BUSINESS_ROUTE]. */
const val CREATE_BUSINESS_NAV_TARGET = "business/new?$ONBOARDING_ARG_CREATE_ONLY=true"

/**
 * Route (pattern) of the onboarding flow's start destination (not a bottom tab). The
 * optional [ONBOARDING_ARG_START_AT_SIGN_IN] argument defaults to false, so plain
 * navigation still begins at the language step.
 */
const val ONBOARDING_ROUTE = "onboarding?$ONBOARDING_ARG_START_AT_SIGN_IN={$ONBOARDING_ARG_START_AT_SIGN_IN}"

/**
 * Route that opens onboarding directly at the sign-in step — the post-sign-out landing
 * (ADR-040): the user already picked a language, so re-running the language/welcome
 * steps would be noise.
 */
const val ONBOARDING_SIGN_IN_ROUTE = "onboarding?$ONBOARDING_ARG_START_AT_SIGN_IN=true"

/**
 * Onboarding feature graph (§4.0): language pick → welcome carousel → sign-in →
 * create-vs-join fork → create-business/join → link-Google → done.
 *
 * @param onOnboardingComplete invoked once the flow reaches its final step — the app
 *   shell navigates to the Booking tab (§4.0 step 7). Defaults keep the Wave 0 call
 *   site (`onboardingGraph()`) source-compatible until the integrator wires it.
 * @param onConnectGoogle seam for the W1-F Google account linking flow (Drive/Calendar
 *   scopes); onboarding itself never blocks on it ("Do it later" is prominent).
 */
fun NavGraphBuilder.onboardingGraph(
    onOnboardingComplete: () -> Unit = {},
    onConnectGoogle: () -> Unit = {},
    onBusinessCreated: (businessId: String) -> Unit = {},
    onCreateBusinessBack: () -> Unit = {},
) {
    composable(
        route = CREATE_BUSINESS_ROUTE,
        arguments =
            listOf(
                navArgument(ONBOARDING_ARG_CREATE_ONLY) {
                    type = NavType.BoolType
                    defaultValue = true
                },
            ),
    ) {
        CreateBusinessRoute(onBusinessCreated = onBusinessCreated, onBack = onCreateBusinessBack)
    }
    composable(
        route = ONBOARDING_ROUTE,
        arguments =
            listOf(
                navArgument(ONBOARDING_ARG_START_AT_SIGN_IN) {
                    type = NavType.BoolType
                    defaultValue = false
                },
            ),
    ) {
        OnboardingRoute(
            onOnboardingComplete = onOnboardingComplete,
            onConnectGoogle = onConnectGoogle,
        )
    }
}

@Composable
internal fun OnboardingRoute(
    onOnboardingComplete: () -> Unit,
    onConnectGoogle: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    BackHandler(enabled = viewModel.canGoBack()) {
        viewModel.goBack()
    }

    LaunchedEffect(state.step) {
        if (state.step == OnboardingStep.DONE) onOnboardingComplete()
    }
    // Help/assistant context (ADR-108): every onboarding step maps to the guide's sign-in screen.
    LaunchedEffect(Unit) { CurrentScreenTracker.setScreen(HelpScreenIds.SIGN_IN) }

    when (state.step) {
        OnboardingStep.LANGUAGE ->
            LanguageScreen(
                state = state,
                onLanguageSelected = viewModel::selectLanguage,
                onContinue = viewModel::continueFromLanguage,
            )
        OnboardingStep.WELCOME ->
            WelcomeScreen(onFinished = viewModel::finishWelcome)
        OnboardingStep.PICK_BUSINESS -> {
            val businesses by viewModel.usableBusinesses.collectAsStateWithLifecycle()
            PickBusinessScreen(
                businesses = businesses,
                onPick = viewModel::pickBusiness,
                onCreate = viewModel::createFromPicker,
                enabled = !state.isBusy,
                invitations = state.pendingInvitations,
                onAcceptInvitation = viewModel::acceptPendingInvitation,
                acceptingInvitationId = state.acceptingInvitationId,
                failedInvitationId = state.failedInvitationId,
            )
        }
        OnboardingStep.INVITES ->
            InvitationsStepScreen(
                invitations = state.pendingInvitations,
                onAccept = viewModel::acceptPendingInvitation,
                onNotNow = viewModel::skipInvitations,
                onCheckAgain = viewModel::recheckInvitations,
                acceptingInvitationId = state.acceptingInvitationId,
                failedInvitationId = state.failedInvitationId,
                enabled = !state.isBusy,
            )
        OnboardingStep.SIGN_IN ->
            SignInScreen(
                state = state,
                onModeChange = viewModel::setAuthMode,
                onSubmit = viewModel::submitEmailAuth,
                onGoogleSignIn = viewModel::signInWithGoogle,
                onContinueOffline = viewModel::continueWithoutAccount,
            )
        OnboardingStep.FORK ->
            ForkScreen(
                state = state,
                onCreate = viewModel::chooseCreate,
                onJoin = viewModel::chooseJoin,
            )
        OnboardingStep.JOIN ->
            JoinScreen(
                state = state,
                onAccept = viewModel::acceptInvite,
                onRefresh = viewModel::refreshInvites,
            )
        OnboardingStep.CREATE_BUSINESS ->
            CreateBusinessScreen(
                state = state,
                onFormChange = viewModel::updateForm,
                onLogoCropped = viewModel::onLogoCropped,
                onSubmit = viewModel::submitCreateBusiness,
            )
        OnboardingStep.LINK_GOOGLE ->
            LinkGoogleScreen(
                onConnect = {
                    onConnectGoogle()
                    viewModel.finishOnboarding()
                },
                onLater = viewModel::finishOnboarding,
            )
        OnboardingStep.DONE -> Unit
    }
}

/** Host of [CREATE_BUSINESS_ROUTE]: the create form in create-only mode (ADR-116). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreateBusinessRoute(
    onBusinessCreated: (String) -> Unit,
    onBack: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val created by rememberUpdatedState(onBusinessCreated)
    // A create in flight (and a created business waiting for the switch) is never abandoned
    // half-way by back: the page closes once the shell lands in the new business.
    BackHandler(enabled = state.isBusy) {}
    LaunchedEffect(state.step, state.activeBusinessId) {
        val id = state.activeBusinessId
        if (state.step == OnboardingStep.DONE && id != null) created(id)
    }
    // Help/assistant context (ADR-108): the guide's create_business task lives on app_shell.
    LaunchedEffect(Unit) { CurrentScreenTracker.setScreen(HelpScreenIds.APP_SHELL) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.business_switcher_create),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    ExplainableIcon(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        explanationRes = R.string.common_action_close,
                        onClick = { if (!state.isBusy) onBack() },
                    )
                },
            )
        },
    ) { padding ->
        CreateBusinessScreen(
            state = state,
            onFormChange = viewModel::updateForm,
            onLogoCropped = viewModel::onLogoCropped,
            onSubmit = viewModel::submitCreateBusiness,
            modifier = Modifier.padding(padding),
            showTitle = false,
        )
    }
}
