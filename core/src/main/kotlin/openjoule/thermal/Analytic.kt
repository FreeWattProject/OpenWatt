package openjoule.thermal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tan

/**
 * Classical series solutions (Carslaw & Jaeger) for a body at uniform T0 plunged into a fluid at
 * constant T∞ with surface coefficient h. They return the dimensionless centre temperature
 * θ = (T − T∞)/(T0 − T∞), so θ starts at 1 and decays to 0.
 *
 * Used both to validate [FoodSolver] and, via the product rule for bricks, to fit an equivalent β.
 */
object Analytic {
    private const val TERMS = 60

    /** Infinite slab of half-thickness [halfThickness]; eigenvalues solve λ tan λ = Bi. */
    fun slabCenter(time: Double, halfThickness: Double, alpha: Double, h: Double, k: Double): Double {
        val bi = h * halfThickness / k
        val fo = alpha * time / (halfThickness * halfThickness)
        var sum = 0.0
        for (n in 0 until TERMS) {
            val lambda = root(n * PI, n * PI + PI / 2) { it * tan(it) - bi }
            val cn = 4 * sin(lambda) / (2 * lambda + sin(2 * lambda))
            val term = cn * exp(-lambda * lambda * fo)
            sum += term
            if (n > 2 && kotlin.math.abs(term) < 1e-12) break
        }
        return sum
    }

    /** Sphere of radius [radius]; eigenvalues solve 1 − λ cot λ = Bi. */
    fun sphereCenter(time: Double, radius: Double, alpha: Double, h: Double, k: Double): Double {
        val bi = h * radius / k
        val fo = alpha * time / (radius * radius)
        var sum = 0.0
        for (n in 0 until TERMS) {
            // 1 − λcotλ is increasing on (nπ, (n+1)π), from −∞-ish to +∞.
            val lambda = root(n * PI + 1e-9, (n + 1) * PI - 1e-9) { 1 - it * cos(it) / sin(it) - bi }
            val cn = 4 * (sin(lambda) - lambda * cos(lambda)) / (2 * lambda - sin(2 * lambda))
            val term = cn * exp(-lambda * lambda * fo)
            sum += term
            if (n > 2 && kotlin.math.abs(term) < 1e-12) break
        }
        return sum
    }

    /**
     * Centre of a rectangular brick with full side lengths [dims] (m); use [Double.POSITIVE_INFINITY]
     * for unbounded directions. Exact by separation of variables: θ = θx · θy · θz.
     */
    fun brickCenter(time: Double, dims: DoubleArray, alpha: Double, h: Double, k: Double): Double =
        dims.fold(1.0) { acc, d -> if (d.isInfinite()) acc else acc * slabCenter(time, d / 2, alpha, h, k) }

    /** Bisection for an increasing function on (lo, hi). */
    private inline fun root(lo0: Double, hi0: Double, f: (Double) -> Double): Double {
        var lo = lo0 + 1e-12
        var hi = hi0 - 1e-12
        repeat(100) {
            val mid = (lo + hi) / 2
            if (f(mid) > 0) hi = mid else lo = mid
        }
        return (lo + hi) / 2
    }
}
