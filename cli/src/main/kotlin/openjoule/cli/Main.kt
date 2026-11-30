package openjoule.cli

import openjoule.planner.Aggressiveness
import openjoule.planner.CookRequest
import openjoule.planner.TurboPlanner
import openjoule.thermal.FoodShape
import openjoule.thermal.Foods
import openjoule.thermal.Pathogen
import openjoule.thermal.WaterEstimator
import openjoule.thermal.WaterParams
import openjoule.protocol.fToC
import openjoule.protocol.mini.MiniDriver
import java.io.File
import kotlin.system.exitProcess

private const val USAGE = """
usage: openjoule plan [options]
       openjoule fit-bath LOG.csv [--heater W] [--litres L]

fit-bath reads a log from tools/spike/mini_spike.py (water only: heat up, then stop or lower the
setpoint and let it coast) and prints the bath's heat capacity and loss coefficient for --capacity
and --ua.

plan options:

  --food beef|pork|lamb|chicken|fish   (default beef)
  --thickness MM                       thickness of the piece (required)
  --weight G                           weight; with --shape steak this sets the footprint (default 300)
  --shape steak|slab|cylinder|sphere   (default steak)
  --target C                           desired core temperature (required)
  --start C                            starting food temperature (default 5)
  --mode gentle|normal|fast            aggressiveness (default normal)
  --pasteurize                         require 6D L. monocytogenes at the core
  --litres L                           water volume (default 5)
  --covered                            pot is covered (slower heat loss)
  --heater W                           heater power (default 800)
  --ua W/K                             measured heat-loss coefficient (overrides the guess)
  --capacity J/K                       measured bath heat capacity (overrides the guess)
  --evap W/KPA                         evaporative loss per kPa of vapour-pressure difference (default 0:
                                       folded into --ua)
  --ambient C                          room temperature (default 21)
  --rh FRACTION                        room relative humidity, 0-1 (default 0.5)
  --max C                              device maximum setpoint (default 92)
  --guard C                            max core overshoot allowed for fast-heating meat (default 1.5)
  --overshoot C                        max core overshoot allowed for typical meat (default 0.5)
  --log-reduction N                    with --pasteurize: required log10 reduction at the core (default 6)
  --edge-cap CMIN                      cap the "more done" edge ring: degree-minutes above target at
                                       --edge-depth below the surface, typical meat (default: report only)
  --edge-depth MM                      depth for --edge-cap (default 2)
  --drop-at-done                       drop to the target by the time the core is done, then hold (with
                                       --pasteurize, safety then finishes at the target)
  --csv FILE                           write the predicted trajectory
"""

fun main(args: Array<String>) {
    if (args.firstOrNull() == "fit-bath" && args.size >= 2) {
        fitBath(File(args[1]), parseOptions(args.drop(2)))
        return
    }
    if (args.isEmpty() || args[0] != "plan") {
        System.err.println(USAGE.trimIndent())
        exitProcess(2)
    }
    val opts = parseOptions(args.drop(1))
    fun d(name: String, default: Double? = null): Double =
        opts[name]?.toDouble() ?: default ?: run { System.err.println("missing --$name"); exitProcess(2) }

    val food = Foods.byId(opts["food"] ?: "beef")
    val thickness = d("thickness") / 1000
    val massKg = d("weight", 300.0) / 1000
    val shape = when (opts["shape"] ?: "steak") {
        "steak" -> FoodShape.fromWeight(thickness, massKg, food)
        "slab" -> FoodShape.Slab(thickness)
        "cylinder" -> FoodShape.Cylinder(thickness)
        "sphere" -> FoodShape.Sphere(thickness)
        else -> error("unknown shape")
    }
    val aggressiveness = Aggressiveness.ALL.first { it.id == (opts["mode"] ?: "normal") }
    val request = CookRequest(
        food = food,
        shape = shape,
        massKg = massKg,
        targetCoreC = d("target"),
        initialFoodC = d("start", 5.0),
        aggressiveness = aggressiveness,
        pasteurize = if ("pasteurize" in opts) {
            Pathogen.LISTERIA_6D.copy(targetLogReduction = d("log-reduction", Pathogen.LISTERIA_6D.targetLogReduction))
        } else {
            null
        },
        guardCoreC = d("guard", 1.5),
        maxCoreOvershoot = d("overshoot", 0.5),
        maxEdgeExcessCMin = opts["edge-cap"]?.toDouble(),
        edgeDepthMm = d("edge-depth", 2.0),
        dropByDone = "drop-at-done" in opts,
    )
    val guess = WaterParams.guess(d("litres", 5.0), d("heater", 800.0), covered = "covered" in opts)
    val water = guess.copy(
        lossCoefficient = opts["ua"]?.toDouble() ?: guess.lossCoefficient,
        heatCapacity = opts["capacity"]?.toDouble() ?: guess.heatCapacity,
        ambient = d("ambient", 21.0),
        evaporation = d("evap", 0.0),
        relativeHumidity = d("rh", 0.5),
    )

    val started = System.nanoTime()
    val plan = TurboPlanner().plan(request, water, deviceMaxC = d("max", 92.0))
    val ms = (System.nanoTime() - started) / 1_000_000

    fun mins(s: Double?) = s?.let { "%d:%02d".format((it / 3600).toInt(), ((it % 3600) / 60).toInt()) } ?: "never"
    println("Food:        ${food.displayName}, ${"%.0f".format(thickness * 1000)} mm, ${"%.0f".format(massKg * 1000)} g, $shape")
    println("Bath:        C=${"%.0f".format(water.heatCapacity)} J/K, UA=${"%.1f".format(water.lossCoefficient)} W/K, ${water.heaterPower.toInt()} W " +
        (if (water.evaporation > 0) "E=${"%.2f".format(water.evaporation)} W/kPa, " else "") +
        "(loss ${"%.0f".format(water.lossAt(request.targetCoreC))} W at target, " +
        "coasts ${"%.2f".format(water.coolingRate(request.targetCoreC + 5) * 60)} °C/min at target+5)")
    println("Target:      ${request.targetCoreC} °C core, mode ${aggressiveness.id}")
    println()
    println("Standard:    bath ${request.targetCoreC} °C, done in ${mins(plan.standard.doneAt)}" +
        (if (request.pasteurize != null) ", safe in ${mins(plan.standard.safeAt)}" else ""))
    if (plan.isTurbo) {
        val saved = 1 - plan.outcome.readyAt(request)!! / plan.standard.readyAt(request)!!
        println("Turbo:       preheat to ${plan.highC} °C, add food, drop setpoint to ${request.targetCoreC} °C after ${mins(plan.switchAfter)}")
        println("             done in ${mins(plan.outcome.doneAt)}" +
            (if (request.pasteurize != null) ", safe in ${mins(plan.outcome.safeAt)}" else "") +
            "  (${"%.0f".format(saved * 100)} % faster)")
        println("             gray band ≤ ${"%.1f".format(plan.outcome.bandMm)} mm above ${request.targetCoreC + aggressiveness.overTargetC} °C, " +
            "core peak ${"%.2f".format(plan.outcome.corePeak)} °C")
        println("             fast-heating meat: band ${"%.1f".format(plan.outcome.guardBandMm)} mm, core peak ${"%.2f".format(plan.outcome.guardCorePeak)} °C")
        println("             edge (${"%.0f".format(request.edgeDepthMm)} mm deep): peak ${"%.2f".format(plan.outcome.edgePeak)} °C, " +
            "excess ${"%.0f".format(plan.outcome.edgeExcessCMin)} °C·min above target" +
            (request.maxEdgeExcessCMin?.let { " (cap ${"%.0f".format(it)})" } ?: ""))
    } else {
        println("Turbo:       no faster program satisfies the limits; cook at the target.")
    }
    println("(planned in $ms ms)")

    opts["csv"]?.let { path ->
        File(path).printWriter().use { out ->
            out.println("minutes,setpoint,water,core_slow,core_nominal,core_fast,surface_nominal,log_reduction")
            for (p in plan.outcome.trajectory) {
                out.println(listOf(p.time / 60, p.setpoint, p.water, p.coreSlow, p.coreNominal, p.coreFast, p.surfaceNominal, p.logReduction ?: "")
                    .joinToString(",") { if (it is Double) "%.3f".format(it) else it.toString() })
            }
        }
        println("Trajectory written to $path")
    }
}

/** System identification from a spike log, the probe-free replacement for the patent's power meter. */
private fun fitBath(file: File, opts: Map<String, String>) {
    val heater = opts["heater"]?.toDouble() ?: 800.0
    val prior = WaterParams.guess(opts["litres"]?.toDouble() ?: 5.0, heater)
    val est = WaterEstimator(prior)
    val lines = file.readLines()
    val header = lines.first().split(",")
    fun col(name: String) = header.indexOf(name).also { require(it >= 0) { "missing column $name" } }
    val cSec = col("seconds")
    val cWater = col("water_c")
    val cState = col("state")
    val cUnit = col("unit")
    val cSet = col("setpoint")
    var rows = 0
    for (line in lines.drop(1)) {
        val f = line.split(",")
        val t = f[cSec].toDoubleOrNull() ?: continue
        val w = f[cWater].toDoubleOrNull() ?: continue
        val cooking = MiniDriver.isCooking(f[cState])
        val sp = f[cSet].toDoubleOrNull()?.let { if (f[cUnit] == "F") fToC(it) else it }
        // Not cooking means heater off: model that as a setpoint far below the water.
        est.add(t, w, if (cooking && sp != null) sp else -273.0)
        rows++
    }
    val e = est.estimate
    println("rows=$rows windows=${est.windowsUsed}")
    println("heat capacity C = ${"%.0f".format(e.heatCapacity)} J/K  (~${"%.1f".format(e.heatCapacity / 4186)} L of water)")
    println("loss coefficient UA = ${"%.2f".format(e.lossCoefficient)} W/K")
    println("coast-down at 60 °C: ${"%.2f".format(e.coolingRate(60.0) * 60)} °C/min (ambient ${e.ambient} °C assumed)")
    println("use: --capacity ${"%.0f".format(e.heatCapacity)} --ua ${"%.2f".format(e.lossCoefficient)} --heater ${heater.toInt()}")
    if (est.windowsUsed < 10) println("warning: few usable windows; log a longer heat-up and a coast-down of 20+ minutes")
}

private fun parseOptions(args: List<String>): Map<String, String> {
    val flags = setOf("pasteurize", "covered", "drop-at-done")
    val out = HashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        require(a.startsWith("--")) { "unexpected argument $a" }
        val key = a.removePrefix("--")
        if (key in flags) {
            out[key] = "true"
            i++
        } else {
            out[key] = args.getOrNull(i + 1) ?: error("--$key needs a value")
            i += 2
        }
    }
    return out
}
