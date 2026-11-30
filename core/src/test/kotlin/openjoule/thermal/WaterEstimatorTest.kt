package openjoule.thermal

import kotlin.math.abs
import kotlin.math.round
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

class WaterEstimatorTest {
    /** Readings as the Mini would give them: every 2 s, rounded to 0.1 °C, with a little noise. */
    private fun reading(t: Double, rng: Random) = round((t + rng.nextDouble(-0.03, 0.03)) * 10) / 10

    @Test
    fun learnsBathFromPreheatAndCoastDown() {
        val truth = WaterParams(heatCapacity = 4.0 * 4186 + 1500, lossCoefficient = 9.0, heaterPower = 800.0)
        // Start from a poor guess: 6 L, half the true loss.
        val est = WaterEstimator(WaterParams.guess(6.0, 800.0).copy(lossCoefficient = 4.0))
        val bath = WaterBath(truth, 20.0)
        val rng = Random(1)
        var t = 0.0
        val dt = 2.0
        // Preheat to 65 °C, hold briefly, then drop the setpoint to 55 °C and coast.
        fun run(setpoint: Double, seconds: Double) {
            val end = t + seconds
            while (t < end) {
                bath.step(dt, setpoint, 0.0)
                t += dt
                est.add(t, reading(bath.temperature, rng), setpoint)
            }
        }
        run(65.0, 3600.0)
        run(55.0, 1800.0)
        val e = est.estimate
        val cErr = abs(e.heatCapacity - truth.heatCapacity) / truth.heatCapacity
        val uaErr = abs(e.lossCoefficient - truth.lossCoefficient) / truth.lossCoefficient
        assertTrue(cErr < 0.1 && uaErr < 0.15, "C=${e.heatCapacity} (err $cErr), UA=${e.lossCoefficient} (err $uaErr), windows=${est.windowsUsed}")
    }
    @Test
    fun evaporationIsOffByDefaultAndGrowsSteeplyWhenSet() {
        val linear = WaterParams(heatCapacity = 26000.0, lossCoefficient = 2.0, heaterPower = 850.0)
        assertTrue(abs(linear.lossAt(58.0) - 2.0 * (58.0 - 21.0)) < 1e-9)
        // Cook 1 (2026-10-05): E ≈ 4.6 W/kPa, about 77 W at 58 °C and 28 W at 40 °C.
        val open = linear.copy(lossCoefficient = 0.35, evaporation = 4.6)
        assertTrue(open.evaporationLoss(58.0) in 70.0..85.0, "evaporation at 58 °C ${open.evaporationLoss(58.0)}")
        assertTrue(open.evaporationLoss(40.0) in 22.0..34.0, "evaporation at 40 °C ${open.evaporationLoss(40.0)}")
        // Holding at the setpoint the bath supplies exactly its losses.
        val bath = WaterBath(open, 58.0)
        bath.step(10.0, 58.0, 0.0)
        assertTrue(abs(bath.lastHeaterPower - open.lossAt(58.0)) < 1e-6 && abs(bath.temperature - 58.0) < 1e-9)
    }

    @Test
    fun knownEvaporationKeepsTheLinearLossHonest() {
        val truth = WaterParams(heatCapacity = 26000.0, lossCoefficient = 0.35, heaterPower = 850.0, evaporation = 4.6)
        fun learn(prior: WaterParams): WaterParams {
            val est = WaterEstimator(prior)
            val bath = WaterBath(truth, 20.0)
            val rng = Random(2)
            var t = 0.0
            fun run(setpoint: Double, seconds: Double) {
                val end = t + seconds
                while (t < end) {
                    bath.step(2.0, setpoint, 0.0)
                    t += 2.0
                    est.add(t, reading(bath.temperature, rng), setpoint)
                }
            }
            run(65.0, 3600.0)
            run(30.0, 3600.0)
            return est.estimate
        }
        val guess = WaterParams(heatCapacity = 24000.0, lossCoefficient = 2.0, heaterPower = 850.0)
        val withE = learn(guess.copy(evaporation = 4.6))
        assertTrue(withE.evaporation == 4.6, "evaporation dropped from the estimate")
        assertTrue(abs(withE.heatCapacity - truth.heatCapacity) / truth.heatCapacity < 0.1, "C=${withE.heatCapacity}")
        assertTrue(withE.lossCoefficient < 1.5, "UA=${withE.lossCoefficient} should be the small linear part")
        // Without the evaporation term the same data needs a much larger linear UA.
        val withoutE = learn(guess)
        assertTrue(withoutE.lossCoefficient > withE.lossCoefficient + 1.0, "UA without E ${withoutE.lossCoefficient}")
    }
}
