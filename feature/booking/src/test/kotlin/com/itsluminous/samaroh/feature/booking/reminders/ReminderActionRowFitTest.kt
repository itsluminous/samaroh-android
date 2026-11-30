package com.itsluminous.samaroh.feature.booking.reminders

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The full-screen reminder's Dismiss / Snooze / View row at large font scales on a narrow
 * phone: every label stays on ONE line, all three share one font size, and the buttons
 * are equally wide in one row (the owner's report: at big fonts the last button got the
 * leftover width and its label wrapped onto three lines).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ReminderActionRowFitTest {
    @get:Rule
    val compose = createComposeRule()

    private fun string(id: Int): String = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    private fun setRow(
        width: Dp,
        fontScale: Float,
        showSnooze: Boolean = true,
    ) {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                SamarohTheme {
                    Box(Modifier.width(width)) {
                        ReminderActionRow(showSnooze = showSnooze, onDismiss = {}, onSnooze = {}, onView = {})
                    }
                }
            }
        }
    }

    private fun label(id: Int): SemanticsNodeInteraction = compose.onNodeWithText(string(id), useUnmergedTree = true)

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    private fun assertOneRowOfEqualSingleLineButtons(
        width: Dp,
        fontScale: Float,
    ) {
        setRow(width, fontScale)
        val labels = listOf(R.string.booking_reminder_dismiss, R.string.booking_reminder_snooze, R.string.booking_reminder_view)
        val layouts = labels.map { label(it).layout() }
        // label → (lines, clipped) — every label one line and fully visible.
        // (TextAlign.Center lays the paragraph out at the slot width, so "clipped" compares the
        // text's own width with its slot rather than didOverflowWidth.)
        val actual =
            labels.indices.associate {
                val l = layouts[it]
                string(labels[it]) to
                    (
                        l.lineCount to
                            (l.isLineEllipsized(0) || l.multiParagraph.intrinsics.maxIntrinsicWidth > l.layoutInput.constraints.maxWidth)
                    )
            }
        assertWithMessage("label → (lines, clipped) @ fontScale $fontScale, $width")
            .that(actual)
            .isEqualTo(labels.associate { string(it) to (1 to false) })
        // One shared text size across the row.
        assertThat(layouts.map { it.layoutInput.style.fontSize }.distinct()).hasSize(1)
        val buttons =
            listOf(REMINDER_ACTION_DISMISS_TAG, REMINDER_ACTION_SNOOZE_TAG, REMINDER_ACTION_VIEW_TAG)
                .map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
        // One row: same top, same height; equal widths (±1dp rounding); inside the box.
        assertThat(buttons.map { it.top.value }.distinct()).hasSize(1)
        assertThat(buttons.map { it.height.value }.distinct()).hasSize(1)
        val widths = buttons.map { it.width.value }
        assertThat(widths.max() - widths.min()).isAtMost(1f)
        assertThat(buttons.last().right.value).isAtMost(width.value)
    }

    // Row widths are the popup's content width: phone width minus its 2 × 16dp side padding.

    @Test
    fun `fontScale 1_3 on a 360dp phone`() = assertOneRowOfEqualSingleLineButtons(328.dp, 1.3f)

    @Test
    fun `fontScale 1_5 on a 360dp phone`() = assertOneRowOfEqualSingleLineButtons(328.dp, 1.5f)

    @Test
    fun `fontScale 2_0 on a 360dp phone`() = assertOneRowOfEqualSingleLineButtons(328.dp, 2.0f)

    /** Largest font + Display size "larger" on a 411dp phone ≈ 316dp wide. */
    @Test
    fun `fontScale 2_0 on a 316dp screen`() = assertOneRowOfEqualSingleLineButtons(284.dp, 2.0f)

    /** Below the readable floor the buttons stack full-width at full size instead of truncating. */
    @Test
    fun `labels that cannot fit even at the floor stack instead of truncating`() {
        setRow(160.dp, 2.0f)
        val buttons =
            listOf(REMINDER_ACTION_DISMISS_TAG, REMINDER_ACTION_SNOOZE_TAG, REMINDER_ACTION_VIEW_TAG)
                .map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
        assertThat(buttons.map { it.left.value }.distinct()).hasSize(1)
        assertThat(buttons.zipWithNext().all { (a, b) -> b.top >= a.bottom }).isTrue()
        val layout = label(R.string.booking_reminder_view).layout()
        assertThat(layout.isLineEllipsized(layout.lineCount - 1)).isFalse()
    }

    @Test
    fun `default font keeps the full label size`() {
        var themeSize = 0f
        compose.setContent {
            SamarohTheme {
                themeSize = MaterialTheme.typography.labelLarge.fontSize.value
                Box(Modifier.width(360.dp)) {
                    ReminderActionRow(showSnooze = true, onDismiss = {}, onSnooze = {}, onView = {})
                }
            }
        }
        val layout = label(R.string.booking_reminder_dismiss).layout()
        assertThat(layout.layoutInput.style.fontSize.value).isEqualTo(themeSize)
    }

    @Test
    fun `without Snooze the two buttons still share one line`() {
        setRow(284.dp, 2.0f, showSnooze = false)
        assertThat(label(R.string.booking_reminder_dismiss).layout().lineCount).isEqualTo(1)
        assertThat(label(R.string.booking_reminder_view).layout().lineCount).isEqualTo(1)
    }
}

@Config(qualifiers = "en-w411dp-h891dp-xhdpi")
class ReminderActionRowFitEnTest : ReminderActionRowFitTest()

@Config(qualifiers = "hi-w411dp-h891dp-xhdpi")
class ReminderActionRowFitHiTest : ReminderActionRowFitTest()

@Config(qualifiers = "b+hi+Latn-w411dp-h891dp-xhdpi")
class ReminderActionRowFitHiLatnTest : ReminderActionRowFitTest()
