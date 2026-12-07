package com.supershade.ui.shade

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

/** Collapsed body line count, set from Settings → Notifications. */
val LocalNotificationBodyLines = androidx.compose.runtime.compositionLocalOf { 3 }

/** Upper bound for the combined (system × SuperShade) text size, relative to 100 %. */
private const val MAX_TOTAL_TEXT_SCALE = 2.2f

/**
 * This density with all sp text scaled by [scale] (the "Text size" setting), on top of the system font
 * size. It goes through the base density's own sp→dp conversion, so Android 14+'s non-linear font
 * scaling (large system fonts grow less) is kept. At [scale] 1 it returns this density unchanged.
 */
fun Density.withTextScale(scale: Float): Density {
    if (scale == 1f) return this
    val base = this
    return object : Density {
        override val density: Float get() = base.density
        override val fontScale: Float get() = base.fontScale * scale

        override fun TextUnit.toDp(): Dp {
            val sys = with(base) { this@toDp.toDp() }
            // Never smaller than the system size; never past MAX_TOTAL_TEXT_SCALE in total.
            val cap = maxOf(sys.value, value * MAX_TOTAL_TEXT_SCALE)
            return (sys.value * scale).coerceAtMost(cap).dp
        }

        override fun Dp.toSp(): TextUnit {
            // Approximate inverse; only used for dp→sp conversions (rare in this app).
            return with(base) { (this@toSp / scale).toSp() }
        }
    }
}
