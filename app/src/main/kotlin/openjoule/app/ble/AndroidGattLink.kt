package openjoule.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import openjoule.protocol.GattException
import openjoule.protocol.GattLink
import java.util.UUID

/**
 * [GattLink] over Android's BluetoothGatt.
 *
 * Android allows a single outstanding GATT operation, so every operation takes [mutex] and waits
 * for its callback. The Mini's Base64 JSON commands are longer than the default 20-byte ATT
 * payload, so [connect] negotiates a larger MTU before anything else.
 */
@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT before creating a link
class AndroidGattLink(
    private val context: Context,
    private val device: BluetoothDevice,
    private val opTimeoutMillis: Long = 10_000,
) : GattLink {
    private val mutex = Mutex()
    private var gatt: BluetoothGatt? = null
    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private var pendingConnect: CompletableDeferred<Unit>? = null
    private var pendingMtu: CompletableDeferred<Int>? = null
    private var pendingDiscovery: CompletableDeferred<Unit>? = null
    private var pendingRead: CompletableDeferred<ByteArray>? = null
    private var pendingWrite: CompletableDeferred<Unit>? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                _connected.value = true
                pendingConnect?.complete(Unit)
            } else {
                _connected.value = false
                val err = GattException("disconnected (status $status)")
                listOf(pendingConnect, pendingMtu, pendingDiscovery, pendingRead, pendingWrite).forEach { it?.completeExceptionally(err) }
                g.close()
                if (gatt === g) gatt = null
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            pendingMtu?.complete(mtu)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) pendingDiscovery?.complete(Unit)
            else pendingDiscovery?.completeExceptionally(GattException("service discovery failed ($status)"))
        }

        // API 33+
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) pendingRead?.complete(value)
            else pendingRead?.completeExceptionally(GattException("read ${c.uuid} failed ($status)"))
        }

        // API < 33
        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            if (status == BluetoothGatt.GATT_SUCCESS) pendingRead?.complete(c.value ?: ByteArray(0))
            else pendingRead?.completeExceptionally(GattException("read ${c.uuid} failed ($status)"))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) pendingWrite?.complete(Unit)
            else pendingWrite?.completeExceptionally(GattException("write ${c.uuid} failed ($status)"))
        }
    }

    override suspend fun connect() = mutex.withLock {
        if (gatt != null && _connected.value) return@withLock
        gatt?.close()
        gatt = null
        ensureBonded()
        val done = CompletableDeferred<Unit>().also { pendingConnect = it }
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw GattException("connectGatt returned null")
        withTimeout(20_000) { done.await() }

        val mtu = CompletableDeferred<Int>().also { pendingMtu = it }
        if (gatt!!.requestMtu(REQUESTED_MTU)) withTimeoutOrNull(opTimeoutMillis) { mtu.await() }

        val discovered = CompletableDeferred<Unit>().also { pendingDiscovery = it }
        if (!gatt!!.discoverServices()) throw GattException("discoverServices refused")
        withTimeout(opTimeoutMillis) { discovered.await() }
    }

    override suspend fun disconnect() = mutex.withLock {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _connected.value = false
    }

    override suspend fun characteristics(service: UUID): Set<UUID> =
        gatt?.getService(service)?.characteristics?.map { it.uuid }?.toSet() ?: emptySet()

    override suspend fun read(service: UUID, characteristic: UUID): ByteArray = mutex.withLock {
        val g = gatt ?: throw GattException("not connected")
        val c = find(g, service, characteristic)
        val result = CompletableDeferred<ByteArray>().also { pendingRead = it }
        if (!g.readCharacteristic(c)) throw GattException("read $characteristic refused")
        withTimeout(opTimeoutMillis) { result.await() }
    }

    override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray, withResponse: Boolean) = mutex.withLock {
        val g = gatt ?: throw GattException("not connected")
        val c = find(g, service, characteristic)
        val type = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val result = CompletableDeferred<Unit>().also { pendingWrite = it }
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, value, type) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                c.writeType = type
                c.value = value
                g.writeCharacteristic(c)
            }
        }
        if (!accepted) throw GattException("write $characteristic refused")
        // Android reports onCharacteristicWrite for both write types once the stack has sent it.
        withTimeout(opTimeoutMillis) { result.await() }
    }

    private fun find(g: BluetoothGatt, service: UUID, characteristic: UUID): BluetoothGattCharacteristic =
        g.getService(service)?.getCharacteristic(characteristic) ?: throw GattException("characteristic $characteristic not found")

    /**
     * Anova: "The Mini requires explicit pairing acceptance on the host device." Ask for the bond up
     * front so the system pairing dialog appears now, not in the middle of a read.
     */
    private suspend fun ensureBonded() {
        if (device.bondState == BluetoothDevice.BOND_BONDED) return
        val bonded = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                @Suppress("DEPRECATION")
                val d: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                if (d?.address != device.address) return
                when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                    BluetoothDevice.BOND_BONDED -> bonded.complete(true)
                    BluetoothDevice.BOND_NONE -> bonded.complete(false)
                }
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
        try {
            if (device.bondState != BluetoothDevice.BOND_BONDING && !device.createBond()) return
            // The user has to tap "Pair"; give them time. Carry on regardless: some firmware bonds
            // lazily on the first encrypted read instead.
            withTimeoutOrNull(60_000) { bonded.await() }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    companion object {
        const val REQUESTED_MTU = 247
    }
}
