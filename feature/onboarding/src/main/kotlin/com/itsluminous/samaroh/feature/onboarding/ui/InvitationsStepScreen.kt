package com.itsluminous.samaroh.feature.onboarding.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.designsystem.component.SamarohCard
import com.itsluminous.samaroh.core.i18n.R

/** Test tag of each invitation card on the after-sign-in invitations step. */
const val INVITATION_CARD_TEST_TAG = "invitation_card"

/**
 * The after-sign-in invitations step (ADR-117): an account that can already use a business
 * AND has pending invitations sees them once per sign-in, before the app (or the picker).
 * Accept & join activates one and opens that business; Not now continues as without
 * invitations (they stay in the switcher); Check again re-reads them. Same cards as the
 * join screen; [enabled] is false while an accept or a re-read runs.
 */
@Composable
fun InvitationsStepScreen(
    invitations: List<PendingInvitation>,
    onAccept: (PendingInvitation) -> Unit,
    onNotNow: () -> Unit,
    onCheckAgain: () -> Unit,
    modifier: Modifier = Modifier,
    acceptingInvitationId: String? = null,
    failedInvitationId: String? = null,
    enabled: Boolean = true,
) {
    Column(modifier = modifier.fillMaxSize().padding(24.dp)) {
        Text(
            text = stringResource(R.string.onboarding_join_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Text(
            text = stringResource(R.string.business_invites_sign_in_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 16.dp),
        )
        LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(invitations, key = { it.memberId }) { invitation ->
                val invitedAs = stringResource(R.string.onboarding_join_invited_as, invitation.displayName)
                SamarohCard(modifier = Modifier.testTag(INVITATION_CARD_TEST_TAG)) {
                    Text(text = invitation.businessName ?: invitedAs, style = MaterialTheme.typography.titleLarge)
                    if (invitation.businessName != null) {
                        Text(
                            text = invitedAs,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (invitation.memberId == failedInvitationId) {
                        Text(
                            text = stringResource(R.string.onboarding_join_accept_failed),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Button(
                        onClick = { onAccept(invitation) },
                        enabled = enabled && acceptingInvitationId == null,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                if (invitation.memberId ==
                                    acceptingInvitationId
                                ) {
                                    R.string.common_state_loading
                                } else {
                                    R.string.onboarding_join_accept
                                },
                            ),
                        )
                    }
                }
            }
        }
        OutlinedButton(
            onClick = onNotNow,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).defaultMinSize(minHeight = 48.dp),
        ) {
            Text(stringResource(R.string.business_invites_not_now))
        }
        TextButton(
            onClick = onCheckAgain,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
        ) {
            Text(stringResource(R.string.onboarding_join_refresh))
        }
    }
}
