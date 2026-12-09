package com.itsluminous.samaroh.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import com.itsluminous.samaroh.applink.AppLink
import com.itsluminous.samaroh.core.data.navigation.BookingExpenseDraftHolder
import com.itsluminous.samaroh.core.data.navigation.CurrentScreenTracker
import com.itsluminous.samaroh.core.data.navigation.HelpNavigationHolder
import com.itsluminous.samaroh.core.data.share.ShareAction
import com.itsluminous.samaroh.core.data.share.ShareIntakeHolder
import com.itsluminous.samaroh.core.data.share.ShareRouting
import com.itsluminous.samaroh.core.designsystem.component.ExplainableIcon
import com.itsluminous.samaroh.core.designsystem.component.OfflineBanner
import com.itsluminous.samaroh.core.designsystem.theme.SamarohMotion
import com.itsluminous.samaroh.core.designsystem.theme.rememberReducedMotion
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.di.HelpBookingCardOpener
import com.itsluminous.samaroh.feature.booking.BOOKING_ROUTE
import com.itsluminous.samaroh.feature.booking.bookingGraph
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLinkHolder
import com.itsluminous.samaroh.feature.expenses.EXPENSES_ROUTE
import com.itsluminous.samaroh.feature.expenses.expensesGraph
import com.itsluminous.samaroh.feature.expenses.sharetarget.ShareTargetHolder
import com.itsluminous.samaroh.feature.expenses.sharetarget.SharedInvoiceFile
import com.itsluminous.samaroh.feature.files.FILES_ROUTE
import com.itsluminous.samaroh.feature.files.filesGraph
import com.itsluminous.samaroh.feature.inventory.INVENTORY_ROUTE
import com.itsluminous.samaroh.feature.inventory.inventoryGraph
import com.itsluminous.samaroh.feature.menu.MENU_ROUTE
import com.itsluminous.samaroh.feature.menu.SYNC_STATUS_ROUTE
import com.itsluminous.samaroh.feature.menu.menuGraph
import com.itsluminous.samaroh.feature.menu.syncStatusGraph
import com.itsluminous.samaroh.feature.notes.notesGraph
import com.itsluminous.samaroh.feature.onboarding.CREATE_BUSINESS_NAV_TARGET
import com.itsluminous.samaroh.feature.onboarding.CREATE_BUSINESS_ROUTE
import com.itsluminous.samaroh.feature.onboarding.ONBOARDING_ROUTE
import com.itsluminous.samaroh.feature.onboarding.ONBOARDING_SIGN_IN_ROUTE
import com.itsluminous.samaroh.feature.onboarding.onboardingGraph
import com.itsluminous.samaroh.feature.reports.reportsGraph
import com.itsluminous.samaroh.feature.reports.reportsRoute
import com.itsluminous.samaroh.share.ShareBlocked
import com.itsluminous.samaroh.share.ShareChooserDialog
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.launch

/**
 * App shell (Wave-1 integration): first launch routes to onboarding (§4.0) until the
 * completion flag is set; afterwards the module-tab scaffold hosts the feature graphs with
 * the §4.5 app bar (cloud sync indicator + Menu kebab, ADR-087) and offline banner.
 *
 * The root NavGraph is built ONCE (ADR-099, [rememberStableNavGraph]); every one-shot the
 * feature graphs must observe reaches them as a `State` or a holder, never as a value the
 * graph builder captured.
 *
 * A reminder deep link (ADR-098) is NOT a parameter: it lives in the singleton
 * [BookingDeepLinkHolder] (set by `MainActivity`, consumed by the calendar ViewModel once
 * applied); the shell only watches it to switch to the Booking tab — or to drop it when
 * the member has no Booking tab (no `booking.view`), so nothing booking-related shows.
 * @param pendingAppLink destination parsed from a `https://samaroh-web.vercel.app` VIEW
 *   intent (ADR-033) — routes to the matching tab; ledger/masterlist/settings sub-targets
 *   are handed to the feature graphs, which consume them via [onAppLinkConsumed].
 * @param onAppLinkConsumed clears the pending App Link once routed.
 * @param pendingShare files arrived via the Save to Samaroh share target (ADR-086): the
 *   shell shows the chooser and routes the pick; cleared via [onShareConsumed].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SamarohApp(
    pendingAppLink: AppLink? = null,
    onAppLinkConsumed: () -> Unit = {},
    pendingShare: Boolean = false,
    onShareConsumed: () -> Unit = {},
    viewModel: MainViewModel = hiltViewModel(),
) {
    val navController = rememberNavController()
    val isOnline by rememberIsOnline()
    val onboardingComplete by viewModel.onboardingComplete.collectAsStateWithLifecycle()
    val navTabsState by viewModel.navTabs.collectAsStateWithLifecycle()
    val syncIndicator by viewModel.syncIndicator.collectAsStateWithLifecycle()
    val signedOut by viewModel.signedOut.collectAsStateWithLifecycle()
    val activityContext = LocalContext.current

    // Wait for the DataStore read before choosing the start destination (no flicker).
    val onboarded = onboardingComplete ?: return
    // Tab-level §3 gate: wait for the first permission recompute (and the tab choice) too —
    // rendering all tabs and then dropping one would flash a tab the member cannot view.
    val navTabs = navTabsState ?: return
    // Permitted modules: every guard, deep link and explicit destination routes by these
    // (hidden is not blocked, ADR-119). The bar and every landing use navTabs.shown/landing.
    val visibleTabs = navTabs.permitted
    val shareContext by viewModel.shareContext.collectAsStateWithLifecycle()
    val shareIntakeHolder = remember(activityContext) { ShellEntryPoints.of(activityContext).shareIntakeHolder() }
    val invoiceShareHolder = remember(activityContext) { ShellEntryPoints.of(activityContext).invoiceShareHolder() }
    // The share-chooser one-shots are kept as State OBJECTS too: the root graph is built
    // once (ADR-099), so the feature graphs receive these States and read them live.
    val pendingShareInvoiceState = remember { mutableStateOf(false) }
    var pendingShareInvoice by pendingShareInvoiceState
    val pendingItemPhotoState = remember { mutableStateOf<android.net.Uri?>(null) }
    var pendingItemPhoto by pendingItemPhotoState
    val pendingSaveToFilesState = remember { mutableStateOf(false) }
    var pendingSaveToFiles by pendingSaveToFilesState
    // Saveable so activity recreation (locale/theme change) keeps the SAME nav graph —
    // a changed startDestination breaks NavController state restoration. The completion
    // navigation (not a graph swap) moves the user on; a process restart re-reads the flag.
    // The member's landing tab (ADR-119: the tab chosen in Settings → Tabs, else the first
    // shown one); no module at all → Menu.
    val startDestination = rememberSaveable { if (onboarded) NavPermissions.landingRoute(navTabs) else ONBOARDING_ROUTE }
    // The graph's start destination once a reset moved the shell onto another landing tab
    // (business switch, onboarding completion, root Menu): the bar's tab switch pops up to the
    // start destination, so it must be the tab at the bottom of the back stack or every later
    // switch would push (the ADR-116 limit). Saveable, so a recreation re-applies it.
    val graphStartState = rememberSaveable { mutableStateOf(startDestination) }

    /**
     * Makes [route] the graph's start destination once it is the back stack's only (root)
     * destination; a no-op otherwise (e.g. onboarding completed over a kept stack, ADR-089),
     * so the start never points at an entry in the middle of the stack.
     */
    fun setGraphStart(route: String) {
        if (navController.previousBackStackEntry != null) return
        navController.graph.setStartDestination(route)
        graphStartState.value = route
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    // Full-screen flows without the shell chrome: onboarding, and the switcher's Create new
    // business page (ADR-116), which brings its own top bar.
    val inOnboarding =
        currentDestination?.hierarchy?.any { it.route == ONBOARDING_ROUTE || it.route == CREATE_BUSINESS_ROUTE }
            ?: (startDestination == ONBOARDING_ROUTE)

    // Tab-level §3 gate, reactive leg: when a sync recompute revokes the module the user
    // is currently ON (or the saved start tab is no longer viewable), move to the first
    // visible tab. Hierarchy matching (ADR-042) covers nested subscreens too.
    val hierarchyRoutes =
        currentDestination
            ?.hierarchy
            ?.mapNotNull { it.route }
            ?.toList()
            .orEmpty()
    val currentTab = NavTabSelection.selectedTab(hierarchyRoutes)
    val currentTabState = rememberUpdatedState(currentTab)
    val barTabsState = rememberUpdatedState(navTabs.shown)
    // Re-read on every back-stack change (backStackEntry above is the State that
    // recomposes us): whether the Menu home should offer a back arrow (ADR-087).
    val menuHasParent = backStackEntry != null && navController.previousBackStackEntry != null
    // ADR-099: everything the ONCE-built root graph must observe later goes through a
    // State — parameters and derived shell values alike; the graph builder below captures
    // only these stable references, never the values.
    val pendingAppLinkState = rememberUpdatedState(pendingAppLink)
    val onAppLinkConsumedState = rememberUpdatedState(onAppLinkConsumed)
    val onboardedState = rememberUpdatedState(onboarded)
    val navTabsNow = rememberUpdatedState(navTabs)
    // The tab the Menu was pushed over and whether it was shown then (ADR-119 rule 6): set when
    // the Menu is opened, forgotten once it leaves the back stack (see menuOnBackStack below).
    val menuParentTabState = rememberSaveable { mutableStateOf<String?>(null) }
    val menuParentShownState = rememberSaveable { mutableStateOf(false) }
    // ADR-112: a root Menu (member started with no module) gets a back arrow once a module
    // appears live — with a single module there is no bar to leave the Menu by. ADR-119: over
    // a tab that was just hidden, the arrow (and system back) opens the landing tab.
    val menuBackState =
        rememberUpdatedState(
            NavPermissions.menuBack(menuHasParent, navTabs, menuParentTabState.value, menuParentShownState.value),
        )
    val menuHasBackState = remember { derivedStateOf { menuBackState.value != null } }
    // A State, not the value: the once-built graph's Menu callbacks read it later (ADR-099).
    val menuHasParentState = rememberUpdatedState(menuHasParent)
    val menuBackOpensTabState = remember { derivedStateOf { menuHasParentState.value && menuBackState.value is MenuBack.OpenTab } }
    LaunchedEffect(visibleTabs, currentTab) {
        if (currentTab != null && currentTab !in visibleTabs) {
            navController.navigate(NavPermissions.landingRoute(navTabs)) {
                popUpTo(navController.graph.findStartDestination().id) { saveState = false }
                launchSingleTop = true
            }
        }
    }

    /**
     * The bottom-bar tab switch (Material pattern: save the leaving tab's stack, restore
     * the target's) — used by the bar items, every deep link / holder and Help "Show me".
     *
     * The Menu is PUSHED over the current tab (ADR-087), so from inside it the tab switch
     * must pop the Menu graph first WITHOUT saving it: `popUpTo(start) { saveState }` would
     * file the popped Menu entries as the start tab's saved state and the `restoreState`
     * leg would re-push them at once — the tap visibly did nothing (the bar tap from the
     * Menu was broken this way until ADR-108 fixed it here).
     */
    fun navigateToTab(route: String) {
        if (navController.currentDestination?.hierarchy?.any { it.route == MENU_TAB_ROUTE } == true) {
            navController.popBackStack(MENU_TAB_ROUTE, inclusive = true)
        }
        // The Create new business page is pushed over a tab like the Menu (ADR-116): pop it
        // unsaved too, or the tab's saved state would re-push it at once.
        if (navController.currentDestination?.route == CREATE_BUSINESS_ROUTE) {
            navController.popBackStack(CREATE_BUSINESS_ROUTE, inclusive = true)
        }
        // ADR-119: when the tab at the root of the back stack (the start destination) was
        // hidden and the target is shown, the switch also pops that root and the target becomes
        // the start, so back never returns to the hidden tab. The tabs above the root are
        // popped first, each saved under its own id (a pop up to the root would also file their
        // state under the root's id, and showing the root again would restore them instead);
        // any such stale entry for the root is cleared, and the root itself is popped unsaved.
        val start = navController.graph.findStartDestination().id
        val root = graphStartState.value
        val reRoot =
            NavPermissions.reRootsOnSwitch(
                root = root,
                target = route,
                shown = navTabsNow.value.shown,
                rootOnBackStack = runCatching { navController.getBackStackEntry(start) }.isSuccess,
            )
        if (reRoot) {
            runCatching { navController.clearBackStack(root) }
            while (true) {
                val top = navController.currentBackStackEntry?.destination?.route
                if (top == null || top == root || top !in NavPermissions.moduleRoutes) break
                if (!navController.popBackStack(top, inclusive = true, saveState = true)) break
            }
        }
        navController.navigate(route) {
            popUpTo(start) {
                saveState = !reRoot
                inclusive = reRoot
            }
            launchSingleTop = true
            restoreState = true
        }
        if (reRoot) setGraphStart(route)
    }

    // ---- Business switcher (ADR-116) ----
    val activeBusinessId by viewModel.activeBusinessId.collectAsStateWithLifecycle()
    val businessChoices by viewModel.businessChoices.collectAsStateWithLifecycle()
    val switchInFlight by viewModel.switchInFlight.collectAsStateWithLifecycle()
    var switcherOpen by rememberSaveable { mutableStateOf(false) }
    // The switcher's pending invitations (ADR-117).
    val invitationsViewModel: BusinessInvitationsViewModel = hiltViewModel()
    val switcherInvitations by invitationsViewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val shellScope = rememberCoroutineScope()
    val bookingDeepLinks = remember(activityContext) { ShellEntryPoints.of(activityContext).bookingDeepLinks() }

    /**
     * After a switch (ADR-116): every screen may hold ids of the previous business (party
     * ledger, item detail, an open form), so the WHOLE back stack goes, nothing saved, and
     * every tab's saved state is dropped; the shell lands on [route] of the new business.
     */
    fun resetTabsTo(route: String) {
        navController.navigate(route) {
            popUpTo(0) { inclusive = true }
            launchSingleTop = true
        }
        setGraphStart(route)
        // Then drop EVERY tab's saved stack, the landing tab's included: a tab can be on the
        // back stack and still hold a saved stack from an earlier tab switch (the tab gate
        // pushes the new first tab fresh while the old one stays saved), and a later
        // `restoreState` would bring the old business's screens back. For the landing tab,
        // clearBackStack restores that saved copy on top and pops it again; the fresh entry stays.
        NavPermissions.moduleRoutes.forEach { tab -> runCatching { navController.clearBackStack(tab) } }
    }

    // The business the shell's screens belong to (see the adopt effect below).
    val shownBusinessId = rememberSaveable { mutableStateOf<String?>(null) }

    // The switch outcome is STATE consumed with the lifecycle (not a channel): only a started
    // shell applies it, so a stopped activity instance can never swallow it.
    val pendingSwitch by viewModel.pendingSwitch.collectAsStateWithLifecycle()
    LaunchedEffect(pendingSwitch) {
        val event = pendingSwitch ?: return@LaunchedEffect
        switcherOpen = false
        when (event) {
            is BusinessSwitchEvent.Switched -> {
                // The newest pending reminder wins: one for this business replaces the one that
                // started the switch; one for ANOTHER business is routed after this switch.
                val pendingLink = bookingDeepLinks.pending.value
                val link = if (pendingLink == null) event.reminder else pendingLink.takeIf { it.businessId == event.businessId }
                // A reminder opens Booking even when Booking is hidden from the bar (ADR-119).
                val opensReminder = link != null && BOOKING_ROUTE in event.tabs.permitted
                // A reminder for a business whose member cannot view Booking shows nothing (§3).
                if (link != null && !opensReminder) bookingDeepLinks.consume(link)
                resetTabsTo(BusinessSwitching.landingRoute(event.tabs, opensReminder))
                // Re-park the link for the NEW calendar when the old one consumed it mid-switch;
                // never over a newer link that arrived meanwhile.
                if (link != null && opensReminder && bookingDeepLinks.pending.value == null) bookingDeepLinks.set(link)
                shownBusinessId.value = event.businessId
                if (event.announce) {
                    val message = activityContext.getString(R.string.business_switcher_switched, event.businessName)
                    shellScope.launch { snackbarHostState.showSnackbar(message) }
                }
            }
            is BusinessSwitchEvent.Refused -> {
                // A reminder falls back to the plain calendar; a business the user picked or
                // just created that cannot open says so, and its create page closes.
                // Only the link this switch carried; any other pending link is routed afresh.
                event.reminder?.let(bookingDeepLinks::consume)
                if (navController.currentDestination?.route == CREATE_BUSINESS_ROUTE) navController.popBackStack()
                if (event.reminder == null) {
                    val message = activityContext.getString(R.string.business_switcher_unavailable)
                    shellScope.launch { snackbarHostState.showSnackbar(message) }
                }
            }
        }
        viewModel.switchApplied(event)
    }

    // The active business changed WITHOUT a reset onto it (ADR-116): a sync revoked access, a
    // sign-in over the running app picked another one or was left at the picker, a refused
    // switch whose provider moved elsewhere, process death between select and reset. Screens
    // of the previous business must not stay: adopt it with the same reset. [shownBusinessId]
    // is the business the screens belong to: set at the first one, after each reset, and
    // cleared when none is active (sign-out); kept across recreation. Judged only when no
    // switch is in flight and the shell is out of onboarding.
    LaunchedEffect(activeBusinessId, switchInFlight, inOnboarding, pendingSwitch) {
        val now = activeBusinessId
        if (now == null) {
            if (!switchInFlight) shownBusinessId.value = null
            return@LaunchedEffect
        }
        if (switchInFlight || pendingSwitch != null || inOnboarding) return@LaunchedEffect
        when (shownBusinessId.value) {
            null -> shownBusinessId.value = now
            now -> Unit
            else -> viewModel.adoptActiveBusiness(now)
        }
    }

    // A reminder for ANOTHER usable business selects that business first (ADR-116): the
    // switch resets the tabs onto Booking, whose new calendar opens the still-pending card.
    val pendingBookingLink by bookingDeepLinks.pending.collectAsStateWithLifecycle()
    val businessRouting by viewModel.businessRouting.collectAsStateWithLifecycle()
    // Held on the Create new business page: a reset would drop the business being created.
    val onCreatePage = currentDestination?.route == CREATE_BUSINESS_ROUTE
    // An invitation being accepted (ADR-117) is about to switch business: hold routing too.
    val acceptingInvitation = switcherInvitations.accepting
    LaunchedEffect(pendingBookingLink, onboarded, visibleTabs, businessRouting, switchInFlight, onCreatePage, acceptingInvitation) {
        val link = pendingBookingLink ?: return@LaunchedEffect
        // Cold start: wait for the real active business and usable set, never placeholders.
        val routing = businessRouting ?: return@LaunchedEffect
        if (!onboarded || switchInFlight || onCreatePage || acceptingInvitation) return@LaunchedEffect
        if (BusinessSwitching.reminderNeedsSwitch(link.businessId, routing.activeBusinessId, routing.usableBusinessIds)) {
            link.businessId?.let { viewModel.switchBusiness(it, reminder = link) }
            return@LaunchedEffect
        }
        val onBooking = navController.currentDestination?.hierarchy?.any { it.route == BOOKING_ROUTE } == true
        if (BOOKING_ROUTE !in visibleTabs) {
            bookingDeepLinks.consume(link)
        } else if (!onBooking) {
            navigateToTab(BOOKING_ROUTE)
        }
    }

    // Record expense from a booking card (ADR-101): switch to the Expenses tab; its host
    // opens the add-entry form from the holder. No Expenses tab (no `expenses.view`) → the
    // request is dropped here, nothing expenses-related shows (§3 gate, hide-not-grey).
    val bookingExpenseDrafts = remember(activityContext) { ShellEntryPoints.of(activityContext).bookingExpenseDrafts() }
    val pendingExpenseDraft by bookingExpenseDrafts.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingExpenseDraft, onboarded, visibleTabs) {
        val draft = pendingExpenseDraft ?: return@LaunchedEffect
        if (!onboarded) return@LaunchedEffect
        val onExpenses = navController.currentDestination?.hierarchy?.any { it.route == EXPENSES_ROUTE } == true
        if (EXPENSES_ROUTE !in visibleTabs) {
            bookingExpenseDrafts.consume(draft)
        } else if (!onExpenses) {
            navigateToTab(EXPENSES_ROUTE)
        }
    }

    // Web App Link (ADR-033): switch to the target tab with the bottom-bar navigation
    // pattern; tab-only links are consumed here, sub-targets (ledger/masterlist/settings)
    // by the feature graphs below once they finished navigating.
    // The Menu is not a tab (ADR-087): its links PUSH the Menu graph over the current
    // tab, exactly like the kebab, so back returns to where the user was.
    fun openMenu() {
        val menuOpen = navController.currentDestination?.hierarchy?.any { it.route == MENU_TAB_ROUTE } == true
        if (!menuOpen) {
            val parent =
                navController.currentDestination
                    ?.hierarchy
                    ?.mapNotNull { it.route }
                    ?.toList()
                    ?.let(NavTabSelection::selectedTab)
            menuParentTabState.value = parent
            menuParentShownState.value = parent != null && parent in navTabsNow.value.shown
        }
        navController.navigate(MENU_TAB_ROUTE) { launchSingleTop = true }
    }

    /**
     * The Menu back arrow's [MenuBack.OpenTab] (ADR-112/119): leave the Menu for the landing
     * tab with the tab switch (which also re-roots when the tab under the Menu was the root and
     * is hidden now). From a ROOT Menu the tab becomes the only, and so the root, entry.
     */
    fun openLandingTab(route: String) {
        val hasParent = menuHasParentState.value
        navigateToTab(route)
        if (!hasParent) setGraphStart(route)
    }

    // ADR-089 re-sign-in: the signed-out banner / Sync status / Menu identity row open the
    // onboarding SIGN-IN step on top of the current screen — unlike the ADR-040 sign-out
    // landing, local data is intact and back returns here. A successful sign-in as the
    // same account ends onboarding (returning-user fast path) and drains the held queue.
    fun openSignIn() {
        navController.navigate(ONBOARDING_SIGN_IN_ROUTE) { launchSingleTop = true }
    }

    // Help lives in the Menu (ADR-115, replaces ADR-108's app-bar `?`): the kebab records
    // the screen on display (CurrentScreenTracker, kept current by the feature hosts) and
    // the Menu's Help row opens the guide at that screen's section. It reaches the Menu
    // host as a State (ADR-099), survives activity recreation (a language switch from the
    // Menu recreates it; the back stack is restored, so the origin must be too) and is
    // forgotten once the Menu graph leaves the BACK STACK — not merely the top: sign-in
    // pushed over the Menu keeps it. A Menu opened another way afterwards (App Link, root
    // Menu) opens Help at the top.
    val currentScreen by CurrentScreenTracker.state.collectAsStateWithLifecycle()
    val helpOriginState = rememberSaveable { mutableStateOf<String?>(null) }
    // Recomputed per back-stack change only. Null while there is no back stack yet (first
    // composition, also right after a recreation, before the NavHost restores it): unknown is
    // not "closed", or the restored origin would be wiped before the stack comes back.
    val menuOnBackStack: Boolean? =
        remember(backStackEntry) {
            backStackEntry?.let { runCatching { navController.getBackStackEntry(MENU_TAB_ROUTE) }.isSuccess }
        }
    LaunchedEffect(menuOnBackStack) {
        if (menuOnBackStack == false) {
            helpOriginState.value = null
            menuParentTabState.value = null
            menuParentShownState.value = false
        }
    }

    fun openMenuFromKebab() {
        helpOriginState.value = NavPermissions.helpOriginForKebab(currentScreen.effective)
        openMenu()
    }

    // Help "Show me" (ADR-108): the Help screen parks the task's deep-link id in the
    // holder; the shell switches to the owning tab (hidden tab → dropped, hide-not-grey)
    // and the feature host lands on the inner screen and consumes it. Menu targets are
    // landed by the Menu host; `booking/card` opens the nearest booking's card through
    // the ADR-098 holder; Reports and Sign in are landed right here.
    val helpNavigation = remember(activityContext) { ShellEntryPoints.of(activityContext).helpNavigation() }
    val helpBookingCardOpener = remember(activityContext) { ShellEntryPoints.of(activityContext).helpBookingCardOpener() }
    val pendingHelpTargetState = helpNavigation.pending.collectAsStateWithLifecycle()
    val pendingHelpTarget by pendingHelpTargetState
    val helpTargetIdState = remember { derivedStateOf { pendingHelpTargetState.value?.deepLinkId } }
    LaunchedEffect(pendingHelpTarget, onboarded, visibleTabs) {
        val target = pendingHelpTarget ?: return@LaunchedEffect
        if (!onboarded) return@LaunchedEffect

        fun switchToTab(route: String): Boolean {
            if (route !in visibleTabs) return false
            navigateToTab(route)
            return true
        }
        when (val landing = HelpDeepLinkResolver.resolve(target.deepLinkId)) {
            null -> helpNavigation.consume(target)
            is HelpLanding.Tab -> {
                val switched = switchToTab(landing.route)
                if (!switched || !landing.featureLands) helpNavigation.consume(target)
            }
            HelpLanding.BookingCard -> {
                if (switchToTab(BOOKING_ROUTE)) helpBookingCardOpener.openNearestCard()
                helpNavigation.consume(target)
            }
            HelpLanding.Menu -> openMenu()
            HelpLanding.Reports -> {
                openMenu()
                navController.navigate(reportsRoute()) { launchSingleTop = true }
                helpNavigation.consume(target)
            }
            HelpLanding.SignIn -> {
                openSignIn()
                helpNavigation.consume(target)
            }
        }
    }

    LaunchedEffect(pendingAppLink, onboarded) {
        val link = pendingAppLink
        if (link != null && onboarded) {
            val tabRoute =
                when (link) {
                    AppLink.Booking -> BOOKING_ROUTE
                    is AppLink.Expenses -> EXPENSES_ROUTE
                    is AppLink.Inventory -> INVENTORY_ROUTE
                    AppLink.Files -> FILES_ROUTE
                    is AppLink.Menu, AppLink.Reports -> null
                }
            if (tabRoute != null) {
                navigateToTab(tabRoute)
            } else {
                openMenu()
            }
            // Reports sits on the root NavHost above the Menu (back returns to Menu).
            if (link == AppLink.Reports) {
                navController.navigate(reportsRoute()) { launchSingleTop = true }
            }
            val featureConsumes =
                when (link) {
                    is AppLink.Expenses -> link.partyId != null
                    is AppLink.Inventory -> link.masterlist
                    is AppLink.Menu -> link.settings
                    else -> false
                }
            if (!featureConsumes) onAppLinkConsumed()
        }
    }

    // Share-chooser routing (ADR-086): each pick lands on its tab; the feature graph
    // consumes the flag once it took over the parked payload.
    // Create-invoice (ADR-078, unchanged): the expenses graph opens the party picker.
    LaunchedEffect(pendingShareInvoice, onboarded) {
        if (pendingShareInvoice && onboarded) navigateToTab(EXPENSES_ROUTE)
    }
    LaunchedEffect(pendingItemPhoto, onboarded) {
        if (pendingItemPhoto != null && onboarded) navigateToTab(INVENTORY_ROUTE)
    }
    LaunchedEffect(pendingSaveToFiles, onboarded) {
        if (pendingSaveToFiles && onboarded) navigateToTab(FILES_ROUTE)
    }
    // The chooser itself (ADR-086): rows per payload + permissions, permission-hidden.
    if (pendingShare && onboarded) {
        val files = shareIntakeHolder.peek()
        val context = shareContext
        val blocked =
            when {
                files.isEmpty() -> ShareBlocked.UNSUPPORTED
                context == null || !context.hasBusiness -> ShareBlocked.SIGNED_OUT
                else -> null
            }
        val actions =
            if (blocked == null &&
                context != null
            ) {
                ShareRouting.availableActions(files, context.isOwner, context.permissions)
            } else {
                emptyList()
            }
        ShareChooserDialog(
            actions = actions,
            blocked = blocked ?: if (actions.isEmpty()) ShareBlocked.NO_OPTIONS else null,
            onPick = { action ->
                onShareConsumed()
                when (action) {
                    ShareAction.CREATE_INVOICE -> {
                        val single = shareIntakeHolder.consume().single()
                        invoiceShareHolder.set(SharedInvoiceFile(single.uri, single.mimeType, single.displayName))
                        pendingShareInvoice = true
                    }
                    ShareAction.SET_ITEM_PHOTO -> pendingItemPhoto = shareIntakeHolder.consume().single().uri
                    ShareAction.SAVE_TO_FILES -> pendingSaveToFiles = true
                }
            },
            onDismiss = {
                shareIntakeHolder.clear()
                onShareConsumed()
            },
        )
    }

    // Pending invitations in the switcher (ADR-117): read each time the sheet opens; an
    // accepted one (activated and usable) switches through the ADR-116 path.
    val sheetShown = switcherOpen && !inOnboarding
    LaunchedEffect(sheetShown) { if (sheetShown) invitationsViewModel.onSheetShown() else invitationsViewModel.onSheetHidden() }
    LaunchedEffect(switcherInvitations.acceptedBusinessId) {
        val id = switcherInvitations.acceptedBusinessId ?: return@LaunchedEffect
        viewModel.switchBusiness(id)
        invitationsViewModel.acceptedHandled()
    }
    if (sheetShown) {
        BusinessSwitcherSheet(
            businesses = businessChoices,
            currentBusinessId = activeBusinessId,
            enabled = !switchInFlight,
            invitations = switcherInvitations.invitations,
            onAcceptInvitation = invitationsViewModel::accept,
            acceptingInvitationId = switcherInvitations.acceptingId,
            failedInvitationId = switcherInvitations.failedId,
            onSelect = { id ->
                if (id == activeBusinessId) switcherOpen = false else viewModel.switchBusiness(id)
            },
            onCreate = {
                switcherOpen = false
                navController.navigate(CREATE_BUSINESS_NAV_TARGET) { launchSingleTop = true }
            },
            onDismiss = { switcherOpen = false },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (!inOnboarding) {
                // §4.5 app bar: the active business name (fallback: app name pre-onboarding).
                // Tapping the name opens the business switcher (ADR-116).
                val businessName by viewModel.activeBusinessName.collectAsStateWithLifecycle()
                TopAppBar(
                    title = {
                        val name = businessName
                        if (name == null) {
                            AppBarTitle(stringResource(R.string.common_app_name))
                        } else {
                            BusinessSwitcherTitle(name = name, onClick = { switcherOpen = true })
                        }
                    },
                    actions = {
                        SyncCloudIcon(
                            indicator = syncIndicator,
                            // Badge > 0 or signed out → open the Sync-status screen (§4.5, ADR-089).
                            onOpenSyncStatus = { navController.navigate(SYNC_STATUS_ROUTE) },
                        )
                        // Menu kebab (ADR-087): right of the sync icon; pushes the Menu
                        // graph over the current tab. Hidden while the Menu is open. No
                        // help icon here: Help is a Menu row that opens at the section of
                        // the screen the kebab was tapped on (ADR-115).
                        if (NavPermissions.showsMenuKebab(hierarchyRoutes)) {
                            ExplainableIcon(
                                icon = Icons.Filled.MoreVert,
                                explanationRes = R.string.common_nav_menu,
                                onClick = ::openMenuFromKebab,
                            )
                        }
                    },
                )
            }
        },
        bottomBar = {
            // §3 tab-level gate: only the member's visible module tabs render (hidden,
            // not greyed); the list recomputes live when sync changes permissions. Fewer
            // than two visible modules → no bar (ADR-087, ADR-112): the Menu is behind
            // the kebab, and a one-tab bar is noise.
            if (!inOnboarding) {
                ShellBottomBar(
                    // ADR-119: the tabs the member chose to show (a hidden tab opened by a
                    // reminder or Show me selects no item). Both are read from States inside
                    // the slot: a plain captured value did not recompose the bar's
                    // subcomposition, so the open tab stayed unselected after a cold start.
                    visibleTabs = barTabsState.value,
                    currentTab = currentTabState.value,
                    // From inside the Menu the tap pops it first (ADR-087/108).
                    onTabClick = { route -> navigateToTab(route) },
                )
            }
        },
    ) { padding ->
        // consumeWindowInsets is the IME-gap fix: every form screen pins its action row
        // with `imePadding()`, but the shell already spent the bottom-bar + nav-bar
        // insets via `padding` here. Without marking them consumed, each screen's inner
        // Scaffold re-adds the nav-bar inset AND `imePadding()` adds the FULL keyboard
        // height on top of the bottom-bar padding — a dead gap the size of the bottom
        // bar between the save row and the keyboard. Consuming makes descendants pad
        // only the REMAINING inset (keyboard minus what's already padded), so pinned
        // rows sit snugly above the IME on every tab with one shell-level fix.
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            // Offline-banner slot (§4.5): persistent thin banner while disconnected.
            val bannerReducedMotion = rememberReducedMotion()
            AnimatedVisibility(
                visible = !isOnline,
                enter =
                    if (bannerReducedMotion) {
                        androidx.compose.animation.EnterTransition.None
                    } else {
                        androidx.compose.animation.expandVertically(SamarohMotion.enterSpec()) +
                            androidx.compose.animation.fadeIn(SamarohMotion.enterSpec())
                    },
                exit =
                    if (bannerReducedMotion) {
                        androidx.compose.animation.ExitTransition.None
                    } else {
                        androidx.compose.animation.shrinkVertically(SamarohMotion.exitSpec()) +
                            androidx.compose.animation.fadeOut(SamarohMotion.exitSpec())
                    },
            ) {
                OfflineBanner()
            }
            // Signed-out banner (ADR-089): the device lost its session — nothing syncs
            // until the user signs in again. Persistent (not a snackbar) because the
            // condition persists; hidden inside onboarding where sign-in itself is shown.
            if (signedOut && !inOnboarding) {
                SignedOutBanner(onSignIn = ::openSignIn)
            }
            // Nav-level motion (§6 polish): consistent fade-through from the shared spec,
            // disabled entirely when the user has reduced motion on.
            val reducedMotion = rememberReducedMotion()
            // ADR-099: the graph is built ONCE (stable builder) — shell recompositions
            // (sync badge, banners, deep-link consumption) no longer rebuild it, so the
            // feature hosts keep their inner nav stacks and ViewModels. One-shot targets
            // reach the feature graphs as States / holders, never as captured values.
            val graph =
                rememberStableNavGraph(navController, startDestination, graphStartState) {
                    // Help "Show me" targets (ADR-108) reach every feature host as the same
                    // State; each host lands only on the ids it owns and consumes them.
                    val consumeHelpTarget: () -> Unit = { pendingHelpTargetState.value?.let(helpNavigation::consume) }
                    bookingGraph(
                        helpTarget = helpTargetIdState,
                        onHelpTargetConsumed = consumeHelpTarget,
                    )
                    expensesGraph(
                        partyIdToOpen = derivedStateOf { (pendingAppLinkState.value as? AppLink.Expenses)?.partyId },
                        onPartyDeepLinkConsumed = { onAppLinkConsumedState.value() },
                        shareTargetRequested = derivedStateOf { pendingShareInvoiceState.value && onboardedState.value },
                        onShareTargetConsumed = { pendingShareInvoiceState.value = false },
                        helpTarget = helpTargetIdState,
                        onHelpTargetConsumed = consumeHelpTarget,
                    )
                    inventoryGraph(
                        openMasterlist = derivedStateOf { (pendingAppLinkState.value as? AppLink.Inventory)?.masterlist == true },
                        onMasterlistDeepLinkConsumed = { onAppLinkConsumedState.value() },
                        sharedPhotoUri = pendingItemPhotoState,
                        onSharedPhotoConsumed = { pendingItemPhotoState.value = null },
                        helpTarget = helpTargetIdState,
                        onHelpTargetConsumed = consumeHelpTarget,
                    )
                    notesGraph()
                    // FILES tab (ADR-085); the share chooser's Save to Files lands here (ADR-086).
                    filesGraph(
                        saveToFilesRequested = derivedStateOf { pendingSaveToFilesState.value && onboardedState.value },
                        onSaveToFilesConsumed = { pendingSaveToFilesState.value = false },
                    )
                    // Menu graph (ADR-042/087): the Menu screens PLUS its root-level
                    // subscreens (Reports, Sync status) nest under one graph route; the
                    // kebab pushes it over the current tab, back pops it.
                    navigation(route = MENU_TAB_ROUTE, startDestination = MENU_ROUTE) {
                        menuGraph(
                            // Back arrow on the Menu home: pops to the tab beneath it, or —
                            // on a ROOT Menu (member started with no module) once a module
                            // appears — opens that module (ADR-112, NavPermissions.menuBack).
                            canGoBack = menuHasBackState,
                            // System back on the Menu home does what the arrow does when it
                            // opens the landing tab (ADR-119 rule 6).
                            interceptSystemBack = menuBackOpensTabState,
                            onBack = {
                                when (val back = menuBackState.value) {
                                    MenuBack.Pop -> navController.popBackStack()
                                    is MenuBack.OpenTab -> openLandingTab(back.route)
                                    null -> Unit
                                }
                            },
                            onOpenReports = { navController.navigate(reportsRoute()) },
                            // Menu-search report result (ADR-075): deep link to the detail.
                            onOpenReportDetail = { reportArg -> navController.navigate(reportsRoute(reportArg)) },
                            openSettings = derivedStateOf { (pendingAppLinkState.value as? AppLink.Menu)?.settings == true },
                            onSettingsDeepLinkConsumed = { onAppLinkConsumedState.value() },
                            // Sign-out (ADR-040): session dropped + local data wiped — land on the
                            // onboarding SIGN-IN step (language already chosen) with the whole
                            // back stack cleared so back cannot return to the signed-in UI.
                            onSignedOut = {
                                navController.navigate(ONBOARDING_SIGN_IN_ROUTE) {
                                    popUpTo(0) { inclusive = true }
                                    launchSingleTop = true
                                }
                            },
                            // Identity row "Sign in" while signed out (ADR-089).
                            onSignIn = ::openSignIn,
                            // Help opens at the kebab's origin (ADR-115); Help "Show me" for
                            // Menu screens (ADR-108).
                            helpOrigin = helpOriginState,
                            helpTarget = helpTargetIdState,
                            onHelpTargetConsumed = consumeHelpTarget,
                        )
                        reportsGraph()
                        syncStatusGraph(onBack = { navController.popBackStack() }, onSignIn = ::openSignIn)
                    }
                    onboardingGraph(
                        // Create new business from the switcher (ADR-116): select it, land in it.
                        onBusinessCreated = { businessId -> viewModel.switchBusiness(businessId) },
                        onCreateBusinessBack = { navController.popBackStack() },
                        onOnboardingComplete = {
                            viewModel.completeOnboarding()
                            // The landing tab (ADR-119; first shown tab by default, §3); no module
                            // at all → the Menu (ADR-087). Read LIVE from the State — the builder
                            // ran once, long before onboarding completes.
                            val landing = NavPermissions.landingRoute(navTabsNow.value)
                            navController.navigate(landing) {
                                popUpTo(ONBOARDING_ROUTE) { inclusive = true }
                            }
                            setGraphStart(landing)
                        },
                        onConnectGoogle = { viewModel.connectGoogle(activityContext) },
                    )
                }
            NavHost(
                navController = navController,
                graph = graph,
                enterTransition = { SamarohMotion.screenEnter(reducedMotion) },
                exitTransition = { SamarohMotion.screenExit(reducedMotion) },
                popEnterTransition = { SamarohMotion.screenEnter(reducedMotion) },
                popExitTransition = { SamarohMotion.screenExit(reducedMotion) },
            )
        }
    }
}

/** §4.5 cloud status icon: ✅ synced / 🔄 pending / ☁️⚠️ + count when items error out. */
@Composable
private fun SyncCloudIcon(
    indicator: SyncIndicator,
    onOpenSyncStatus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val badgeCount = if (indicator.errorCount > 0) indicator.errorCount else indicator.pendingCount
    // Tapping the icon while items are pending/errored opens the Sync-status list (§4.5).
    val onTap: (() -> Unit)? = if (badgeCount > 0) onOpenSyncStatus else null
    // Active-run feedback (§4.5): while a run executes the icon swaps to the plain
    // circular-arrows Sync glyph and spins (rotating a cloud looks odd); with
    // reduced motion on, a static badge dot marks the run instead of the rotation.
    val reducedMotion = rememberReducedMotion()
    val spinning = indicator.syncing && !reducedMotion
    val rotation: Float =
        if (spinning) {
            val transition = rememberInfiniteTransition(label = "sync_spin")
            transition
                .animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(animation = tween(durationMillis = 1200, easing = LinearEasing)),
                    label = "sync_spin_angle",
                ).value
        } else {
            0f
        }
    BadgedBox(
        badge = {
            if (badgeCount > 0) {
                Badge { Text(badgeCount.toString()) }
            } else if (indicator.syncing && reducedMotion) {
                // Reduced-motion fallback: a plain dot instead of the spin.
                Badge()
            }
        },
        modifier = modifier,
    ) {
        when {
            indicator.syncing ->
                ExplainableIcon(
                    icon = Icons.Filled.Sync,
                    explanationRes = R.string.sync_notification_syncing,
                    onClick = onTap,
                    modifier = Modifier.graphicsLayer { rotationZ = rotation },
                )
            // ADR-089: no user session — queued changes are waiting for sign-in and pulls
            // return nothing. Never the green check. Tap opens Sync status (sign-in banner).
            indicator.needsSignIn ->
                ExplainableIcon(
                    icon = Icons.Filled.CloudOff,
                    explanationRes = R.string.sync_signed_out_icon,
                    tint = MaterialTheme.colorScheme.error,
                    onClick = onOpenSyncStatus,
                )
            indicator.errorCount > 0 ->
                ExplainableIcon(
                    icon = Icons.Filled.CloudOff,
                    explanationRes = R.string.settings_sync_errors_title,
                    tint = MaterialTheme.colorScheme.error,
                    onClick = onTap,
                )
            indicator.pendingCount > 0 ->
                ExplainableIcon(
                    icon = Icons.Filled.CloudSync,
                    explanationRes = R.string.common_state_pending,
                    onClick = onTap,
                )
            else ->
                ExplainableIcon(
                    icon = Icons.Filled.CloudDone,
                    explanationRes = R.string.common_state_synced,
                )
        }
    }
}

/**
 * Persistent shell banner while the device has lost its session (ADR-089): explains why
 * nothing syncs and offers the way out. Sits under the offline banner, above the NavHost.
 */
@Composable
private fun SignedOutBanner(
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.CloudOff,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.sync_signed_out_banner),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onSignIn) {
                Text(stringResource(R.string.sync_signed_out_action_sign_in))
            }
        }
    }
}

/** The app-bar title never shrinks below this fraction of its base font size. */
internal const val TITLE_MIN_FONT_SCALE = 0.65f

/**
 * Scale selection for the app-bar title: shrink between [TITLE_MIN_FONT_SCALE] and 1×
 * of [fontSize] to keep long business names on one line (same BasicText autoSize
 * pattern as the report money cells); anything still wider ellipsizes. Returns null
 * when [fontSize] is not an sp value (em/unspecified) — no scaling then, plain layout.
 */
internal fun titleAutoSize(fontSize: TextUnit): TextAutoSize? =
    if (fontSize.isSp) {
        TextAutoSize.StepBased(
            minFontSize = fontSize * TITLE_MIN_FONT_SCALE,
            maxFontSize = fontSize,
        )
    } else {
        null
    }

/**
 * App-bar business name (§4.5). Long names shrink their font to stay on ONE line
 * instead of wrapping the app bar taller, down to [TITLE_MIN_FONT_SCALE]; below
 * that they ellipsize.
 */
@Composable
private fun AppBarTitle(text: String) {
    // TopAppBar provides titleLarge + content color via the locals; BasicText applies
    // no content color of its own, so resolve it the way material Text does.
    val style = LocalTextStyle.current
    val autoSize = titleAutoSize(style.fontSize)
    if (autoSize == null) {
        Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    BasicText(
        text = text,
        style = style.merge(TextStyle(color = LocalContentColor.current)),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        autoSize = autoSize,
    )
}

/**
 * The tappable business name (ADR-116): [AppBarTitle] plus a ▾ so it reads as tappable; the
 * whole name opens the business switcher. Its accessibility name is
 * `business.switcher.open` ("{business}, switch business"), the visible name first.
 */
@Composable
private fun BusinessSwitcherTitle(
    name: String,
    onClick: () -> Unit,
) {
    val label = stringResource(R.string.business_switcher_open, name)
    Row(
        modifier =
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .semantics(mergeDescendants = true) { contentDescription = label }
                .clickable(role = Role.Button, onClick = onClick)
                .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f, fill = false)) { AppBarTitle(name) }
        // Decorative affordance: the control is the whole (labelled) name, not this icon.
        Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null)
    }
}

/**
 * Hilt entry point for the two share holders the shell hands payloads to (ADR-086):
 * the unified intake (any files) and the expenses Create-invoice holder (ADR-078).
 */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface ShellEntryPoints {
    fun shareIntakeHolder(): ShareIntakeHolder

    fun invoiceShareHolder(): ShareTargetHolder

    /** Pending reminder deep link (ADR-098). */
    fun bookingDeepLinks(): BookingDeepLinkHolder

    /** Pending record-expense-from-booking draft (ADR-101). */
    fun bookingExpenseDrafts(): BookingExpenseDraftHolder

    /** Pending Help "Show me" target (ADR-108). */
    fun helpNavigation(): HelpNavigationHolder

    /** Lands `booking/card` Show-me requests on the nearest booking (ADR-108). */
    fun helpBookingCardOpener(): HelpBookingCardOpener

    companion object {
        fun of(context: android.content.Context): ShellEntryPoints =
            EntryPointAccessors.fromApplication(context.applicationContext, ShellEntryPoints::class.java)
    }
}
