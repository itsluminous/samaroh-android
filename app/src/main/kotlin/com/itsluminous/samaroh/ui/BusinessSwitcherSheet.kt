package com.itsluminous.samaroh.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.data.navigation.CurrentScreenTracker
import com.itsluminous.samaroh.core.data.navigation.HelpScreenIds
import com.itsluminous.samaroh.core.data.navigation.NavTabs
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.designsystem.component.ScrollableSheetScaffold
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.feature.booking.BOOKING_ROUTE
import com.itsluminous.samaroh.feature.onboarding.ui.BusinessChoiceRow
import com.itsluminous.samaroh.feature.onboarding.ui.CreateBusinessRow
import com.itsluminous.samaroh.feature.onboarding.ui.InvitationRow
import com.itsluminous.samaroh.feature.onboarding.ui.InvitationsHeader

/**
 * The business switcher (ADR-116, design Option B): a modal sheet on
 * [ScrollableSheetScaffold] (ADR-107) opened by tapping the business name in the app bar.
 * Header "Switch business"; the usable businesses in provider order (owned first, then by
 * name), the one open now marked; Create new business pinned in the footer, so it is ALWAYS
 * the last row and always visible, however long the list. A one-business account sees its
 * business plus Create new business. Between them, the account's own pending invitations
 * under Invitations (ADR-117); Accept & join opens that business.
 */
@Composable
internal fun BusinessSwitcherSheet(
    businesses: List<BusinessChoice>,
    currentBusinessId: String?,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    onDismiss: () -> Unit,
    /** False while a switch is being applied: taps are ignored, so one tap is one switch. */
    enabled: Boolean = true,
    invitations: List<PendingInvitation> = emptyList(),
    onAcceptInvitation: (PendingInvitation) -> Unit = {},
    /** The invitation being accepted: the businesses and Create wait too. */
    acceptingInvitationId: String? = null,
    failedInvitationId: String? = null,
) {
    val rowsEnabled = enabled && acceptingInvitationId == null
    // Assistant context (ADR-108): the switch/create tasks live on the guide's app_shell page.
    DisposableEffect(Unit) {
        CurrentScreenTracker.setOverlay(HelpScreenIds.APP_SHELL)
        onDispose { CurrentScreenTracker.setOverlay(null) }
    }
    ScrollableSheetScaffold(
        onDismissRequest = onDismiss,
        // Rows are full-bleed (the current row's tint reaches the sheet edges) and carry
        // the 24dp inset themselves; the pinned slots are already inset by the scaffold.
        contentPadding = PaddingValues(0.dp),
        verticalArrangement = Arrangement.Top,
        header = {
            Text(
                text = stringResource(R.string.business_switcher_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp).semantics { heading() },
            )
        },
        footer = {
            HorizontalDivider()
            CreateBusinessRow(onClick = { if (rowsEnabled) onCreate() }, horizontalPadding = 0.dp)
        },
    ) {
        businesses.forEach { choice ->
            BusinessChoiceRow(
                choice = choice,
                current = choice.business.id == currentBusinessId,
                onClick = { if (rowsEnabled) onSelect(choice.business.id) },
            )
        }
        if (invitations.isNotEmpty()) {
            InvitationsHeader()
            invitations.forEach { invitation ->
                InvitationRow(
                    invitation = invitation,
                    onAccept = { if (rowsEnabled) onAcceptInvitation(invitation) },
                    accepting = invitation.memberId == acceptingInvitationId,
                    failed = invitation.memberId == failedInvitationId,
                    enabled = rowsEnabled,
                )
            }
        }
    }
}

/** Pure decisions of a business switch (ADR-116), unit-tested apart from the shell. */
object BusinessSwitching {
    /**
     * Whether a reminder for [linkBusinessId] must switch business first: it names another
     * business than [activeBusinessId] that is in [usableBusinessIds]. A business the account
     * cannot use never switches (the calendar shows no card for it, ADR-098).
     */
    fun reminderNeedsSwitch(
        linkBusinessId: String?,
        activeBusinessId: String?,
        usableBusinessIds: Collection<String>,
    ): Boolean = linkBusinessId != null && linkBusinessId != activeBusinessId && linkBusinessId in usableBusinessIds

    /**
     * The tab the shell resets to after switching to a business with [tabs]: its landing tab
     * (ADR-119; Menu when nothing is shown). When a reminder for that business is waiting
     * ([openingReminder]) and Booking is permitted, Booking, where the card opens — even when
     * Booking is hidden from the bar (hidden is not blocked).
     */
    fun landingRoute(
        tabs: NavTabs,
        openingReminder: Boolean,
    ): String = if (openingReminder && BOOKING_ROUTE in tabs.permitted) BOOKING_ROUTE else NavPermissions.landingRoute(tabs)
}
