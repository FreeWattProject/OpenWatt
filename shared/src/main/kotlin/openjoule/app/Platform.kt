package openjoule.app

import kotlinx.coroutines.flow.Flow
import openjoule.protocol.GattLink

/**
 * What differs between the Android app and the Linux desktop app. Everything else in this folder
 * (hub, screens, chart, prefs) is compiled into both, so a cook behaves the same on either.
 */
interface Platform {
    val store: KeyValueStore

    /** Cookers seen nearby; runs until cancelled, throws if Bluetooth is unavailable. */
    fun scan(): Flow<FoundCooker>

    fun link(address: String): GattLink

    /** Monotonic milliseconds (demo-mode clock). */
    fun elapsedMillis(): Long

    /** A cook began or resumed: keep [CookerHub.runSession] running until it ends. */
    fun keepCookAlive(hub: CookerHub)

    /** Shown while connecting, e.g. where the pairing prompt will appear. */
    val pairingHint: String
}

interface KeyValueStore {
    fun get(key: String): String?

    /** null removes the key. */
    fun put(key: String, value: String?)
}

data class FoundCooker(val address: String, val name: String, val rssi: Int?, val model: String)
