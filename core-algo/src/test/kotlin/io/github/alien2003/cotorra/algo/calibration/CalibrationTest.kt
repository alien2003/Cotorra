package io.github.alien2003.cotorra.algo.calibration

import io.github.alien2003.cotorra.algo.detector.CalibrationFlag
import io.github.alien2003.cotorra.algo.detector.DetectorParams
import io.github.alien2003.cotorra.data.nightlog.OwnCalibration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.exp

class CalibrationTest {
    private val params = DetectorParams()
    private val day = 86_400_000L
    private val tonight = TonightContext(deadlineMs = 100 * day, accelName = "accel", accelVendor = "synthetic")

    private fun own(
        c: Double = -3.0,
        s: Double = 0.5,
        hrMed: Double = 56.0,
        hrLow: Double = 52.0,
        movValid: Boolean = true,
        hrValid: Boolean = true,
        nCal: Int = 250,
    ) = OwnCalibration(c, s, hrMed, hrLow, nMov = 200, nHr = 200, nCal = nCal, movValid = movValid, hrValid = hrValid)

    private fun prior(
        i: Int,
        c: Double = -2.0,
        s: Double = 0.7,
        daysBefore: Int = i + 1,
        nCal: Int = 250,
        accelName: String = "accel",
    ) =
        PriorNight(
            logId = "prior-$i",
            deadlineMs = tonight.deadlineMs - daysBefore * day,
            accelName = accelName,
            accelVendor = "synthetic",
            own = own(c = c, s = s, hrMed = 60.0, hrLow = 50.0, nCal = nCal),
        )

    @Test
    fun `own segment matches hand-computed values`() {
        val logs = DoubleArray(60) { it / 100.0 }
        val samples = IntArray(60) { if (it < 31) 250 else 260 }
        val hrs = DoubleArray(60) { 50.0 + it / 10.0 }
        val own = Calibration.ownSegment(logs, samples, hrs, params)
        assertEquals(0.295, checkNotNull(own.c), 1e-12)
        assertEquals(0.15 * 1.4826, checkNotNull(own.s), 1e-12)
        assertEquals(250, own.nCal)
        // H: 50.0..55.9 step 0.1 -> median 52.95, P10 = 50 + 5.9 * 0.1 = 50.59.
        assertEquals(52.95, checkNotNull(own.hrMed), 1e-9)
        assertEquals(50.59, checkNotNull(own.hrLow), 1e-9)
        assertTrue(own.movValid)
        assertTrue(own.hrValid)
        val short = Calibration.ownSegment(logs.copyOf(59), samples.copyOf(59), DoubleArray(60) { 120.0 }, params)
        assertFalse(short.movValid, "59 epochs are fewer than 10 min")
        assertFalse(short.hrValid, "a median of 120 bpm is outside 35..110")
    }

    @Test
    fun `combination table of section 4_3`() {
        val three = (0 until 3).map { prior(it) }
        val combined = Calibration.combine(own(), three, three, params)
        assertEquals(CalibrationFlag.CALIB_COMBINED, combined.movementFlag)
        assertEquals(0.5 * -3.0 + 0.5 * -2.0, checkNotNull(combined.movement).c, 1e-12)
        assertEquals(0.5 * 0.5 + 0.5 * 0.7, combined.movement?.s ?: 0.0, 1e-12)
        assertEquals(CalibrationFlag.CALIB_COMBINED, combined.hrFlag)
        assertEquals(58.0, checkNotNull(combined.hrMed), 1e-12)
        assertEquals(51.0, checkNotNull(combined.hrLow), 1e-12)
        assertEquals(3, combined.toEvent(0L, 0).priorCount.mov)

        val two = three.take(2)
        val ownOnly = Calibration.combine(own(), two, two, params)
        assertEquals(CalibrationFlag.CALIB_OWN, ownOnly.movementFlag)
        assertEquals(-3.0, ownOnly.movement?.c ?: 0.0, 0.0)
        assertEquals(emptyList<String>(), ownOnly.priorNightIds)

        val priorsOnly = Calibration.combine(own(movValid = false, hrValid = false), three, three, params)
        assertEquals(CalibrationFlag.CALIB_PRIORS_ONLY, priorsOnly.movementFlag)
        assertEquals(CalibrationFlag.CALIB_PRIORS_ONLY, priorsOnly.hrFlag)
        assertEquals(-2.0, priorsOnly.movement?.c ?: 0.0, 0.0)

        val none = Calibration.combine(own(movValid = false, hrValid = false), two, two, params)
        assertEquals(CalibrationFlag.NO_CALIBRATION, none.movementFlag)
        assertEquals(CalibrationFlag.HR_NO_CALIBRATION, none.hrFlag)
        assertNull(none.movement)
        assertNull(none.hrMed)
    }

    @Test
    fun `an active own segment is replaced by the priors`() {
        val three = (0 until 3).map { prior(it, c = -3.0, s = 0.4) }
        // cOwn = -2.1 > -3.0 + 2 * 0.4 = -2.2.
        val result = Calibration.combine(own(c = -2.1), three, three, params)
        assertEquals(CalibrationFlag.CALIB_OWN_ACTIVE, result.movementFlag)
        assertEquals(-3.0, result.movement?.c ?: 0.0, 0.0)
        assertEquals(0.4, result.movement?.s ?: 0.0, 0.0)
        val calm = Calibration.combine(own(c = -2.3), three, three, params)
        assertEquals(CalibrationFlag.CALIB_COMBINED, calm.movementFlag)
    }

    @Test
    fun `spread and threshold clamps`() {
        val still = Calibration.combine(own(c = -3.2, s = 0.0), emptyList(), emptyList(), params)
        assertEquals(0.30, still.movement?.s ?: 0.0, 0.0)
        // exp(-3.2 + 2.5 * 0.3) - 0.01 = 0.0763 -> floor 0.10.
        assertEquals(0.10, still.movement?.threshold ?: 0.0, 0.0)
        val chaotic = Calibration.combine(own(c = 0.5, s = 4.0), emptyList(), emptyList(), params)
        assertEquals(1.50, chaotic.movement?.s ?: 0.0, 0.0)
        assertEquals(3.0, chaotic.movement?.threshold ?: 0.0, 0.0)
        val mid = Calibration.combine(own(c = -2.0, s = 0.5), emptyList(), emptyList(), params)
        assertEquals(exp(-2.0 + 2.5 * 0.5) - 0.01, mid.movement?.threshold ?: 0.0, 1e-12)
    }

    @Test
    fun `prior nights are filtered by validity, age, sensor and rate, newest first`() {
        val priors =
            listOf(
                prior(0, daysBefore = 1),
                prior(1, daysBefore = 31),
                prior(2, daysBefore = -1),
                prior(3, daysBefore = 2, accelName = "other"),
                prior(4, daysBefore = 3, nCal = 320),
                prior(5, daysBefore = 4, nCal = 312),
                prior(6, daysBefore = 5).copy(own = own(movValid = false)),
                prior(7, daysBefore = 30),
            )
        val selected = Calibration.selectPriors(priors, tonight, nCal = 250, forHeartRate = false, params = params)
        assertEquals(listOf("prior-0", "prior-5", "prior-7"), selected.map { it.logId })
        val heartRate = Calibration.selectPriors(priors, tonight, nCal = 250, forHeartRate = true, params = params)
        assertEquals(listOf("prior-0", "prior-5", "prior-6", "prior-7"), heartRate.map { it.logId })
        assertEquals(emptyList<PriorNight>(), Calibration.selectPriors(priors, tonight, nCal = 0, forHeartRate = false, params = params))
        val many = (0 until 20).map { prior(it) }
        val newest = Calibration.selectPriors(many, tonight, nCal = 250, forHeartRate = false, params = params)
        assertEquals((0 until 14).map { "prior-$it" }, newest.map { it.logId })
    }

    @Test
    fun `a logged calibration loads to the same reference`() {
        val three = (0 until 3).map { prior(it) }
        val results =
            listOf(
                Calibration.combine(own(), three, three, params),
                Calibration.combine(own(), emptyList(), emptyList(), params),
                Calibration.combine(own(movValid = false, hrValid = false), three, three, params),
                Calibration.combine(own(movValid = false, hrValid = false), emptyList(), emptyList(), params),
            )
        for (result in results) {
            val loaded = CalibrationResult.fromEvent(result.toEvent(1L, 270))
            assertEquals(result.movement, loaded.movement)
            assertEquals(result.hrMed, loaded.hrMed)
            assertEquals(result.hrLow, loaded.hrLow)
            assertEquals(result.movementFlag, loaded.movementFlag)
            assertEquals(result.hrFlag, loaded.hrFlag)
            assertEquals(result.own.nCal, loaded.own.nCal)
        }
        assertNotNull(results[0].movement)
    }
}
