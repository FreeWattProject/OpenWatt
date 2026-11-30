package openjoule.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import openjoule.app.ble.AndroidGattLink
import openjoule.app.ble.scanForCookers
import openjoule.app.service.CookService
import openjoule.protocol.GattException
import openjoule.protocol.GattLink

class AndroidPlatform(private val context: Context) : Platform {
    // A new file name: the old "openjoule" file stored floats under some keys, which getString can't read.
    private val sp = context.getSharedPreferences("openjoule2", Context.MODE_PRIVATE)

    override val store = object : KeyValueStore {
        override fun get(key: String): String? = sp.getString(key, null)
        override fun put(key: String, value: String?) {
            sp.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
        }
    }

    override fun scan() = scanForCookers(context)

    @SuppressLint("MissingPermission") // MainActivity requests BLUETOOTH_CONNECT before anything connects
    override fun link(address: String): GattLink {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw GattException("Bluetooth unavailable")
        return AndroidGattLink(context, adapter.getRemoteDevice(address))
    }

    override fun elapsedMillis() = SystemClock.elapsedRealtime()

    override fun keepCookAlive(hub: CookerHub) {
        ContextCompat.startForegroundService(context, Intent(context, CookService::class.java))
    }

    override val pairingHint = "Accept the pairing request if Android asks."
}
