package com.itsluminous.samaroh.core.data.session

import com.itsluminous.samaroh.core.model.Business
import kotlinx.coroutines.flow.Flow

/*
 * Active-business + current-user session contract — ADDITIVE Wave-1 integration seam
 * (docs/decisions.md ADR-017). Every feature previously carried its own "which business /
 * which user" assumption (booking's actor provider, expenses' session defaults, the
 * inventory and menu first-business lookups); this contract unifies them behind one pair
 * of flows implemented in `core:auth` on top of `SessionHolder`.
 *
 * Signed-out / offline default: OWNER semantics on the local businesses — the app is fully
 * usable before sign-in. Since ADR-113 an account may hold several businesses; the
 * active one is resolved within the usable set (see [ActiveBusinessSelector]).
 */

/**
 * The business all tabs operate on; emits null before onboarding creates one. Since
 * ADR-113 it is the remembered choice when that business is still usable, else the
 * deterministic default (owned first, then by name) of [ActiveBusinessSelector.usableBusinesses].
 * When that set is empty but live local businesses exist, it emits the first one by name
 * (the pre-ADR-113 pick, NOT usable — the permission gates decide what it shows).
 */
interface ActiveBusinessProvider {
    val activeBusiness: Flow<Business?>
}

/** One business the current user may operate on (ADR-113). */
data class BusinessChoice(
    val business: Business,
    /** True when the user owns it; always true with no account (device-local owner mode). */
    val isOwner: Boolean,
)

/**
 * Multi-business selection seam — ADDITIVE (docs/decisions.md ADR-113). Implemented by the
 * same `core:auth` provider as [ActiveBusinessProvider], so the two never disagree.
 */
interface ActiveBusinessSelector {
    /**
     * Live businesses the user may use: owned, or an ACTIVE membership (pending and revoked
     * excluded). With no account on this device: every live local business except
     * invite-only ones. Ordered owned first, then by name (case-insensitive), then id —
     * the default order.
     */
    val usableBusinesses: Flow<List<BusinessChoice>>

    /**
     * Remembers [businessId] as the active business (device-local, wiped at sign-out).
     * Returns false and changes nothing when it is not in [usableBusinesses].
     */
    suspend fun select(businessId: String): Boolean
}

/** The acting user. Emits null while signed out — consumers fall back to owner-mode (§3). */
interface CurrentUserProvider {
    /** Auth user id of the signed-in user, or null when signed out. */
    val currentUserId: Flow<String?>
}
