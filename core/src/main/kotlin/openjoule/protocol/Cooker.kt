package openjoule.protocol

import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * Minimal GATT access the drivers need. Android implements it over BluetoothGatt; tests and the
 * demo mode implement it in memory. Implementations must serialize operations (Android allows one
 * outstanding GATT operation at a time) and throw [GattException] on failure.
 */
interface GattLink {
    val connected: StateFlow<Boolean>

    /** Connect, bond if required, negotiate MTU and discover services. */
    suspend fun connect()

    suspend fun disconnect()

    /** UUIDs of all characteristics in [service], for capability checks. */
    suspend fun characteristics(service: UUID): Set<UUID>

    suspend fun read(service: UUID, characteristic: UUID): ByteArray

    suspend fun write(service: UUID, characteristic: UUID, value: ByteArray, withResponse: Boolean)
}

class GattException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class TemperatureUnit { C, F }

/** What a model can do. The planner and UI only look at this, never at the model itself. */
data class Capabilities(
    val model: String,
    val minSetpointC: Double,
    val maxSetpointC: Double,
    val setpointResolutionC: Double,
    /** Rated heater power, W, if known. Used to seed the water model. */
    val heaterPowerW: Double?,
    val hasTimer: Boolean,
    /**
     * Whether the heater stops when the device timer runs out. Null until verified on hardware
     * (docs/protocols/mini.md, Phase 0 checklist).
     */
    val timerStopsHeating: Boolean?,
    /** The device can store a multi-step temperature program itself (e.g. Nano change points). */
    val onDeviceSchedule: Boolean,
)

data class CookerState(
    val connected: Boolean = false,
    val cooking: Boolean = false,
    val waterTempC: Double? = null,
    val setpointC: Double? = null,
    val unit: TemperatureUnit = TemperatureUnit.C,
    val timerRunning: Boolean = false,
    val timerRemainingSeconds: Long? = null,
    /** Model-specific raw values, for the debug screen and protocol captures. */
    val raw: Map<String, String> = emptyMap(),
    /** Monotonic time of the last successful refresh, ms. */
    val updatedAtMillis: Long = 0,
    val error: String? = null,
)

/** One sous vide cooker. All temperatures are °C regardless of what the device displays. */
interface CookerDriver {
    val capabilities: Capabilities
    val state: StateFlow<CookerState>

    suspend fun connect()

    suspend fun disconnect()

    /** Read everything once and publish it on [state]. */
    suspend fun refresh(): CookerState

    suspend fun setSetpoint(celsius: Double)

    /** Start heating to [celsius]; [timerSeconds] 0 means no timer. */
    suspend fun start(celsius: Double, timerSeconds: Long = 0)

    suspend fun stop()
}

fun cToF(c: Double) = c * 9 / 5 + 32

fun fToC(f: Double) = (f - 32) * 5 / 9

/**
 * An external measurement of the cooker's electrical energy use, e.g. a smart plug with an energy
 * meter. Optional: it turns bath calorimetry from heater-off windows only into a continuous energy
 * balance (the patent's method).
 */
fun interface PowerMeter {
    /** Cumulative energy since some fixed origin, J; null if unavailable right now. */
    suspend fun energyJoules(): Double?
}
