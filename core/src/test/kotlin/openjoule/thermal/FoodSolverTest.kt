package openjoule.thermal

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class FoodSolverTest {
    private val k = 0.48
    private val h = 95.0
    private val alpha = 1.25e-7

    private fun maxCenterError(beta: Double, radius: Double, analytic: (Double) -> Double): Double {
        val t0 = 5.0
        val tw = 55.0
        val solver = FoodSolver(FoodModel(radius, beta, alpha, h, k), t0, nodes = 40)
        val dt = 2.0
        var t = 0.0
        var worst = 0.0
        while (t < 3 * 3600) {
            solver.step(dt, tw)
            t += dt
            if (t > 120) {
                val exact = tw + (t0 - tw) * analytic(t)
                worst = maxOf(worst, abs(solver.core - exact))
            }
        }
        return worst
    }

    @Test
    fun slabMatchesSeriesSolution() {
        val r = 0.0125
        val err = maxCenterError(0.0, r) { Analytic.slabCenter(it, r, alpha, h, k) }
        assertTrue(err < 0.1, "slab centre error $err °C")
    }

    @Test
    fun sphereMatchesSeriesSolution() {
        val r = 0.025
        val err = maxCenterError(2.0, r) { Analytic.sphereCenter(it, r, alpha, h, k) }
        assertTrue(err < 0.1, "sphere centre error $err °C")
    }

    @Test
    fun brickWithTwoInfiniteSidesIsASlab() {
        val r = 0.02
        for (t in listOf(600.0, 1800.0, 3600.0)) {
            val a = Analytic.slabCenter(t, r, alpha, h, k)
            val b = Analytic.brickCenter(t, doubleArrayOf(2 * r, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY), alpha, h, k)
            assertTrue(abs(a - b) < 1e-12)
        }
    }

    @Test
    fun energyIsConserved() {
        // Heat entering through the surface must equal the rise in stored heat.
        val model = FoodModel(0.02, 0.7, alpha, h, k)
        val solver = FoodSolver(model, 5.0, nodes = 40)
        // Total "volume" ∫ r^β dr over [0, R] for the r^β-weighted mean.
        val vol = Math.pow(model.halfThickness, model.beta + 1) / (model.beta + 1)
        val area = Math.pow(model.halfThickness, model.beta)
        var influx = 0.0
        val dt = 1.0
        repeat(3600) {
            solver.step(dt, 60.0, theta = 1.0)
            // Backward Euler: flux evaluated at the new surface temperature.
            influx += dt * alpha * (h / k) * area * (60.0 - solver.surface)
        }
        val stored = (solver.mean - 5.0) * vol
        assertTrue(abs(stored - influx) < 1e-9 * abs(influx), "stored=$stored influx=$influx")
    }
}
