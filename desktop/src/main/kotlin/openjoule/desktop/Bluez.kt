package openjoule.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import openjoule.app.FoundCooker
import openjoule.protocol.GattException
import openjoule.protocol.GattLink
import openjoule.protocol.mini.MiniProtocol
import java.util.UUID
import java.util.concurrent.TimeUnit

/*
 * BlueZ over D-Bus through the `busctl` and `bluetoothctl` tools that ship with every systemd/BlueZ
 * Linux, the same way tools/spike/mini_spike.py talked to the Mini on hardware day. No D-Bus library,
 * no native code. One process per GATT operation (~10 ms) is plenty for a read every couple of seconds.
 */

// shortcut: first adapter only; add an adapter picker if someone has two.
const val DEFAULT_ADAPTER = "/org/bluez/hci0"
private const val DEVICE = "org.bluez.Device1"
private const val CHARACTERISTIC = "org.bluez.GattCharacteristic1"
private const val MINI_MODEL = "Anova Precision Cooker Mini"

fun devicePath(adapter: String, address: String) = "$adapter/dev_" + address.uppercase().replace(':', '_')

/** `busctl call` arguments for GattCharacteristic1.WriteValue. */
fun writeValueArgs(path: String, value: ByteArray, withResponse: Boolean): List<String> =
    listOf("call", "org.bluez", path, CHARACTERISTIC, "WriteValue", "aya{sv}", value.size.toString()) +
        value.map { (it.toInt() and 0xFF).toString() } +
        listOf("1", "type", "s", if (withResponse) "request" else "command")

/** The bytes of a `busctl --json=short` ReadValue reply: {"type":"ay","data":[[...]]}. */
fun readValueBytes(reply: JsonElement): ByteArray =
    reply.jsonObject.getValue("data").jsonArray[0].jsonArray.map { it.jsonPrimitive.int.toByte() }.toByteArray()

/** Object paths under [prefix] from `busctl tree --list` output. */
fun pathsUnder(treeList: String, prefix: String) = treeList.lineSequence().map { it.trim() }.filter { it.startsWith("$prefix/") }.toList()

/**
 * Service UUID → (characteristic UUID → object path) for one device, from its object paths and a
 * UUID lookup. Paths look like …/dev_XX/service0010/char0011[/desc0013].
 */
fun gattTable(paths: List<String>, device: String, uuidOf: (String) -> String): Map<UUID, Map<UUID, String>> {
    val services = paths.filter { it.substringBeforeLast('/') == device && it.substringAfterLast('/').startsWith("service") }
    return services.associate { s ->
        val chars = paths.filter { it.substringBeforeLast('/') == s && it.substringAfterLast('/').startsWith("char") }
        UUID.fromString(uuidOf(s)) to chars.associateBy { UUID.fromString(uuidOf(it)) }
    }
}

internal fun exec(vararg cmd: String): String {
    val p = ProcessBuilder(*cmd).start()
    val out = p.inputStream.readBytes().decodeToString()
    val err = p.errorStream.readBytes().decodeToString()
    if (p.waitFor() != 0) throw GattException(err.trim().ifEmpty { "${cmd.take(4).joinToString(" ")} failed" })
    return out
}

// busctl gives up on its own after --timeout, so exec never hangs on an unresponsive cooker.
internal fun busctl(vararg args: String): JsonElement? =
    exec("busctl", "--json=short", "--timeout=15", *args).takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it) }

private fun property(path: String, iface: String, name: String): JsonPrimitive? =
    busctl("get-property", "org.bluez", path, iface, name)?.jsonObject?.get("data") as? JsonPrimitive

private fun tree() = exec("busctl", "tree", "--list", "org.bluez")

class BluezGattLink(private val address: String, adapter: String = DEFAULT_ADAPTER) : GattLink {
    private val device = devicePath(adapter, address)
    private val mutex = Mutex()
    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()
    private var gatt: Map<UUID, Map<UUID, String>> = emptyMap()

    private fun flag(name: String) = property(device, DEVICE, name)?.content == "true"

    override suspend fun connect() = op {
        if (!flag("Paired")) {
            // bluetoothctl registers a default agent in single-command mode, so the Mini's pairing prompt works.
            runCatching { exec("bluetoothctl", "--timeout", "30", "pair", address) }
            runCatching { exec("bluetoothctl", "--timeout", "10", "trust", address) }
        }
        if (!flag("Connected")) busctl("call", "org.bluez", device, DEVICE, "Connect")
        val deadline = System.currentTimeMillis() + 30_000
        while (!flag("ServicesResolved")) {
            if (System.currentTimeMillis() > deadline) throw GattException("connected, but services never resolved")
            delay(250)
        }
        gatt = gattTable(pathsUnder(tree(), device), device) { p ->
            val iface = if (p.substringAfterLast('/').startsWith("service")) "org.bluez.GattService1" else CHARACTERISTIC
            property(p, iface, "UUID")?.content ?: throw GattException("no UUID on $p")
        }
        _connected.value = true
    }

    override suspend fun disconnect() = op {
        runCatching { busctl("call", "org.bluez", device, DEVICE, "Disconnect") }
        _connected.value = false
    }

    override suspend fun characteristics(service: UUID): Set<UUID> = gatt[service]?.keys ?: emptySet()

    override suspend fun read(service: UUID, characteristic: UUID): ByteArray = op {
        readValueBytes(busctl("call", "org.bluez", path(service, characteristic), CHARACTERISTIC, "ReadValue", "a{sv}", "0")!!)
    }

    override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray, withResponse: Boolean) = op {
        busctl(*writeValueArgs(path(service, characteristic), value, withResponse).toTypedArray())
        Unit
    }

    private fun path(service: UUID, characteristic: UUID) =
        gatt[service]?.get(characteristic) ?: throw GattException("characteristic $characteristic not found")

    /** One operation at a time, off the UI thread; a failure re-checks whether the link is still up. */
    private suspend fun <T> op(block: suspend () -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                block()
            } catch (e: Exception) {
                _connected.value = runCatching { flag("Connected") }.getOrDefault(false)
                throw e as? GattException ?: GattException(e.message ?: e.toString(), e)
            }
        }
    }
}

/** Cookers BlueZ knows about on [adapter]: advertising the Mini service, or named like one. */
private fun knownCookers(adapter: String): List<FoundCooker> =
    pathsUnder(tree(), adapter).filter { '/' !in it.removePrefix("$adapter/") && it.substringAfterLast('/').startsWith("dev_") }.mapNotNull { p ->
        val uuids = runCatching { busctl("get-property", "org.bluez", p, DEVICE, "UUIDs")!!.jsonObject.getValue("data").jsonArray.map { it.jsonPrimitive.content.lowercase() } }
            .getOrDefault(emptyList())
        val name = runCatching { property(p, DEVICE, "Alias")?.content }.getOrNull()
        if (MiniProtocol.SERVICE.toString() !in uuids && name?.contains("anova", ignoreCase = true) != true) return@mapNotNull null
        val address = property(p, DEVICE, "Address")?.content ?: return@mapNotNull null
        FoundCooker(address, name ?: MINI_MODEL, runCatching { property(p, DEVICE, "RSSI")?.int }.getOrNull(), MINI_MODEL)
    }

fun scanBluez(adapter: String = DEFAULT_ADAPTER): Flow<FoundCooker> = flow {
    // BlueZ ends a discovery when the client that started it exits, so bluetoothctl stays open for the scan.
    val bt = ProcessBuilder("bluetoothctl").redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val stdin = bt.outputStream.bufferedWriter()
    try {
        stdin.write("scan on\n")
        stdin.flush()
        while (true) {
            knownCookers(adapter).forEach { emit(it) }
            delay(1500)
        }
    } finally {
        runCatching { stdin.write("scan off\nquit\n"); stdin.flush() }
        if (!bt.waitFor(3, TimeUnit.SECONDS)) bt.destroy()
    }
}.flowOn(Dispatchers.IO)
