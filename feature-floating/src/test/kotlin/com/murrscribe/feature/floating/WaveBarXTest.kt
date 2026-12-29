package com.murrscribe.feature.floating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveBarXTest {
    @Test
    fun xAdvancesWithIndexWhenHoleIsZero() {
        // Regression: hole==0 must still advance by (bar+gap) per bar,
        // or WaveView.onDraw loops forever (ANR 2026-12-29).
        assertEquals(0f, waveBarX(0, hole = 0f, gap = 3f, bar = 3f), 0.001f)
        assertEquals(6f, waveBarX(1, hole = 0f, gap = 3f, bar = 3f), 0.001f)
        assertEquals(60f, waveBarX(10, hole = 0f, gap = 3f, bar = 3f), 0.001f)
    }

    @Test
    fun xAdvancesWithIndexWhenHolePresent() {
        assertEquals(13f, waveBarX(0, hole = 10f, gap = 3f, bar = 3f), 0.001f)
        assertEquals(19f, waveBarX(1, hole = 10f, gap = 3f, bar = 3f), 0.001f)
    }

    @Test
    fun xIsStrictlyIncreasing() {
        var prev = Float.NEGATIVE_INFINITY
        for (i in 0 until 64) {
            val x = waveBarX(i, hole = 0f, gap = 3f, bar = 3f)
            assertTrue("x must increase at i=$i", x > prev)
            prev = x
        }
    }
}
