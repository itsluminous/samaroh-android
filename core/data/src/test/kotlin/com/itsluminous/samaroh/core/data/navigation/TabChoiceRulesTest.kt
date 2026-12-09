package com.itsluminous.samaroh.core.data.navigation

import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.BOOKING
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.EXPENSES
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.FILES
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.INVENTORY
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds.NOTES
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.ExpensesPermissions
import com.itsluminous.samaroh.core.model.MemberPermissions
import org.junit.Test

/** The tab-choice rules (ADR-119, shared §6 "Tab choice"). */
class TabChoiceRulesTest {
    private val all = NavModuleIds.all

    @Test
    fun `permitted follows view permissions and owners see every module`() {
        val member =
            MemberPermissions(
                booking = BookingPermissions(view = true),
                expenses = ExpensesPermissions(view = true),
            )

        assertThat(NavModuleIds.permitted(isOwner = false, permissions = member)).containsExactly(BOOKING, EXPENSES).inOrder()
        assertThat(NavModuleIds.permitted(isOwner = true, permissions = MemberPermissions())).isEqualTo(all)
        assertThat(NavModuleIds.permitted(isOwner = false, permissions = MemberPermissions())).isEmpty()
    }

    @Test
    fun `shown is permitted minus hidden in module order`() {
        assertThat(TabChoiceRules.shown(all, setOf(INVENTORY, NOTES))).containsExactly(BOOKING, EXPENSES, FILES).inOrder()
    }

    @Test
    fun `permissions win over the stored choice`() {
        // Files was never hidden but is not permitted: it never shows.
        val tabs = NavTabs.of(listOf(BOOKING, EXPENSES), TabChoice(hidden = setOf(BOOKING)))

        assertThat(tabs.shown).containsExactly(EXPENSES)
        assertThat(tabs.permitted).containsExactly(BOOKING, EXPENSES).inOrder()
    }

    @Test
    fun `a choice that hides every permitted module shows them all`() {
        val tabs = NavTabs.of(listOf(BOOKING, EXPENSES), TabChoice(hidden = setOf(BOOKING, EXPENSES)))

        assertThat(tabs.shown).containsExactly(BOOKING, EXPENSES).inOrder()
        assertThat(tabs.landing).isEqualTo(BOOKING)
    }

    @Test
    fun `a module gained later shows by default`() {
        val stored = TabChoice(hidden = setOf(INVENTORY))

        assertThat(NavTabs.of(listOf(BOOKING, NOTES), stored).shown).containsExactly(BOOKING, NOTES).inOrder()
    }

    @Test
    fun `landing is the stored one when shown, else the first shown, else the Menu`() {
        assertThat(TabChoiceRules.landing(listOf(BOOKING, EXPENSES), EXPENSES)).isEqualTo(EXPENSES)
        assertThat(TabChoiceRules.landing(listOf(BOOKING, EXPENSES), INVENTORY)).isEqualTo(BOOKING)
        assertThat(TabChoiceRules.landing(listOf(BOOKING, EXPENSES), "bogus")).isEqualTo(BOOKING)
        assertThat(TabChoiceRules.landing(emptyList(), EXPENSES)).isNull()
    }

    @Test
    fun `the last ticked tab cannot be unticked`() {
        val stored = TabChoice(hidden = setOf(BOOKING, INVENTORY, NOTES, FILES))

        assertThat(TabChoiceRules.toggle(all, stored, EXPENSES, show = false)).isEqualTo(stored)
    }

    @Test
    fun `an untick in the fallback state sticks`() {
        // Everything hidden → all show; unticking Booking writes a fresh set, not stored + Booking.
        val listed = listOf(BOOKING, EXPENSES)
        val stored = TabChoice(hidden = setOf(BOOKING, EXPENSES))

        val next = TabChoiceRules.toggle(listed, stored, BOOKING, show = false)

        assertThat(next.hidden).containsExactly(BOOKING)
        assertThat(NavTabs.of(listed, next).shown).containsExactly(EXPENSES)
    }

    @Test
    fun `an entry for a module that is not listed is kept, unknown ids are dropped`() {
        val listed = listOf(BOOKING, EXPENSES)
        val stored = TabChoice(hidden = setOf(FILES, "sixth"))

        val next = TabChoiceRules.toggle(listed, stored, BOOKING, show = false)

        assertThat(next.hidden).containsExactly(BOOKING, FILES)
    }

    @Test
    fun `a module that is not listed cannot be toggled`() {
        val stored = TabChoice()

        assertThat(TabChoiceRules.toggle(listOf(BOOKING, EXPENSES), stored, FILES, show = false)).isEqualTo(stored)
    }

    @Test
    fun `hiding the landing module clears it`() {
        val stored = TabChoice(landing = EXPENSES)

        val next = TabChoiceRules.toggle(all, stored, EXPENSES, show = false)

        assertThat(next.landing).isNull()
        assertThat(next.hidden).containsExactly(EXPENSES)
    }

    @Test
    fun `a landing for a module that is not listed is kept`() {
        val stored = TabChoice(landing = FILES)

        val next = TabChoiceRules.toggle(listOf(BOOKING, EXPENSES, INVENTORY), stored, INVENTORY, show = false)

        assertThat(next.landing).isEqualTo(FILES)
    }

    @Test
    fun `picking a landing stores it, but only among ticked tabs`() {
        val stored = TabChoice(hidden = setOf(INVENTORY))

        assertThat(TabChoiceRules.pickLanding(all, stored, EXPENSES)).isEqualTo(TabChoice(hidden = setOf(INVENTORY), landing = EXPENSES))
        assertThat(TabChoiceRules.pickLanding(all, stored, INVENTORY)).isEqualTo(stored)
    }

    @Test
    fun `an unknown stored landing is dropped on write`() {
        val next = TabChoiceRules.toggle(all, TabChoice(landing = "sixth"), NOTES, show = false)

        assertThat(next.landing).isNull()
    }

    @Test
    fun `re-showing a hidden tab removes it from hidden`() {
        val next = TabChoiceRules.toggle(all, TabChoice(hidden = setOf(NOTES, FILES)), NOTES, show = true)

        assertThat(next.hidden).containsExactly(FILES)
    }
}
