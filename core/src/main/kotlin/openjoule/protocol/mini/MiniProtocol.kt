package openjoule.protocol.mini

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * Anova Precision Cooker Mini ("Gen 3") BLE protocol, from Anova's official developer docs
 * (developer.anovaculinary.com/docs/devices/mini) and MIT-licensed reference implementation
 * (github.com/anova-culinary/developer-project-mini).
 *
 * Every value is a JSON object, UTF-8 encoded, then Base64 encoded; the characteristic value is the
 * Base64 ASCII text.
 */
object MiniProtocol {
    val SERVICE: UUID = UUID.fromString("910772a8-a5e7-49a7-bc6d-701e9a783a5c")

    /** Write {"setpoint": x} in the device's current unit. Readable. */
    val SET_TEMPERATURE: UUID = UUID.fromString("0f5639f7-3c4e-47d0-9496-0672c89ea48a")

    /** Read {"current": x}, always °C (the reference client converts for display). */
    val CURRENT_TEMPERATURE: UUID = UUID.fromString("6ffdca46-d6a8-4fb2-8fd9-c6330f1939e3")

    /** Read {"running": bool, "remaining": seconds}. */
    val TIMER: UUID = UUID.fromString("a2b179f8-944e-436f-a246-c66caaf7061f")

    /** Read {"state": "idle"|"cooking"|..., "temperatureUnit": "C"|"F"}; write start/stop/changeUnit commands. */
    val STATE: UUID = UUID.fromString("54e53c60-367a-4783-a5c1-b1770c54142b")

    /**
     * Write {"currentTime": ISO-8601 UTC}, with response. Note: Anova's "BLE Protocol" page lists
     * …-96c3-…; the API reference page and reference code use …-96e3-…, which is what we use.
     */
    val SET_CLOCK: UUID = UUID.fromString("d8a89692-cae8-4b74-96e3-0b99d3637793")

    /** Read {"deviceName", "firmwareVersion", "serialNumber", ...}. */
    val SYSTEM_INFO: UUID = UUID.fromString("153c9432-7c83-4b88-9252-7588229d5473")

    val REQUIRED = setOf(SET_TEMPERATURE, CURRENT_TEMPERATURE, TIMER, STATE, SET_CLOCK, SYSTEM_INFO)

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(obj: JsonObject): ByteArray =
        Base64.getEncoder().encode(obj.toString().toByteArray(Charsets.UTF_8))

    /** Throws [IllegalArgumentException] on malformed data. */
    fun decode(bytes: ByteArray): JsonObject {
        val text = Base64.getDecoder().decode(bytes.toString(Charsets.US_ASCII).trim()).toString(Charsets.UTF_8)
        val el = json.parseToJsonElement(text)
        require(el is JsonObject) { "expected a JSON object, got $text" }
        return el
    }

    fun setpoint(value: Double) = buildJsonObject { put("setpoint", roundTo(value, 1)) }

    fun start(setpoint: Double, timerSeconds: Long) = buildJsonObject {
        put("command", "start")
        putJsonObject("payload") {
            put("setpoint", roundTo(setpoint, 1))
            put("timer", timerSeconds)
            // Optional per Anova's docs; values mirror the reference client.
            put("cookableId", "openjoule")
            put("cookableType", "recipe")
        }
    }

    fun stop() = buildJsonObject { put("command", "stop") }

    fun changeUnit(unit: String) = buildJsonObject {
        put("command", "changeUnit")
        putJsonObject("payload") { put("temperatureUnit", unit) }
    }

    /** Seconds precision, "Z" suffix, as in Anova's example "2024-02-06T12:00:00Z". */
    fun clock(now: Instant) = buildJsonObject { put("currentTime", now.truncatedTo(ChronoUnit.SECONDS).toString()) }

    private fun roundTo(v: Double, decimals: Int): Double {
        val f = Math.pow(10.0, decimals.toDouble())
        return Math.round(v * f) / f
    }
}

internal fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonElement.compact(): String = toString()
