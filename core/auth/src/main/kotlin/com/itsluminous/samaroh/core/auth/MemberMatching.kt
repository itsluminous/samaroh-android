package com.itsluminous.samaroh.core.auth

import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.MemberStatus

/**
 * The caller's own `business_members` row among [this] (one business's rows): the row with
 * the caller's user id, else a not-yet-claimed INVITED row (`user_id` null) addressed to
 * the caller's non-blank email — the same rule as the RLS policies (002/004: an active
 * member always has `user_id = auth.uid()`; the email path exists only for invites). A row
 * claimed by another user never matches by email, and a blank email matches nothing
 * (device-local owner rows carry `invited_email = ""`).
 * Shared by [DefaultPermissionGuard] and [SessionActiveBusinessProvider] (ADR-113) so the
 * usable set and the permission gates always agree.
 */
internal fun List<BusinessMember>.memberFor(session: Session): BusinessMember? =
    firstOrNull { it.userId == session.userId }
        ?: firstOrNull { member ->
            member.userId == null &&
                member.status == MemberStatus.INVITED &&
                session.email.isNotBlank() &&
                member.invitedEmail.equals(session.email, ignoreCase = true)
        }
