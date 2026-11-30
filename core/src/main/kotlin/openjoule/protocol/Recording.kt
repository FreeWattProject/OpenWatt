package openjoule.protocol

import kotlinx.coroutines.flow.StateFlow
import java.util.Base64
import java.util.UUID

/**
 * Wraps a [GattLink] and records every read and write as a line of text:
 *
 *     <millis> R|W|w <characteristic-uuid> <base64 value>
 *
 * (W = write with response, w = without). The files are the "protocol captures" requested in
 * docs/protocols/mini.md and replay as test fixtures via [ReplayLink].
 */
class RecordingLink(
    private val inner: GattLink,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val sink: (String) -> Unit,
) : GattLink by inner {
    override suspend fun read(service: UUID, characteristic: UUID): ByteArray =
        inner.read(service, characteristic).also { sink("${nowMillis()} R $characteristic ${b64(it)}") }

    override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray, withResponse: Boolean) {
        inner.write(service, characteristic, value, withResponse)
        sink("${nowMillis()} ${if (withResponse) "W" else "w"} $characteristic ${b64(value)}")
    }

    private fun b64(v: ByteArray) = Base64.getEncoder().encodeToString(v)
}

/**
 * Serves reads from a capture made by [RecordingLink], in order per characteristic, and records
 * writes. A characteristic whose captured reads are exhausted keeps returning its last value.
 */
class ReplayLink(
    capture: List<String>,
    override val connected: StateFlow<Boolean>,
    private val advertised: Set<UUID>,
) : GattLink {
    private val reads = HashMap<UUID, ArrayDeque<ByteArray>>()
    private val last = HashMap<UUID, ByteArray>()
    val writes = mutableListOf<Pair<UUID, ByteArray>>()

    init {
        for (line in capture) {
            val parts = line.trim().split(" ")
            if (parts.size != 4 || parts[1] != "R") continue
            reads.getOrPut(UUID.fromString(parts[2])) { ArrayDeque() } += Base64.getDecoder().decode(parts[3])
        }
    }

    override suspend fun connect() = Unit
    override suspend fun disconnect() = Unit
    override suspend fun characteristics(service: UUID): Set<UUID> = advertised

    override suspend fun read(service: UUID, characteristic: UUID): ByteArray {
        val q = reads[characteristic]
        val v = q?.removeFirstOrNull() ?: last[characteristic] ?: throw GattException("no captured value for $characteristic")
        last[characteristic] = v
        return v
    }

    override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray, withResponse: Boolean) {
        writes += characteristic to value
    }
}
