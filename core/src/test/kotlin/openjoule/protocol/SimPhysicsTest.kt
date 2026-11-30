package openjoule.protocol

import kotlinx.coroutines.test.runTest
import openjoule.protocol.mini.MiniDriver
import openjoule.protocol.sim.SimPhysics
import openjoule.protocol.sim.SimulatedMini
import openjoule.thermal.WaterParams
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The non-ideal simulator is test infrastructure: check it is physically sane before trusting it. */
class SimPhysicsTest {
    private var now = 0L
    private val water = WaterParams(5 * 4186.0 + 1500, 7.0, 800.0)

    @Test
    fun controllerHoldsTheSetpointAndConservesEnergy() = runTest {
        val sim = SimulatedMini(water, startTemp = 20.0, nowMillis = { now }, physics = SimPhysics(noiseC = 0.0, sensorLagSeconds = 1.0))
        val driver = MiniDriver(sim, { now })
        driver.connect()
        driver.start(60.0)
        val temps = ArrayList<Double>()
        repeat(3 * 3600 / 10) {
            now += 10_000
            temps += driver.refresh().waterTempC!!
        }
        val last = temps.takeLast(360)
        assertTrue(last.all { abs(it - 60.0) <= 0.2 }, "not holding: ${last.minOrNull()}..${last.maxOrNull()}")
        assertTrue(temps.max() < 61.0, "overshoot to ${temps.max()}")
        // Holding 60 °C costs UA·ΔT = 7·39 W; over the last hour the heater must deliver that.
        val e0 = sim.heaterEnergy
        now += 3600_000
        driver.refresh()
        val watts = (sim.heaterEnergy - e0) / 3600
        assertEquals(7.0 * (60 - water.ambient), watts, 10.0)
    }

    @Test
    fun evaporationAddsLossThatGrowsWithTemperature() {
        val p = SimPhysics(evaporationWPerKPa = 20.0)
        val at40 = p.evaporationLoss(40.0, 21.0)
        val at70 = p.evaporationLoss(70.0, 21.0)
        assertTrue(at40 > 0 && at70 > 3 * at40, "40 °C: $at40 W, 70 °C: $at70 W")
        // Buck's formula at 100 °C is one atmosphere.
        assertEquals(101.3, SimPhysics.saturationKPa(100.0), 0.3)
    }

    @Test
    fun readingsAreRoundedToTheConfiguredResolution() = runTest {
        for (res in listOf(0.1, 0.01)) {
            val sim = SimulatedMini(water, startTemp = 20.0, nowMillis = { now }, physics = SimPhysics(resolutionC = res, noiseC = 0.05))
            val driver = MiniDriver(sim, { now })
            driver.connect()
            driver.start(50.0)
            repeat(50) {
                now += 7_000
                val r = driver.refresh().waterTempC!!
                assertEquals(0.0, abs(r / res - Math.round(r / res)), 1e-6, "$r not a multiple of $res")
            }
        }
    }
}
