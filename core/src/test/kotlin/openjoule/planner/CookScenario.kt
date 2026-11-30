package openjoule.planner

import kotlinx.coroutines.test.runTest
import openjoule.protocol.mini.MiniDriver
import openjoule.protocol.sim.SimPhysics
import openjoule.protocol.sim.SimulatedMini
import openjoule.thermal.CalorimetryEstimate
import openjoule.thermal.FoodShape
import openjoule.thermal.FoodSolver
import openjoule.thermal.Foods
import openjoule.thermal.LethalityAccumulator
import openjoule.thermal.Pathogen
import openjoule.thermal.ShapeFit
import openjoule.thermal.WaterParams

/**
 * What is really in the pot, as opposed to what the user entered ([CookScenario.entered]).
 * Defaults are "the user entered everything correctly and the meat is typical".
 */
data class Truth(
    /** α relative to the food's nominal literature value. */
    val alphaScale: Double = 1.0,
    val h: Double = 120.0,
    /** Real thickness / entered thickness (same weight, so the footprint changes). */
    val thicknessFactor: Double = 1.0,
    val initialFoodC: Double = 5.0,
    val litres: Double = 5.0,
    val lossCoefficient: Double = 7.0,
    val heaterPower: Double = 800.0,
    val ambient: Double = 21.0,
    val physics: SimPhysics? = SimPhysics(),
    /** A smart-plug energy meter on the cooker: relative gain error, null = none. */
    val powerMeterGainError: Double? = null,
) {
    override fun toString() = "α×%.2f h=%.0f thick×%.2f T0=%.0f L=%.1f UA=%.1f P=%.0f%s".format(
        alphaScale, h, thicknessFactor, initialFoodC, litres, lossCoefficient, heaterPower,
        (if (physics == null) " ideal" else if (physics.resolutionC < 0.1) " res=${physics.resolutionC}" else "") +
            (powerMeterGainError?.let { " meter" } ?: ""),
    )
}

data class ScenarioResult(
    val truth: Truth,
    val plan: Plan,
    /** Seconds after food-in. */
    val switchedAt: Double?,
    val declaredDoneAt: Double?,
    val trueDoneAt: Double?,
    val declaredSafeAt: Double?,
    /** True log reduction at the core when the app declared it done (and safe). */
    val trueLogReductionAtDone: Double?,
    /** True core temperature when the app declared it done. */
    val trueCoreAtDone: Double?,
    val trueCorePeak: Double,
    val maxCommandedSetpoint: Double,
    val maxWater: Double,
    val calibration: CalorimetryEstimate?,
    val calibrationAtSwitch: CalorimetryEstimate?,
    val alarms: Set<String>,
)

/** Runs a full cook through [CookSession] against a simulated cooker and a "true" steak. */
class CookScenario(
    val entered: CookRequest = CookRequest(Foods.BEEF, FoodShape.fromWeight(0.03, 0.4, Foods.BEEF), 0.4, 56.0),
    val enteredLitres: Double = 5.0,
    val calorimetry: CalorimetryOptions? = null,
    /** How long the user takes to put the food in after the water is ready, s. */
    val userDelaySeconds: Int = 600,
    val maxCookSeconds: Int = 6 * 3600,
    /** Called every tick after food-in with (seconds since food-in, sim); lets tests inject faults. */
    val fault: suspend (Double, SimulatedMini) -> Unit = { _, _ -> },
) {
    fun run(truth: Truth): ScenarioResult {
        var result: ScenarioResult? = null
        runTest { result = runSuspending(truth) }
        return result!!
    }

    private suspend fun runSuspending(truth: Truth): ScenarioResult {
        var now = 0L
        val water = WaterParams(truth.litres * 4186 + 1500, truth.lossCoefficient, truth.heaterPower, truth.ambient)
        val sim = SimulatedMini(water, startTemp = 18.0, nowMillis = { now }, physics = truth.physics)
        val driver = MiniDriver(sim, monotonicMillis = { now })
        val plan = TurboPlanner().plan(entered, WaterParams.guess(enteredLitres, 800.0))
        driver.connect()
        val meter = truth.powerMeterGainError?.let { e -> openjoule.protocol.PowerMeter { sim.heaterEnergy * (1 + e) } }
        val session = CookSession(driver, plan, { now }, calorimetry = calorimetry, powerMeter = meter)
        session.begin()

        suspend fun tick() {
            now += 2000
            session.tick()
        }
        var waited = 0
        while (session.status.value.phase != CookSession.Phase.READY_FOR_FOOD && waited < 4 * 3600) {
            tick()
            waited += 2
        }
        check(session.status.value.phase == CookSession.Phase.READY_FOR_FOOD) { "never preheated: $truth" }
        repeat(userDelaySeconds / 2) { tick() }

        val f = entered.food
        val realShape = FoodShape.fromWeight(entered.shape.thickness * truth.thicknessFactor, entered.massKg, f)
        val steak = FoodSolver(
            ShapeFit.modelFor(realShape, f, f.alphaNominal * truth.alphaScale, truth.h, ShapeFit.Calibration.LATE),
            truth.initialFoodC,
            40,
        )
        val lethality = LethalityAccumulator(entered.pasteurize ?: Pathogen.LISTERIA_6D)
        sim.addFood(steak, f.heatCapacity(entered.massKg))
        session.foodAdded()

        val target = entered.targetCoreC
        var switchedAt: Double? = null
        var calAtSwitch: CalorimetryEstimate? = null
        var declaredDone: Double? = null
        var declaredSafe: Double? = null
        var trueDone: Double? = null
        var lrAtDone: Double? = null
        var coreAtDone: Double? = null
        var peak = steak.core
        var maxWater = sim.waterTemp
        val alarms = HashSet<String>()
        var t = 0.0
        while (t < maxCookSeconds) {
            val core0 = steak.core
            tick()
            t += 2.0
            lethality.add(2.0, core0, steak.core)
            peak = maxOf(peak, steak.core)
            maxWater = maxOf(maxWater, sim.waterTemp)
            fault(t, sim)
            val st = session.status.value
            st.alarm?.let { alarms += it }
            if (switchedAt == null && st.phase != CookSession.Phase.HOT) {
                switchedAt = t
                calAtSwitch = st.calibration
            }
            if (trueDone == null && steak.core >= target - entered.coreTolerance) trueDone = t
            if (declaredDone == null && st.phase == CookSession.Phase.DONE) {
                declaredDone = t
                lrAtDone = lethality.logReduction
                coreAtDone = steak.core
                if (entered.pasteurize != null) declaredSafe = t
            }
            // Keep going a little past "done" so overshoot after the declaration is seen.
            if (declaredDone != null && t > declaredDone!! + 1800 && trueDone != null) break
        }
        val setpoints = sim.log.mapNotNull { line ->
            Regex("\"setpoint\":([0-9.]+)").find(line)?.groupValues?.get(1)?.toDouble()
        }
        return ScenarioResult(
            truth = truth,
            plan = plan,
            switchedAt = switchedAt,
            declaredDoneAt = declaredDone,
            trueDoneAt = trueDone,
            declaredSafeAt = declaredSafe,
            trueLogReductionAtDone = lrAtDone,
            trueCoreAtDone = coreAtDone,
            trueCorePeak = peak,
            maxCommandedSetpoint = setpoints.maxOrNull() ?: Double.NaN,
            maxWater = maxWater,
            calibration = session.status.value.calibration,
            calibrationAtSwitch = calAtSwitch,
            alarms = alarms,
        )
    }
}
