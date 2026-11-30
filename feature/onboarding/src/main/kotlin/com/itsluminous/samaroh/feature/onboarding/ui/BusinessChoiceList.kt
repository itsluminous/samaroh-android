package com.itsluminous.samaroh.feature.onboarding.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.itsluminous.samaroh.core.auth.PendingInvitation
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.i18n.R
import java.text.BreakIterator

/** Test tag of every business row ([BusinessChoiceRow]) in the switcher and the picker. */
const val BUSINESS_ROW_TEST_TAG = "business_row"

/** Test tag of the Create new business row ([CreateBusinessRow]); always the last row. */
const val CREATE_BUSINESS_ROW_TEST_TAG = "business_create_row"

/**
 * One business of the switcher sheet and the first-sign-in picker (design Option B,
 * ADR-116): an initials avatar, the name (wraps, never clipped: long Devanagari names), the
 * role on a second line and, for the business open now, \"role · Current\", a check and a
 * tinted row. The current state is exposed as `selected` semantics, not read twice.
 *
 * [horizontalPadding] is the row's own inset: full-bleed rows (sheet content, picker) pass
 * the screen inset; rows inside an already padded slot pass 0.
 */
@Composable
fun BusinessChoiceRow(
    choice: BusinessChoice,
    current: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 24.dp,
) {
    val role =
        stringResource(if (choice.isOwner) R.string.menu_members_owner_badge else R.string.business_role_member)
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(BUSINESS_ROW_TEST_TAG)
                .background(if (current) colors.secondaryContainer else Color.Transparent)
                .selectable(selected = current, onClick = onClick, role = Role.Button)
                .defaultMinSize(minHeight = 64.dp)
                .padding(horizontal = horizontalPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .background(if (current) colors.primary else colors.primaryContainer, CircleShape)
                    .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = businessInitials(choice.business.name),
                style = MaterialTheme.typography.titleSmall,
                color = if (current) colors.onPrimary else colors.onPrimaryContainer,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = choice.business.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (current) colors.onSecondaryContainer else colors.onSurface,
            )
            Text(
                text = if (current) stringResource(R.string.business_switcher_role_current, role) else role,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
        if (current) {
            // Decorative: the row already carries `selected` semantics (not an icon-only control).
            Icon(imageVector = Icons.Filled.Check, contentDescription = null, tint = colors.onSecondaryContainer)
        }
    }
}

/** \"Create new business\" — always the LAST row of the switcher (pinned footer) and the picker. */
@Composable
fun CreateBusinessRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 24.dp,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(CREATE_BUSINESS_ROW_TEST_TAG)
                .clickable(onClick = onClick, role = Role.Button)
                .defaultMinSize(minHeight = 56.dp)
                .padding(horizontal = horizontalPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            // Decorative: the row's text names the action.
            Icon(imageVector = Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Text(
            text = stringResource(R.string.business_switcher_create),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Test tag of the Invitations section header ([InvitationsHeader]). */
const val INVITATIONS_HEADER_TEST_TAG = "invitations_header"

/** Test tag of every pending-invitation row ([InvitationRow]). */
const val INVITATION_ROW_TEST_TAG = "invitation_row"

/**
 * Header of the pending invitations (ADR-117): placed AFTER the businesses and BEFORE
 * Create new business, which stays last. Shown only when there are invitations.
 */
@Composable
fun InvitationsHeader(
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 24.dp,
) {
    Text(
        text = stringResource(R.string.business_invites_title),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(INVITATIONS_HEADER_TEST_TAG)
                .padding(start = horizontalPadding, end = horizontalPadding, top = 12.dp, bottom = 4.dp)
                .semantics { heading() },
    )
}

/**
 * One pending invitation (ADR-117; visual reference: design Option C's invitation row,
 * inside the Option B sheet): a mail icon, the business name and "Invited as …" on two
 * lines, and Accept & join. Without a business name, "Invited as …" alone (never the
 * invitee's own name twice). [failed]: the last accept of this row failed (shown in place
 * of the second line); [accepting]: its accept is running (the button reads Loading…).
 */
@Composable
fun InvitationRow(
    invitation: PendingInvitation,
    onAccept: () -> Unit,
    modifier: Modifier = Modifier,
    accepting: Boolean = false,
    failed: Boolean = false,
    enabled: Boolean = true,
    horizontalPadding: Dp = 24.dp,
) {
    val colors = MaterialTheme.colorScheme
    val invitedAs = stringResource(R.string.onboarding_join_invited_as, invitation.displayName)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(INVITATION_ROW_TEST_TAG)
                .defaultMinSize(minHeight = 64.dp)
                .padding(start = horizontalPadding, end = (horizontalPadding - 12.dp).coerceAtLeast(0.dp), top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            // Decorative: the row's text names the invitation.
            Icon(imageVector = Icons.Outlined.MailOutline, contentDescription = null, tint = colors.onSurfaceVariant)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = invitation.businessName ?: invitedAs,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurface,
            )
            when {
                failed ->
                    Text(
                        text = stringResource(R.string.onboarding_join_accept_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                invitation.businessName != null ->
                    Text(text = invitedAs, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
        TextButton(onClick = onAccept, enabled = enabled && !accepting) {
            Text(
                text = stringResource(if (accepting) R.string.common_state_loading else R.string.onboarding_join_accept),
            )
        }
    }
}

/**
 * Up to two initials for the avatar: the first user-perceived character (grapheme, so a
 * Devanagari consonant keeps its vowel sign) of the first two words. Blank → empty.
 */
fun businessInitials(name: String): String =
    name
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .take(2)
        .joinToString("") { firstGrapheme(it).uppercase() }

private fun firstGrapheme(word: String): String {
    val it = BreakIterator.getCharacterInstance()
    it.setText(word)
    val end = it.next()
    return if (end == BreakIterator.DONE) word else word.substring(0, end)
}
