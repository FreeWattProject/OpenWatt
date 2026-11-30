package openjoule.protocol.mini

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import openjoule.protocol.Capabilities
import openjoule.protocol.CookerDriver
import openjoule.protocol.CookerState
import openjoule.protocol.GattException
import openjoule.protocol.GattLink
import openjoule.protocol.TemperatureUnit
import java.time.Instant
import kotlin.math.abs

class MiniDriver(
    private val link: GattLink,
    private val monotonicMillis: () -> Long = System::currentTimeMillis,
    private val wallClock: () -> Instant = Instant::now,
) : CookerDriver {
    override val capabilities = CAPABILITIES

    private val _state = MutableStateFlow(CookerState())
    override val state: StateFlow<CookerState> = _state.asStateFlow()

    /** Last setpoint we commanded, used if the device's setpoint cannot be read back. */
    private var commandedSetpointC: Double? = null

    override suspend fun connect() {
        link.connect()
        val found = link.characteristics(MiniProtocol.SERVICE)
        val missing = MiniProtocol.REQUIRED - found
        if (missing.isNotEmpty()) {
            link.disconnect()
            throw GattException("not an Anova Mini: missing characteristics $missing")
        }
        // Anova: "Always set the device clock on connection", written with response.
        link.write(MiniProtocol.SERVICE, MiniProtocol.SET_CLOCK, MiniProtocol.encode(MiniProtocol.clock(wallClock())), withResponse = true)
        refresh()
    }

    override suspend fun disconnect() {
        link.disconnect()
        _state.update { it.copy(connected = false) }
    }

    suspend fun systemInfo(): JsonObject = readJson(MiniProtocol.SYSTEM_INFO)

    override suspend fun refresh(): CookerState {
        try {
            val st = readJson(MiniProtocol.STATE)
            val temp = readJson(MiniProtocol.CURRENT_TEMPERATURE)
            val timer = readJson(MiniProtocol.TIMER)
            val setpointJson = runCatching { readJson(MiniProtocol.SET_TEMPERATURE) }.getOrNull()

            val unit = if (st.string("temperatureUnit").equals("F", ignoreCase = true)) TemperatureUnit.F else TemperatureUnit.C
            // Hardware (fw 01.00.00): the setpoint is °C in both directions, whatever temperatureUnit says.
            val setpointC = setpointJson?.double("setpoint") ?: commandedSetpointC
            // Hardware reports {"mode": "idle"|"cook"}; Anova's docs and reference client say "state".
            val stateName = st.string("mode") ?: st.string("state")
            val next = CookerState(
                connected = true,
                cooking = isCooking(stateName),
                // Anova's reference client treats "current" as °C and converts for display.
                waterTempC = temp.double("current"),
                setpointC = setpointC,
                unit = unit,
                timerRunning = timerRunning(timer),
                timerRemainingSeconds = timer.long("remaining") ?: timerRemaining(timer),
                raw = buildMap {
                    put("state", st.toString())
                    put("currentTemperature", temp.toString())
                    put("timer", timer.toString())
                    setpointJson?.let { put("setTemperature", it.toString()) }
                },
                updatedAtMillis = monotonicMillis(),
            )
            _state.value = next
            return next
        } catch (e: Exception) {
            _state.update { it.copy(connected = link.connected.value, error = e.message) }
            throw e
        }
    }

    override suspend fun setSetpoint(celsius: Double) {
        checkRange(celsius)
        commandedSetpointC = celsius
        write(MiniProtocol.SET_TEMPERATURE, MiniProtocol.setpoint(celsius))
        runCatching { refresh() }
        verifySetpoint(celsius)
    }

    override suspend fun start(celsius: Double, timerSeconds: Long) {
        checkRange(celsius)
        require(timerSeconds >= 0)
        commandedSetpointC = celsius
        write(MiniProtocol.STATE, MiniProtocol.start(celsius, timerSeconds))
        runCatching { refresh() }
        verifySetpoint(celsius)
    }

    /**
     * The device ignores a setpoint it rejects (outside 0–90 °C) without any error, keeping the old
     * one, so a write only counts once the device reads it back. A dropped Turbo switch-down would
     * otherwise leave the bath at the high setpoint.
     */
    private suspend fun verifySetpoint(celsius: Double) {
        val actual = readJson(MiniProtocol.SET_TEMPERATURE).double("setpoint")
        if (actual == null || abs(actual - celsius) > SETPOINT_TOLERANCE_C) {
            throw GattException("setpoint not applied: wrote $celsius °C, device reads $actual")
        }
    }

    /**
     * On hardware, the first stop after a completed timer only cleared the timer and the cooker kept
     * cooking, so read the state back and repeat until it is idle.
     */
    override suspend fun stop() {
        repeat(STOP_ATTEMPTS) {
            write(MiniProtocol.STATE, MiniProtocol.stop())
            val s = runCatching { refresh() }.getOrNull()
            if (s != null && !s.cooking) return
        }
        throw GattException("cooker still cooking after $STOP_ATTEMPTS stop commands")
    }

    private fun checkRange(c: Double) =
        require(c in capabilities.minSetpointC..capabilities.maxSetpointC) { "setpoint $c °C outside ${capabilities.minSetpointC}..${capabilities.maxSetpointC}" }

    // Hardware: {"mode": "idle"|"running"|"completed", "initial": s, "startedAtTimestamp": ...}.
    // The documented form is {"running": bool, "remaining": s}.
    private fun timerRunning(timer: JsonObject) = timer.bool("running") ?: (timer.string("mode") == "running")

    /** The timer only starts once the water reaches the setpoint, so count from its start time. */
    private fun timerRemaining(timer: JsonObject): Long? {
        if (!timerRunning(timer)) return null
        val initial = timer.long("initial") ?: return null
        val started = timer.string("startedAtTimestamp")?.let(::parseDeviceTimestamp) ?: return null
        return (initial - java.time.Duration.between(started, wallClock()).seconds).coerceAtLeast(0)
    }

    private suspend fun readJson(characteristic: java.util.UUID): JsonObject =
        MiniProtocol.decode(link.read(MiniProtocol.SERVICE, characteristic))

    // The reference client writes commands without response; only the clock uses a response.
    private suspend fun write(characteristic: java.util.UUID, obj: JsonObject) =
        link.write(MiniProtocol.SERVICE, characteristic, MiniProtocol.encode(obj), withResponse = false)

    companion object {
        const val STOP_ATTEMPTS = 3

        /** The written value is rounded to 0.1 °C. */
        const val SETPOINT_TOLERANCE_C = 0.051

        /** The firmware space-pads its timestamps: "2026-10- 5T20:16: 9Z". */
        fun parseDeviceTimestamp(s: String): Instant? = runCatching { Instant.parse(s.replace(' ', '0')) }.getOrNull()

        /**
         * The documented state values are "idle|cooking|..."; anything else that mentions cooking or
         * heating is treated as active until hardware captures say otherwise.
         */
        fun isCooking(state: String?): Boolean {
            val s = state?.lowercase() ?: return false
            return s == "cooking" || "cook" in s || "heat" in s || "preheat" in s
        }

        /**
         * Measured on hardware (fw 01.00.00, 2026-10-05): the device accepts 0–90 °C and silently
         * ignores anything outside; the timer does not stop the cook. Heater power is the label's
         * 800 W but stays null until Stage 2 measures it.
         */
        val CAPABILITIES = Capabilities(
            model = "Anova Precision Cooker Mini",
            minSetpointC = 0.0,
            maxSetpointC = 90.0,
            setpointResolutionC = 0.1,
            heaterPowerW = null,
            hasTimer = true,
            timerStopsHeating = false,
            onDeviceSchedule = false,
        )
    }
}
