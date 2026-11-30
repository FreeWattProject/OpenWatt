package openjoule.protocol.sim

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import openjoule.protocol.GattException
import openjoule.protocol.GattLink
import openjoule.protocol.mini.MiniProtocol
import openjoule.thermal.FoodSolver
import openjoule.thermal.WaterBath
import openjoule.thermal.WaterParams
import java.time.Instant
import java.util.UUID
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * An in-memory Anova Mini speaking the same JSON/Base64 GATT protocol, with a physical water bath
 * behind it. Lets the driver, the cook session and the whole app run without hardware.
 *
 * Time comes from [nowMillis] so tests can run hours of cooking in virtual time. Physics advances
 * lazily whenever the link is touched.
 */
class SimulatedMini(
    water: WaterParams = WaterParams.guess(5.0, 800.0),
    startTemp: Double = 20.0,
    private val nowMillis: () -> Long,
    /** The real Mini keeps cooking when its timer completes (hardware, 2026-10-05). */
    var timerStopsHeating: Boolean = false,
    /** Non-ideal hardware behaviour; null keeps the ideal controller of [WaterBath]. */
    private val physics: SimPhysics? = null,
) : GattLink {
    private val bath = WaterBath(water, startTemp)
    private val params = water

    // State of the non-ideal model (see SimPhysics).
    private var heaterPower = 0.0
    private var integral = 0.0
    private var sensor = startTemp
    private val rng = Random(physics?.seed ?: 0)
    private var lastUpdate = nowMillis()

    private var cooking = false
    private var setpointC = 56.0
    private var unitF = false
    private var timerInitial = 0L
    private var timerRemaining = 0.0
    private var timerMode = "idle"
    private var timerStartedAt: Instant? = null

    /** Device clock: the last SET_CLOCK value plus the time since it was written. */
    private var clockAt: Pair<Instant, Long>? = null
    private fun deviceClock(): Instant? = clockAt?.let { (t, at) -> t.plusMillis(nowMillis() - at) }

    /** The "real" food in the bath, if any, and its heat capacity in J/K. */
    private var food: FoodSolver? = null
    private var foodHeatCapacity = 0.0
    private var foodHeatFlow = 0.0

    /** Drop food into the bath. The solver is advanced with the bath; read it back to see the truth. */
    fun addFood(solver: FoodSolver, heatCapacity: Double) {
        advance()
        food = solver
        foodHeatCapacity = heatCapacity
        foodHeatFlow = 0.0
    }

    /** Commands received, newest last; tests assert on these. */
    val log = mutableListOf<String>()

    /** When set, every operation fails as if the radio link dropped. */
    var outOfRange = false

    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    val waterTemp: Double get() = advance().let { bath.temperature }

    override suspend fun connect() {
        if (outOfRange) throw GattException("device not found")
        _connected.value = true
    }

    override suspend fun disconnect() {
        _connected.value = false
    }

    override suspend fun characteristics(service: UUID): Set<UUID> =
        if (service == MiniProtocol.SERVICE) MiniProtocol.REQUIRED else emptySet()

    override suspend fun read(service: UUID, characteristic: UUID): ByteArray {
        check()
        advance()
        val obj: JsonObject = when (characteristic) {
            MiniProtocol.STATE -> buildJsonObject {
                // As the hardware reports it (fw 01.00.00), not as Anova's docs describe it.
                put("mode", if (cooking) "cook" else "idle")
                put("temperatureUnit", if (unitF) "F" else "C")
            }
            MiniProtocol.CURRENT_TEMPERATURE -> buildJsonObject { put("current", roundTo(reading(), physics?.resolutionC ?: 0.1)) }
            MiniProtocol.TIMER -> buildJsonObject {
                put("mode", timerMode)
                put("initial", timerInitial)
                if (timerMode == "running") timerStartedAt?.let { put("startedAtTimestamp", firmwareTimestamp(it)) }
            }
            // °C whatever temperatureUnit says.
            MiniProtocol.SET_TEMPERATURE -> buildJsonObject { put("setpoint", Math.round(setpointC * 100) / 100.0) }
            MiniProtocol.SYSTEM_INFO -> buildJsonObject {
                put("deviceName", "Simulated Precision Cooker Mini")
                put("firmwareVersion", "sim")
                put("serialNumber", "SIM0000000001")
            }
            else -> throw GattException("read not permitted on $characteristic")
        }
        return MiniProtocol.encode(obj)
    }

    override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray, withResponse: Boolean) {
        check()
        advance()
        val obj = MiniProtocol.decode(value)
        log += "$characteristic $obj"
        fun num(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.doubleOrNull ?: throw GattException("missing $k")
        // The hardware takes °C in any unit and silently ignores values outside 0–90 °C.
        fun applySetpoint(v: Double) {
            if (v in 0.0..90.0) setpointC = v
        }
        when (characteristic) {
            MiniProtocol.SET_TEMPERATURE -> applySetpoint(num(obj, "setpoint"))
            MiniProtocol.SET_CLOCK -> clockAt = Instant.parse((obj["currentTime"] as JsonPrimitive).content) to nowMillis()
            MiniProtocol.STATE -> when ((obj["command"] as? JsonPrimitive)?.content) {
                "start" -> {
                    val p = obj["payload"]!!.jsonObject
                    applySetpoint(num(p, "setpoint"))
                    timerInitial = (p["timer"] as? JsonPrimitive)?.doubleOrNull?.roundToLong() ?: 0L
                    timerRemaining = timerInitial.toDouble()
                    timerMode = "idle"
                    cooking = true
                }
                "stop" -> {
                    // Hardware: the first stop after a completed timer only cleared the timer.
                    if (timerMode != "completed") cooking = false
                    timerMode = "idle"
                }
                "changeUnit" -> unitF = (obj["payload"]!!.jsonObject["temperatureUnit"] as JsonPrimitive).content == "F"
                else -> throw GattException("unknown command $obj")
            }
            else -> throw GattException("write not permitted on $characteristic")
        }
    }

    private fun check() {
        if (outOfRange) {
            _connected.value = false
            throw GattException("link lost")
        }
        if (!_connected.value) throw GattException("not connected")
    }

    /** Total heater energy delivered so far, J. Tests use it as the "power meter" truth. */
    var heaterEnergy = 0.0
        private set

    private fun reading(): Double {
        val p = physics ?: return bath.temperature
        return sensor + p.sensorOffsetC + if (p.noiseC > 0) rng.nextDouble(-p.noiseC, p.noiseC) * 1.7320508 else 0.0
    }

    private fun advance() {
        val now = nowMillis()
        var remaining = (now - lastUpdate) / 1000.0
        lastUpdate = now
        while (remaining > 0) {
            val dt = minOf(if (physics != null) 1.0 else 2.0, remaining)
            // The timer waits until the water reaches the setpoint, then counts down.
            if (cooking && timerMode == "idle" && timerInitial > 0 && timerRemaining > 0 && bath.temperature >= setpointC - 0.05) {
                timerMode = "running"
                timerStartedAt = deviceClock()
            }
            if (timerMode == "running") {
                timerRemaining = max(0.0, timerRemaining - dt)
                if (timerRemaining == 0.0) {
                    timerMode = "completed"
                    if (timerStopsHeating) cooking = false
                }
            }
            val w0 = bath.temperature
            if (physics == null) {
                bath.step(dt, if (cooking) setpointC else -273.0, foodHeatFlow)
                heaterEnergy += bath.lastHeaterPower * dt
            } else {
                stepPhysical(physics, dt)
            }
            food?.let { f ->
                foodHeatFlow = f.step(dt, w0, bath.temperature) * foodHeatCapacity / dt
            }
            remaining -= dt
        }
    }

    private fun stepPhysical(p: SimPhysics, dt: Double) {
        val t = bath.temperature
        // PI controller with anti-windup, like a typical circulator firmware.
        val demand = if (cooking) {
            val e = (setpointC - t) / p.controllerBandC
            integral = (integral + dt / p.controllerIntegralSeconds * e).coerceIn(0.0, 1.0)
            (e + integral).coerceIn(0.0, 1.0)
        } else {
            integral = 0.0
            0.0
        }
        // The element's own heat capacity: delivered power lags the command.
        heaterPower += (demand * params.heaterPower - heaterPower) * (1 - exp(-dt / p.heaterLagSeconds))
        val loss = params.lossAt(t) + p.evaporationLoss(t, params.ambient)
        bath.temperature = t + dt * (heaterPower - loss - foodHeatFlow) / params.heatCapacity
        heaterEnergy += heaterPower * dt
        sensor += (bath.temperature - sensor) * (1 - exp(-dt / p.sensorLagSeconds))
    }

    /** Space-padded like the firmware ("2026-10- 5T20:16: 9Z"); assumed for every field after the year. */
    private fun firmwareTimestamp(t: Instant): String {
        val z = t.atZone(java.time.ZoneOffset.UTC)
        return "%04d-%2d-%2dT%2d:%2d:%2dZ".format(z.year, z.monthValue, z.dayOfMonth, z.hour, z.minute, z.second)
    }

    private fun roundTo(v: Double, step: Double) = Math.round(v / step) * step
}

/**
 * Hardware imperfections for [SimulatedMini], so estimators are tested against more than the
 * idealised model they assume. Defaults are plausible guesses for a small circulator, not
 * measurements.
 */
data class SimPhysics(
    /** Proportional band of the cooker's PI controller, °C: full power only this far below the setpoint. */
    val controllerBandC: Double = 1.0,
    val controllerIntegralSeconds: Double = 120.0,
    /** Time constant of the heating element, s. */
    val heaterLagSeconds: Double = 8.0,
    /** Evaporative loss per kPa of vapour-pressure difference, W/kPa. 0 = all loss is linear. */
    val evaporationWPerKPa: Double = 0.0,
    val relativeHumidity: Double = 0.5,
    /** Time constant of the cooker's temperature sensor, s. */
    val sensorLagSeconds: Double = 5.0,
    /** Calibration error of the cooker's sensor, °C. */
    val sensorOffsetC: Double = 0.0,
    /** Uniform reading noise, 1-σ °C, before rounding to [resolutionC]. */
    val noiseC: Double = 0.02,
    /** Resolution of the reported temperature, °C (the Mini's BLE value is assumed to have one decimal). */
    val resolutionC: Double = 0.1,
    val seed: Int = 1,
) {
    fun evaporationLoss(waterC: Double, ambientC: Double) =
        evaporationWPerKPa * (saturationKPa(waterC) - relativeHumidity * saturationKPa(ambientC))

    companion object {
        /** Buck (1981) saturation vapour pressure over water, kPa. */
        fun saturationKPa(c: Double) = WaterParams.saturationKPa(c)
    }
}
