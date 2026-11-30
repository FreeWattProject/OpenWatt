package openjoule.thermal

import kotlin.math.pow

/**
 * First-order thermal-death kinetics (Baldwin, Appendix A):
 *
 *     LR = (1/D_ref) ∫ 10^((T(t) − T_ref)/z) dt
 */
data class Pathogen(
    val name: String,
    /** Decimal reduction time at [referenceTemp], seconds. */
    val dRefSeconds: Double,
    /** °C */
    val referenceTemp: Double,
    /** °C */
    val z: Double,
    /** Required log10 reduction. */
    val targetLogReduction: Double,
) {
    /** Log reductions per second while held at [tempC]. */
    fun rate(tempC: Double): Double = 10.0.pow((tempC - referenceTemp) / z) / dRefSeconds

    companion object {
        /**
         * Baldwin's Table 2 criterion: "2 minutes at 70 °C with z = 7.5 °C for a million to one
         * reduction in L. monocytogenes", which "applies to all foods" (FDA 2011). D70 = 2 min / 6.
         */
        val LISTERIA_6D = Pathogen("L. monocytogenes", dRefSeconds = 120.0 / 6, referenceTemp = 70.0, z = 7.5, targetLogReduction = 6.0)
    }
}

/** Accumulates log reductions at one point of the food (use the core: it heats slowest). */
class LethalityAccumulator(val pathogen: Pathogen, initial: Double = 0.0) {
    var logReduction: Double = initial
        private set

    val done: Boolean get() = logReduction >= pathogen.targetLogReduction

    /** Trapezoidal update over a step of [dt] seconds. */
    fun add(dt: Double, tempStart: Double, tempEnd: Double) {
        // Below ~50 °C the rate is negligible (and the kinetics model is not valid anyway).
        if (tempStart < 50.0 && tempEnd < 50.0) return
        logReduction += dt * (pathogen.rate(tempStart) + pathogen.rate(tempEnd)) / 2
    }

    fun copy() = LethalityAccumulator(pathogen, logReduction)
}
