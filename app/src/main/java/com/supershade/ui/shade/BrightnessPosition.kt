package com.supershade.ui.shade

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.supershade.domain.brightness.BrightnessCurve

/**
 * A brightness slider's position (0..1), on [BrightnessCurve]. At the dark end neighbouring levels
 * are far apart on the slider, so the position stays where the finger put it instead of snapping
 * to the level's own spot, and moves only when the brightness really changes from elsewhere.
 */
@Stable
class BrightnessPosition(level: Int) {
    var fraction by mutableFloatStateOf(BrightnessCurve.toFraction(level))
        private set
    var dragging by mutableStateOf(false)

    val level: Int get() = BrightnessCurve.toLevel(fraction)

    /** Moves the slider to [f] and returns the brightness level there. */
    fun moveTo(f: Float): Int {
        fraction = f.coerceIn(0f, 1f)
        return level
    }

    fun follow(newLevel: Int) {
        if (!dragging && newLevel.coerceIn(1, 255) != level) fraction = BrightnessCurve.toFraction(newLevel)
    }
}

@Composable
fun rememberBrightnessPosition(brightness: Int): BrightnessPosition {
    val position = remember { BrightnessPosition(brightness) }
    LaunchedEffect(brightness) { position.follow(brightness) }
    return position
}
