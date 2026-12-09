package dev.infusion.tv.ui.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp

internal fun fittedIdentityTitleStyle(
    measurer: TextMeasurer,
    title: String,
    baseStyle: TextStyle,
    maxWidth: Dp,
    maxHeight: Dp,
    maxLines: Int,
    density: Density,
): TextStyle {
    val fontSize = baseStyle.fontSize
    val lineHeight = baseStyle.lineHeight

    if (!fontSize.isSp || !lineHeight.isSp) return baseStyle
    val widthPx = with(density) { maxWidth.roundToPx() }
    val heightPx = with(density) { maxHeight.roundToPx() }
    val baseLineHeightPx = with(density) { lineHeight.toPx() }
    if (widthPx <= 0 || heightPx <= 0 || baseLineHeightPx <= 0f) return baseStyle

    fun styleAt(scale: Float): TextStyle = baseStyle.copy(
        fontSize = fontSize * scale,
        lineHeight = lineHeight * scale,
    )

    fun fitsAt(scale: Float): Boolean {
        val layout = measurer.measure(
            text = title,
            style = styleAt(scale),
            overflow = TextOverflow.Ellipsis,
            maxLines = maxLines,
            constraints = Constraints(maxWidth = widthPx, maxHeight = heightPx),
        )
        return !layout.hasVisualOverflow &&
            layout.size.width <= widthPx &&
            layout.size.height <= heightPx
    }

    val scale = largestFittingIdentityTitleScale(
        floorScale = IdentityTitleFloorScale,

        ceilingScale = heightPx / baseLineHeightPx,
        iterations = IdentityTitleFitIterations,
        fitsAt = ::fitsAt,
    ) ?: return baseStyle
    return styleAt(scale)
}

internal fun largestFittingIdentityTitleScale(
    floorScale: Float,
    ceilingScale: Float,
    iterations: Int,
    fitsAt: (Float) -> Boolean,
): Float? {
    if (ceilingScale <= floorScale) return null

    if (fitsAt(ceilingScale)) return ceilingScale

    if (!fitsAt(floorScale)) return null
    var low = floorScale
    var high = ceilingScale
    repeat(iterations) {
        val mid = (low + high) / 2f
        if (fitsAt(mid)) low = mid else high = mid
    }
    return low
}

@Composable
internal fun rememberFittedIdentityTitleStyle(
    title: String,
    baseStyle: TextStyle,
    maxWidth: Dp,
    maxHeight: Dp,
    maxLines: Int,
): TextStyle {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    return remember(
        title,
        baseStyle,
        maxWidth,
        maxHeight,
        maxLines,
        density,
        fontFamilyResolver,
    ) {
        fittedIdentityTitleStyle(
            measurer = measurer,
            title = title,
            baseStyle = baseStyle,
            maxWidth = maxWidth,
            maxHeight = maxHeight,
            maxLines = maxLines,
            density = density,
        )
    }
}

private const val IdentityTitleFloorScale = 1f

private const val IdentityTitleFitIterations = 8
