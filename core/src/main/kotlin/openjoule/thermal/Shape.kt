package openjoule.thermal

import kotlin.math.sqrt

/**
 * How the user describes the food's shape. Everything ends up as (R, β) for [FoodModel].
 *
 * Baldwin (Appendix A): "a cube is well approximated by taking β = 1.25, a square cylinder by
 * β = 0.70, and a 2:3:5 brick by β = 0.28". Rather than hard-coding those, [ShapeFit.betaForBrick]
 * fits β so that the 1-D model's centre reaches a reference temperature θ at the same moment as the
 * exact 3-D brick solution (product of slab series solutions).
 *
 * Matching at θ = 0.5 reproduces Baldwin's numbers (cube 1.21, square cylinder 0.70, 2:3:5 brick
 * 0.32; see ShapeFitTest). Matching near the end of heating (θ = 0.02) gives larger β (1.43, 0.78,
 * 0.56) because the far faces of a brick only contribute late. So:
 *  - [ShapeFit.Calibration.CONSERVATIVE] (θ = 0.5) is used for doneness and pasteurization. It heats
 *    the core more slowly than the real 3-D body near the end, so it never declares food done early.
 *  - [ShapeFit.Calibration.LATE] (θ = 0.02) is used for edge/overshoot limits and the water model.
 */
sealed interface FoodShape {
    /** Smallest dimension, m (full thickness). */
    val thickness: Double

    /** A large flat piece: heat effectively enters from two faces only. */
    data class Slab(override val thickness: Double) : FoodShape

    /** Long cylinder (sausage, rolled roast, tenderloin); [thickness] is the diameter. */
    data class Cylinder(override val thickness: Double) : FoodShape

    /** Ball or egg; [thickness] is the diameter. */
    data class Sphere(override val thickness: Double) : FoodShape

    /** Rectangular piece with sides x ≤ y ≤ z (any order accepted). */
    data class Brick(val x: Double, val y: Double, val z: Double) : FoodShape {
        override val thickness: Double get() = minOf(x, y, z)
    }

    companion object {
        /**
         * A steak, chop or fillet described the way a cook would: thickness and weight. The footprint
         * area follows from the volume (mass/density); [aspect] is length/width of the footprint.
         */
        fun fromWeight(thickness: Double, massKg: Double, food: FoodType, aspect: Double = 1.5): FoodShape {
            require(aspect >= 1.0)
            val area = massKg / food.density / thickness
            val width = sqrt(area / aspect)
            val length = width * aspect
            // A "steak" thinner than it is wide is the normal case; if the numbers say otherwise
            // (tiny weight for the thickness) the brick will simply come out cube-like.
            return Brick(thickness, width, length)
        }
    }
}

object ShapeFit {
    /** Reference centre temperature (dimensionless) at which the 1-D and 3-D models are matched. */
    enum class Calibration(val thetaMatch: Double) {
        CONSERVATIVE(0.5),
        LATE(0.02),
    }

    fun modelFor(
        shape: FoodShape,
        food: FoodType,
        alpha: Double,
        h: Double,
        calibration: Calibration = Calibration.LATE,
    ): FoodModel {
        val conservative = calibration == Calibration.CONSERVATIVE
        val beta = when (shape) {
            is FoodShape.Slab -> 0.0
            // Real "cylinders" and "spheres" have ends and flats; Baldwin's Table 1 "cylinder-like"
            // and "sphere-like" columns correspond to β = 0.70 and 1.25 (see BaldwinTablesTest).
            is FoodShape.Cylinder -> if (conservative) 0.70 else 1.0
            is FoodShape.Sphere -> if (conservative) 1.25 else 2.0
            is FoodShape.Brick -> betaForBrick(
                doubleArrayOf(shape.x, shape.y, shape.z), food.alphaNominal, Convection.H_NOMINAL, food.conductivity, calibration.thetaMatch,
            )
        }
        return FoodModel(shape.thickness / 2, beta, alpha, h, food.conductivity)
    }

    /**
     * Equivalent β for a brick with full side lengths [dims]. Unbounded sides may be
     * [Double.POSITIVE_INFINITY]. Monotone in β, so plain bisection is enough.
     */
    fun betaForBrick(dims: DoubleArray, alpha: Double, h: Double, k: Double, thetaMatch: Double = Calibration.LATE.thetaMatch): Double {
        val sorted = dims.sortedArray()
        val half = sorted[0] / 2
        // Time for the exact brick centre to reach thetaMatch.
        val target = timeToTheta(thetaMatch) { t -> Analytic.brickCenter(t, sorted, alpha, h, k) }
        var lo = 0.0
        var hi = 2.0
        repeat(30) {
            val mid = (lo + hi) / 2
            val t = oneDimensionalTimeToTheta(FoodModel(half, mid, alpha, h, k), thetaMatch)
            // Larger β heats faster; if 1-D is still slower than the brick, increase β.
            if (t > target) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    private inline fun timeToTheta(thetaMatch: Double, theta: (Double) -> Double): Double {
        var lo = 0.0
        var hi = 60.0
        while (theta(hi) > thetaMatch) hi *= 2
        repeat(60) {
            val mid = (lo + hi) / 2
            if (theta(mid) > thetaMatch) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    private fun oneDimensionalTimeToTheta(model: FoodModel, thetaMatch: Double): Double {
        // θ = (T − 1)/(0 − 1) with food starting at 0 and water at 1.
        val solver = FoodSolver(model, initialTemp = 0.0, nodes = 40)
        val dt = 0.02 * model.halfThickness * model.halfThickness / model.alpha / 40
        var t = 0.0
        var prev = 1.0
        while (true) {
            solver.step(dt, 1.0)
            t += dt
            val theta = 1.0 - solver.core
            if (theta <= thetaMatch) {
                // Linear interpolation inside the last step.
                return t - dt * (thetaMatch - theta) / (prev - theta)
            }
            prev = theta
        }
    }
}
