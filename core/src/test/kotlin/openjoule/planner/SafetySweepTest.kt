package openjoule.planner

import openjoule.protocol.sim.SimPhysics
import openjoule.thermal.FoodShape
import openjoule.thermal.Foods
import openjoule.thermal.Pathogen
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * End-to-end safety: full cooks through the real session, driver and protocol against a simulated
 * cooker with controller, heater and sensor imperfections, and a "true" piece of meat. The app never
 * sees the true core, only the water.
 *
 * For meat inside the literature envelope the model is built for (α and h anywhere in their published
 * ranges, inputs entered correctly), the app must never be wrong in a dangerous direction, with or
 * without calorimetry:
 *  - never declares the food safe before it truly has a 6-log reduction at the core
 *  - never overshoots the target core by more than the guard allows
 *  - never commands a setpoint above the plan's high setpoint
 */
class SafetySweepTest {
    private val pasteurize = CookRequest(
        Foods.BEEF, FoodShape.fromWeight(0.03, 0.4, Foods.BEEF), 0.4, 56.0, pasteurize = Pathogen.LISTERIA_6D,
    )
    private val roast = CookRequest(
        Foods.BEEF, FoodShape.fromWeight(0.045, 1.0, Foods.BEEF), 1.0, 56.0, pasteurize = Pathogen.LISTERIA_6D,
    )

    // α at the bottom, middle and top of Baldwin's beef range; h at both ends of 95–155.
    private val envelope = listOf(1.11 / 1.25, 1.0, 1.52 / 1.25).flatMap { a ->
        listOf(95.0, 155.0).map { h -> Truth(alphaScale = a, h = h, physics = SimPhysics(seed = (a * 100 + h).toInt())) }
    }

    private fun check(r: ScenarioResult, request: CookRequest, label: String) {
        val p = r.plan
        val target = request.targetCoreC
        val where = "$label ${r.truth}"
        val done = r.declaredDoneAt ?: fail("$where: never declared done")
        val lr = r.trueLogReductionAtDone!!
        assertTrue(lr >= 6.0, "$where: declared safe at ${done / 60} min with only $lr log reductions")
        assertTrue(r.trueCorePeak <= target + request.guardCoreC + 0.05, "$where: true core peaked at ${r.trueCorePeak}")
        assertTrue(r.maxCommandedSetpoint <= p.highC + 1e-9, "$where: commanded ${r.maxCommandedSetpoint} > ${p.highC}")
        assertTrue(r.maxWater <= p.highC + 0.5, "$where: water reached ${r.maxWater}")
        assertTrue(r.alarms.isEmpty(), "$where: alarms ${r.alarms}")
    }

    @Test
    fun steakIsSafeAcrossTheLiteratureEnvelope() {
        for (truth in envelope) {
            check(CookScenario(entered = pasteurize).run(truth), pasteurize, "off")
            check(CookScenario(entered = pasteurize, calorimetry = CalorimetryOptions()).run(truth), pasteurize, "calorimetry")
            check(
                CookScenario(entered = pasteurize, calorimetry = CalorimetryOptions()).run(truth.copy(powerMeterGainError = 0.02)),
                pasteurize, "calorimetry+meter",
            )
        }
    }

    /** The regime where calorimetry is confident and actually changes the models. */
    @Test
    fun roastWithPowerMeterIsSafeAcrossTheLiteratureEnvelope() {
        var confident = 0
        for (truth in envelope) {
            val t = truth.copy(litres = 3.0, powerMeterGainError = -0.02)
            val r = CookScenario(entered = roast, enteredLitres = 3.0, calorimetry = CalorimetryOptions(), maxCookSeconds = 10 * 3600).run(t)
            check(r, roast, "roast+meter")
            if (r.calibration?.confident == true) confident++
        }
        assertTrue(confident >= envelope.size / 2, "calorimetry confident in only $confident of ${envelope.size} roasts")
    }

    /**
     * Inputs entered wrongly (outside what the model can know about). Calorimetry must not make
     * "done" worse: at the moment it is declared, the true core must be at the target (within the
     * tolerance), or at least no further below it than without calorimetry.
     */
    @Test
    fun calorimetryNeverMakesDonenessWorse() {
        val truths = listOf(
            Truth(thicknessFactor = 1.15),
            Truth(thicknessFactor = 0.87),
            Truth(initialFoodC = 12.0),
            Truth(alphaScale = 1.3),
            Truth(alphaScale = 0.85),
        )
        val ok = roast.targetCoreC - roast.coreTolerance - 0.1
        for (truth in truths) {
            val t = truth.copy(litres = 3.0, powerMeterGainError = 0.0)
            fun run(c: CalorimetryOptions?) =
                CookScenario(entered = roast, enteredLitres = 3.0, calorimetry = c, maxCookSeconds = 10 * 3600).run(t)
            val off = run(null)
            val on = run(CalorimetryOptions())
            val coreOn = on.trueCoreAtDone!!
            val coreOff = off.trueCoreAtDone!!
            assertTrue(
                coreOn >= minOf(ok, coreOff - 0.1),
                "$truth: core ${"%.2f".format(coreOn)} °C at 'done' with calorimetry, ${"%.2f".format(coreOff)} °C without",
            )
            assertTrue(on.trueCorePeak <= roast.targetCoreC + roast.guardCoreC + 0.05, "$truth: overshoot ${on.trueCorePeak}")
        }
    }
}
