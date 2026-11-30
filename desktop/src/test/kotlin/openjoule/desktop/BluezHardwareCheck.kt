package openjoule.desktop

import kotlinx.coroutines.runBlocking
import openjoule.protocol.mini.MiniProtocol
import kotlin.test.Test

/** Read-only check against a real Mini: `OJ_HW_ADDRESS=F8:… ./gradlew :desktop:test --tests '*HardwareCheck*'`. Never writes. */
class BluezHardwareCheck {
    @Test fun connectAndRead() {
        val address = System.getenv("OJ_HW_ADDRESS") ?: return
        runBlocking {
            val link = BluezGattLink(address)
            link.connect()
            println("characteristics: ${link.characteristics(MiniProtocol.SERVICE).size}")
            for (c in listOf(MiniProtocol.CURRENT_TEMPERATURE, MiniProtocol.STATE, MiniProtocol.SET_TEMPERATURE)) {
                println("$c -> ${MiniProtocol.decode(link.read(MiniProtocol.SERVICE, c))}")
            }
        }
    }
}
