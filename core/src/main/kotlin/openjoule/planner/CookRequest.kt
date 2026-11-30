package openjoule.planner

import openjoule.thermal.FoodShape
import openjoule.thermal.FoodType
import openjoule.thermal.Pathogen

/**
 * How far the planner may push the water above the target. The constraint is expressed the way a
 * cook sees the result: the depth of the "gray band" (tissue whose peak temperature exceeded
 * target + [overTargetC]) must stay within [maxBandMm]. This is the patent's "acceptable temperature
 * gradient" / "how hot the edges of the food item can get", made concrete.
 */
data class Aggressiveness(
    val id: String,
    val overTargetC: Double,
    val maxBandMm: Double,
    /** Never set the water more than this far above the target. */
    val maxBoostC: Double,
) {
    companion object {
        val GENTLE = Aggressiveness("gentle", overTargetC = 2.0, maxBandMm = 2.0, maxBoostC = 6.0)
        val NORMAL = Aggressiveness("normal", overTargetC = 3.0, maxBandMm = 3.0, maxBoostC = 10.0)
        val FAST = Aggressiveness("fast", overTargetC = 3.0, maxBandMm = 5.0, maxBoostC = 15.0)
        val ALL = listOf(GENTLE, NORMAL, FAST)
    }
}

data class CookRequest(
    val food: FoodType,
    val shape: FoodShape,
    val massKg: Double,
    val targetCoreC: Double,
    val initialFoodC: Double = 5.0,
    val aggressiveness: Aggressiveness = Aggressiveness.NORMAL,
    /** If set, "done" also requires this log reduction at the core. */
    val pasteurize: Pathogen? = null,
    /** Core counts as done at target − this (Baldwin's Table 1 uses 0.5 °C). */
    val coreTolerance: Double = 0.5,
    /** The nominal model's core may not exceed target + this. */
    val maxCoreOvershoot: Double = 0.5,
    /** The fast-heating guard model's core may not exceed target + this. */
    val guardCoreC: Double = 1.5,
    /** The guard model's gray band may exceed [Aggressiveness.maxBandMm] by at most this. */
    val guardBandMm: Double = 2.0,
    /**
     * Cap on the nominal model's edge excess, °C·min: ∫ max(0, T(edge) − target) dt at [edgeDepthMm]
     * below the surface. A slightly-more-done ring that the gray band (target + overTargetC) misses.
     * Null: reported but not limited.
     */
    val maxEdgeExcessCMin: Double? = null,
    /** Depth at which [maxEdgeExcessCMin] is measured, mm. */
    val edgeDepthMm: Double = 2.0,
    /**
     * Drop the setpoint to the target no later than the moment the nominal core is done, then hold
     * (pasteurization, if requested, finishes at the target). Without this, a cook limited by
     * pasteurization may keep the bath high until it is safe, which is faster but cooks the edges longer.
     */
    val dropByDone: Boolean = false,
) {
    init {
        require(massKg > 0)
        require(maxEdgeExcessCMin == null || maxEdgeExcessCMin >= 0)
        require(edgeDepthMm >= 0)
        require(targetCoreC in 40.0..95.0) { "target out of sous vide range" }
        require(initialFoodC < targetCoreC)
    }
}
