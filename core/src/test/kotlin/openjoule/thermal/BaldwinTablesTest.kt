package openjoule.thermal

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Reproduces the published tables in Baldwin, "Sous Vide Cooking: A Review" (IJGFS 2012), which were
 * computed with the same 1-D model. These are the project's ground truth in place of a probe.
 * Data: the CSV files in src/test/resources/baldwin (page references in the file headers).
 */
class BaldwinTablesTest {
    private fun csv(name: String): List<List<String>> =
        javaClass.getResource("/baldwin/$name")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .drop(1)
            .map { it.split(",").map(String::trim) }

    /** Minutes for the centre to come within [tolerance] °C of the bath. */
    private fun heatingMinutes(model: FoodModel, t0: Double, tw: Double, tolerance: Double): Double {
        val solver = FoodSolver(model, t0, nodes = 40)
        val dt = 2.0
        var t = 0.0
        while (solver.core < tw - tolerance) {
            solver.step(dt, tw)
            t += dt
        }
        return t / 60
    }

    /**
     * Table 1: heating times to 0.5 °C below the bath, α = 1.4e-7, h = 95. The table does not state
     * the starting or bath temperature ("between 45 and 80 °C"), and entries are rounded to
     * ¼ hour, so we accept ±15 % at fridge temperature into a 55 °C bath.
     *
     * The "cylinder-like" and "sphere-like" columns match β = 0.70 (square cylinder) and β = 1.25
     * (cube), Baldwin's own values for those shapes; a true infinite cylinder (β = 1) or sphere
     * (β = 2) heats 20–35 % faster than the table.
     */
    @Test
    fun table1HeatingTimes() {
        val failures = mutableListOf<String>()
        for (row in csv("table1_heating_minutes.csv")) {
            val mm = row[0].toDouble()
            for ((col, beta) in listOf(1 to 0.0, 2 to 0.70, 3 to 1.25)) {
                val published = row[col].toDoubleOrNull() ?: continue
                val model = FoodModel(mm / 2000, beta, 1.4e-7, 95.0, 0.48)
                val ours = heatingMinutes(model, 5.0, 55.0, 0.5)
                val rel = abs(ours - published) / published
                if (published >= 15 && rel > 0.15) failures += "${mm}mm β=$beta: published $published, model ${"%.1f".format(ours)}"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    /**
     * Table 2: time to pasteurize (6D L. monocytogenes, D70 = 20 s, z = 7.5) at the centre,
     * α = 1.11e-7, h = 95, β = 0 up to 30 mm and 0.28 above, from fridge temperature.
     *
     * Safety matters in one direction only: the model must never claim "safe" more than 5 % earlier
     * than the table. It may be later; at 25–30 mm the table is consistent with β ≈ 0.1–0.2
     * rather than the stated β = 0, and our β = 0 is up to 12 % slower there.
     */
    @Test
    fun table2PasteurizationTimes() {
        val rows = csv("table2_pasteurization_minutes.csv")
        val baths = listOf(55, 56, 57, 58, 59, 60, 61, 62, 63, 64, 65, 66)
        val failures = mutableListOf<String>()
        for (row in rows) {
            val mm = row[0].toDouble()
            for ((i, bath) in baths.withIndex()) {
                val published = row[i + 1].toDouble()
                val beta = if (mm <= 30) 0.0 else 0.28
                val solver = FoodSolver(FoodModel(mm / 2000, beta, 1.11e-7, 95.0, 0.48), 5.0, nodes = 40)
                val acc = LethalityAccumulator(Pathogen.LISTERIA_6D)
                val dt = 2.0
                var t = 0.0
                while (!acc.done) {
                    val c0 = solver.core
                    solver.step(dt, bath.toDouble())
                    acc.add(dt, c0, solver.core)
                    t += dt
                }
                val ours = t / 60
                val rel = (ours - published) / published
                if (rel < -0.05 || rel > 0.15) failures += "${mm}mm @${bath}°C: published $published min, model ${"%.1f".format(ours)}"
            }
        }
        assertTrue(failures.isEmpty(), "${failures.size} cells outside -5%..+15%:\n" + failures.joinToString("\n"))
    }
}
