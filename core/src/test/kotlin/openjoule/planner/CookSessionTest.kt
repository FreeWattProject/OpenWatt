package openjoule.planner

import kotlinx.coroutines.test.runTest
import openjoule.protocol.PowerMeter
import openjoule.protocol.mini.MiniDriver
import openjoule.protocol.mini.MiniProtocol
import openjoule.protocol.sim.SimulatedMini
import openjoule.thermal.FoodShape
import openjoule.thermal.FoodSolver
import openjoule.thermal.Foods
import openjoule.thermal.ShapeFit
import openjoule.thermal.WaterParams
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CookSessionTest {
    private var now = 0L
    // The real bath differs from what the planner assumes: 4 L instead of 5, more heat loss.
    private val realBath = WaterParams(heatCapacity = 4.0 * 4186 + 1500, lossCoefficient = 9.0, heaterPower = 800.0)
    private val sim = SimulatedMini(realBath, startTemp = 18.0, nowMillis = { now })
    private val driver = MiniDriver(sim, monotonicMillis = { now })
    private val request = CookRequest(Foods.BEEF, FoodShape.fromWeight(0.03, 0.4, Foods.BEEF), 0.4, 56.0)
    private val plan = TurboPlanner().plan(request, WaterParams.guess(5.0, 800.0))

    /** The actual steak: nominal properties with the more accurate (late) shape calibration. */
    private val steak = FoodSolver(
        ShapeFit.modelFor(request.shape, request.food, request.food.alphaNominal, 120.0, ShapeFit.Calibration.LATE),
        request.initialFoodC,
        40,
    )

    private suspend fun advance(session: CookSession, seconds: Int, step: Int = 2) {
        repeat(seconds / step) {
            now += step * 1000L
            session.tick()
        }
    }

    @Test
    fun turboCookRunsEndToEnd() = runTest {
        assertTrue(plan.isTurbo)
        driver.connect()
        val session = CookSession(driver, plan, { now })
        session.begin()
        assertEquals(CookSession.Phase.PREHEATING, session.status.value.phase)

        advance(session, 3 * 3600)
        assertEquals(CookSession.Phase.READY_FOR_FOOD, session.status.value.phase)
        sim.addFood(steak, request.food.heatCapacity(request.massKg))
        session.foodAdded()
        assertEquals(CookSession.Phase.HOT, session.status.value.phase)

        var switchedAt: Double? = null
        var doneAt: Double? = null
        var truePeak = steak.core
        repeat(4 * 3600 / 2) {
            now += 2000
            session.tick()
            truePeak = maxOf(truePeak, steak.core)
            val st = session.status.value
            if (switchedAt == null && st.phase != CookSession.Phase.HOT) switchedAt = st.elapsed
            if (doneAt == null && st.phase == CookSession.Phase.DONE) doneAt = st.elapsed
        }
        val sw = assertNotNull(switchedAt, "never dropped the setpoint")
        val done = assertNotNull(doneAt, "never finished")
        // The closed loop adapts to the real bath, so timings move, but stay in the plan's ballpark.
        assertTrue(kotlin.math.abs(sw - plan.switchAfter) < 20 * 60, "switched at ${sw / 60} min, planned ${plan.switchAfter / 60}")
        assertTrue(done < plan.standard.doneAt!!, "turbo finished at ${done / 60} min, standard ${plan.standard.doneAt!! / 60}")
        assertTrue(truePeak <= request.targetCoreC + request.guardCoreC, "real core peaked at $truePeak")
        assertTrue(steak.core >= request.targetCoreC - 0.5, "real core ${steak.core}")
        assertNull(session.status.value.alarm)
    }

    @Test
    fun alarmsWhenCookerIsUnreachableAtSwitchTime() = runTest {
        driver.connect()
        val session = CookSession(driver, plan, { now })
        session.begin()
        advance(session, 3 * 3600)
        sim.addFood(steak, request.food.heatCapacity(request.massKg))
        session.foodAdded()
        advance(session, (plan.switchAfter - 300).toInt())
        sim.outOfRange = true
        advance(session, 600)
        val alarm = assertNotNull(session.status.value.alarm)
        assertTrue("56.0" in alarm, alarm)
        // Back in range: the session reconnects and drops the setpoint.
        sim.outOfRange = false
        advance(session, 10)
        assertTrue(session.status.value.phase != CookSession.Phase.HOT)
    }

    @Test
    fun restoredSessionContinues() = runTest {
        driver.connect()
        val session = CookSession(driver, plan, { now })
        session.begin()
        advance(session, 3 * 3600)
        sim.addFood(steak, request.food.heatCapacity(request.massKg))
        session.foodAdded()
        advance(session, 600)
        val before = session.status.value
        val restored = CookSession.restore(driver, plan, session.snapshot(), { now })
        now += 2000
        restored.tick()
        val after = restored.status.value
        assertEquals(CookSession.Phase.HOT, after.phase)
        assertTrue(kotlin.math.abs(after.coreC!! - before.coreC!!) < 0.5, "core ${before.coreC} -> ${after.coreC}")
        advance(restored, 3 * 3600)
        assertEquals(CookSession.Phase.DONE, restored.status.value.phase)
    }

    /** Someone follows the "unreachable" alarm and sets the target on the cooker itself. */
    @Test
    fun setpointDroppedOnTheDeviceEndsTheHotPhaseForGood() = runTest {
        driver.connect()
        val session = CookSession(driver, plan, { now })
        session.begin()
        advance(session, 3 * 3600)
        sim.addFood(steak, request.food.heatCapacity(request.massKg))
        session.foodAdded()
        advance(session, 600)
        assertEquals(CookSession.Phase.HOT, session.status.value.phase)
        driver.setSetpoint(request.targetCoreC)
        val writesBefore = sim.log.size
        advance(session, 4)
        // Recognised at once, not only when the planned switch time comes round.
        assertEquals(CookSession.Phase.COASTING, session.status.value.phase)
        advance(session, 3 * 3600)
        assertTrue(session.status.value.phase in setOf(CookSession.Phase.HOLDING, CookSession.Phase.DONE))
        val raised = sim.log.drop(writesBefore).filter {
            it.startsWith(MiniProtocol.SET_TEMPERATURE.toString()) && "${plan.highC}" in it
        }
        assertTrue(raised.isEmpty(), "setpoint raised again: $raised")
    }

    @Test
    fun brokenPowerMeterDoesNotDisturbTheCook() = runTest {
        driver.connect()
        var calls = 0
        val flaky = PowerMeter {
            calls++
            when (calls % 3) {
                0 -> throw java.io.IOException("plug offline")
                1 -> null
                else -> sim.heaterEnergy
            }
        }
        val session = CookSession(driver, plan, { now }, calorimetry = CalorimetryOptions(), powerMeter = flaky)
        session.begin()
        advance(session, 3 * 3600)
        sim.addFood(steak, request.food.heatCapacity(request.massKg))
        session.foodAdded()
        advance(session, 4 * 3600)
        assertEquals(CookSession.Phase.DONE, session.status.value.phase)
        assertTrue(calls > 1000)
    }

    @Test
    fun restoredSessionWithCalorimetryContinues() = runTest {
        driver.connect()
        val options = CalorimetryOptions()
        val meter = PowerMeter { sim.heaterEnergy }
        val session = CookSession(driver, plan, { now }, calorimetry = options, powerMeter = meter)
        session.begin()
        advance(session, 3 * 3600)
        sim.addFood(steak, request.food.heatCapacity(request.massKg))
        session.foodAdded()
        advance(session, 1200)
        val restored = CookSession.restore(driver, plan, session.snapshot(), { now }, calorimetry = options, powerMeter = meter)
        advance(restored, 4 * 3600)
        assertEquals(CookSession.Phase.DONE, restored.status.value.phase)
        assertNotNull(restored.status.value.calibration, "calorimeter got no data after restore")
    }

    @Test
    fun calorimetryIsFedFromTheCook() = runTest {
        driver.connect()
        val session = CookSession(driver, plan, { now }, calorimetry = CalorimetryOptions(), powerMeter = PowerMeter { sim.heaterEnergy })
        session.begin()
        advance(session, 3 * 3600)
        assertNull(session.status.value.calibration, "estimate before the food went in")
        sim.addFood(steak, request.food.heatCapacity(request.massKg))
        session.foodAdded()
        advance(session, 3600)
        val c = assertNotNull(session.status.value.calibration)
        assertTrue(c.windows > 50 && c.foodOffSeconds > 1800, "too little data reached the calorimeter: $c")
        assertTrue(c.scaleLow < c.scale && c.scale < c.scaleHigh)
    }
}
