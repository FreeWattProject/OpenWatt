package openjoule.planner

import openjoule.thermal.Convection
import openjoule.thermal.FoodModel
import openjoule.thermal.FoodSolver
import openjoule.thermal.LethalityAccumulator
import openjoule.thermal.ShapeFit
import openjoule.thermal.WaterBath
import openjoule.thermal.WaterParams

/**
 * Three bracketing models of the same piece of food. Without a probe the core temperature is never
 * measured, so the planner reasons about the whole plausible range of food properties
 * (Baldwin Table A.4 for α, 95–155 W/m²·K for h, two shape calibrations; see [ShapeFit]):
 *
 * - [slow]: lowest α and h, conservative shape. Decides pasteurization, exactly as Baldwin's Table 2
 *   does, so the food is never declared safe early.
 * - [nominal]: typical α and h, conservative shape (the setup behind Baldwin's Table 1). Decides
 *   when the food is done and must satisfy the user's gray-band and core-overshoot limits. Its heat
 *   uptake drives the water model.
 * - [fast]: highest α and h, late shape calibration. A guard rail: even for meat at the fast end of
 *   the literature, the core and edges may only exceed the limits by [CookRequest.guardCoreC] and
 *   [CookRequest.guardBandMm].
 */
data class FoodModels(val slow: FoodModel, val nominal: FoodModel, val fast: FoodModel) {
    companion object {
        fun of(request: CookRequest): FoodModels {
            val f = request.food
            val conservative = ShapeFit.modelFor(request.shape, f, f.alphaMin, Convection.H_MIN, ShapeFit.Calibration.CONSERVATIVE)
            val late = ShapeFit.modelFor(request.shape, f, f.alphaMax, Convection.H_MAX, ShapeFit.Calibration.LATE)
            return FoodModels(
                slow = conservative,
                nominal = conservative.copy(alpha = f.alphaNominal, h = Convection.H_NOMINAL),
                fast = late,
            )
        }
    }
}

/** Everything needed to predict a cook forward from "now": the bath and the three food models. */
class CookState(
    val water: WaterBath,
    val slow: FoodSolver,
    val nominal: FoodSolver,
    val fast: FoodSolver,
    val lethality: LethalityAccumulator?,
    /** Seconds since the food went in. */
    var time: Double = 0.0,
    private val foodHeatCapacity: Double,
) {
    /** Watts flowing into the food during the last step, from the nominal model. */
    var foodHeatFlow = 0.0
        private set

    fun copy() = CookState(water.copy(), slow.copy(), nominal.copy(), fast.copy(), lethality?.copy(), time, foodHeatCapacity)
        .also { it.foodHeatFlow = foodHeatFlow }

    /** A copy whose bath uses updated [params] (e.g. from the live estimator) at a measured temperature. */
    fun withWater(params: WaterParams, temperature: Double) =
        CookState(WaterBath(params, temperature), slow.copy(), nominal.copy(), fast.copy(), lethality?.copy(), time, foodHeatCapacity)
            .also { it.foodHeatFlow = foodHeatFlow }

    /** Advance [dt] s with the cooker regulating to [setpoint]. */
    fun step(dt: Double, setpoint: Double) {
        val w0 = water.temperature
        water.step(dt, setpoint, foodHeatFlow)
        advanceFood(dt, w0, water.temperature)
    }

    /**
     * Advance the food only, driven by a *measured* water temperature ramp. Used while cooking:
     * the food models act as an observer of the core temperature we cannot measure.
     */
    fun advanceFood(dt: Double, waterStart: Double, waterEnd: Double) {
        val core0 = slow.core
        slow.step(dt, waterStart, waterEnd)
        fast.step(dt, waterStart, waterEnd)
        val dMean = nominal.step(dt, waterStart, waterEnd)
        foodHeatFlow = dMean * foodHeatCapacity / dt
        lethality?.add(dt, core0, slow.core)
        time += dt
    }

    companion object {
        fun start(
            request: CookRequest,
            water: WaterParams,
            waterTemp: Double,
            models: FoodModels = FoodModels.of(request),
            nodes: Int = 30,
        ): CookState {
            fun solver(m: FoodModel) = FoodSolver(m, request.initialFoodC, nodes)
            return CookState(
                water = WaterBath(water, waterTemp),
                slow = solver(models.slow),
                nominal = solver(models.nominal),
                fast = solver(models.fast),
                lethality = request.pasteurize?.let { LethalityAccumulator(it) },
                foodHeatCapacity = request.food.heatCapacity(request.massKg),
            )
        }
    }
}

data class TrajectoryPoint(
    val time: Double,
    val setpoint: Double,
    val water: Double,
    val coreSlow: Double,
    val coreNominal: Double,
    val coreFast: Double,
    val surfaceNominal: Double,
    val logReduction: Double?,
)

data class Outcome(
    /** Seconds after food-in at which the nominal core reached target − tolerance; null if never. */
    val doneAt: Double?,
    /** Seconds after food-in at which the slow core was pasteurized; null if not requested or never. */
    val safeAt: Double?,
    /** Gray band of the nominal model, mm. */
    val bandMm: Double,
    val corePeak: Double,
    /** Gray band of the fast-heating guard model, mm. */
    val guardBandMm: Double,
    val guardCorePeak: Double,
    val maxWater: Double,
    val trajectory: List<TrajectoryPoint>,
    /** When the setpoint dropped to the target, s after food-in (0 for a plain cook). */
    val switchAt: Double = 0.0,
    /** Nominal model: ∫ max(0, T(edge) − target) dt, °C·min (see [CookRequest.maxEdgeExcessCMin]). */
    val edgeExcessCMin: Double = 0.0,
    /** Nominal model: highest temperature reached at the edge depth, °C. */
    val edgePeak: Double = 0.0,
) {
    fun feasible(request: CookRequest): Boolean {
        val target = request.targetCoreC
        val a = request.aggressiveness
        val edgeCap = request.maxEdgeExcessCMin
        return doneAt != null &&
            bandMm <= a.maxBandMm + 1e-9 &&
            corePeak <= target + request.maxCoreOvershoot + 1e-9 &&
            guardBandMm <= a.maxBandMm + request.guardBandMm + 1e-9 &&
            guardCorePeak <= target + request.guardCoreC + 1e-9 &&
            (edgeCap == null || edgeExcessCMin <= edgeCap + 1e-9) &&
            (!request.dropByDone || switchAt <= doneAt + 1e-9)
    }

    /** When the user can eat: done, and safe if pasteurization was requested. */
    fun readyAt(request: CookRequest): Double? =
        if (request.pasteurize == null) doneAt else if (doneAt == null || safeAt == null) null else maxOf(doneAt, safeAt)
}

/**
 * Run a two-stage program: hold [high] until absolute time [switchAt] (s since food-in), then hold
 * the target. Stops when the outcome is settled or [maxDuration] is reached.
 */
fun simulate(
    request: CookRequest,
    start: CookState,
    high: Double,
    switchAt: Double,
    dt: Double = 10.0,
    maxDuration: Double = 24 * 3600.0,
    sampleEvery: Double = 0.0,
): Outcome {
    val s = start.copy()
    val target = request.targetCoreC
    val doneLevel = target - request.coreTolerance
    var doneAt: Double? = if (s.nominal.core >= doneLevel) s.time else null
    var safeAt: Double? = if (s.lethality?.done == true) s.time else null
    var maxWater = s.water.temperature
    var corePeak = s.nominal.core
    var guardPeak = s.fast.core
    val edgeDepth = request.edgeDepthMm / 1000
    var edgeExcess = 0.0
    var edgePeak = s.nominal.temperatureAtDepth(edgeDepth)
    val traj = ArrayList<TrajectoryPoint>()
    var nextSample = s.time

    fun record(setpoint: Double) {
        if (sampleEvery > 0 && s.time >= nextSample) {
            traj += TrajectoryPoint(
                s.time, setpoint, s.water.temperature, s.slow.core, s.nominal.core, s.fast.core, s.nominal.surface, s.lethality?.logReduction,
            )
            nextSample += sampleEvery
        }
    }

    val end = start.time + maxDuration
    while (s.time < end) {
        val setpoint = if (s.time < switchAt) high else target
        record(setpoint)
        val fastBefore = s.fast.core
        val nominalBefore = s.nominal.core
        s.step(dt, setpoint)
        maxWater = maxOf(maxWater, s.water.temperature)
        corePeak = maxOf(corePeak, s.nominal.core)
        guardPeak = maxOf(guardPeak, s.fast.core)
        val edge = s.nominal.temperatureAtDepth(edgeDepth)
        edgeExcess += dt * maxOf(0.0, edge - target) / 60
        edgePeak = maxOf(edgePeak, edge)
        if (doneAt == null && s.nominal.core >= doneLevel) doneAt = s.time
        if (safeAt == null && s.lethality?.done == true) safeAt = s.time
        val settled = s.time >= switchAt &&
            doneAt != null &&
            (request.pasteurize == null || safeAt != null) &&
            s.water.temperature <= target + 0.25 &&
            // Cores are near target and no longer rising, so the peaks (band, overshoot) are final.
            s.fast.core >= target - 0.25 && s.fast.core - fastBefore <= 1e-3 &&
            s.nominal.core - nominalBefore <= 1e-3
        if (settled) break
    }
    record(if (s.time < switchAt) high else target)
    val bandAt = target + request.aggressiveness.overTargetC
    return Outcome(
        doneAt = doneAt,
        safeAt = safeAt,
        bandMm = s.nominal.bandDepthAbove(bandAt) * 1000,
        corePeak = corePeak,
        guardBandMm = s.fast.bandDepthAbove(bandAt) * 1000,
        guardCorePeak = guardPeak,
        maxWater = maxWater,
        trajectory = traj,
        switchAt = switchAt,
        edgeExcessCMin = edgeExcess,
        edgePeak = edgePeak,
    )
}
