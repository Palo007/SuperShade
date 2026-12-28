package com.supershade.domain.brightness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessCurveTest {
    @Test fun endsReachMinAndMax() {
        assertEquals(1, BrightnessCurve.toLevel(0f))
        assertEquals(255, BrightnessCurve.toLevel(1f))
        assertEquals(0f, BrightnessCurve.toFraction(1), 0.001f)
        assertEquals(1f, BrightnessCurve.toFraction(255), 0.001f)
    }

    @Test fun everyLevelSurvivesTheRoundTrip() {
        for (level in 1..255) assertEquals(level, BrightnessCurve.toLevel(BrightnessCurve.toFraction(level)))
    }

    @Test fun lowerHalfStaysDark() {
        assertTrue(BrightnessCurve.toLevel(0.5f) in 20..24)
    }
}
