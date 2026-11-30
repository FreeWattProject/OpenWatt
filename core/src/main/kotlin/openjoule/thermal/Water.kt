package openjoule.thermal

import kotlin.math.exp

/**
 * Lumped energy balance of the water bath, after US12144454B2 Eq. 1:
 *
 *     C · dT/dt = u·P − UA·(T − T_amb) − E·(p_sat(T) − RH·p_sat(T_amb)) − F_food
 *
 * With [WaterParams.evaporation] = 0 (the default) the evaporation term is folded into UA, as before.
 * An uncovered pot loses most of its heat by evaporation, which grows much faster with temperature
 * than the linear term (cook 1, 2026-10-05: about 85 % of the loss, ~77 W at 58 °C).
 *
 * The cooker's own controller is modelled as ideal: full power below the setpoint, exactly the power
 * needed to hold at the setpoint, and heater off above it (water coasts down naturally; immersion
 * circulators cannot cool).
 */
data class WaterParams(
    /** Heat capacity of water + pot + cooker, J/K. 4186 J/K per litre of water. */
    val heatCapacity: Double,
    /** Heat loss to the room proportional to T − T_amb, W/K (includes evaporation when [evaporation] = 0). */
    val lossCoefficient: Double,
    /** Heater power, W. */
    val heaterPower: Double,
    /** °C */
    val ambient: Double = 21.0,
    /** Evaporative loss per kPa of vapour-pressure difference between the water and the room, W/kPa. */
    val evaporation: Double = 0.0,
    /** Room relative humidity, 0–1; only used with [evaporation]. */
    val relativeHumidity: Double = 0.5,
) {
    init {
        require(heatCapacity > 0 && lossCoefficient >= 0 && heaterPower > 0)
        require(evaporation >= 0 && relativeHumidity in 0.0..1.0)
    }

    /** Evaporative loss at [tempC], W (no condensation is modelled). */
    fun evaporationLoss(tempC: Double): Double =
        if (evaporation == 0.0) 0.0 else evaporation * maxOf(0.0, saturationKPa(tempC) - relativeHumidity * saturationKPa(ambient))

    /** Total heat loss to the room at [tempC], W. */
    fun lossAt(tempC: Double): Double = lossCoefficient * (tempC - ambient) + evaporationLoss(tempC)

    /** Natural cooling rate at [tempC] with nothing in the bath, °C/s (positive number). */
    fun coolingRate(tempC: Double) = lossAt(tempC) / heatCapacity

    companion object {
        const val WATER_J_PER_LITRE_K = 4186.0

        /** Buck (1981) saturation vapour pressure over water, kPa. */
        fun saturationKPa(c: Double) = 0.61121 * exp((18.678 - c / 234.5) * (c / (257.14 + c)))

        /**
         * Starting guess for an uncovered stock pot. UA ≈ 6–8 W/K reproduces the ~25 % duty cycle
         * of an 800 W circulator holding 55 °C that is shown in US12144454B2 Fig. 6B. Replace with
         * measured values (see docs/protocols/mini.md, "System identification").
         */
        fun guess(litres: Double, heaterPower: Double, covered: Boolean = false) = WaterParams(
            heatCapacity = litres * WATER_J_PER_LITRE_K + 1500.0,
            lossCoefficient = (if (covered) 3.5 else 7.0) * (litres / 6.0).coerceIn(0.5, 2.0),
            heaterPower = heaterPower,
        )
    }
}

class WaterBath(val params: WaterParams, var temperature: Double) {
    /** Heater power used during the last [step], W. Useful for checking duty cycle. */
    var lastHeaterPower = 0.0
        private set

    /**
     * Advance [dt] seconds with the cooker regulating to [setpoint] while the food absorbs
     * [foodHeatFlow] watts.
     */
    fun step(dt: Double, setpoint: Double, foodHeatFlow: Double) {
        val p = params
        val losses = p.lossAt(temperature) + foodHeatFlow
        val power = when {
            temperature < setpoint - 1e-9 -> p.heaterPower
            losses > 0 && temperature <= setpoint + 1e-9 -> minOf(losses, p.heaterPower)
            else -> 0.0
        }
        var next = temperature + dt * (power - losses) / p.heatCapacity
        var used = power
        // The controller does not overshoot: heating stops at the setpoint.
        if (temperature < setpoint && next > setpoint) {
            used = power * (setpoint - temperature) / (next - temperature)
            next = setpoint
        }
        // Coasting down: once at the setpoint the controller starts holding.
        if (temperature > setpoint && next < setpoint && p.heaterPower >= losses) next = setpoint
        temperature = next
        lastHeaterPower = used
    }

    fun copy() = WaterBath(params, temperature).also { it.lastHeaterPower = lastHeaterPower }
}
