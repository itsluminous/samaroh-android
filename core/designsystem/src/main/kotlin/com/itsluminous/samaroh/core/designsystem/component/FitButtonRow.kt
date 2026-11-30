package com.itsluminous.samaroh.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor

/**
 * One button of a [FitButtonRow]: its [label] (measured by the row) and how to draw the
 * button. [content] receives the modifier, content padding and label composable it MUST
 * pass on — `{ modifier, padding, label -> OutlinedButton(onClick, modifier, contentPadding = padding) { label() } }` —
 * so the row controls every button's width and label size. [extraWidth] is the width of
 * anything the button draws beside the label (e.g. a 24dp leading icon).
 */
class FitButton(
    val label: String,
    val extraWidth: Dp = 0.dp,
    val content: @Composable (modifier: Modifier, contentPadding: PaddingValues, label: @Composable () -> Unit) -> Unit,
)

object FitButtonRowDefaults {
    /**
     * Horizontal padding inside each EQUAL-WIDTH button: a third of the M3 default (24dp).
     * Labels are centred in equal cells, so this only shows when a label nears its cell
     * edge — where every dp of label room saves shrinking.
     */
    val ContentPadding: PaddingValues = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

    /** Gap between buttons (the M3 8dp button spacing). */
    val Spacing: Dp = 8.dp

    /**
     * Readable floor for shrunk labels: 14sp at DEFAULT font — the stock Material button
     * label size. Above default font it is a size the font scale does not grow (resolved
     * through the platform's non-linear sp → px curve), so at the largest system font a
     * row can still shrink far enough to stay one row while never drawing a label smaller
     * than a standard button at normal font. Below default font it scales down with the
     * user's choice (14sp), so a "small" font can still shrink instead of stacking.
     * Trade-off: at large font scales a shrunk label can be well below the user's chosen
     * size (the owner asked for contraction over wrapping); the floor bounds it.
     */
    val MinTextSize: Dp = 14.dp
}

/**
 * A row of 2+ side-by-side buttons whose labels stay on ONE line: when the labels do not
 * fit, every label shrinks to the SAME smaller size (step [FIT_SCALE_STEP], never below
 * [minTextSize]), so a big system font or a long Hindi label never wraps one button while
 * its neighbours sit on one line. If even the floor does not fit, the buttons stack in a
 * column at the full size instead of truncating — an action label must stay readable.
 *
 * - [equalWidth] `true` (default): the buttons split the row into equal cells (a bar of
 *   peer actions); the widest label must fit its cell.
 * - [equalWidth] `false`: the buttons keep their own widths, packed with [alignment] (e.g.
 *   end-aligned dialog actions); all of them together must fit the row.
 *
 * [textStyle] must be the style the buttons render their labels in (M3 buttons use
 * `labelLarge`); [buttonModifier] is applied to every button (e.g. a bar's min height).
 * [minTextSize] is read as the RENDERED size of the floor at/above default font (a dp
 * value the font scale does not grow) and as sp below default font — see [fitFloorSp].
 */
@Composable
fun FitButtonRow(
    buttons: List<FitButton>,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
    spacing: Dp = FitButtonRowDefaults.Spacing,
    contentPadding: PaddingValues = FitButtonRowDefaults.ContentPadding,
    buttonModifier: Modifier = Modifier,
    equalWidth: Boolean = true,
    alignment: Alignment.Horizontal = Alignment.Start,
    minTextSize: Dp = FitButtonRowDefaults.MinTextSize,
) {
    if (buttons.isEmpty()) return
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val labels = buttons.map { it.label }
        val bounded = constraints.hasBoundedWidth && textStyle.fontSize.isSp
        val rowWidthPx = constraints.maxWidth
        val geometry =
            with(density) {
                FitGeometry(
                    spacingPx = spacing.roundToPx(),
                    paddingPx =
                        (contentPadding.calculateStartPadding(layoutDirection) + contentPadding.calculateEndPadding(layoutDirection))
                            .roundToPx(),
                    extraPx = buttons.map { it.extraWidth.roundToPx() },
                    minButtonPx = ButtonDefaults.MinWidth.roundToPx(),
                )
            }
        // The floor in sp — the label's own unit, so the ratio stays right under API 34+'s
        // non-linear font scaling — as a fraction of the label size; never above 1, so a
        // label already at/below the floor never grows.
        val minScale =
            if (bounded) (fitFloorSp(minTextSize, density) / textStyle.fontSize.value).coerceAtMost(1f) else 1f
        val scale =
            remember(labels, rowWidthPx, geometry, equalWidth, textStyle, density, fontFamilyResolver, minScale) {
                if (!bounded) {
                    1f
                } else {
                    val widthsAt = { s: Float ->
                        labels.map { label ->
                            measurer
                                .measure(label, style = textStyle.copy(fontSize = textStyle.fontSize * s), maxLines = 1, softWrap = false)
                                .size.width
                        }
                    }
                    if (equalWidth) {
                        val budget = fitCellBudgetPx(rowWidthPx, geometry)
                        fitFontScale(budget, minScale) { s -> widthsAt(s).zip(geometry.extraPx).maxOf { (w, extra) -> w + extra } }
                    } else {
                        fitFontScale(rowWidthPx - 1, minScale) { s -> packedRowWidthPx(widthsAt(s), geometry) }
                    }
                }
            }
        if (scale != null) {
            val fitted = textStyle.copy(fontSize = textStyle.fontSize * scale)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing, if (equalWidth) Alignment.Start else alignment),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                buttons.forEach { button ->
                    val cell = if (equalWidth) Modifier.weight(1f) else Modifier
                    button.content(cell.then(buttonModifier), contentPadding) {
                        FitLabel(button.label, fitted, singleLine = true)
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing),
                horizontalAlignment = alignment,
            ) {
                buttons.forEach { button ->
                    val cell = if (equalWidth) Modifier.fillMaxWidth() else Modifier
                    button.content(cell.then(buttonModifier), contentPadding) {
                        FitLabel(button.label, textStyle, singleLine = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun FitLabel(
    text: String,
    style: TextStyle,
    singleLine: Boolean,
) {
    Text(
        text = text,
        style = style,
        textAlign = TextAlign.Center,
        maxLines = if (singleLine) 1 else Int.MAX_VALUE,
        softWrap = !singleLine,
        overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip,
    )
}

/**
 * [minTextSize] as an sp value: at/above default font the sp that renders as [minTextSize]
 * (Density's dp → sp maps through the non-linear font scale curve); below default font
 * [minTextSize]'s value in sp, i.e. 14dp × the user's smaller scale.
 */
internal fun fitFloorSp(
    minTextSize: Dp,
    density: Density,
): Float = if (density.fontScale >= 1f) with(density) { minTextSize.toSp().value } else minTextSize.value

/** Pixel geometry of a [FitButtonRow]: gap, per-button horizontal padding, extras, M3 min width. */
internal data class FitGeometry(
    val spacingPx: Int,
    val paddingPx: Int,
    val extraPx: List<Int>,
    val minButtonPx: Int,
)

/**
 * Width (px) a label (plus its button's extra content) may take inside one of the equal
 * cells across [rowWidthPx]: the cell minus the button's horizontal padding, minus 1px so
 * layout rounding of the weighted cells can never clip a label that measured as fitting.
 */
internal fun fitCellBudgetPx(
    rowWidthPx: Int,
    geometry: FitGeometry,
): Int {
    val count = geometry.extraPx.size
    return ((rowWidthPx - geometry.spacingPx * (count - 1)) / count - geometry.paddingPx - 1).coerceAtLeast(0)
}

/** Total width (px) of packed buttons with label widths [labelWidthsPx]: each at least the M3 min width, plus gaps. */
internal fun packedRowWidthPx(
    labelWidthsPx: List<Int>,
    geometry: FitGeometry,
): Int =
    labelWidthsPx.indices.sumOf { i ->
        maxOf(labelWidthsPx[i] + geometry.extraPx[i] + geometry.paddingPx, geometry.minButtonPx)
    } + geometry.spacingPx * (labelWidthsPx.size - 1)

/** Step between candidate scales when shrinking. */
internal const val FIT_SCALE_STEP = 0.02f

/**
 * The largest font scale in [[minScale], 1] at which [requiredAt] (the px a layout needs at
 * a scale) fits [availablePx], or `null` when even [minScale] does not fit. Starts from the
 * proportional guess and steps down by [FIT_SCALE_STEP], so it measures a handful of times
 * rather than every step.
 */
internal fun fitFontScale(
    availablePx: Int,
    minScale: Float,
    requiredAt: (Float) -> Int,
): Float? {
    val full = requiredAt(1f)
    if (full <= availablePx) return 1f
    if (availablePx <= 0 || full <= 0) return null
    // Width grows ~linearly with font size; start at the proportional guess (an overestimate
    // when part of the width is fixed padding, so stepping down converges), snapped down to
    // the step grid, then correct for hinting/kerning by stepping down.
    var scale = floor((availablePx.toFloat() / full) / FIT_SCALE_STEP + 1e-4f) * FIT_SCALE_STEP
    scale = scale.coerceAtMost(1f - FIT_SCALE_STEP)
    while (scale >= minScale - 1e-4f) {
        if (requiredAt(scale) <= availablePx) return scale
        scale -= FIT_SCALE_STEP
    }
    // The floor itself is off the step grid: try it once before giving up.
    return if (minScale < 1f && requiredAt(minScale) <= availablePx) minScale else null
}
