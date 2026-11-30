package openjoule.thermal

import kotlin.math.abs

/**
 * Online estimate of the bath's [WaterParams] from temperature readings alone.
 *
 * The patent fits its water model from measured heater power. The Anova Mini does not report power,
 * so instead we use the two regimes where the power is known anyway:
 *  - heating towards a setpoint well above the water: heater at full rated power (u = 1)
 *  - coasting down from above the setpoint: heater off (u = 0)
 * Samples taken while the cooker is holding at its setpoint carry no information and are skipped.
 *
 * Over each window [t1, t2] the energy balance integrates to a regression that is linear in
 * θ = [a, b] = [P/C, UA/C]:
 *
 *     ΔT + (1/C)∫F dt = a·∫u dt − b·∫(T − T_amb) dt
 *
 * solved by recursive least squares, seeded with a prior so early estimates stay sensible.
 *
 * A known evaporation term in the prior ([WaterParams.evaporation]) is subtracted before the fit and
 * carried into [estimate], so UA is then only the linear part of the loss.
 */
class WaterEstimator(
    prior: WaterParams,
    /** Relative 1-σ uncertainty of the prior. */
    priorUncertainty: Double = 0.5,
    private val windowSeconds: Double = 60.0,
    /** Readings within this distance of the setpoint count as "holding" and are ignored. */
    private val holdBand: Double = 0.3,
    /** Variance of a window's ΔT measurement, °C² (0.1 °C display resolution). */
    private val noiseVariance: Double = 0.01,
) {
    private val heaterPower = prior.heaterPower
    private val ambient = prior.ambient
    private val evaporationModel = prior
    private val theta = doubleArrayOf(prior.heaterPower / prior.heatCapacity, prior.lossCoefficient / prior.heatCapacity)
    private val cov = arrayOf(
        doubleArrayOf((theta[0] * priorUncertainty).let { it * it }, 0.0),
        doubleArrayOf(0.0, (theta[1] * priorUncertainty).let { it * it }),
    )

    private data class Sample(val t: Double, val temp: Double, val u: Int, val food: Double)

    private val window = ArrayList<Sample>()

    var windowsUsed = 0
        private set

    val estimate: WaterParams
        get() {
            val c = heaterPower / theta[0]
            return evaporationModel.copy(heatCapacity = c, lossCoefficient = (theta[1] * c).coerceAtLeast(0.0))
        }

    /**
     * Feed one reading. [foodHeatFlow] is the model's estimate of the watts going into the food
     * (0 when the bath is empty).
     */
    fun add(timeSeconds: Double, tempC: Double, setpointC: Double, foodHeatFlow: Double = 0.0) {
        val u = when {
            tempC < setpointC - holdBand -> 1
            tempC > setpointC + holdBand -> 0
            else -> -1
        }
        if (u < 0 || (window.isNotEmpty() && window.last().u != u)) {
            window.clear()
            if (u < 0) return
        }
        window += Sample(timeSeconds, tempC, u, foodHeatFlow)
        if (window.last().t - window.first().t >= windowSeconds) {
            update(window)
            val last = window.last()
            window.clear()
            window += last
        }
    }

    private fun update(samples: List<Sample>) {
        var intU = 0.0
        var intExcess = 0.0
        var intFood = 0.0
        var intEvaporation = 0.0
        for (i in 1 until samples.size) {
            val p = samples[i - 1]
            val q = samples[i]
            val dt = q.t - p.t
            intU += dt * p.u
            intExcess += dt * ((p.temp + q.temp) / 2 - ambient)
            intFood += dt * (p.food + q.food) / 2
            intEvaporation += dt * evaporationModel.evaporationLoss((p.temp + q.temp) / 2)
        }
        val c = heaterPower / theta[0]
        val y = samples.last().temp - samples.first().temp + (intFood + intEvaporation) / c
        val phi = doubleArrayOf(intU, -intExcess)
        if (abs(phi[0]) + abs(phi[1]) == 0.0) return

        // RLS: K = Pφ / (σ² + φᵀPφ); θ += K(y − φᵀθ); P −= KφᵀP
        val pPhi = doubleArrayOf(
            cov[0][0] * phi[0] + cov[0][1] * phi[1],
            cov[1][0] * phi[0] + cov[1][1] * phi[1],
        )
        val denom = noiseVariance + phi[0] * pPhi[0] + phi[1] * pPhi[1]
        val k = doubleArrayOf(pPhi[0] / denom, pPhi[1] / denom)
        val err = y - (phi[0] * theta[0] + phi[1] * theta[1])
        theta[0] += k[0] * err
        theta[1] += k[1] * err
        // Keep the model physical.
        theta[0] = theta[0].coerceAtLeast(1e-6)
        theta[1] = theta[1].coerceAtLeast(0.0)
        val p00 = cov[0][0] - k[0] * pPhi[0]
        val p01 = cov[0][1] - k[0] * pPhi[1]
        val p10 = cov[1][0] - k[1] * pPhi[0]
        val p11 = cov[1][1] - k[1] * pPhi[1]
        cov[0][0] = p00; cov[0][1] = p01; cov[1][0] = p10; cov[1][1] = p11
        windowsUsed++
    }
}
