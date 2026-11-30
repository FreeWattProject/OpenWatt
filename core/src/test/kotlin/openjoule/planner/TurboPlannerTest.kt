package openjoule.planner

import openjoule.thermal.FoodModel
import openjoule.thermal.FoodShape
import openjoule.thermal.FoodSolver
import openjoule.thermal.Foods
import openjoule.thermal.LethalityAccumulator
import openjoule.thermal.Pathogen
import openjoule.thermal.ShapeFit
import openjoule.thermal.WaterBath
import openjoule.thermal.WaterParams
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TurboPlannerTest {
    private val planner = TurboPlanner()
    private val bath = WaterParams.guess(litres = 5.0, heaterPower = 800.0)

    private fun steak(mm: Double, grams: Double, target: Double, mode: Aggressiveness = Aggressiveness.NORMAL) =
        CookRequest(Foods.BEEF, FoodShape.fromWeight(mm / 1000, grams / 1000, Foods.BEEF), grams / 1000, target, aggressiveness = mode)

    @Test
    fun turboIsNeverSlowerThanStandardAndIsFeasible() {
        for (req in listOf(steak(20.0, 250.0, 54.0), steak(35.0, 450.0, 57.0), steak(50.0, 700.0, 60.0))) {
            val plan = planner.plan(req, bath)
            assertTrue(plan.outcome.feasible(req), "infeasible plan for $req")
            assertTrue(plan.doneAfter <= plan.standard.doneAt!!, "turbo slower than standard for $req")
        }
    }

    /**
     * US12144454B2 Fig. 6A: 55 °C target, bath raised to ~70 °C for ~30 min, done in roughly half
     * the conventional time. The patent treats the food's properties as known (selected by food type
     * and cut), so compare with the guard model switched off. That shape also needs a bath that sheds
     * heat quickly once the heater is off.
     */
    @Test
    fun reproducesThePatentExampleWhenFoodPropertiesAreTrusted() {
        val fastCooling = WaterParams(heatCapacity = 3.0 * 4186 + 1000, lossCoefficient = 25.0, heaterPower = 1100.0)
        val req = steak(30.0, 400.0, 55.0, Aggressiveness.FAST).copy(guardCoreC = 50.0, guardBandMm = 100.0)
        val plan = planner.plan(req, fastCooling)
        val saved = 1 - plan.doneAfter / plan.standard.doneAt!!
        assertTrue(plan.highC >= 65.0, "high setpoint ${plan.highC}")
        assertTrue(plan.switchAfter in 900.0..2700.0, "hot phase ${plan.switchAfter / 60} min")
        assertTrue(saved >= 0.4, "only ${"%.0f".format(saved * 100)} % faster")
    }

    /** The guard costs speed, never correctness: guarded plans are still faster than standard. */
    @Test
    fun guardedPlanTradesSpeedForRobustness() {
        val fastCooling = WaterParams(heatCapacity = 3.0 * 4186 + 1000, lossCoefficient = 25.0, heaterPower = 1100.0)
        val req = steak(30.0, 400.0, 55.0, Aggressiveness.FAST)
        val guarded = planner.plan(req, fastCooling)
        val trusted = planner.plan(req.copy(guardCoreC = 50.0, guardBandMm = 100.0), fastCooling)
        assertTrue(guarded.isTurbo)
        assertTrue(guarded.doneAfter < guarded.standard.doneAt!!)
        assertTrue(trusted.doneAfter <= guarded.doneAfter)
    }

    /**
     * Without a probe the real meat could be anywhere in the literature range. Replay the plan's
     * setpoint program against "true" foods sampled across that range and check the promises hold.
     */
    @Test
    fun planIsRobustAcrossPlausibleFoodProperties() {
        val req = steak(30.0, 400.0, 56.0)
        val plan = planner.plan(req, bath)
        assertTrue(plan.isTurbo)
        val f = req.food
        val shapes = listOf(ShapeFit.Calibration.CONSERVATIVE, ShapeFit.Calibration.LATE)
        for (alpha in listOf(f.alphaMin, f.alphaNominal, f.alphaMax)) for (h in listOf(95.0, 155.0)) for (cal in shapes) {
            val truth = ShapeFit.modelFor(req.shape, f, alpha, h, cal)
            val r = replay(plan, truth)
            val tag = "α=$alpha h=$h $cal"
            assertTrue(r.corePeak <= req.targetCoreC + req.guardCoreC + 0.05, "$tag core peak ${r.corePeak}")
            assertTrue(r.bandMm <= req.aggressiveness.maxBandMm + req.guardBandMm + 0.5, "$tag band ${r.bandMm}")
            assertTrue(r.finalCore > req.targetCoreC - 0.5, "$tag never got done: ${r.finalCore}")
        }
    }

    @Test
    fun pasteurizationIsNeverClaimedEarly() {
        val req = CookRequest(
            Foods.CHICKEN, FoodShape.fromWeight(0.03, 0.25, Foods.CHICKEN), 0.25, 62.0, pasteurize = Pathogen.LISTERIA_6D,
        )
        val plan = planner.plan(req, bath)
        val safeAt = assertNotNull(plan.outcome.safeAt)
        val f = req.food
        for (alpha in listOf(f.alphaMin, f.alphaMax)) for (h in listOf(95.0, 155.0)) {
            val truth = ShapeFit.modelFor(req.shape, f, alpha, h, ShapeFit.Calibration.CONSERVATIVE)
            val r = replay(plan, truth, Pathogen.LISTERIA_6D, until = safeAt)
            assertTrue(r.logReduction!! >= 6.0 - 0.05, "α=$alpha h=$h only ${r.logReduction} log at claimed safe time")
        }
    }

    private data class Replay(val corePeak: Double, val bandMm: Double, val finalCore: Double, val logReduction: Double?)

    private fun replay(plan: Plan, truth: FoodModel, pathogen: Pathogen? = null, until: Double = 6 * 3600.0): Replay {
        val req = plan.request
        val food = FoodSolver(truth, req.initialFoodC, 40)
        val water = WaterBath(plan.water, plan.highC)
        val lr = pathogen?.let { LethalityAccumulator(it) }
        val dt = 5.0
        var t = 0.0
        var peak = food.core
        var heatFlow = 0.0
        while (t < until) {
            val sp = if (t < plan.switchAfter) plan.highC else req.targetCoreC
            val w0 = water.temperature
            val c0 = food.core
            // Water sees the true food's heat uptake from the previous step.
            water.step(dt, sp, heatFlow)
            val dMean = food.step(dt, w0, water.temperature)
            heatFlow = dMean * req.food.heatCapacity(req.massKg) / dt
            lr?.add(dt, c0, food.core)
            peak = maxOf(peak, food.core)
            t += dt
        }
        return Replay(peak, food.bandDepthAbove(req.targetCoreC + req.aggressiveness.overTargetC) * 1000, food.core, lr?.logReduction)
    }
    /** Measured on the owner's uncovered 6 L stainless pot (cook 1, 2026-10-05). */
    private val openPot = WaterParams(heatCapacity = 26000.0, lossCoefficient = 0.35, heaterPower = 850.0, evaporation = 4.6)

    /** Cook 1's puck with pasteurization and a 2.2 °C allowance: the case that left a more-done ring. */
    private fun pasteurizedPuck() = CookRequest(
        Foods.BEEF, FoodShape.Slab(0.030), 0.142, 56.1, initialFoodC = 4.0,
        pasteurize = Pathogen.LISTERIA_6D, maxCoreOvershoot = 2.2, guardCoreC = 2.2,
    )

    @Test
    fun edgeExcessIsReportedAndCapped() {
        val req = pasteurizedPuck()
        val free = planner.plan(req, openPot)
        assertTrue(free.isTurbo && free.outcome.edgeExcessCMin > 150, "uncapped edge excess ${free.outcome.edgeExcessCMin}")
        val capped = planner.plan(req.copy(maxEdgeExcessCMin = 60.0), openPot)
        assertTrue(capped.outcome.feasible(capped.request))
        assertTrue(capped.outcome.edgeExcessCMin <= 60.0 + 1e-9, "capped edge excess ${capped.outcome.edgeExcessCMin}")
        assertTrue(capped.readyAfter!! >= free.readyAfter!!, "a tighter edge cannot be faster")
        assertTrue(capped.readyAfter!! <= capped.standard.readyAt(req)!!, "never slower than standard")
    }

    @Test
    fun dropByDoneSwitchesBeforeTheCoreIsDone() {
        val req = pasteurizedPuck()
        val holdHigh = planner.plan(req, openPot)
        // Pasteurization is the bottleneck, so without the option the bath stays high past "done".
        assertTrue(holdHigh.switchAfter > holdHigh.outcome.doneAt!!)
        val drop = planner.plan(req.copy(dropByDone = true), openPot)
        assertTrue(drop.isTurbo)
        assertTrue(drop.switchAfter <= drop.outcome.doneAt!! + 1e-9, "switch ${drop.switchAfter} after done ${drop.outcome.doneAt}")
        assertTrue(drop.outcome.edgeExcessCMin < holdHigh.outcome.edgeExcessCMin)
        assertNotNull(drop.outcome.safeAt)
    }
}
