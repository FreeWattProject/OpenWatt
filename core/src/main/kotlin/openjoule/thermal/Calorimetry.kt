package openjoule.thermal

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/** What the heater is known to be doing during a reading. */
enum class HeaterState { ON, OFF, UNKNOWN }

data class CalorimetryConfig(
    /** Length of one regression window, s. */
    val windowSeconds: Double = 30.0,
    /** Readings this long after the heater state changes are skipped (element and sensor lag), s. */
    val settleSeconds: Double = 20.0,
    /** A gap between readings longer than this breaks a run (lost link), s. */
    val maxGapSeconds: Double = 20.0,
    /**
     * Expected variance of one reading, °C²: rounding to 0.1 °C plus sensor noise. Only used to judge
     * the fit ([CalorimetryEstimate.reducedChi2]); the fit itself uses the residual variance, but
     * never less than [readingVarianceFloor].
     */
    val readingVariance: Double = 0.0015,
    /**
     * Least variance assumed for one reading, °C²: rounding to 0.1 °C alone is 0.1²/12. Residuals can
     * look smaller (a held temperature reads the same value for minutes), but the rounding still
     * hides up to ±0.05 °C.
     */
    val readingVarianceFloor: Double = 0.1 * 0.1 / 12,
    /**
     * Least relative half-width of the reported interval: model and discretisation error that no
     * amount of data averages away.
     */
    val minRelativeHalfWidth: Double = 0.05,
    /** Range of the α multiplier searched, relative to the nominal food model. */
    val scaleMin: Double = 0.4,
    val scaleMax: Double = 2.5,
    val gridPoints: Int = 37,
    /** Points of the second, finer grid around where the posterior has its mass. */
    val fineGridPoints: Int = 41,
    /**
     * Prior 1-σ of the heat-uptake gain. The gain absorbs errors in the bath's heat capacity
     * (litres), the food's mass and heat capacity, and its starting temperature.
     */
    val gainSigma: Double = 0.3,
    /** The food solver is stepped at least this often, s; water is linear in between. */
    val solverStepSeconds: Double = 20.0,
    val solverNodes: Int = 20,
    /** Heater-off time with food in the bath needed before an estimate can be trusted, s. */
    val minFoodOffSeconds: Double = 600.0,
    /** An estimate is trusted only if its 95 % interval is narrower than this ratio (high / low). */
    val maxIntervalRatio: Double = 1.6,
    /** ...and if the residuals are no worse than this many times the expected noise. */
    val maxReducedChi2: Double = 6.0,
)

/**
 * Result of [BathCalorimeter.estimate]. [scale] multiplies the nominal model's α: an effective rate
 * of the food's *total* heat uptake. It does not reliably show a piece that is thicker than entered
 * (same weight, smaller footprint), whose core is slow while its total uptake barely changes.
 */
data class CalorimetryEstimate(
    /** Posterior median. */
    val scale: Double,
    /** 2.5 % and 97.5 % posterior quantiles. */
    val scaleLow: Double,
    val scaleHigh: Double,
    /** Fitted heat-uptake gain (1 = the bath, food and starting temperature are as entered). */
    val gain: Double,
    /** Fitted bath heat loss at the operating temperature, W/K. */
    val lossCoefficient: Double,
    /** Heater-off seconds with food in the bath that went into the fit. */
    val foodOffSeconds: Double,
    val windows: Int,
    /** Residual variance relative to [CalorimetryConfig.readingVariance] (≈1 when the model fits). */
    val reducedChi2: Double,
    /** All the conditions in [CalorimetryConfig] for using this estimate are met. */
    val confident: Boolean,
)

/**
 * Uses the water bath as a calorimeter to measure how fast the food actually takes up heat.
 *
 * Whenever the heater state is known, the bath's energy balance over a window [t1, t2] is
 *
 *     ΔT = a·∫u dt − b·∫(T − T_amb) dt − g·ΔQ_food(s) / C
 *
 * Consecutive windows share readings, so the fit is done on temperature *levels* within each
 * contiguous run (with a free offset per run), where every reading carries its own independent
 * rounding error. Treating the differences as independent would overstate the noise on slow trends,
 * which is where the information about the food is.
 *
 * with a = P/C, b = UA/C, and ΔQ_food(s) the heat the nominal food model takes up when its α is
 * multiplied by s and it is driven by the *measured* water temperature. For each s on a grid, (a, b, g)
 * is a linear least-squares problem (with weak priors). The misfit across the grid gives a posterior
 * over s. The time profile of the food's heat uptake carries the information: thin or fast-conducting
 * food takes its heat early, thick or slow food keeps drawing heat for longer.
 *
 * With a [openjoule.protocol.PowerMeter] every window is usable. Without one, only windows where the
 * heater is surely ON (water far below the setpoint) or surely OFF (water above the setpoint, or the
 * cooker stopped) are used, so the unknown duty cycle while the cooker holds its setpoint never enters.
 *
 * Limits (docs/thermal-model.md, "Bath calorimetry"): the bath sees the food's *total* heat uptake,
 * so it cannot tell a thicker-than-entered piece from a normal one. And with 0.1 °C readings the
 * food's signal is only resolvable when the food is a large share of the bath's heat capacity.
 */
class BathCalorimeter(
    /** Nominal food model; only its α is varied. */
    private val food: FoodModel,
    private val foodHeatCapacity: Double,
    private val initialFoodC: Double,
    /** Prior bath model: its heat capacity sets the scale of the food term. */
    private val bath: WaterParams,
    private val config: CalorimetryConfig = CalorimetryConfig(),
    /** Windows whose mean water temperature is below this are ignored (keeps the loss model local). */
    private val minWindowC: Double = Double.NEGATIVE_INFINITY,
) {
    private class Sample(val t: Double, val temp: Double, val heater: HeaterState, val energy: Double)

    /** [run] numbers contiguous windows: within a run, each window starts where the previous ended. */
    private class Window(val start: Int, val end: Int, val heater: HeaterState, val withFood: Boolean, val metered: Boolean, val run: Int)

    private val samples = ArrayList<Sample>()
    private var foodIndex: Int? = null

    val hasFood: Boolean get() = foodIndex != null

    /**
     * Add a reading. [heaterEnergyJ] is the cumulative heater energy from a [openjoule.protocol.PowerMeter],
     * or NaN. Where it is available, every window is usable whatever the heater is doing.
     */
    fun add(timeSeconds: Double, tempC: Double, heater: HeaterState, heaterEnergyJ: Double = Double.NaN) {
        if (samples.isNotEmpty() && timeSeconds <= samples.last().t) return
        samples += Sample(timeSeconds, tempC, heater, heaterEnergyJ)
    }

    /** The food went in at [timeSeconds]; the water was at [tempC]. */
    fun foodAdded(timeSeconds: Double, tempC: Double) {
        check(foodIndex == null) { "food already added" }
        if (samples.isNotEmpty() && timeSeconds <= samples.last().t) {
            foodIndex = samples.size - 1
        } else {
            foodIndex = samples.size
            samples += Sample(timeSeconds, tempC, HeaterState.UNKNOWN, samples.lastOrNull()?.energy ?: Double.NaN)
        }
    }

    fun estimate(): CalorimetryEstimate? {
        val fi = foodIndex ?: return null
        val windows = windows(fi)
        val foodOff = windows.filter { it.withFood && (it.heater == HeaterState.OFF || it.metered) }
        if (foodOff.isEmpty()) return null
        val foodOffSeconds = foodOff.sumOf { samples[it.end].t - samples[it.start].t }

        val knots = knots(fi, windows)
        val c = bath.heatCapacity
        // a: heater gain. Per second of full power (P/C) for state windows, or per joule metered (1/C,
        // folded into the regressor so a ≈ 1). Both kinds of window never mix in one fit.
        val metered = windows.any { it.metered }
        val theta0 = doubleArrayOf(if (metered) 1.0 else bath.heaterPower / c, bath.lossCoefficient / c, 1.0)
        val priorSd = doubleArrayOf(theta0[0] * 0.5, theta0[1] * 0.5, config.gainSigma)

        // Regressors that do not depend on s.
        val y = DoubleArray(windows.size)
        val xa = DoubleArray(windows.size)
        val xb = DoubleArray(windows.size)
        for ((k, w) in windows.withIndex()) {
            y[k] = samples[w.end].temp - samples[w.start].temp
            var intU = 0.0
            var intExcess = 0.0
            for (i in w.start + 1..w.end) {
                val dt = samples[i].t - samples[i - 1].t
                if (w.heater == HeaterState.ON) intU += dt
                intExcess += dt * ((samples[i].temp + samples[i - 1].temp) / 2 - bath.ambient)
            }
            xa[k] = if (w.metered) (samples[w.end].energy - samples[w.start].energy) / c else intU
            xb[k] = -intExcess
        }

        fun logGrid(from: Double, to: Double, n: Int) = DoubleArray(n) { i -> exp(ln(from) + (ln(to) - ln(from)) * i / (n - 1)) }

        // Two passes over a coarse grid: the first, with the expected noise, finds the residual
        // variance; the second weighs the data against the priors with that variance.
        val coarse = logGrid(config.scaleMin, config.scaleMax, config.gridPoints)
        val coarseUptake = Array(coarse.size) { heatUptake(fi, coarse[it], knots) }
        val first = profile(coarse, coarseUptake, windows, y, xa, xb, theta0, priorSd, config.readingVariance)
        val best0 = first.objective.indices.minBy { first.objective[it] }
        val variance = max(config.readingVarianceFloor, first.sse[best0] / first.dof)
        val second = profile(coarse, coarseUptake, windows, y, xa, xb, theta0, priorSd, variance)

        // A finer grid over the region holding the posterior mass, one coarse cell either side.
        val cw = coarse.indices.map { exp(-(second.objective[it] - second.objective.min()) / 2) }
        val mass = coarse.indices.filter { cw[it] > 1e-6 }
        val from = coarse[maxOf(0, mass.first() - 1)]
        val to = coarse[minOf(coarse.size - 1, mass.last() + 1)]
        val grid = logGrid(from, to, config.fineGridPoints)
        val uptake = Array(grid.size) { heatUptake(fi, grid[it], knots) }
        val fine = profile(grid, uptake, windows, y, xa, xb, theta0, priorSd, variance)
        val objective = fine.objective
        val sse = fine.sse
        val fits = fine.fits

        val best = objective.indices.minBy { objective[it] }
        val reducedChi2 = sse[best] / first.dof / config.readingVariance
        val weights = DoubleArray(grid.size) { exp(-(objective[it] - objective[best]) / 2) }
        val logs = DoubleArray(grid.size) { ln(grid[it]) }
        val median = exp(quantile(logs, weights, 0.5))
        val floor = ln(1 + config.minRelativeHalfWidth)
        val low = minOf(exp(quantile(logs, weights, 0.025)), median * exp(-floor))
        val high = maxOf(exp(quantile(logs, weights, 0.975)), median * exp(floor))
        val theta = fits[best]
        // An interval that runs into the edge of the search range means the data did not pin s down.
        val edge = low <= config.scaleMin * 1.0001 || high >= config.scaleMax * 0.9999 ||
            (from <= config.scaleMin && weights.first() > 1e-3) || (to >= config.scaleMax && weights.last() > 1e-3)
        val confident = !edge &&
            foodOffSeconds >= config.minFoodOffSeconds &&
            high / low <= config.maxIntervalRatio &&
            reducedChi2 <= config.maxReducedChi2
        return CalorimetryEstimate(
            scale = median,
            scaleLow = low,
            scaleHigh = high,
            gain = theta[2],
            lossCoefficient = theta[1] * c,
            foodOffSeconds = foodOffSeconds,
            windows = windows.size,
            reducedChi2 = reducedChi2,
            confident = confident,
        )
    }

    private class Profile(val objective: DoubleArray, val sse: DoubleArray, val fits: Array<DoubleArray>, val dof: Int)

    /**
     * For each α multiplier on the grid, solve the (a, b, g) least-squares problem with priors.
     * Within each run the cumulative ΔT (the temperature level relative to the run's first reading)
     * is fitted, after removing the run's mean: that eliminates the run's unknown offset and leaves
     * one independent rounding error per reading. Returns the penalised objective, the raw residual
     * sum of squares (°C²) and the fit.
     */
    private fun profile(
        grid: DoubleArray,
        uptake: Array<DoubleArray>,
        windows: List<Window>,
        y: DoubleArray,
        xa: DoubleArray,
        xb: DoubleArray,
        theta0: DoubleArray,
        priorSd: DoubleArray,
        variance: Double,
    ): Profile {
        val c = bath.heatCapacity
        val objective = DoubleArray(grid.size)
        val sse = DoubleArray(grid.size)
        val fits = Array(grid.size) { DoubleArray(3) }
        // Runs as index ranges into windows.
        val runs = ArrayList<IntRange>()
        var from = 0
        for (k in 1..windows.size) {
            if (k == windows.size || windows[k].run != windows[k - 1].run) {
                runs += from until k
                from = k
            }
        }
        val levels = windows.size + runs.size
        val dof = max(1, levels - runs.size - 3)
        // Per run: levels 0..n (level 0 is the run's first reading), as cumulative sums.
        val ly = DoubleArray(levels)
        val lx = Array(3) { DoubleArray(levels) }
        for (gi in grid.indices) {
            val q = uptake[gi]
            val ata = Array(3) { DoubleArray(3) }
            val aty = DoubleArray(3)
            var raw = 0.0
            var at = 0
            for (r in runs) {
                val start = at
                ly[at] = 0.0
                for (j in 0..2) lx[j][at] = 0.0
                at++
                for (k in r) {
                    val w = windows[k]
                    ly[at] = ly[at - 1] + y[k]
                    lx[0][at] = lx[0][at - 1] + xa[k]
                    lx[1][at] = lx[1][at - 1] + xb[k]
                    lx[2][at] = lx[2][at - 1] + if (w.withFood) -(q[w.end] - q[w.start]) / c else 0.0
                    at++
                }
                val n = at - start
                val my = (start until at).sumOf { ly[it] } / n
                for (i in start until at) ly[i] -= my
                for (j in 0..2) {
                    val mx = (start until at).sumOf { lx[j][it] } / n
                    for (i in start until at) lx[j][i] -= mx
                }
            }
            for (i in 0 until levels) {
                for (r in 0..2) {
                    aty[r] += lx[r][i] * ly[i] / variance
                    for (col in 0..2) ata[r][col] += lx[r][i] * lx[col][i] / variance
                }
            }
            for (r in 0..2) {
                ata[r][r] += 1 / (priorSd[r] * priorSd[r])
                aty[r] += theta0[r] / (priorSd[r] * priorSd[r])
            }
            val theta = solve3(ata, aty)
            for (i in 0 until levels) {
                val e = ly[i] - (lx[0][i] * theta[0] + lx[1][i] * theta[1] + lx[2][i] * theta[2])
                raw += e * e
            }
            var prior = 0.0
            for (r in 0..2) prior += ((theta[r] - theta0[r]) / priorSd[r]).let { it * it }
            sse[gi] = raw
            objective[gi] = raw / variance + prior
            fits[gi] = theta
        }
        return Profile(objective, sse, fits, dof)
    }

    /**
     * Contiguous runs of a known heater state, cut into windows after the settling time. If the
     * heater energy is metered, all readings are usable and the heater state does not matter.
     */
    private fun windows(foodIndex: Int): List<Window> {
        if (samples.all { !it.energy.isNaN() }) return meteredWindows(foodIndex)
        val out = ArrayList<Window>()
        var runStart = 0
        var windowStart = -1
        var run = 0
        for (i in samples.indices) {
            val s = samples[i]
            val broken = i == 0 ||
                s.heater != samples[i - 1].heater ||
                i == foodIndex ||
                s.t - samples[i - 1].t > config.maxGapSeconds
            if (broken) {
                runStart = i
                windowStart = -1
                run++
            }
            if (s.heater == HeaterState.UNKNOWN) continue
            if (windowStart < 0) {
                if (s.t - samples[runStart].t >= config.settleSeconds) windowStart = i
                continue
            }
            if (s.t - samples[windowStart].t >= config.windowSeconds) {
                val mean = (samples[windowStart].temp + s.temp) / 2
                if (mean >= minWindowC) {
                    out += Window(windowStart, i, s.heater, windowStart >= foodIndex, metered = false, run)
                } else {
                    run++
                }
                windowStart = i
            }
        }
        return out
    }

    private fun meteredWindows(foodIndex: Int): List<Window> {
        val out = ArrayList<Window>()
        var windowStart = 0
        var run = 0
        for (i in 1 until samples.size) {
            if (i == foodIndex || samples[i].t - samples[i - 1].t > config.maxGapSeconds) {
                windowStart = i
                run++
                continue
            }
            if (samples[i].t - samples[windowStart].t >= config.windowSeconds) {
                val mean = (samples[windowStart].temp + samples[i].temp) / 2
                if (mean >= minWindowC) {
                    out += Window(windowStart, i, HeaterState.UNKNOWN, windowStart >= foodIndex, metered = true, run)
                } else {
                    run++
                }
                windowStart = i
            }
        }
        return out
    }

    /** Sample indices at which the food solver is evaluated: all window ends, plus a minimum rate. */
    private fun knots(foodIndex: Int, windows: List<Window>): IntArray {
        val need = BooleanArray(samples.size)
        need[foodIndex] = true
        need[samples.size - 1] = true
        for (w in windows) if (w.withFood) {
            need[w.start] = true
            need[w.end] = true
        }
        var last = samples[foodIndex].t
        for (i in foodIndex until samples.size) {
            if (samples[i].t - last >= config.solverStepSeconds) need[i] = true
            if (need[i]) last = samples[i].t
        }
        return (foodIndex until samples.size).filter { need[it] }.toIntArray()
    }

    /** Heat taken up by the food since it went in, J, at each knot (other entries are unused). */
    private fun heatUptake(foodIndex: Int, scale: Double, knots: IntArray): DoubleArray {
        val q = DoubleArray(samples.size)
        val solver = FoodSolver(food.copy(alpha = food.alpha * scale), initialFoodC, config.solverNodes)
        for (k in 1 until knots.size) {
            val a = samples[knots[k - 1]]
            val b = samples[knots[k]]
            solver.step(b.t - a.t, a.temp, b.temp)
            q[knots[k]] = foodHeatCapacity * (solver.mean - initialFoodC)
        }
        q[foodIndex] = 0.0
        return q
    }

    private fun quantile(x: DoubleArray, w: DoubleArray, p: Double): Double {
        // Treat the weights as a piecewise-constant density on cells centred on the grid points.
        val total = w.sum()
        var acc = 0.0
        for (i in x.indices) {
            val lo = if (i == 0) x[0] else (x[i - 1] + x[i]) / 2
            val hi = if (i == x.size - 1) x[i] else (x[i] + x[i + 1]) / 2
            val mass = w[i] / total
            if (acc + mass >= p) {
                return if (mass <= 0) lo else lo + (hi - lo) * (p - acc) / mass
            }
            acc += mass
        }
        return x.last()
    }
}

/** Solve a 3×3 system by Gaussian elimination with partial pivoting. */
internal fun solve3(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
    val m = Array(3) { r -> doubleArrayOf(a[r][0], a[r][1], a[r][2], b[r]) }
    for (col in 0..2) {
        val pivot = (col..2).maxBy { abs(m[it][col]) }
        val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
        for (r in col + 1..2) {
            val f = m[r][col] / m[col][col]
            for (k in col..3) m[r][k] -= f * m[col][k]
        }
    }
    val x = DoubleArray(3)
    for (r in 2 downTo 0) {
        var s = m[r][3]
        for (k in r + 1..2) s -= m[r][k] * x[k]
        x[r] = s / m[r][r]
    }
    return x
}
