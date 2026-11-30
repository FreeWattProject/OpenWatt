package openjoule.desktop

import kotlinx.serialization.json.Json
import openjoule.app.store.Prefs
import openjoule.app.store.WizardInput
import openjoule.planner.CookSession
import openjoule.protocol.mini.MiniProtocol
import openjoule.thermal.WaterParams
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class BluezTest {
    private val dev = devicePath(DEFAULT_ADAPTER, "aa:bb:cc:dd:ee:ff")

    @Test fun devicePathUsesUppercaseUnderscores() = assertEquals("/org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF", dev)

    @Test fun writeArgsMatchTheSpike() {
        val args = writeValueArgs("/p", byteArrayOf(0x41, -1), withResponse = false)
        assertEquals(listOf("call", "org.bluez", "/p", "org.bluez.GattCharacteristic1", "WriteValue", "aya{sv}", "2", "65", "255", "1", "type", "s", "command"), args)
        assertEquals("request", writeValueArgs("/p", byteArrayOf(), withResponse = true).last())
    }

    @Test fun readReplyBytes() =
        assertContentEquals(byteArrayOf(101, 121, -1), readValueBytes(Json.parseToJsonElement("""{"type":"ay","data":[[101,121,255]]}""")))

    @Test fun gattTableGroupsCharacteristicsUnderServices() {
        val tree = """
            /
            /org/bluez/hci0
            $dev
            $dev/service0010
            $dev/service0010/char0011
            $dev/service0010/char0011/desc0013
            $dev/service0010/char0014
            /org/bluez/hci0/dev_11_22_33_44_55_66/service0001
        """.trimIndent()
        val uuids = mapOf(
            "$dev/service0010" to MiniProtocol.SERVICE.toString(),
            "$dev/service0010/char0011" to MiniProtocol.STATE.toString(),
            "$dev/service0010/char0014" to MiniProtocol.TIMER.toString(),
        )
        val table = gattTable(pathsUnder(tree, dev), dev) { uuids.getValue(it) }
        assertEquals(setOf(MiniProtocol.SERVICE), table.keys)
        assertEquals(mapOf(MiniProtocol.STATE to "$dev/service0010/char0011", MiniProtocol.TIMER to "$dev/service0010/char0014"), table.getValue(MiniProtocol.SERVICE))
    }

    @Test fun prefsRoundTripThroughTheFileStore() {
        val file = Files.createTempDirectory("oj").resolve("sub/prefs.properties")
        val cook = Prefs.ActiveCook(
            WizardInput(foodId = "chicken", pasteurize = true),
            WaterParams(20000.0, 3.0, 800.0, 21.0),
            CookSession.Snapshot(CookSession.Phase.HOT, 1234L, 600.0, listOf(1L to 50.0, 2L to 51.5)),
        )
        Prefs(FileStore(file)).apply { activeCook = cook; lastDeviceAddress = "AA:BB"; bath = bath.copy(learnedLoss = 2.5) }
        val back = Prefs(FileStore(file)) // fresh read from disk
        assertEquals(cook, back.activeCook)
        assertEquals("AA:BB", back.lastDeviceAddress)
        assertEquals(2.5, back.bath.learnedLoss)
        assertEquals(null, back.bath.learnedCapacity)
        back.activeCook = null
        assertEquals(null, Prefs(FileStore(file)).activeCook)
    }
}
