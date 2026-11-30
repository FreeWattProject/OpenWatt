package openjoule.planner

import openjoule.thermal.WaterParams

/**
 * A two-stage "Turbo" program, as in US12144454B2 (Fig. 6A): preheat the bath to [highC], put the
 * food in, hold [highC] until [switchAfter] seconds, then drop the setpoint to the target. The
 * heater goes off and the bath coasts down while the food's core finishes rising to the target.
 *
 * When [isTurbo] is false the plan is ordinary sous vide (bath at target the whole time).
 */
data class Plan(
    val request: CookRequest,
    val water: WaterParams,
    val highC: Double,
    val switchAfter: Double,
    val outcome: Outcome,
    /** Ordinary sous vide at the target, for comparison. */
    val standard: Outcome,
) {
    val isTurbo: Boolean get() = highC > request.targetCoreC
    val doneAfter: Double get() = outcome.doneAt!!
    val readyAfter: Double? get() = outcome.readyAt(request)
}

/**
 * Searches the program space described in US12144454B2: for each candidate high setpoint the
 * longest feasible hot phase is found by bisection (later switch ⇒ faster but hotter edges and core,
 * so feasibility is monotone), then the candidate with the earliest ready time wins.
 */
class TurboPlanner(
    private val dt: Double = 10.0,
    private val highStep: Double = 0.5,
    /** Switch-time resolution, s. */
    private val switchResolution: Double = 15.0,
    private val nodes: Int = 30,
) {
    fun plan(request: CookRequest, water: WaterParams, deviceMaxC: Double = 92.0, trajectorySample: Double = 60.0): Plan {
        val target = request.targetCoreC
        val models = FoodModels.of(request)
        val standardStart = CookState.start(request, water, target, models, nodes)
        val standard = simulate(request, standardStart, target, 0.0, dt, sampleEvery = trajectorySample)
        val standardReady = standard.readyAt(request)
            ?: error("food never reaches target; check inputs")

        var best = Plan(request, water, target, 0.0, standard, standard)
        var bestReady = standardReady
        val maxHigh = minOf(target + request.aggressiveness.maxBoostC, deviceMaxC)
        var high = target + highStep
        while (high <= maxHigh + 1e-9) {
            val start = CookState.start(request, water, high, models, nodes)
            val switchAt = longestFeasibleSwitch(request, start, high, standardReady)
            if (switchAt != null) {
                val outcome = simulate(request, start, high, switchAt, dt)
                val ready = outcome.readyAt(request)
                if (ready != null && ready < bestReady - 1.0) {
                    bestReady = ready
                    best = Plan(request, water, high, switchAt, outcome, standard)
                }
            }
            high += highStep
        }
        if (!best.isTurbo) return best
        // Re-run the winner with trajectory sampling for display.
        val start = CookState.start(request, water, best.highC, models, nodes)
        return best.copy(outcome = simulate(request, start, best.highC, best.switchAfter, dt, sampleEvery = trajectorySample))
    }

    /**
     * Recompute when to drop the setpoint, from the live state of a cook in progress (receding
     * horizon). Returns an absolute time (s since food-in); a value ≤ [CookState.time] means
     * "switch now".
     */
    fun replanSwitch(request: CookRequest, now: CookState, high: Double, horizon: Double): Double {
        val sw = longestFeasibleSwitch(request, now, high, horizon, earliest = now.time)
        return sw ?: now.time
    }

    private fun longestFeasibleSwitch(
        request: CookRequest,
        start: CookState,
        high: Double,
        horizon: Double,
        earliest: Double = start.time,
    ): Double? {
        fun feasible(sw: Double) = simulate(request, start, high, sw, dt).feasible(request)
        if (!feasible(earliest)) return null
        var lo = earliest
        var hi = maxOf(earliest, horizon)
        if (feasible(hi)) return hi
        while (hi - lo > switchResolution) {
            val mid = (lo + hi) / 2
            if (feasible(mid)) lo = mid else hi = mid
        }
        return lo
    }
}
