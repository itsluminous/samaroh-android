package com.itsluminous.samaroh.core.data.navigation

import com.itsluminous.samaroh.core.model.MemberPermissions

/**
 * Module ids of the bottom-bar tabs in canonical order (ADR-087/119). They equal the
 * feature graphs' tab routes (`booking`, `expenses`, …; the app tests the equality) and the
 * web's module ids, and they are the values stored by [TabChoice] on the device.
 */
object NavModuleIds {
    const val BOOKING = "booking"
    const val EXPENSES = "expenses"
    const val INVENTORY = "inventory"
    const val NOTES = "notes"
    const val FILES = "files"

    val all: List<String> = listOf(BOOKING, EXPENSES, INVENTORY, NOTES, FILES)

    /**
     * The modules a member with [permissions] may open (§3 tab-level gate, hide-not-grey);
     * owners open all. May be empty.
     */
    fun permitted(
        isOwner: Boolean,
        permissions: MemberPermissions,
    ): List<String> =
        buildList {
            if (isOwner || permissions.booking.view) add(BOOKING)
            if (isOwner || permissions.expenses.view) add(EXPENSES)
            if (isOwner || permissions.inventory.view) add(INVENTORY)
            if (isOwner || permissions.notes.view) add(NOTES)
            if (isOwner || permissions.files.view) add(FILES)
        }
}

/**
 * The member's device-only tab choice for one business (ADR-119): the modules they HID
 * (hidden, not enabled, so a module gained later shows by default) and the module the app
 * opens on. Values are raw stored strings; [TabChoiceRules] ignores unknown ones.
 */
data class TabChoice(
    val hidden: Set<String> = emptySet(),
    val landing: String? = null,
)

/**
 * The shell's tabs for one business: [permitted] (permissions; guards, deep links and
 * explicit destinations route by it), [shown] (the bar and the single-module rule) and
 * [landing] (where app start, sign-in, a business switch and onboarding land; null = Menu).
 */
data class NavTabs(
    val permitted: List<String>,
    val shown: List<String>,
    val landing: String?,
) {
    companion object {
        fun of(
            permitted: List<String>,
            choice: TabChoice,
        ): NavTabs {
            val shown = TabChoiceRules.shown(permitted, choice.hidden)
            return NavTabs(permitted, shown, TabChoiceRules.landing(shown, choice.landing))
        }
    }
}

/**
 * Pure rules of the tab choice (shared contract `docs/files-tab-design.md` §6 "Tab choice",
 * ADR-119). Same rules as the web.
 */
object TabChoiceRules {
    /** `permitted − hidden` in module order; all of [permitted] when that is empty (rule 1/3). */
    fun shown(
        permitted: List<String>,
        hidden: Set<String>,
    ): List<String> = permitted.filter { it !in hidden }.ifEmpty { permitted }

    /** The stored landing if shown, else the first shown module, else null (the Menu) (rule 5). */
    fun landing(
        shown: List<String>,
        stored: String?,
    ): String? = stored?.takeIf { it in shown } ?: shown.firstOrNull()

    /**
     * Ticks or unticks [module] on the Tabs page that [listed] the modules shown to the
     * member. Refused (returns [stored]) for a module that was not listed, or when it would
     * leave no tab ticked (rule 3: the last one stays on).
     */
    fun toggle(
        listed: List<String>,
        stored: TabChoice,
        module: String,
        show: Boolean,
    ): TabChoice {
        if (module !in listed) return stored
        val ticked = shown(listed, stored.hidden).toMutableSet()
        if (show) ticked += module else ticked -= module
        if (ticked.isEmpty()) return stored
        return write(listed, ticked, stored, pickedLanding = null)
    }

    /** Picks [module] as the landing; refused unless it is ticked (shown). */
    fun pickLanding(
        listed: List<String>,
        stored: TabChoice,
        module: String,
    ): TabChoice {
        val ticked = shown(listed, stored.hidden).toSet()
        if (module !in ticked) return stored
        return write(listed, ticked, stored, pickedLanding = module)
    }

    /**
     * What a save writes (rule 3): `hidden = (listed − ticked) ∪ (stored known ids not
     * listed)`, dropping unknown ids, so a choice made in the fallback state sticks and an
     * entry for a module the member cannot open now is kept for when it comes back. The
     * landing changes only when [pickedLanding] is given; an unknown one is dropped, one for a
     * listed module that ends up unticked is cleared, one for an unlisted module is kept.
     */
    fun write(
        listed: List<String>,
        ticked: Set<String>,
        stored: TabChoice,
        pickedLanding: String?,
    ): TabChoice {
        val known = NavModuleIds.all.toSet()
        val hidden =
            (listed.filter { it !in ticked } + stored.hidden.filter { it in known && it !in listed })
                .filter { it in known }
                .toSet()
        val landing =
            (pickedLanding ?: stored.landing)
                ?.takeIf { it in known }
                ?.takeUnless { it in listed && it !in ticked }
        return TabChoice(hidden = hidden, landing = landing)
    }
}
