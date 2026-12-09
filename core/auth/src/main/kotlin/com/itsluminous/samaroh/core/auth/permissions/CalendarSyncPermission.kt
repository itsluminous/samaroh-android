package com.itsluminous.samaroh.core.auth.permissions

import com.itsluminous.samaroh.core.model.MemberPermissions

/**
 * Whether this account may run Google Calendar sync for a business (ADR-120): turn the
 * toggle on or off, and let this device push the business's bookings to the account's own
 * Google Calendar. Needs `settings.gcal_sync` (the product permission) AND
 * `settings.manage_business`, because every enable/disable and the calendar registration
 * (`business_settings.gcal_calendar_id`, ADR-048) are `business_settings` writes, which RLS
 * allows only with `manage_business` (shared `002_rls.sql`). Owners hold both
 * ([PermissionMatrix.fullAccess]). Anyone else (a viewer of a business whose owner turned
 * sync on) must not create calendars in their own Google account or queue writes the
 * server rejects.
 */
fun MemberPermissions.mayRunCalendarSync(): Boolean = settings.gcalSync && settings.manageBusiness
