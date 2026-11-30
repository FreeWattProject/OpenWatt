package openjoule.planner

import openjoule.thermal.CalorimetryEstimate
import openjoule.thermal.FoodShape
import openjoule.thermal.Foods
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CalibrationTest {
    private val request = CookRequest(Foods.BEEF, FoodShape.fromWeight(0.03, 0.4, Foods.BEEF), 0.4, 56.0)
    private val base = FoodModels.of(request)

    private fun estimate(scale: Double, low: Double, high: Double, confident: Boolean = true) = CalorimetryEstimate(
        scale = scale, scaleLow = low, scaleHigh = high, gain = 1.0, lossCoefficient = 7.0,
        foodOffSeconds = 3600.0, windows = 100, reducedChi2 = 1.0, confident = confident,
    )

    @Test
    fun noOrUnconfidentEstimateChangesNothing() {
        assertEquals(base, base.calibrated(null))
        assertEquals(base, base.calibrated(estimate(1.5, 1.4, 1.6, confident = false)))
    }

    @Test
    fun tightEstimateNarrowsTheGuard() {
        val c = base.calibrated(estimate(1.0, 0.95, 1.05))
        assertTrue(c.fast.alpha < base.fast.alpha, "guard not tightened")
        assertEquals(base.slow.alpha, c.slow.alpha)
        // Doneness follows the lower bound, not the median.
        assertEquals(0.95 * base.nominal.alpha, c.nominal.alpha, 1e-20)
    }

    @Test
    fun fastFoodWidensTheGuardAndIsDoneSoonerButNeverSaferSooner() {
        val c = base.calibrated(estimate(1.6, 1.5, 1.7))
        assertTrue(c.fast.alpha > base.fast.alpha)
        assertEquals(1.5 * base.nominal.alpha, c.nominal.alpha, 1e-20)
        assertEquals(base.slow.alpha, c.slow.alpha)
    }

    @Test
    fun slowFoodDelaysSafetyAndDoneness() {
        val c = base.calibrated(estimate(0.7, 0.65, 0.75))
        assertTrue(c.slow.alpha < base.slow.alpha)
        assertTrue(c.nominal.alpha < base.nominal.alpha)
    }

    /** Property: whatever the estimate, the safety ordering holds and nothing gets less conservative. */
    @Test
    fun invariantsHoldForAnyEstimate() {
        val rng = Random(42)
        repeat(5000) {
            val a = rng.nextDouble(0.2, 3.0)
            val b = rng.nextDouble(0.2, 3.0)
            val low = minOf(a, b)
            val high = maxOf(a, b)
            val mid = rng.nextDouble(low, high)
            val c = base.calibrated(estimate(mid, low, high))
            assertTrue(c.slow.alpha <= base.slow.alpha, "pasteurization model got faster")
            assertTrue(c.nominal.alpha <= maxOf(low * base.nominal.alpha, c.slow.alpha) + 1e-20, "doneness beyond the lower bound")
            assertTrue(c.slow.alpha <= c.nominal.alpha && c.nominal.alpha <= c.fast.alpha, "ordering broken: $c")
            assertTrue(c.fast.alpha >= high * base.nominal.alpha - 1e-18, "guard below the estimate's upper bound")
            // Only α is ever changed: geometry and surface coefficients stay.
            assertEquals(base.fast.copy(alpha = c.fast.alpha), c.fast)
            assertEquals(base.slow.copy(alpha = c.slow.alpha), c.slow)
        }
    }
}
