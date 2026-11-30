package openjoule.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import openjoule.app.FoundCooker
import openjoule.protocol.mini.MiniProtocol

/** Cookers we know how to talk to, keyed by the service UUID they advertise. */
private val KNOWN_SERVICES = mapOf(
    MiniProtocol.SERVICE to "Anova Precision Cooker Mini",
)

@SuppressLint("MissingPermission") // callers check BLUETOOTH_SCAN
fun scanForCookers(context: Context): Flow<FoundCooker> = callbackFlow {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    val scanner = adapter?.bluetoothLeScanner
    if (adapter == null || !adapter.isEnabled || scanner == null) {
        close(IllegalStateException("Bluetooth is off"))
        return@callbackFlow
    }
    val cb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val uuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
            val model = uuids.firstNotNullOfOrNull { KNOWN_SERVICES[it] } ?: return
            trySend(FoundCooker(result.device.address, result.device.name ?: result.scanRecord?.deviceName ?: model, result.rssi, model))
        }

        override fun onScanFailed(errorCode: Int) {
            close(IllegalStateException("scan failed ($errorCode)"))
        }
    }
    val filters = KNOWN_SERVICES.keys.map { ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build() }
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    scanner.startScan(filters, settings, cb)
    awaitClose { runCatching { scanner.stopScan(cb) } }
}
