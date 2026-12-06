package com.supershade.plus

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp

/**
 * How roomy the gaps between the shade's parts are: 1 is the original spacing, less is tighter.
 * Set from Settings -> SuperShade Plus -> Look -> Spacing. Kept as app-wide state that follows the
 * setting live, so a change shows at once, even in a shade that is already open.
 */
object ShadeSpacing {
    val factor = mutableFloatStateOf(PlusSettings_DEFAULT)

    private var listening = false

    /** Reads the setting and follows its changes. Safe to call more than once. */
    fun init(context: Context) {
        factor.floatValue = PlusSettings.spacing(context) / 100f
        if (listening) return
        listening = true
        PlusSettings.prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == PlusSettings.SPACING) {
            factor.floatValue = prefs.getInt(PlusSettings.SPACING, 50).coerceIn(0, 150) / 100f
        }
    }
}

private const val PlusSettings_DEFAULT = 0.5f

/** Kept for callers that provide it; [gap] reads [ShadeSpacing] directly. */
val LocalShadeSpacing = staticCompositionLocalOf { 1f }

/** [dp], a gap between parts of the shade, scaled by the Spacing setting. */
@Composable
fun gap(dp: Dp): Dp = dp * ShadeSpacing.factor.floatValue
