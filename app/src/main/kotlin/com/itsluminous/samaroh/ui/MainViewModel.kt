package com.itsluminous.samaroh.ui

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.itsluminous.samaroh.core.auth.PermissionGuard
import com.itsluminous.samaroh.core.data.repository.BookingRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessProvider
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.data.session.CurrentUserProvider
import com.itsluminous.samaroh.core.data.settings.SettingsDataStore
import com.itsluminous.samaroh.core.data.sync.SyncAuthState
import com.itsluminous.samaroh.core.data.sync.SyncStatus
import com.itsluminous.samaroh.core.google.auth.GoogleAccountLinker
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLink
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Theme selection read from the shared settings DataStore (§4.4; keys owned by feature:menu). */
data class ThemePrefs(
    /** `system` | `light` | `dark` — wire values of the menu tab's ThemeMode. */
    val themeMode: String = THEME_SYSTEM,
    val dynamicColor: Boolean = true,
) {
    companion object {
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
    }
}

/** What the share chooser needs to decide its rows (ADR-086). */
data class ShareContext(
    val hasBusiness: Boolean,
    val isOwner: Boolean,
    val permissions: MemberPermissions,
)

/** Outcome of [MainViewModel.switchBusiness] for the shell to apply (ADR-116). */
sealed interface BusinessSwitchEvent {
    val businessId: String

    /** The reminder that asked for the switch, or null when the user picked the business. */
    val reminder: BookingDeepLink?

    /** [businessId] is now active; its member sees [tabs]. The shell resets the tabs and confirms. */
    data class Switched(
        override val businessId: String,
        val businessName: String,
        val tabs: List<String>,
        override val reminder: BookingDeepLink? = null,
        /** False when the active business changed by itself (see [MainViewModel.adoptActiveBusiness]): no snackbar. */
        val announce: Boolean = true,
    ) : BusinessSwitchEvent

    /** [businessId] is not usable, or the reminder's booking is not one of its rows: nothing changed. */
    data class Refused(
        override val businessId: String,
        override val reminder: BookingDeepLink? = null,
    ) : BusinessSwitchEvent
}

/** What the shell routes reminders on (ADR-116); null until both sources have emitted. */
data class BusinessRouting(
    val activeBusinessId: String?,
    val usableBusinessIds: Set<String>,
)

/** App-bar cloud icon state (§4.5): ✅ synced / 🔄 pending / ☁️⚠️ + count on errors. */
data class SyncIndicator(
    val pendingCount: Int = 0,
    val errorCount: Int = 0,
    /** True while a sync run is executing — the cloud icon animates (§4.5). */
    val syncing: Boolean = false,
    /** Whether sync may run at all (ADR-089): signed-out devices get the sign-in state. */
    val authState: SyncAuthState = SyncAuthState.SIGNED_IN,
) {
    /**
     * The cloud icon's "sign in to sync" state: a LOST session always (pulls are dead too),
     * a never-signed-in device only once it has queued changes that cannot leave it.
     */
    val needsSignIn: Boolean
        get() =
            authState == SyncAuthState.SIGNED_OUT ||
                (authState == SyncAuthState.NO_ACCOUNT && pendingCount > 0)
}

/**
 * App-shell state (Wave-1 integration seam f): first-launch onboarding routing, theme
 * preferences, the app-bar sync indicator and the onboarding Google-link hand-off.
 */
@HiltViewModel
class MainViewModel
    @Inject
    constructor(
        @SettingsDataStore private val settings: DataStore<Preferences>,
        syncStatus: SyncStatus,
        private val permissionGuard: PermissionGuard,
        private val googleAccountLinker: GoogleAccountLinker,
        private val activeBusinessProvider: ActiveBusinessProvider,
        private val currentUserProvider: CurrentUserProvider,
        private val businessSelector: ActiveBusinessSelector,
        private val bookingRepository: BookingRepository,
    ) : ViewModel() {
        /** Null while the DataStore read is in flight — the shell waits before routing. */
        val onboardingComplete: StateFlow<Boolean?> =
            settings.data
                .map { prefs -> prefs[KEY_ONBOARDING_COMPLETE] ?: false }
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /**
         * Bottom-nav tabs visible to the current member (§3 tab-level gate): modules
         * without `view` disappear from the bar; Menu always stays. Null until the first
         * recompute (the shell waits — no flash of tabs that then vanish). Signed-out or
         * pre-onboarding keeps the owner-mode default (all tabs). Reactive: a permission
         * change pulled by sync recomputes the list and drops/restores tabs live.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        val visibleTabs: StateFlow<List<String>?> =
            combine(
                currentUserProvider.currentUserId,
                activeBusinessProvider.activeBusiness,
            ) { userId, business -> userId to business }
                .flatMapLatest { (userId, business) -> tabsFor(userId, business) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        private fun tabsFor(
            userId: String?,
            business: Business?,
        ): Flow<List<String>> =
            when {
                userId == null || business == null -> flowOf(NavPermissions.allTabRoutes)
                else ->
                    combine(
                        permissionGuard.permissions(business.id),
                        permissionGuard.isOwner(business.id),
                    ) { permissions, isOwner ->
                        NavPermissions.visibleTabRoutes(isOwner, permissions)
                    }
            }

        /** The businesses this account may open (ADR-113 usable set, default order) — the switcher list. */
        val businessChoices: StateFlow<List<BusinessChoice>> =
            businessSelector.usableBusinesses.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

        /**
         * Active business + usable ids for the shell's reminder routing. Null until BOTH have
         * emitted, so a cold-start reminder is never routed on placeholders (an empty usable
         * list would drop it, a null active id would switch to the business already open).
         */
        val businessRouting: StateFlow<BusinessRouting?> =
            combine(
                activeBusinessProvider.activeBusiness.map { it?.id },
                businessSelector.usableBusinesses.map { list -> list.map { it.business.id }.toSet() },
            ) { active, usable -> BusinessRouting(active, usable) }
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /**
         * Id of the business every tab operates on; null before there is one. Derived from
         * [businessRouting], so the shell's view of the active business never runs ahead of
         * or behind what [switchApplied] waits for.
         */
        val activeBusinessId: StateFlow<String?> =
            businessRouting
                .map { it?.activeBusinessId }
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        private val _pendingSwitch = MutableStateFlow<BusinessSwitchEvent?>(null)

        /**
         * The switch outcome waiting for the shell (it resets the tabs on
         * [BusinessSwitchEvent.Switched]), cleared by [switchApplied]. State, not a channel:
         * the shell reads it with the lifecycle, so a stopped activity never consumes it.
         */
        val pendingSwitch: StateFlow<BusinessSwitchEvent?> = _pendingSwitch.asStateFlow()

        private val _switchInFlight = MutableStateFlow(false)

        /**
         * True from [switchBusiness] until the shell applied its outcome ([switchApplied]):
         * the shell's reminder routing waits, so it never navigates on a half-switched state.
         */
        val switchInFlight: StateFlow<Boolean> = _switchInFlight.asStateFlow()

        private var switchJob: Job? = null
        private var switchTarget: String? = null

        /**
         * Switches the app to [businessId] (ADR-116): remembers it through the provider's
         * `select()` (refused unless usable — never a business the account cannot use), waits
         * until it is the active business, then reports the member's tabs there. A pointer
         * switch only: works offline, and unsynced outbox rows of the previous business keep
         * pushing (their payloads carry `business_id`). Runs in the ViewModel, so a recomposition
         * that restarts the caller's effect cannot cut it in half. A repeat for the target
         * already in flight is ignored.
         *
         * [reminder]: the switch was asked by a reminder tap. It only goes ahead when that
         * booking is a local row OF [businessId], so a launch intent naming a business but no
         * booking of it (stale, crafted) cannot move the app to another business.
         */
        fun switchBusiness(
            businessId: String,
            reminder: BookingDeepLink? = null,
        ) {
            if (switchTarget == businessId && switchJob?.isActive == true) return
            switchJob?.cancel()
            switchTarget = businessId
            _switchInFlight.value = true
            switchJob =
                viewModelScope.launch {
                    val event =
                        try {
                            runSwitch(businessId, reminder)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            BusinessSwitchEvent.Refused(businessId, reminder)
                        }
                    _pendingSwitch.value = event
                }
        }

        private suspend fun runSwitch(
            businessId: String,
            reminder: BookingDeepLink?,
        ): BusinessSwitchEvent {
            val refused = BusinessSwitchEvent.Refused(businessId, reminder)
            if (reminder != null && bookingRepository.booking(reminder.bookingId)?.businessId != businessId) return refused
            if (!businessSelector.select(businessId)) return refused
            // The provider must follow; if it resolved elsewhere meanwhile (access revoked by a
            // sync), this is a refusal, and the shell adopts whatever became active.
            val business =
                withTimeoutOrNull(SWITCH_TIMEOUT_MS) { activeBusinessProvider.activeBusiness.first { it?.id == businessId } }
                    ?: return refused
            val tabs = tabsFor(currentUserProvider.currentUserId.first(), business).first()
            return BusinessSwitchEvent.Switched(businessId, business.name, tabs, reminder)
        }

        /**
         * The active business changed WITHOUT [switchBusiness] (ADR-116): membership revoked by
         * a sync, a business picked during a sign-in over the running app, a restore after
         * process death. Same reset as a switch, without a confirmation snackbar.
         */
        fun adoptActiveBusiness(businessId: String) {
            if (switchJob?.isActive == true) return
            switchTarget = businessId
            _switchInFlight.value = true
            switchJob =
                viewModelScope.launch {
                    // Whatever is active NOW (it may have moved again): reset onto that, silently.
                    val event =
                        try {
                            activeBusinessProvider.activeBusiness.first()?.let { business ->
                                val tabs = tabsFor(currentUserProvider.currentUserId.first(), business).first()
                                BusinessSwitchEvent.Switched(business.id, business.name, tabs, announce = false)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            null
                        }
                    if (event == null) _switchInFlight.value = false else _pendingSwitch.value = event
                }
        }

        /**
         * The shell applied [event] (tabs reset). Reminder routing resumes once
         * [businessRouting] shows the new active business, so it never re-routes on a stale id.
         */
        fun switchApplied(event: BusinessSwitchEvent) {
            if (!_pendingSwitch.compareAndSet(event, null)) return
            viewModelScope.launch {
                if (event is BusinessSwitchEvent.Switched) {
                    withTimeoutOrNull(SWITCH_TIMEOUT_MS) { businessRouting.first { it?.activeBusinessId == event.businessId } }
                }
                if (switchJob?.isActive != true && _pendingSwitch.value == null) _switchInFlight.value = false
            }
        }

        /**
         * Share-chooser inputs (ADR-086): whether a business + session exist, the owner
         * flag and the raw permissions — [com.itsluminous.samaroh.core.data.share.ShareRouting]
         * turns them into rows. Signed-out/offline owner mode passes every gate.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        val shareContext: StateFlow<ShareContext?> =
            combine(
                currentUserProvider.currentUserId,
                activeBusinessProvider.activeBusiness,
            ) { userId, business -> userId to business }
                .flatMapLatest { (userId, business) ->
                    when {
                        business == null -> flowOf(ShareContext(hasBusiness = false, isOwner = true, permissions = MemberPermissions()))
                        userId == null -> flowOf(ShareContext(hasBusiness = true, isOwner = true, permissions = MemberPermissions()))
                        else ->
                            combine(
                                permissionGuard.permissions(business.id),
                                permissionGuard.isOwner(business.id),
                            ) { permissions, isOwner -> ShareContext(hasBusiness = true, isOwner = isOwner, permissions = permissions) }
                    }
                }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /**
         * Active business name for the top app bar; null before onboarding creates one
         * (the shell falls back to the app name).
         */
        val activeBusinessName: StateFlow<String?> =
            activeBusinessProvider.activeBusiness
                .map { it?.name?.ifBlank { null } }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

        val themePrefs: StateFlow<ThemePrefs> =
            settings.data
                .map { prefs ->
                    ThemePrefs(
                        themeMode = prefs[KEY_THEME_MODE] ?: ThemePrefs.THEME_SYSTEM,
                        dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: true,
                    )
                }.stateIn(viewModelScope, SharingStarted.Eagerly, ThemePrefs())

        val syncIndicator: StateFlow<SyncIndicator> =
            combine(
                syncStatus.pendingCount,
                syncStatus.itemErrors,
                syncStatus.isSyncing,
                syncStatus.authState,
            ) { pending, errors, syncing, auth ->
                SyncIndicator(pendingCount = pending, errorCount = errors.size, syncing = syncing, authState = auth)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncIndicator())

        /**
         * ADR-089: true while this device has LOST its session (was signed in, no explicit
         * sign-out) — the shell shows the persistent "signed out" banner with a Sign in
         * action; nothing syncs until the user signs in again.
         */
        val signedOut: StateFlow<Boolean> =
            syncStatus.authState
                .map { it == SyncAuthState.SIGNED_OUT }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

        /** Marks first-launch onboarding as done (§4.0 step 7) — persists across restarts. */
        fun completeOnboarding() {
            viewModelScope.launch { settings.edit { it[KEY_ONBOARDING_COMPLETE] = true } }
        }

        /**
         * Onboarding "Connect Google" hand-off to the W1-F link flow (§4.0 step 6).
         * Fire-and-forget: onboarding never blocks on it, and Settings shows the outcome.
         */
        fun connectGoogle(activityContext: Context) {
            viewModelScope.launch { googleAccountLinker.link(activityContext) }
        }

        private companion object {
            val KEY_ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
            val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
            val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")

            /** Upper bound for a selected business to become active (one local DataStore write). */
            const val SWITCH_TIMEOUT_MS = 5_000L
        }
    }
