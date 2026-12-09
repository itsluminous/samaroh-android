package com.itsluminous.samaroh.feature.menu.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.itsluminous.samaroh.core.auth.NavTabsSource
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.core.data.navigation.TabChoiceRules
import com.itsluminous.samaroh.core.data.session.ActiveBusinessProvider
import com.itsluminous.samaroh.core.data.session.CurrentUserProvider
import com.itsluminous.samaroh.core.data.settings.TabPreferencesStore
import com.itsluminous.samaroh.core.i18n.R
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Settings → Tabs (ADR-119; kupraki's pick, "Option B without the preview"): the open
 * business's modules the member may open ([permitted], the page lists only these), the ones
 * ticked ([shown]) and the landing tab.
 */
data class TabsUiState(
    /** False until the first read; the page and the Settings row wait for it. */
    val loaded: Boolean = false,
    val businessId: String? = null,
    val businessName: String = "",
    val permitted: List<String> = emptyList(),
    val shown: List<String> = emptyList(),
    val landing: String? = null,
) {
    /** The setting exists only with two or more modules to choose from (shared §6 rule 8). */
    val available: Boolean get() = businessId != null && permitted.size >= 2

    /** Some module is not permitted: the page says such tabs are not listed (rule 2). */
    val someLocked: Boolean get() = permitted.size < NavModuleIds.all.size
}

@HiltViewModel
class TabsViewModel
    @Inject
    constructor(
        currentUserProvider: CurrentUserProvider,
        activeBusinessProvider: ActiveBusinessProvider,
        navTabsSource: NavTabsSource,
        private val tabPreferences: TabPreferencesStore,
    ) : ViewModel() {
        @OptIn(ExperimentalCoroutinesApi::class)
        val uiState: StateFlow<TabsUiState> =
            combine(currentUserProvider.currentUserId, activeBusinessProvider.activeBusiness) { userId, business -> userId to business }
                .flatMapLatest { (userId, business) ->
                    if (business == null) {
                        flowOf(TabsUiState(loaded = true))
                    } else {
                        navTabsSource.tabs(userId, business).map { tabs ->
                            TabsUiState(
                                loaded = true,
                                businessId = business.id,
                                businessName = business.name,
                                permitted = tabs.permitted,
                                shown = tabs.shown,
                                landing = tabs.landing,
                            )
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TabsUiState())

        /** Ticks or unticks [module]; the last ticked one stays on (the rules refuse it). */
        fun setShown(
            module: String,
            show: Boolean,
        ) = save { listed, stored -> TabChoiceRules.toggle(listed, stored, module, show) }

        /** Opens the app on [module] (a ticked one). */
        fun setLanding(module: String) = save { listed, stored -> TabChoiceRules.pickLanding(listed, stored, module) }

        /**
         * Applies [change] to the stored choice of the business the page shows, inside the
         * store's transaction (so quick taps never lose one); `listed` is what the page listed.
         */
        private fun save(change: (List<String>, TabChoice) -> TabChoice) {
            val state = uiState.value
            val businessId = state.businessId ?: return
            if (!state.available) return
            viewModelScope.launch { tabPreferences.update(businessId) { stored -> change(state.permitted, stored) } }
        }
    }

/** The bar label of a module (the same keys as the bottom bar, shared §6 rule 8). */
@StringRes
internal fun moduleLabelRes(module: String): Int =
    when (module) {
        NavModuleIds.BOOKING -> R.string.common_nav_booking
        NavModuleIds.EXPENSES -> R.string.common_nav_expenses
        NavModuleIds.INVENTORY -> R.string.common_nav_inventory
        NavModuleIds.NOTES -> R.string.notes_nav_tab
        NavModuleIds.FILES -> R.string.files_nav_tab
        else -> error("unknown module: $module")
    }
