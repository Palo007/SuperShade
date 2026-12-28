package com.supershade.domain.brightness

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where a brightness level (1..255) sits on a slider (0..1), and back.
 *
 * The level is linear in light but the eye isn't, so a linear slider jumps from dark to bright in
 * its first few millimetres. This is the curve Android's own slider uses (hybrid log-gamma, as in
 * SettingsLib's BrightnessUtils): the lower half of the slider covers the darkest twelfth.
 */
object BrightnessCurve {
    private const val MIN = 1
    private const val MAX = 255
    private const val R = 0.5f
    private const val A = 0.17883277f
    private const val B = 0.28466892f
    private const val C = 0.55991073f

    fun toFraction(level: Int): Float {
        val n = (level.coerceIn(MIN, MAX) - MIN) / (MAX - MIN).toFloat() * 12f
        return (if (n <= 1f) sqrt(n) * R else A * ln(n - B) + C).coerceIn(0f, 1f)
    }

    fun toLevel(fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val n = if (f <= R) (f / R) * (f / R) else exp((f - C) / A) + B
        return (MIN + n / 12f * (MAX - MIN)).roundToInt().coerceIn(MIN, MAX)
    }
}
