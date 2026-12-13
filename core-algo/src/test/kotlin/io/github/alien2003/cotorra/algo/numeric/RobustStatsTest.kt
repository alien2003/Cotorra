package io.github.alien2003.cotorra.algo.numeric

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RobustStatsTest {
    @Test
    fun `median, MAD and P10 of an odd sample match hand-computed values`() {
        // Sorted 1, 2, 3, 4, 100: median 3; |x - 3| = 2, 1, 0, 1, 97 -> median 1; P10: h = 4 * 0.1 = 0.4 -> 1 + 0.4 * 1.
        val values = doubleArrayOf(100.0, 3.0, 1.0, 4.0, 2.0)
        assertEquals(3.0, RobustStats.median(values), 0.0)
        assertEquals(1.0, RobustStats.mad(values), 0.0)
        assertEquals(1.4826, RobustStats.robustSd(values), 1e-12)
        assertEquals(1.4, RobustStats.p10(values), 1e-12)
    }

    @Test
    fun `median, MAD and P10 of an even sample match hand-computed values`() {
        // Sorted 1, 2, 4, 7: median 3; |x - 3| = 2, 1, 1, 4 -> sorted 1, 1, 2, 4 -> median 1.5; P10: h = 0.3 -> 1.3.
        val values = doubleArrayOf(7.0, 1.0, 4.0, 2.0)
        assertEquals(3.0, RobustStats.median(values), 0.0)
        assertEquals(1.5, RobustStats.mad(values), 0.0)
        assertEquals(1.5 * 1.4826, RobustStats.robustSd(values), 1e-12)
        assertEquals(1.3, RobustStats.p10(values), 1e-12)
    }

    @Test
    fun `sixty evenly spaced values`() {
        // x_i = i / 100, i = 0..59: median (0.29 + 0.30) / 2; the deviations are 0.005 + 0.01 j twice each (j = 0..29),
        // so their median is (0.145 + 0.155) / 2 = 0.15. P10: h = 59 * 0.1 = 5.9 -> 0.05 + 0.9 * 0.01 = 0.059.
        val values = DoubleArray(60) { it / 100.0 }
        assertEquals(0.295, RobustStats.median(values), 1e-12)
        assertEquals(0.15, RobustStats.mad(values), 1e-12)
        assertEquals(0.15 * 1.4826, RobustStats.robustSd(values), 1e-12)
        assertEquals(0.059, RobustStats.p10(values), 1e-12)
    }

    @Test
    fun `constant and empty samples`() {
        assertEquals(0.0, RobustStats.mad(doubleArrayOf(5.0, 5.0, 5.0)), 0.0)
        assertTrue(RobustStats.mad(DoubleArray(0)).isNaN())
        assertTrue(RobustStats.robustSd(DoubleArray(0)).isNaN())
        assertTrue(RobustStats.p10(DoubleArray(0)).isNaN())
    }

    @Test
    fun `inputs are not modified`() {
        val values = doubleArrayOf(3.0, 1.0, 2.0)
        RobustStats.mad(values)
        RobustStats.p10(values)
        assertEquals(listOf(3.0, 1.0, 2.0), values.toList())
    }
}
