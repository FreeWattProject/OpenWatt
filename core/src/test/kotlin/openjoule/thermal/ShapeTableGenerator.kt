package openjoule.thermal

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.test.Test

/**
 * W16 offline precompute (docs/w16-fast-shape-planner.md, "What we precompute"). Not a test:
 *
 *   ./gradlew :core:test --tests '*ShapeTableGenerator*' -Dgenerate=shape-tables --rerun
 *
 * Writes src/test/resources/shape-data/{bricks,templates}.csv and summary.txt.
 * Everything is dimensionless: thickness 1, α = k = 1, h = 2·Bi (so Bi = h·(T/2)/k), time in T²/α.
 * β is found on a 0.005 grid of 1-D curves made with exactly ShapeFit's 1-D solver settings:
 * "cons" = largest grid β that is no faster than the 3-D body (floor), "late" = smallest that is no
 * slower (ceil). So no fit error leans towards danger.
 */
class ShapeTableGenerator {
    private val thetas = doubleArrayOf(0.5, 0.3, 0.2, 0.1, 0.05, 0.02)
    private val betas = DoubleArray(401) { it * 0.005 }
    private val brickBi = DoubleArray(13) { 0.25 * 100.0.pow(it / 12.0) }
    private val templateBi = doubleArrayOf(0.5, 1.0, 2.0, 3.0, 5.0, 8.0, 12.0, 18.0)
    private val ratios = DoubleArray(33) { it / 32.0 }
    private val out = File("src/test/resources/shape-data")
    private val summary = StringBuilder()
    private lateinit var curves: Map<Double, Array<DoubleArray>>

    @Test
    fun generate() {
        if (System.getProperty("generate") != "shape-tables") return
        out.mkdirs()
        val t0 = System.nanoTime()
        val allBi = (brickBi + templateBi).distinct()
        curves = allBi.parallelStream().map { bi -> bi to Array(betas.size) { curve1d(betas[it], bi) } }.toList().toMap()
        note("1-D curves: ${allBi.size} Bi x ${betas.size} β in ${(System.nanoTime() - t0) / 1e9} s")
        bricks()
        templates()
        note("total ${(System.nanoTime() - t0) / 1e9} s")
        File(out, "summary.txt").writeText(summary.toString())
    }

    private fun note(s: String) { summary.appendLine(s); println(s) }

    /** Same loop as ShapeFit.oneDimensionalTimeToTheta, for all thetas at once. */
    private fun curve1d(beta: Double, bi: Double): DoubleArray {
        val s = FoodSolver(FoodModel(0.5, beta, 1.0, 2 * bi, 1.0), initialTemp = 0.0, nodes = 40)
        val dt = 0.02 * 0.25 / 40
        val res = DoubleArray(thetas.size)
        var j = 0
        var t = 0.0
        var prev = 1.0
        while (j < thetas.size) {
            s.step(dt, 1.0)
            t += dt
            val th = 1.0 - s.core
            while (j < thetas.size && th <= thetas[j]) { res[j] = t - dt * (thetas[j] - th) / (prev - th); j++ }
            prev = th
        }
        return res
    }

    // Time to θ falls as β rises. NaN = outside [0, 2] (flagged in the summary).
    private fun cons(bi: Double, j: Int, tau: Double): Double {
        val c = curves.getValue(bi)
        var best = -1
        for (i in betas.indices) if (c[i][j] >= tau) best = i
        return if (best < 0) Double.NaN else betas[best]
    }

    private fun late(bi: Double, j: Int, tau: Double): Double {
        val c = curves.getValue(bi)
        for (i in betas.indices) if (c[i][j] <= tau) return betas[i]
        return Double.NaN
    }

    /** Time over the 1-D slab (β=0) and ball (β=2) times at θ=0.5 and 0.02: >1 slower than slab, <1 faster than ball. */
    private fun ratios(bi: Double, tv: DoubleArray): List<String> {
        val c = curves.getValue(bi)
        return listOf(tv[0] / c[0][0], tv[5] / c[0][5], tv[0] / c[betas.size - 1][0], tv[5] / c[betas.size - 1][5]).map { "%.5f".format(it) }
    }

    /** Linear-interpolated β, for checks only. */
    private fun smooth(bi: Double, j: Int, tau: Double): Double {
        val c = curves.getValue(bi)
        for (i in 1 until betas.size) if (c[i][j] <= tau) {
            val f = (c[i - 1][j] - tau) / (c[i - 1][j] - c[i][j])
            return betas[i - 1] + f * (betas[i] - betas[i - 1])
        }
        return Double.NaN
    }

    // ---- bricks: exact product of slab series, eigenvalues cached per Bi ----

    private class SlabSeries(bi: Double) {
        val l = DoubleArray(60)
        val c = DoubleArray(60)
        init {
            for (n in 0 until 60) {
                var lo = n * PI + 1e-12
                var hi = n * PI + PI / 2 - 1e-12
                repeat(100) { val m = (lo + hi) / 2; if (m * tan(m) - bi > 0) hi = m else lo = m }
                val lam = (lo + hi) / 2
                l[n] = lam
                c[n] = 4 * sin(lam) / (2 * lam + sin(2 * lam))
            }
        }
        fun theta(fo: Double): Double {
            var s = 0.0
            for (n in 0 until 60) { val term = c[n] * exp(-l[n] * l[n] * fo); s += term; if (n > 2 && abs(term) < 1e-12) break }
            return s
        }
    }

    private fun timeTo(theta: Double, f: (Double) -> Double): Double {
        var lo = 0.0
        var hi = 1.0
        while (f(hi) > theta) hi *= 2
        repeat(60) { val m = (lo + hi) / 2; if (f(m) > theta) lo = m else hi = m }
        return (lo + hi) / 2
    }

    private fun bricks() {
        val rows = brickBi.toList().parallelStream().flatMap { bi ->
            val series = HashMap<Double, SlabSeries>()
            fun axis(side: Double): (Double) -> Double {
                if (side.isInfinite()) return { 1.0 }
                val s = series.getOrPut(side) { SlabSeries(bi * side) }
                return { t -> s.theta(4 * t / (side * side)) }
            }
            val list = ArrayList<String>()
            for (q in ratios) for (p in ratios) {
                val ay = axis(1.0); val by = axis(if (q == 0.0) Double.POSITIVE_INFINITY else 1 / q)
                val bz = axis(if (p == 0.0) Double.POSITIVE_INFINITY else 1 / p)
                val f = { t: Double -> ay(t) * by(t) * bz(t) }
                val t05 = timeTo(0.5, f)
                val t002 = timeTo(0.02, f)
                list += (listOf(bi, q, p, cons(bi, 0, t05), late(bi, 5, t002), smooth(bi, 0, t05), smooth(bi, 5, t002))
                    .map { "%.6g".format(it) } + ratios(bi, doubleArrayOf(t05, 0.0, 0.0, 0.0, 0.0, t002))).joinToString(",")
            }
            list.stream()
        }.toList()
        File(out, "bricks.csv").writeText("bi,q,p,cons,late,beta05,beta002,slab05,slab002,ball05,ball002\n" + rows.joinToString("\n") + "\n")
        note("bricks: ${rows.size} rows, NaN flags ${rows.count { "NaN" in it }}")
        // Check against today's exact fit (physical units) at a few points.
        for ((bi, q, p) in listOf(Triple(brickBi[4], 1.0, 1.0), Triple(brickBi[6], ratios[21], ratios[13]), Triple(brickBi[8], 0.25, 0.125))) {
            val x = 2 * bi * 0.48 / Convection.H_NOMINAL
            val dims = doubleArrayOf(x, x / q, x / p)
            val e05 = ShapeFit.betaForBrick(dims, 1.25e-7, Convection.H_NOMINAL, 0.48, 0.5)
            val e002 = ShapeFit.betaForBrick(dims, 1.25e-7, Convection.H_NOMINAL, 0.48, 0.02)
            val row = rows.first { r -> r.split(",").let { it[0].toDouble() == "%.6g".format(bi).toDouble() && abs(it[1].toDouble() - q) < 1e-3 && abs(it[2].toDouble() - p) < 1e-3 } }.split(",")
            note("  brick check Bi=%.3g q=%.3f p=%.3f: exact %.4f/%.4f, table cons %s late %s".format(bi, q, p, e05, e002, row[3], row[4]))
        }
    }

    // ---- templates: explicit voxel solve ----

    private class Grid(val nx: Int, val ny: Int, val nz: Int, val d: Double, val type: ByteArray, val mirror: BooleanArray)

    private fun grid(x: ClosedFloatingPointRange<Double>, y: ClosedFloatingPointRange<Double>, z: ClosedFloatingPointRange<Double>,
                     n: Int, mirror: BooleanArray, f: (Double, Double, Double) -> Int): Grid {
        val d = 1.0 / n
        val nx = ceil((x.endInclusive - x.start) / d - 1e-9).toInt()
        val ny = ceil((y.endInclusive - y.start) / d - 1e-9).toInt()
        val nz = ceil((z.endInclusive - z.start) / d - 1e-9).toInt()
        val type = ByteArray(nx * ny * nz)
        for (i in 0 until nx) for (j in 0 until ny) for (k in 0 until nz)
            type[(i * ny + j) * nz + k] = f(x.start + (i + 0.5) * d, y.start + (j + 0.5) * d, z.start + (k + 0.5) * d).toByte()
        return Grid(nx, ny, nz, d, type, mirror)
    }

    /** Coldest-food-cell time to each theta; type 0 water, 1 food, 2 insulator. Returns (times, volume/T³). */
    private fun voxel(g: Grid, bi: Double): Pair<DoubleArray, Double> {
        val h = 2 * bi
        val n = g.type.size
        val idx = IntArray(n) { -1 }
        var nf = 0
        for (c in 0 until n) if (g.type[c] == 1.toByte()) idx[c] = nf++
        val nb = IntArray(nf * 6)
        val wsum = DoubleArray(nf)
        val fc = 1 / (g.d * g.d)
        val wc = 1 / (1 / h + g.d / 2) / g.d
        var maxDiag = 0.0
        var solid = 0
        for (i in 0 until g.nx) for (j in 0 until g.ny) for (k in 0 until g.nz) {
            val c = (i * g.ny + j) * g.nz + k
            if (g.type[c] != 0.toByte()) solid++
            val f = idx[c]
            if (f < 0) continue
            val ijk = intArrayOf(i, j, k)
            val dims = intArrayOf(g.nx, g.ny, g.nz)
            var diag = 0.0
            var e = 0
            for (a in 0 until 3) for (s in intArrayOf(-1, 1)) {
                val m = ijk.copyOf(); m[a] += s
                val v = when {
                    m[a] < 0 -> if (g.mirror[a]) -2 else -1
                    m[a] >= dims[a] -> -1
                    else -> when (g.type[(m[0] * g.ny + m[1]) * g.nz + m[2]].toInt()) { 0 -> -1; 2 -> -2; else -> idx[(m[0] * g.ny + m[1]) * g.nz + m[2]] }
                }
                nb[f * 6 + e++] = v
                if (v >= 0) diag += fc else if (v == -1) { wsum[f] += wc; diag += wc }
            }
            maxDiag = max(maxDiag, diag)
        }
        val dt = 0.9 / maxDiag
        var t0 = DoubleArray(nf)
        var t1 = DoubleArray(nf)
        val res = DoubleArray(thetas.size)
        var j = 0
        var t = 0.0
        var prev = 1.0
        while (j < thetas.size && t < 200.0) {
            var cold = Double.MAX_VALUE
            for (f in 0 until nf) {
                val tf = t0[f]
                var s = wsum[f] * (1 - tf)
                val b = f * 6
                for (e in 0 until 6) { val v = nb[b + e]; if (v >= 0) s += (t0[v] - tf) * fc }
                val nv = tf + dt * s
                t1[f] = nv
                if (nv < cold) cold = nv
            }
            val sw = t0; t0 = t1; t1 = sw
            t += dt
            val th = 1 - cold
            while (j < thetas.size && th <= thetas[j]) { res[j] = t - dt * (thetas[j] - th) / (prev - th); j++ }
            prev = th
        }
        val mirrors = g.mirror.count { it }
        return res to solid * g.d * g.d * g.d * (1 shl mirrors)
    }

    private data class Cut(val name: String, val aspects: DoubleArray, val variants: List<String>, val build: (Double, String, Int) -> Grid)

    private fun sq(v: Double) = v * v

    private val cuts = listOf(
        // Boneless breast: elliptical footprint, thick near one end, domed top, flat bottom.
        Cut("breast", doubleArrayOf(3.0, 4.0, 5.0, 6.0, 7.0, 8.0), listOf("w45-t25", "w45-t45", "w65-t25", "w65-t45")) { a, v, n ->
            val wr = if (v.startsWith("w45")) 0.45 else 0.65
            val taper = if (v.endsWith("t25")) 0.25 else 0.45
            val w0 = wr * a
            grid(0.0..a, 0.0..w0 / 2, 0.0..1.0, n, booleanArrayOf(false, true, false)) { x, y, z ->
                val u = x / a
                val w = w0 * sqrt(max(0.0, 1 - sq(2 * u - 1)))
                val th = if (u < 0.35) 0.7 + 0.3 * u / 0.35 else 1 - (1 - taper) * (u - 0.35) / 0.65
                if (w > 0 && z <= th * sqrt(max(0.0, 1 - sq(2 * y / w)))) 1 else 0
            }
        },
        // Drumstick: rounded bulb, tapering shank, bone on the axis (as meat, or blocking heat).
        Cut("drumstick", doubleArrayOf(2.5, 2.9, 3.3, 3.7, 4.1, 4.5), listOf("n35-bf", "n35-bi", "n50-bf", "n50-bi")) { a, v, n ->
            val narrow = if (v.startsWith("n35")) 0.35 else 0.5
            val bone = if (v.endsWith("bi")) 2 else 1
            grid(0.0..a, 0.0..0.5, 0.0..0.5, n, booleanArrayOf(false, true, true)) { x, y, z ->
                val u = x / a
                val r = if (u < 0.35) 0.5 * sqrt(max(0.0, 1 - sq((0.35 - u) / 0.35))) else 0.5 * (1 - (1 - narrow) * (u - 0.35) / 0.65)
                val rho = sqrt(y * y + z * z)
                when { rho > r -> 0; rho <= 0.1 && u >= 0.1 -> bone; else -> 1 }
            }
        },
        // Ribeye: oval steak of even thickness with a fat cap on one long side.
        Cut("ribeye", doubleArrayOf(3.0, 4.5, 6.0, 8.0, 10.0, 12.0), listOf("w60-ff", "w60-fi", "w85-ff", "w85-fi")) { a, v, n ->
            val w = (if (v.startsWith("w60")) 0.6 else 0.85) * a
            val fat = if (v.endsWith("fi")) 2 else 1
            grid(0.0..a / 2, -w / 2..w / 2, 0.0..0.5, n, booleanArrayOf(true, false, true)) { x, y, _ ->
                when {
                    sq(2 * x / a) + sq(2 * y / w) > 1 -> 0
                    y > 0 && sq(2 * x / a) + sq(2 * y / (0.8 * w)) > 1 -> fat
                    else -> 1
                }
            }
        },
        // T-bone: oval steak split by a T-shaped bone through the full thickness.
        Cut("tbone", doubleArrayOf(3.0, 4.5, 6.0, 8.0, 10.0, 12.0), listOf("w65-bf", "w65-bi", "w85-bf", "w85-bi")) { a, v, n ->
            val w = (if (v.startsWith("w65")) 0.65 else 0.85) * a
            val bone = if (v.endsWith("bi")) 2 else 1
            val x0 = -0.2 * a
            grid(-a / 2..a / 2, 0.0..w / 2, 0.0..0.5, n, booleanArrayOf(false, true, true)) { x, y, _ ->
                when {
                    sq(2 * x / a) + sq(2 * y / w) > 1 -> 0
                    abs(x - x0) <= 0.1 || (x > x0 && y <= 0.1) -> bone
                    else -> 1
                }
            }
        },
    )

    private fun box(ay: Double, az: Double, n: Int) =
        grid(0.0..0.5, 0.0..ay / 2, 0.0..az / 2, n, booleanArrayOf(true, true, true)) { _, _, _ -> 1 }

    private fun templates() {
        // Solver checks first: a 2:3:5 box against the exact brick, and grid convergence.
        for (n in intArrayOf(16, 24)) {
            val (tv, _) = voxel(box(1.5, 2.5, n), 2.0)
            val x = 2 * 2.0 * 0.48 / Convection.H_NOMINAL
            val exact = ShapeFit.betaForBrick(doubleArrayOf(x, 1.5 * x, 2.5 * x), 1.25e-7, Convection.H_NOMINAL, 0.48, 0.5)
            note("  voxel check 2:3:5 Bi=2 N=$n: β(θ=.5) voxel %.4f vs exact %.4f; β(.02) %.4f".format(smooth(2.0, 0, tv[0]), exact, smooth(2.0, 5, tv[5])))
        }
        data class Job(val cut: Cut, val v: String, val a: Double, val bi: Double)
        val jobs = cuts.flatMap { c -> c.variants.flatMap { v -> c.aspects.flatMap { a -> templateBi.map { Job(c, v, a, it) } } } }
        val t0 = System.nanoTime()
        val rows = jobs.parallelStream().map { jb ->
            val (tv, vol) = voxel(jb.cut.build(jb.a, jb.v, 16), jb.bi)
            val cs = thetas.indices.map { cons(jb.bi, it, tv[it]) }
            val ls = thetas.indices.map { late(jb.bi, it, tv[it]) }
            val bs = thetas.indices.map { smooth(jb.bi, it, tv[it]) }
            (listOf(jb.cut.name, jb.v, "%.6g".format(jb.a), "%.6g".format(jb.bi), "%.6g".format(vol)) +
                tv.map { "%.6g".format(it) } + bs.map { "%.4f".format(it) } +
                listOf("%.3f".format(cs.minOrNull()!!), "%.3f".format(ls.maxOrNull()!!)) + ratios(jb.bi, tv)).joinToString(",")
        }.toList()
        val header = "cut,variant,a,bi,vol," + thetas.joinToString(",") { "t$it" } + "," + thetas.joinToString(",") { "b$it" } + ",cons,late,slab05,slab002,ball05,ball002"
        File(out, "templates.csv").writeText(header + "\n" + rows.joinToString("\n") + "\n")
        note("templates: ${rows.size} rows in ${(System.nanoTime() - t0) / 1e9} s, NaN flags ${rows.count { "NaN" in it }}")
        for (c in cuts) {
            val mine = rows.map { it.split(",") }.filter { it[0] == c.name }
            note("  ${c.name}: cons β %.3f..%.3f, late β %.3f..%.3f".format(
                mine.minOf { it[17].toDouble() }, mine.maxOf { it[17].toDouble() }, mine.minOf { it[18].toDouble() }, mine.maxOf { it[18].toDouble() }))
        }
    }
}
