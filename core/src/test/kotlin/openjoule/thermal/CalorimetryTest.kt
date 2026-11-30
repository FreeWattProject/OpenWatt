package openjoule.thermal

import openjoule.planner.CookRequest
import openjoule.planner.FoodModels
import kotlin.math.abs
import kotlin.math.round
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalorimetryTest {
    private val roast = CookRequest(Foods.BEEF, FoodShape.fromWeight(0.045, 1.0, Foods.BEEF), 1.0, 56.0)
    private val steak = CookRequest(Foods.BEEF, FoodShape.fromWeight(0.03, 0.4, Foods.BEEF), 0.4, 56.0)

    private class Data(val t: Double, val temp: Double, val heater: HeaterState, val energy: Double)

    /**
     * A cook as the calorimeter would see it: preheat to [high], wait, food in, hold, then drop to
     * the target and coast. The true food is the nominal model with α × [trueScale], so the right
     * answer is exactly [trueScale]. Readings are rounded to 0.1 °C with a little noise.
     */
    private fun simulate(
        request: CookRequest,
        trueScale: Double,
        litres: Double,
        seed: Int = 1,
        high: Double = 58.0,
        holdMinutes: Int = 90,
        coastMinutes: Int = 60,
        trueInitialC: Double = request.initialFoodC,
        meterGain: Double = 1.0,
        /** Half-width of the uniform sensor noise added before rounding, °C. */
        noise: Double = 0.035,
    ): Pair<List<Data>, Double> {
        val rng = Random(seed)
        val bath = WaterBath(WaterParams(litres * 4186 + 1500, 7.0, 800.0), 20.0)
        val nominal = FoodModels.of(request).nominal
        val food = FoodSolver(nominal.copy(alpha = nominal.alpha * trueScale), trueInitialC, 30)
        val foodC = request.food.heatCapacity(request.massKg)
        val out = ArrayList<Data>()
        var t = 0.0
        var energy = 0.0
        var flow = 0.0
        var foodIn = Double.NaN
        fun run(setpoint: Double, seconds: Double, withFood: Boolean) {
            val end = t + seconds
            while (t < end) {
                val w0 = bath.temperature
                bath.step(2.0, setpoint, flow)
                energy += bath.lastHeaterPower * 2.0
                flow = if (withFood) food.step(2.0, w0, bath.temperature) * foodC / 2.0 else 0.0
                t += 2.0
                val reading = round((bath.temperature + rng.nextDouble(-noise, noise)) * 10) / 10
                val heater = when {
                    reading > setpoint + 0.3 -> HeaterState.OFF
                    reading < setpoint - 2.0 -> HeaterState.ON
                    else -> HeaterState.UNKNOWN
                }
                out += Data(t, reading, heater, energy * meterGain)
            }
        }
        run(high, 3600.0, withFood = false)
        foodIn = t
        run(high, holdMinutes * 60.0, withFood = true)
        run(request.targetCoreC, coastMinutes * 60.0, withFood = true)
        return out to foodIn
    }

    private fun calorimeter(request: CookRequest, priorLitres: Double, config: CalorimetryConfig = CalorimetryConfig()) = BathCalorimeter(
        FoodModels.of(request).nominal,
        request.food.heatCapacity(request.massKg),
        request.initialFoodC,
        WaterParams.guess(priorLitres, 800.0),
        config,
        minWindowC = request.targetCoreC - 2,
    )

    private fun estimate(
        request: CookRequest,
        data: Pair<List<Data>, Double>,
        priorLitres: Double,
        metered: Boolean,
        config: CalorimetryConfig = CalorimetryConfig(),
        drop: (Double) -> Boolean = { false },
    ): CalorimetryEstimate? {
        val cal = calorimeter(request, priorLitres, config)
        val (samples, foodIn) = data
        var added = false
        for (d in samples) {
            if (drop(d.t)) continue
            if (!added && d.t > foodIn) {
                cal.foodAdded(foodIn, d.temp)
                added = true
            }
            cal.add(d.t, d.temp, d.heater, if (metered) d.energy else Double.NaN)
        }
        return cal.estimate()
    }

    @Test
    fun meterRecoversTheDiffusivityOfALargeRoast() {
        for (s in listOf(0.85, 1.0, 1.25)) {
            val e = assertNotNull(estimate(roast, simulate(roast, s, litres = 3.0), priorLitres = 3.0, metered = true))
            assertTrue(e.confident, "not confident for s=$s: $e")
            assertTrue(s in e.scaleLow..e.scaleHigh, "s=$s outside [${e.scaleLow}, ${e.scaleHigh}]")
            assertTrue(abs(e.scale - s) < 0.1 * s, "s=$s estimated ${e.scale}")
        }
    }

    /**
     * The 95 % interval must contain the truth in (nearly) 95 % of cooks, or the safety rules are
     * void. With a noisy sensor the interval comes from the data, not from
     * [CalorimetryConfig.minRelativeHalfWidth].
     */
    @Test
    fun intervalsAreHonestAcrossNoiseRealisations() {
        val s = 1.1
        val results = (1..20).map { seed ->
            estimate(steak, simulate(steak, s, litres = 5.0, seed = seed, noise = 0.5), priorLitres = 5.0, metered = true)!!
        }
        if (System.getProperty("study") == "true") results.forEach { println("${it.scale} [${it.scaleLow}, ${it.scaleHigh}]") }
        val widths = results.map { it.scaleHigh / it.scaleLow }
        assertTrue(widths.min() > 1.15, "interval set by the floor, not the data: ${widths.min()}")
        val covered = results.count { s in it.scaleLow..it.scaleHigh }
        assertTrue(covered >= 17, "truth inside the 95 % interval in only $covered of 20 cooks")
        // ...and not by being uselessly wide: the median is still informative.
        assertTrue(results.map { abs(it.scale - s) }.average() < 0.1, "median error ${results.map { it.scale }}")
    }

    @Test
    fun errorsInBathSizeStartTemperatureAndMeterAreAbsorbedByTheGain() {
        val s = 1.0
        val data = simulate(roast, s, litres = 3.0, trueInitialC = 10.0, meterGain = 1.05)
        val e = estimate(roast, data, priorLitres = 3.5, metered = true)!!
        assertTrue(s in e.scaleLow..e.scaleHigh, "s=$s outside [${e.scaleLow}, ${e.scaleHigh}]; gain ${e.gain}")
    }

    /**
     * The measured limit: with 0.1 °C readings and no meter, a 400 g steak in 5 L of water leaves
     * too little signal to pin α. The calorimeter must say so rather than guess.
     */
    @Test
    fun steakInALargeBathWithoutMeterIsNeverConfident() {
        for (s in listOf(0.85, 1.0, 1.25)) {
            val e = estimate(steak, simulate(steak, s, litres = 5.0), priorLitres = 5.0, metered = false)
            assertTrue(e == null || !e.confident, "confident without enough signal: $e")
        }
    }

    @Test
    fun needsFoodAndUsableWindows() {
        val data = simulate(roast, 1.0, litres = 3.0)
        // Never told the food went in.
        val noFood = calorimeter(roast, 3.0)
        for (d in data.first) noFood.add(d.t, d.temp, d.heater, d.energy)
        assertNull(noFood.estimate())
        // Heater never known and no meter.
        val blind = calorimeter(roast, 3.0)
        blind.foodAdded(0.0, 58.0)
        for (d in data.first) blind.add(d.t, d.temp, HeaterState.UNKNOWN)
        assertNull(blind.estimate())
    }

    @Test
    fun wideIntervalsAreNotTrusted() {
        // Switch off the fit-quality gate, which would also reject this noisy data, to test the width gate alone.
        val config = CalorimetryConfig(maxReducedChi2 = Double.MAX_VALUE)
        val noisy = estimate(steak, simulate(steak, 1.0, litres = 5.0, noise = 1.0), priorLitres = 5.0, metered = true, config = config)!!
        assertTrue(noisy.scaleHigh / noisy.scaleLow > CalorimetryConfig().maxIntervalRatio, "not wide enough to test: $noisy")
        assertTrue(noisy.scaleLow > CalorimetryConfig().scaleMin && noisy.scaleHigh < CalorimetryConfig().scaleMax, "hits the edge: $noisy")
        assertTrue(!noisy.confident, "trusted a wide interval: $noisy")
    }

    /** Residuals far above the sensor's noise mean the bath model is wrong (lid, ice, a second heater...). */
    @Test
    fun poorFitsAreNotTrusted() {
        val data = simulate(roast, 1.0, litres = 3.0)
        assertTrue(estimate(roast, data, 3.0, metered = true)!!.confident)
        // Claim the sensor is 1000× less noisy than it is: the same residuals now indicate a bad model.
        val strict = estimate(roast, data, 3.0, metered = true, config = CalorimetryConfig(readingVariance = 1.5e-6, readingVarianceFloor = 1e-7))!!
        assertTrue(strict.reducedChi2 > CalorimetryConfig().maxReducedChi2, "chi2 ${strict.reducedChi2}")
        assertTrue(!strict.confident)
    }

    @Test
    fun tightEstimatesStillNeedEnoughHeaterOffTime() {
        val data = simulate(roast, 1.0, litres = 3.0)
        assertTrue(estimate(roast, data, 3.0, metered = true)!!.confident)
        val strict = estimate(roast, data, 3.0, metered = true, config = CalorimetryConfig(minFoodOffSeconds = 1e9))!!
        assertTrue(!strict.confident)
    }

    @Test
    fun shortCooksAreNotConfident() {
        val e = estimate(roast, simulate(roast, 1.0, litres = 3.0, holdMinutes = 5, coastMinutes = 0), priorLitres = 3.0, metered = true)
        assertTrue(e == null || !e.confident, "confident after 5 minutes: $e")
    }

    @Test
    fun gapsInTheLinkBreakWindowsInsteadOfBridgingThem() {
        val data = simulate(roast, 1.0, litres = 3.0)
        val foodIn = data.second
        val full = estimate(roast, data, 3.0, metered = true)!!
        // Lose the link for 5 minutes, 20 minutes into the cook.
        val gappy = estimate(roast, data, 3.0, metered = true, drop = { t -> t > foodIn + 1200 && t < foodIn + 1500 })!!
        assertTrue(gappy.windows < full.windows - 5, "windows ${full.windows} -> ${gappy.windows}")
        assertTrue(1.0 in gappy.scaleLow..gappy.scaleHigh)
    }

    @Test
    fun outOfOrderReadingsAreIgnored() {
        val cal = calorimeter(roast, 3.0)
        cal.add(10.0, 50.0, HeaterState.OFF)
        cal.add(10.0, 99.0, HeaterState.OFF)
        cal.add(5.0, 99.0, HeaterState.OFF)
        cal.foodAdded(12.0, 50.0)
        // Nothing usable yet, but no crash either.
        assertNull(cal.estimate())
    }

    @Test
    fun solve3SolvesWithPivoting() {
        // First pivot is zero: needs row exchange.
        val a = arrayOf(doubleArrayOf(0.0, 2.0, 1.0), doubleArrayOf(1.0, 1.0, 0.0), doubleArrayOf(3.0, 0.0, 1.0))
        val x = doubleArrayOf(1.5, -2.0, 4.0)
        val b = DoubleArray(3) { r -> (0..2).sumOf { a[r][it] * x[it] } }
        val got = solve3(a, b)
        for (i in 0..2) assertEquals(x[i], got[i], 1e-12)
    }
}
