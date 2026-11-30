package com.itsluminous.samaroh.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.itsluminous.samaroh.core.auth.InvitationAccept
import com.itsluminous.samaroh.core.auth.InvitationsLoad
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.auth.PendingInvitations
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The switcher sheet's Invitations section (ADR-117). */
data class SwitcherInvitationsState(
    /** From the last server read of this open; empty while loading and offline. */
    val invitations: List<PendingInvitation> = emptyList(),
    /** The invitation being accepted; every other row and Create wait meanwhile. */
    val acceptingId: String? = null,
    /** The invitation whose last accept failed (shows onboarding.join.accept_failed). */
    val failedId: String? = null,
    /** Activated and usable: the shell switches to it, then calls [BusinessInvitationsViewModel.acceptedHandled]. */
    val acceptedBusinessId: String? = null,
)

/**
 * Pending invitations in the business switcher (ADR-117, kupraki 2026-12-01): read from the
 * server each time the sheet opens, never offered from the Room cache (offline shows none,
 * like web's failed read). Accept & join activates one of the account's own invitations and
 * reports its business for the shell to switch to — the switch itself is the ADR-116 path
 * ([MainViewModel.switchBusiness], which `select()`s only a usable business).
 */
@HiltViewModel
class BusinessInvitationsViewModel
    @Inject
    constructor(
        private val pendingInvitations: PendingInvitations,
    ) : ViewModel() {
        private val _state = MutableStateFlow(SwitcherInvitationsState())
        val state: StateFlow<SwitcherInvitationsState> = _state.asStateFlow()

        private var loadJob: Job? = null
        private var acceptJob: Job? = null

        /**
         * The sheet opened: a fresh read; no stale rows or error from an earlier open. An
         * accept still running (the sheet was recreated) keeps its state.
         */
        fun onSheetOpened() {
            if (acceptJob?.isActive == true) return
            _state.value = SwitcherInvitationsState()
            reload()
        }

        private fun reload() {
            loadJob?.cancel()
            loadJob =
                viewModelScope.launch {
                    when (val load = pendingInvitations.load()) {
                        is InvitationsLoad.Loaded -> _state.update { it.copy(invitations = load.invitations) }
                        // Network needed: show none rather than rows that cannot be accepted.
                        InvitationsLoad.Unavailable -> _state.update { it.copy(invitations = emptyList()) }
                    }
                }
        }

        fun accept(invitation: PendingInvitation) {
            if (_state.value.acceptingId != null) return
            loadJob?.cancel()
            _state.update { it.copy(acceptingId = invitation.memberId, failedId = null) }
            acceptJob =
                viewModelScope.launch {
                    when (val result = pendingInvitations.accept(invitation.memberId)) {
                        // Rows stay disabled until the shell has switched.
                        is InvitationAccept.Accepted -> _state.update { it.copy(acceptedBusinessId = result.businessId) }
                        InvitationAccept.Failed -> {
                            _state.update { it.copy(acceptingId = null, failedId = invitation.memberId) }
                            // It may have been withdrawn or accepted elsewhere: re-read; offline keeps the row and its error.
                            val reload = pendingInvitations.load() as? InvitationsLoad.Loaded
                            if (reload != null) _state.update { it.copy(invitations = reload.invitations) }
                        }
                    }
                }
        }

        /**
         * The shell started the switch to [SwitcherInvitationsState.acceptedBusinessId]. The
         * row stays accepting (every row disabled) until the sheet closes on the switch.
         */
        fun acceptedHandled() {
            _state.update { it.copy(acceptedBusinessId = null) }
        }
    }
