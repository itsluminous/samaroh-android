package com.itsluminous.samaroh.core.auth

import com.itsluminous.samaroh.core.data.navigation.NavModuleIds
import com.itsluminous.samaroh.core.data.navigation.NavTabs
import com.itsluminous.samaroh.core.data.navigation.TabChoice
import com.itsluminous.samaroh.core.data.settings.TabPreferencesStore
import com.itsluminous.samaroh.core.model.Business
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject

/**
 * The tabs of one business for the shell and Settings → Tabs (ADR-119): the modules the
 * member may open (permissions; owners and the signed-out owner-mode default open all,
 * ADR-087) combined with the device's [TabChoice] for that business. One source, so the bar,
 * every landing and the Tabs page agree.
 */
class NavTabsSource
    @Inject
    constructor(
        private val permissionGuard: PermissionGuard,
        private val tabPreferences: TabPreferencesStore,
    ) {
        /**
         * The tabs for [business] as user [userId]. No business → every module, no choice
         * (nothing to key it by); no user (device-local or lost session) → every module is
         * permitted and the business's choice still applies.
         */
        fun tabs(
            userId: String?,
            business: Business?,
        ): Flow<NavTabs> =
            when {
                business == null -> flowOf(NavTabs.of(NavModuleIds.all, TabChoice()))
                userId == null ->
                    combine(flowOf(NavModuleIds.all), tabPreferences.choice(business.id), NavTabs::of)
                else ->
                    combine(
                        permissionGuard.permissions(business.id),
                        permissionGuard.isOwner(business.id),
                        tabPreferences.choice(business.id),
                    ) { permissions, isOwner, choice -> NavTabs.of(NavModuleIds.permitted(isOwner, permissions), choice) }
            }
    }
