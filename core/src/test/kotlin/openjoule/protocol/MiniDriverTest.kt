package openjoule.protocol

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import openjoule.protocol.mini.MiniDriver
import openjoule.protocol.mini.MiniProtocol
import openjoule.protocol.sim.SimulatedMini
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MiniDriverTest {
    private var now = 0L
    private val sim = SimulatedMini(nowMillis = { now })
    private val driver = MiniDriver(sim, monotonicMillis = { now }, wallClock = { Instant.parse("2026-10-05T12:00:00.789Z").plusMillis(now) })

    @Test
    fun codecMatchesAnovaReferenceEncoding() {
        // Python reference: base64.b64encode(json.dumps({"setpoint": 65.0}).encode()) — json.dumps
        // adds a space after ':', kotlinx does not; the device parses JSON, so both must decode alike.
        val python = "eyJzZXRwb2ludCI6IDY1LjB9".toByteArray()
        assertEquals(65.0, (MiniProtocol.decode(python)["setpoint"] as JsonPrimitive).content.toDouble())
        val ours = MiniProtocol.encode(MiniProtocol.setpoint(65.0))
        assertEquals("{\"setpoint\":65.0}", String(Base64.getDecoder().decode(ours)))
        assertEquals("{\"currentTime\":\"2026-10-05T12:00:00Z\"}", MiniProtocol.clock(Instant.parse("2026-10-05T12:00:00.789Z")).toString())
    }

    @Test
    fun connectSyncsClockFirstAndReadsState() = runTest {
        driver.connect()
        assertTrue(sim.log.first().startsWith(MiniProtocol.SET_CLOCK.toString()))
        val s = driver.state.value
        assertTrue(s.connected)
        assertFalse(s.cooking)
        assertEquals(20.0, s.waterTempC)
    }

    @Test
    fun startHeatsAndStopStops() = runTest {
        driver.connect()
        driver.start(60.0)
        assertTrue(driver.state.value.cooking)
        now += 60 * 60 * 1000
        val s = driver.refresh()
        assertEquals(60.0, s.waterTempC)
        assertEquals(60.0, s.setpointC)
        driver.stop()
        assertFalse(driver.state.value.cooking)
    }

    @Test
    fun fahrenheitDeviceStillTakesCelsiusSetpoints() = runTest {
        // Hardware: with temperatureUnit "F", the setpoint is still written and read back in °C.
        driver.connect()
        sim.write(MiniProtocol.SERVICE, MiniProtocol.STATE, MiniProtocol.encode(MiniProtocol.changeUnit("F")), false)
        driver.refresh()
        driver.setSetpoint(55.0)
        assertTrue(sim.log.last().contains("\"setpoint\":55.0"), sim.log.last())
        assertEquals(55.0, driver.refresh().setpointC!!, 1e-9)
    }

    @Test
    fun ignoredSetpointIsAnError() = runTest {
        // The device drops rejected setpoints without an error; the driver must not report success.
        val deaf = object : GattLink by sim {
            override suspend fun write(service: java.util.UUID, characteristic: java.util.UUID, value: ByteArray, withResponse: Boolean) {
                if (characteristic != MiniProtocol.SET_TEMPERATURE) sim.write(service, characteristic, value, withResponse)
            }
        }
        val d = MiniDriver(deaf, monotonicMillis = { now })
        d.connect()
        d.start(60.0)
        assertFailsWith<GattException> { d.setSetpoint(56.0) }
    }

    @Test
    fun timerWaitsForSetpointAndDoesNotStopTheCook() = runTest {
        driver.connect()
        driver.start(55.0, timerSeconds = 600)
        assertFalse(driver.state.value.timerRunning) // still heating from 20 °C
        while (!driver.refresh().timerRunning) now += 10_000
        now += 300_000
        assertEquals(300.0, driver.refresh().timerRemainingSeconds!!.toDouble(), 11.0)
        now += 301_000
        val s = driver.refresh()
        assertFalse(s.timerRunning)
        assertTrue(s.cooking)
    }

    @Test
    fun stopRepeatsUntilIdle() = runTest {
        driver.connect()
        driver.start(55.0, timerSeconds = 60)
        now += 3 * 60 * 60 * 1000 // timer completed
        driver.refresh()
        driver.stop()
        assertFalse(driver.state.value.cooking)
        assertEquals(2, sim.log.count { "\"command\":\"stop\"" in it })
    }

    @Test
    fun parsesSpacePaddedFirmwareTimestamps() {
        assertEquals(Instant.parse("2026-10-05T20:16:09Z"), MiniDriver.parseDeviceTimestamp("2026-10- 5T20:16: 9Z"))
    }

    @Test
    fun replaysHardwareTimerCapture() = runTest {
        // tools/spike log of a real Mini (fw 01.00.00, unit F): cooking at 40 °C with a 120 s timer,
        // setpoint dropped to 23 °C; the timer runs once the water reaches 23 °C, completes without
        // stopping the cook, then stop.
        val lines = javaClass.getResource("/captures/mini-fw010000-timer-2026-10-05.capture")!!.readText().lines()
        val replay = MiniDriver(ReplayLink(lines, MutableStateFlow(true), MiniProtocol.REQUIRED), monotonicMillis = { now })
        val states = List(lines.count { it.contains(MiniProtocol.STATE.toString()) }) { replay.refresh() }
        assertTrue(states.all { it.unit == TemperatureUnit.F })
        assertEquals(listOf(40.0, 23.0), states.map { it.setpointC }.distinct()) // °C despite unit F
        val running = states.indexOfFirst { it.timerRunning }
        assertTrue(running > 0 && states[running].waterTempC!! >= 23.0)
        val completed = states.indexOfLast { it.timerRunning } + 1
        assertTrue(states[completed].cooking) // timer done, still cooking
        assertFalse(states.last().cooking) // after stop
    }

    @Test
    fun rejectsDevicesWithoutTheMiniService() = runTest {
        val wrong = object : GattLink by sim {
            override suspend fun characteristics(service: java.util.UUID) = emptySet<java.util.UUID>()
        }
        assertFailsWith<GattException> { MiniDriver(wrong).connect() }
    }

    @Test
    fun captureReplaysToTheSameState() = runTest {
        val capture = mutableListOf<String>()
        val recording = MiniDriver(RecordingLink(sim, { now }) { capture += it }, monotonicMillis = { now })
        recording.connect()
        recording.start(58.0)
        now += 600_000
        val live = recording.refresh()

        val replay = ReplayLink(capture, MutableStateFlow(true), MiniProtocol.REQUIRED)
        val replayed = MiniDriver(replay, monotonicMillis = { now })
        replayed.connect() // reads the first captured snapshot
        replayed.refresh() // after start()
        val last = replayed.refresh()
        assertEquals(live.waterTempC, last.waterTempC)
        assertEquals(live.cooking, last.cooking)
        assertEquals(live.setpointC, last.setpointC)
    }
}
