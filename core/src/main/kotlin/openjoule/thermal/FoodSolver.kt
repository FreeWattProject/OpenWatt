package openjoule.thermal

import kotlin.math.pow

/**
 * Geometry and heat-transfer parameters of the 1-D food model used by Baldwin (Appendix A) and by
 * ChefSteps/Breville patent US12144454B2, Eq. 2–4:
 *
 *     τ_t = α (τ_rr + β/r · τ_r),   0 ≤ r ≤ R
 *     τ_r(0, t) = 0
 *     k τ_r(R, t) = h (T_water − τ(R, t))
 *
 * β ∈ [0, 2] interpolates between an infinite slab (0), an infinite cylinder (1) and a sphere (2).
 * R is half the thickness (slab) or the radius.
 */
data class FoodModel(
    /** m */
    val halfThickness: Double,
    val beta: Double,
    /** m²/s */
    val alpha: Double,
    /** W/m²·K */
    val h: Double,
    /** W/m·K */
    val conductivity: Double,
) {
    init {
        require(halfThickness > 0) { "halfThickness must be positive" }
        require(beta in 0.0..2.0) { "beta must be in [0, 2], was $beta" }
        require(alpha > 0 && h > 0 && conductivity > 0)
    }
}

/**
 * Finite-volume, theta-scheme (Crank–Nicolson by default) solver for [FoodModel].
 *
 * Node i sits at r_i = i·Δr. Each node owns the control volume between neighbouring midpoints,
 * weighted by r^β, which makes the scheme exactly conservative and handles the r = 0 singularity
 * for any (non-integer) β without a special-case formula. The first [startupImplicitSteps] steps use
 * backward Euler (Rannacher start-up) to damp the Crank–Nicolson ringing caused by dropping cold
 * food into hot water.
 */
class FoodSolver private constructor(
    val model: FoodModel,
    val nodes: Int,
    private val temps: DoubleArray,
    private val peaks: DoubleArray,
    private var stepsTaken: Int,
) {
    constructor(model: FoodModel, initialTemp: Double, nodes: Int = 40) :
        this(model, nodes, DoubleArray(nodes + 1) { initialTemp }, DoubleArray(nodes + 1) { initialTemp }, 0)

    private val n = nodes
    private val dr = model.halfThickness / n
    private val volume = DoubleArray(n + 1)
    private val lower = DoubleArray(n + 1)
    private val upper = DoubleArray(n + 1)
    private val diag = DoubleArray(n + 1)
    /** Coefficient of T_water in the surface node's equation. */
    private val surfaceGain: Double

    // Scratch buffers for the tridiagonal solve.
    private val rhs = DoubleArray(n + 1)
    private val a = DoubleArray(n + 1)
    private val b = DoubleArray(n + 1)
    private val c = DoubleArray(n + 1)
    private val cPrime = DoubleArray(n + 1)
    private val dPrime = DoubleArray(n + 1)

    init {
        require(nodes >= 4)
        val beta = model.beta
        val alpha = model.alpha
        fun face(r: Double) = if (r == 0.0) 0.0 else r.pow(beta)
        fun cum(r: Double) = r.pow(beta + 1) / (beta + 1)
        for (i in 0..n) {
            val left = if (i == 0) 0.0 else (i - 0.5) * dr
            val right = if (i == n) model.halfThickness else (i + 0.5) * dr
            volume[i] = cum(right) - cum(left)
            lower[i] = if (i == 0) 0.0 else alpha * face(left) / (dr * volume[i])
            upper[i] = if (i == n) 0.0 else alpha * face(right) / (dr * volume[i])
            diag[i] = -(lower[i] + upper[i])
        }
        surfaceGain = alpha * (model.h / model.conductivity) * model.halfThickness.pow(beta) / volume[n]
        diag[n] -= surfaceGain
    }

    /** Temperature at the slowest-heating point (r = 0). */
    val core: Double get() = temps[0]

    val surface: Double get() = temps[n]

    /** r^β-weighted average temperature; proportional to the food's stored heat. */
    val mean: Double
        get() {
            var s = 0.0
            var v = 0.0
            for (i in 0..n) {
                s += volume[i] * temps[i]
                v += volume[i]
            }
            return s / v
        }

    /** Distance of node [i] from the surface, m. */
    fun depth(i: Int) = model.halfThickness - i * dr

    fun temperature(i: Int) = temps[i]

    /** Highest temperature node [i] has reached since this solver was created. */
    fun peak(i: Int) = peaks[i]

    fun profile(): DoubleArray = temps.copyOf()

    /** Temperature [depthM] below the surface, linearly interpolated; the core if deeper than that. */
    fun temperatureAtDepth(depthM: Double): Double {
        val r = (model.halfThickness - depthM).coerceIn(0.0, model.halfThickness)
        val x = r / dr
        val i = x.toInt().coerceAtMost(n - 1)
        val f = x - i
        return temps[i] * (1 - f) + temps[i + 1] * f
    }

    /**
     * Depth from the surface (m) of the region whose peak temperature has exceeded [threshold].
     * This is the "gray band" for meat: tissue that was cooked past the target doneness.
     */
    fun bandDepthAbove(threshold: Double): Double {
        var deepest = -1
        for (i in n downTo 0) {
            if (peaks[i] > threshold) deepest = i else break
        }
        return if (deepest < 0) 0.0 else depth(deepest)
    }

    /**
     * Advance by [dt] seconds while the water goes linearly from [waterStart] to [waterEnd].
     * @return the change in [mean] over the step (multiply by the food's heat capacity for joules).
     */
    fun step(dt: Double, waterStart: Double, waterEnd: Double = waterStart, theta: Double = 0.5): Double {
        val th = if (stepsTaken < startupImplicitSteps) 1.0 else theta
        val before = mean
        for (i in 0..n) {
            var explicit = diag[i] * temps[i]
            if (i > 0) explicit += lower[i] * temps[i - 1]
            if (i < n) explicit += upper[i] * temps[i + 1]
            rhs[i] = temps[i] + (1 - th) * dt * explicit
            a[i] = -th * dt * lower[i]
            b[i] = 1 - th * dt * diag[i]
            c[i] = -th * dt * upper[i]
        }
        rhs[n] += dt * surfaceGain * (th * waterEnd + (1 - th) * waterStart)
        solveTridiagonal(a, b, c, rhs, temps, cPrime, dPrime)
        for (i in 0..n) if (temps[i] > peaks[i]) peaks[i] = temps[i]
        stepsTaken++
        return mean - before
    }

    fun copy(): FoodSolver = FoodSolver(model, nodes, temps.copyOf(), peaks.copyOf(), stepsTaken)

    companion object {
        const val startupImplicitSteps = 4
    }
}

/** Thomas algorithm. a/b/c/d are read-only; [cp] and [dp] are scratch space of the same size. */
internal fun solveTridiagonal(
    a: DoubleArray,
    b: DoubleArray,
    c: DoubleArray,
    d: DoubleArray,
    out: DoubleArray,
    cp: DoubleArray = DoubleArray(d.size),
    dp: DoubleArray = DoubleArray(d.size),
) {
    val n = d.size
    cp[0] = c[0] / b[0]
    dp[0] = d[0] / b[0]
    for (i in 1 until n) {
        val m = b[i] - a[i] * cp[i - 1]
        cp[i] = if (i < n - 1) c[i] / m else 0.0
        dp[i] = (d[i] - a[i] * dp[i - 1]) / m
    }
    out[n - 1] = dp[n - 1]
    for (i in n - 2 downTo 0) out[i] = dp[i] - cp[i] * out[i + 1]
}
