package openjoule.planner

import openjoule.protocol.sim.SimPhysics
import openjoule.thermal.FoodShape
import openjoule.thermal.Foods
import kotlin.test.Test

/**
 * Not an assertion test: prints how well bath calorimetry identifies the food across a range of
 * truths, and what it does to cook times (results in docs/thermal-model.md). Run with
 *
 *   ./gradlew :core:test --tests '*CalorimetryStudy*' -Dstudy=true [-Donly=off|on]
 *       [-Dtruths=fine|meter] [-Dfood=big]
 *
 * truths=fine: the Mini reports 0.01 °C; truths=meter: an energy meter on the plug;
 * food=big: a 1 kg roast in 3 L instead of a 400 g steak in 5 L.
 */
class CalorimetryStudy {
    @Test
    fun study() {
        if (System.getProperty("study") != "true") return
        val truths = listOf(
            Truth(),
            Truth(alphaScale = 0.89),
            Truth(alphaScale = 1.2),
            Truth(thicknessFactor = 1.15),
            Truth(thicknessFactor = 0.87),
            Truth(initialFoodC = 12.0),
            Truth(litres = 4.0, lossCoefficient = 10.0),
            Truth(physics = null),
        ).let { base ->
            when (System.getProperty("truths")) {
                "fine" -> base.map { it.copy(physics = (it.physics ?: SimPhysics()).copy(resolutionC = 0.01, noiseC = 0.005)) }
                "meter" -> base.map { it.copy(powerMeterGainError = 0.02) }
                else -> base
            }
        }
        fun m(s: Double?) = s?.let { "%5.1f".format(it / 60) } ?: "  -  "
        val configs = listOf("off" to null, "on" to CalorimetryOptions())
            .filter { System.getProperty("only") == null || it.first == System.getProperty("only") }
        for ((label, opts) in configs) {
            println("== calorimetry $label")
            for (truth in truths) {
                val r = if (System.getProperty("food") == "big") {
                    // A 1 kg, 45 mm roast in 3 L: the food is a much larger share of the bath's heat capacity.
                    val roast = CookRequest(Foods.BEEF, FoodShape.fromWeight(0.045, 1.0, Foods.BEEF), 1.0, 56.0)
                    CookScenario(entered = roast, enteredLitres = 3.0, calorimetry = opts, maxCookSeconds = 10 * 3600)
                        .run(truth.copy(litres = truth.litres - 2.0))
                } else {
                    CookScenario(calorimetry = opts).run(truth)
                }
                fun cal(c: openjoule.thermal.CalorimetryEstimate?) = c?.let {
                    "s=%.2f [%.2f, %.2f] g=%.2f chi2=%.1f off=%.0fs %s".format(it.scale, it.scaleLow, it.scaleHigh, it.gain, it.reducedChi2, it.foodOffSeconds, if (it.confident) "OK" else "--")
                } ?: "none"
                println(
                    "%-48s switch %s done %s (true %s) core@done %.2f peak %.2f | at switch %s | end %s".format(
                        truth.toString(), m(r.switchedAt), m(r.declaredDoneAt), m(r.trueDoneAt), r.trueCoreAtDone ?: Double.NaN, r.trueCorePeak,
                        cal(r.calibrationAtSwitch), cal(r.calibration),
                    ),
                )
            }
        }
    }
}
