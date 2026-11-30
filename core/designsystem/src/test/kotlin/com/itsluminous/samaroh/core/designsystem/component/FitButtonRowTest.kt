package com.itsluminous.samaroh.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.width
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** [fitFontScale] / [fitCellBudgetPx] / [packedRowWidthPx] / [fitFloorSp] arithmetic, and the [FitButtonRow] layout contract. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class FitButtonRowTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `labels that already fit keep scale 1`() {
        assertThat(fitFontScale(availablePx = 100, minScale = 0.5f) { s -> (100 * s).toInt() }).isEqualTo(1f)
    }

    @Test
    fun `shrinks to the largest step that fits`() {
        // 200px wide at 1×, 120px available → 0.60 fits exactly.
        val scale = fitFontScale(availablePx = 120, minScale = 0.5f) { s -> (200 * s).toInt() }
        assertThat(scale).isWithin(1e-4f).of(0.6f)
    }

    @Test
    fun `steps below the proportional guess when hinting makes it too wide`() {
        // Width grows a few px faster than linear: the guess 0.60 measures 124px → steps to 0.58.
        val scale = fitFontScale(availablePx = 120, minScale = 0.5f) { s -> (200 * s).toInt() + if (s > 0.59f) 4 else 0 }
        assertThat(scale).isWithin(1e-4f).of(0.58f)
    }

    @Test
    fun `returns null when even the floor does not fit`() {
        assertThat(fitFontScale(availablePx = 80, minScale = 0.5f) { s -> (200 * s).toInt() }).isNull()
    }

    @Test
    fun `the floor itself is accepted`() {
        assertThat(fitFontScale(availablePx = 100, minScale = 0.5f) { s -> (200 * s).toInt() }).isWithin(1e-4f).of(0.5f)
    }

    private fun geometry(count: Int) = FitGeometry(spacingPx = 8, paddingPx = 16, extraPx = List(count) { 0 }, minButtonPx = 58)

    @Test
    fun `cell budget subtracts spacing, padding and a 1px rounding guard`() {
        // (300 - 2×8) / 3 = 94; minus 2×8 padding and 1px → 77.
        assertThat(fitCellBudgetPx(rowWidthPx = 300, geometry = geometry(3))).isEqualTo(77)
        assertThat(fitCellBudgetPx(rowWidthPx = 10, geometry = geometry(3))).isEqualTo(0)
    }

    @Test
    fun `packed width counts padding, extras, gaps and the M3 min button width`() {
        val g = FitGeometry(spacingPx = 8, paddingPx = 16, extraPx = listOf(24, 0), minButtonPx = 58)
        // (100 + 24 + 16) + max(20 + 16, 58) + 8 = 140 + 58 + 8.
        assertThat(packedRowWidthPx(listOf(100, 20), g)).isEqualTo(206)
    }

    private fun setRow(
        width: Dp,
        fontScale: Float,
        labels: List<String>,
        equalWidth: Boolean = true,
    ) {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                SamarohTheme {
                    Box(Modifier.width(width)) {
                        FitButtonRow(
                            equalWidth = equalWidth,
                            alignment = Alignment.End,
                            buttons =
                                labels.mapIndexed { i, text ->
                                    FitButton(text) { m, padding, label ->
                                        if (i == labels.lastIndex) {
                                            Button(onClick = {}, contentPadding = padding, modifier = m.testTag("b$i")) { label() }
                                        } else {
                                            OutlinedButton(onClick = {}, contentPadding = padding, modifier = m.testTag("b$i")) { label() }
                                        }
                                    }
                                },
                        )
                    }
                }
            }
        }
    }

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    @Test
    fun `a long label shrinks every label to one shared size in one row`() {
        val labels = listOf("Go", "Later", "View booking")
        setRow(400.dp, 1.3f, labels)
        val layouts = labels.map { compose.onNodeWithText(it, useUnmergedTree = true).layout() }
        assertThat(layouts.map { it.lineCount }).containsExactly(1, 1, 1)
        assertThat(layouts.map { it.layoutInput.style.fontSize }.distinct()).hasSize(1)
        assertThat(
            layouts
                .first()
                .layoutInput.style.fontSize.value,
        ).isLessThan(16f)
        val bounds = labels.indices.map { compose.onNodeWithTag("b$it").getUnclippedBoundsInRoot() }
        assertThat(bounds.map { it.top }.distinct()).hasSize(1)
        assertThat(bounds.map { it.width.value }.let { it.max() - it.min() }).isAtMost(1f)
    }

    @Test
    fun `never shrinks below the 14sp-at-default-font floor`() {
        // fontScale 1: floor 14sp of a 16sp label = 0.875; a label needing more shrink stacks.
        val labels = listOf("Go", "A label far too long to fit any cell")
        setRow(300.dp, 1.0f, labels)
        val layout = compose.onNodeWithText(labels.last(), useUnmergedTree = true).layout()
        assertThat(layout.layoutInput.style.fontSize.value).isEqualTo(16f)
        val bounds = labels.indices.map { compose.onNodeWithTag("b$it").getUnclippedBoundsInRoot() }
        assertThat(bounds[1].top).isAtLeast(bounds[0].bottom)
    }

    @Test
    fun `packed buttons keep their own widths, end-aligned, and shrink together to share one line`() {
        val labels = listOf("Cancel", "Save the note now")
        setRow(260.dp, 2.0f, labels, equalWidth = false)
        val layouts = labels.map { compose.onNodeWithText(it, useUnmergedTree = true).layout() }
        assertThat(layouts.map { it.lineCount }).containsExactly(1, 1)
        assertThat(layouts.map { it.layoutInput.style.fontSize }.distinct()).hasSize(1)
        val bounds = labels.indices.map { compose.onNodeWithTag("b$it").getUnclippedBoundsInRoot() }
        assertThat(bounds[0].top).isEqualTo(bounds[1].top)
        assertThat(bounds[1].right.value).isWithin(1f).of(260f)
        assertThat(bounds[1].width.value).isGreaterThan(bounds[0].width.value)
    }

    @Test
    fun `floor is 14sp at and below default font and the sp rendering as 14dp above it`() {
        assertThat(fitFloorSp(14.dp, Density(2f, fontScale = 1f))).isWithin(1e-3f).of(14f)
        // Smaller font: the floor follows the user's choice down (14sp = 11.9dp at 0.85).
        assertThat(fitFloorSp(14.dp, Density(2f, fontScale = 0.85f))).isWithin(1e-3f).of(14f)
        // Linear 2× scale: 7sp renders as 14dp.
        assertThat(fitFloorSp(14.dp, Density(2f, fontScale = 2f))).isWithin(1e-3f).of(7f)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
    fun `under the real API 34 font curve the floor still renders as 14dp`() {
        RuntimeEnvironment.setFontScale(1.3f)
        var fontScale = 0f
        var floorDp = 0f
        var labelDp = 0f
        compose.setContent {
            val d = LocalDensity.current
            fontScale = d.fontScale
            // A 16sp label shrunk to its floor scale renders as 14dp.
            val minScale = fitFloorSp(14.dp, d) / 16f
            floorDp = with(d) { (16f * minScale).sp.toDp().value }
            labelDp = with(d) { 16.sp.toDp().value }
        }
        compose.waitForIdle()
        assertThat(fontScale).isWithin(1e-3f).of(1.3f)
        // The curve is non-linear here: 16sp at 1.3× renders under the linear 20.8dp, so a
        // ratio of px sizes would misplace the floor.
        assertThat(labelDp).isGreaterThan(16f)
        assertThat(labelDp).isLessThan(20.8f - 0.1f)
        assertThat(floorDp).isWithin(0.05f).of(14f)
    }

    @Test
    fun `the off-grid floor itself is tried before stacking`() {
        // Fits only at <= 0.45 (fixed 8px above it); the grid guess 0.42 is already under the floor.
        val scale = fitFontScale(availablePx = 90, minScale = 0.45f) { s -> (200 * s).toInt() + if (s > 0.451f) 8 else 0 }
        assertThat(scale).isWithin(1e-4f).of(0.45f)
    }
}
