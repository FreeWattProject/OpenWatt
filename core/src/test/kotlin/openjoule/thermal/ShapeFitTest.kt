package openjoule.thermal

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class ShapeFitTest {
    private val inf = Double.POSITIVE_INFINITY

    private fun beta(vararg dims: Double, cal: ShapeFit.Calibration = ShapeFit.Calibration.CONSERVATIVE) =
        ShapeFit.betaForBrick(dims, 1.25e-7, 95.0, 0.48, cal.thetaMatch)

    /** Baldwin, Appendix A: cube ≈ 1.25, square cylinder ≈ 0.70, 2:3:5 brick ≈ 0.28. */
    @Test
    fun conservativeCalibrationReproducesBaldwinShapeFactors() {
        val cube = beta(0.04, 0.04, 0.04)
        val squareCylinder = beta(0.04, 0.04, inf)
        val brick = beta(0.02, 0.03, 0.05)
        val msg = "cube=$cube squareCyl=$squareCylinder brick235=$brick"
        assertTrue(abs(cube - 1.25) < 0.1, msg)
        assertTrue(abs(squareCylinder - 0.70) < 0.1, msg)
        assertTrue(abs(brick - 0.28) < 0.1, msg)
    }

    @Test
    fun lateCalibrationHeatsFasterThanConservative() {
        for (dims in listOf(doubleArrayOf(0.04, 0.04, 0.04), doubleArrayOf(0.02, 0.03, 0.05), doubleArrayOf(0.03, 0.08, 0.12))) {
            assertTrue(beta(*dims, cal = ShapeFit.Calibration.LATE) > beta(*dims))
        }
    }

    @Test
    fun limits() {
        assertTrue(beta(0.03, inf, inf) < 0.01)
        val steak = FoodShape.fromWeight(0.025, 0.35, Foods.BEEF)
        val b = ShapeFit.modelFor(steak, Foods.BEEF, Foods.BEEF.alphaNominal, 110.0).beta
        assertTrue(b in 0.05..0.6, "steak β=$b")
    }
}
