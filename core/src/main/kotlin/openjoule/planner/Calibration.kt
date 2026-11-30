package openjoule.planner

import openjoule.thermal.CalorimetryEstimate

/**
 * Narrows the three food models with a bath-calorimetry estimate, asymmetrically so that a wrong
 * estimate can never make the cook less safe than the uncalibrated plan:
 *
 * - **slow** (pasteurization) can only get slower: α = min(literature minimum, lower bound of the
 *   estimate). Calorimetry never shortens a "safe at" time. If the food is clearly slower than
 *   the literature allows, the safety time gets longer.
 * - **fast** (overshoot guard) moves to the upper bound of the estimate. This is the speed gain:
 *   a tighter guard allows a longer hot phase. If the estimate says the food is faster than
 *   the literature maximum, the guard widens instead. It never drops below the nominal model.
 * - **nominal** (doneness) moves to the *lower* bound, kept between the other two: "done" is
 *   declared when even food at the slow end of what was measured is done. The lower bound rather
 *   than the median because the bath measures the food's total heat uptake, which shows only part
 *   of the effect when a piece is thicker (and narrower) than entered.
 *
 * An estimate that is not [CalorimetryEstimate.confident] changes nothing.
 */
fun FoodModels.calibrated(estimate: CalorimetryEstimate?): FoodModels {
    if (estimate == null || !estimate.confident) return this
    val base = nominal.alpha
    val slowAlpha = minOf(slow.alpha, estimate.scaleLow * base)
    val fastAlpha = maxOf(estimate.scaleHigh * base, slowAlpha)
    val nominalAlpha = (estimate.scaleLow * base).coerceIn(slowAlpha, fastAlpha)
    return FoodModels(
        slow = slow.copy(alpha = slowAlpha),
        nominal = nominal.copy(alpha = nominalAlpha),
        fast = fast.copy(alpha = maxOf(fastAlpha, nominalAlpha)),
    )
}
