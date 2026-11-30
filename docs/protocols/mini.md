# Anova Precision Cooker Mini — BLE protocol

Sources:
- Anova's developer docs (developer.anovaculinary.com/docs/devices/mini: overview, BLE protocol,
  API reference, commands).
- The MIT-licensed reference client `mini-interactive-chart.py` in
  github.com/anova-culinary/developer-project-mini.

Everything marked **UNVERIFIED** must be confirmed on hardware (see the Phase 0 checklist below).

## GATT

Service `910772a8-a5e7-49a7-bc6d-701e9a783a5c` (Anova calls it "Gen 3"). Scan for this UUID.

| Name | UUID | Access | Payload |
|---|---|---|---|
| SET_TEMPERATURE | `0f5639f7-3c4e-47d0-9496-0672c89ea48a` | write (no response), read | `{"setpoint": 65.0}`, **°C whatever the unit** (hardware; Anova's docs say the device unit) |
| CURRENT_TEMPERATURE | `6ffdca46-d6a8-4fb2-8fd9-c6330f1939e3` | read | `{"current": 65.0}`, °C (reference client converts for display) |
| TIMER | `a2b179f8-944e-436f-a246-c66caaf7061f` | read | docs: `{"running": bool, "remaining": seconds}`; **hardware:** `{"mode": "idle"\|"running"\|"completed", "initial": s, "startedAtTimestamp": "…"}` |
| STATE | `54e53c60-367a-4783-a5c1-b1770c54142b` | read; write (no response) | docs: `{"state": …}`; **hardware:** `{"mode": "idle"\|"cook", "temperatureUnit": "C"\|"F", "cookableId", "cookableType"}`; write commands below |
| SET_CLOCK | `d8a89692-cae8-4b74-96e3-0b99d3637793` | write **with response** | `{"currentTime": "2024-02-06T12:00:00Z"}` |
| SYSTEM_INFO | `153c9432-7c83-4b88-9252-7588229d5473` | read | `{"deviceName", "firmwareVersion", "serialNumber", …}` |

Anova's "BLE Protocol" page prints SET_CLOCK as `…-96c3-…`, but the API reference and the
reference code both use `…-96e3-…`, so we use that.

**Encoding:** JSON → UTF-8 → Base64. The characteristic value is the Base64 ASCII text, in both
directions.

**Commands on STATE:**

```json
{"command": "start", "payload": {"setpoint": 65.0, "timer": 3600, "cookableId": "…", "cookableType": "recipe"}}
{"command": "stop"}
{"command": "changeUnit", "payload": {"temperatureUnit": "C"}}
```

Errors come back as `{"error": "Invalid temperature value", "code": "INVALID_TEMP"}`. Where they
come back is **UNVERIFIED**.

**Connection:**
- The host must accept OS pairing, or the Mini disconnects.
- Sync the clock straight after connecting.
- A `start` command is about 140 Base64 bytes, more than the default 20-byte ATT payload. Android
  must negotiate a larger MTU first (`AndroidGattLink` asks for 247).

## Phase 0 checklist (hardware)

Use `tools/spike/mini_spike.py` on Linux. It only needs BlueZ, `busctl` and `bluetoothctl`. Make
sure the Anova phone app is **not** connected at the same time.

1. `./mini_spike.py scan` → note the MAC. `./mini_spike.py pair MAC` → accept pairing.
2. `./mini_spike.py info MAC` → paste the output here. Record every `state` value seen and the
   SYSTEM_INFO fields.
3. Units: does `CURRENT_TEMPERATURE.current` stay in °C when the device shows °F? Is the
   SET_TEMPERATURE read-back in the device unit?
4. **Timer behaviour (most important):** `start MAC 40 120` with cold water. After 2 minutes, does
   `state` go to idle (heater off), or does it keep heating?
   → Set `Capabilities.timerStopsHeating` in `MiniDriver.CAPABILITIES`.
5. **BLE drop:** start a cook, then turn Bluetooth off on the laptop. Does the Mini keep heating at
   the setpoint? (Expected yes.)
6. Setpoint range: try `setpoint MAC 95` and `setpoint MAC 5`. Record the limits and any error JSON
   → `minSetpointC` / `maxSetpointC`.
7. Rated heater power from the label → `heaterPowerW`.
8. Read rate: how fast can `log` poll before reads fail? Does any characteristic support notify?
   (`busctl introspect` the characteristic and look at `Flags`.)
9. **System identification** (water only, the pot you normally use, no lid):
   ```bash
   # terminal 1: one continuous log for the whole run
   ./mini_spike.py log MAC pot5L
   # terminal 2: heat from cold, then let it coast
   ./mini_spike.py start MAC 65      # wait until it has held 65 °C for ~10 min
   ./mini_spike.py setpoint MAC 25   # heater off, pump keeps mixing; cool ~30 min, then Ctrl-C terminal 1
   cli/build/install/cli/bin/cli fit-bath pot5L.csv --heater <W>
   ```
   Enter the printed `--capacity/--ua` in the app's "Your pot" section, or let the app learn them
   during cooks. Repeat with a lid on.
10. Copy `.capture` files to `core/src/test/resources/captures/` and add replay tests.
11. **Temperature resolution:** in a `log` CSV, does `water_c` ever have more than one decimal?
    Finer readings help every estimator (docs/thermal-model.md, "Bath calorimetry").
12. **Heater off above the setpoint:** heat to 60 °C, hold 10 min, then `setpoint MAC 59.7`. Does
    the water start coasting at once (heater off), or keep holding for a while (integral action)?
    → `CalorimetryOptions.offMarginC`.
13. **Hidden data (GATT exploration, below):** run `gatt MAC --json mini.json`, then
    `gatt MAC --read`, and a 2-minute `watch` during a cook. Capture an HCI snoop log of the
    official app. A characteristic reporting heater power, duty cycle or heater temperature would
    be worth a lot: it is the "energy meter" calorimetry needs.

## GATT exploration (safe by design)

The goal is to find data Anova's docs do not mention, without any risk to the cooker.

| Step | What it does | Risk |
|---|---|---|
| Android HCI snoop log + `btsnoop_att.py` | Records what the official app does; parsed offline | None: passive, on the phone |
| `gatt MAC` | Lists the services BlueZ already discovered when pairing (local cache) | None: no radio traffic |
| `gatt MAC --read` | Reads characteristics of the Anova service and the standard Bluetooth services | Negligible: reads, like the official app |
| `gatt MAC --read-unknown` | Also reads unknown vendor services | Very low: reads only |
| `watch MAC 120` | Turns on notifications (a standard descriptor write) for Anova/standard characteristics | Very low |

The tools never:
- write to anything except the documented Anova characteristics (`start`, `setpoint`, `stop`,
  `clock`, `raw`)
- touch firmware-update services (Nordic DFU, MCUmgr, TI OAD, Silicon Labs OTA, Dialog SUOTA,
  Cypress OTA). These are listed and skipped, even with `--read-unknown`.

Writing to a firmware-update control point is the one way to brick a BLE device, so **do not use
`raw` on characteristics you found this way.** Bring the findings here first.

**Getting a snoop log (Android, no root):**
1. Developer options → "Enable Bluetooth HCI snoop log" → **Enabled**. Not "Filtered": that keeps
   only headers.
2. Toggle Bluetooth off and on.
3. Cook briefly with the official app: connect, start, change the setpoint, stop.
4. Developer options → "Take bug report", then share the zip.
5. The log is at `FS/data/misc/bluetooth/logs/btsnoop_hci.log` (some phones: `FS/data/log/bt/`).
6. Run `./btsnoop_att.py btsnoop_hci.log --gatt mini.json`. Lines marked `*` are undocumented
   characteristics.


## Findings

Stage 1, 2026-10-05: one Mini, laptop over BlueZ, 6 L of water in an uncovered metal pot, room
about 21 °C. Logs are in `tools/spike/runs/`; the timer run is the replay fixture
`core/src/test/resources/captures/mini-fw010000-timer-2026-10-05.capture`.

**Discovery and pairing**
- Advertises as `6UU0NvNO` (the first 8 characters of `deviceId`). The name changes to `Anova`
  after connecting. Scan for the service UUID, not a name.
- Pairing over BlueZ worked first try (bonded, no PIN).
- `mini_spike.py` needed two fixes on systemd 257:
  - `busctl --json` can't render BlueZ's `GetManagedObjects` (integer-keyed `ManufacturerData`),
    so objects are now read one at a time.
  - BlueZ cancels a discovery when the D-Bus client that started it exits, so `scan` now keeps
    `bluetoothctl` open for the whole scan.

**1.1 Info dump**
```
SYSTEM_INFO          {"firmwareVersion": "01.00.00", "hardwareVersion": "1.0.0", "deviceId": "6UU0NvNO…", "releaseTrack": "production"}
STATE                {"mode": "idle", "temperatureUnit": "F"}
CURRENT_TEMPERATURE  {"current": 21.73}
TIMER                {"mode": "idle", "initial": 0}
SET_TEMPERATURE      {"setpoint": 58.33}
```
- STATE uses the key `mode`, not `state`. Values seen: `idle`, `cook`. While cooking it also
  echoes `cookableId` and `cookableType` from the start command.
- TIMER values seen: `idle`, `running` (with `startedAtTimestamp`), `completed`. There is no
  `remaining`; compute it as `initial − (now − startedAtTimestamp)`.
- The firmware **space-pads timestamps**: `"2026-10- 5T20:16: 9Z"`.

**1.2 Units.** The device was in °F (it has no screen; the unit is an app setting).
- `current` is °C.
- **The setpoint is °C in both directions.** It read 58.33, which is 137 °F in °C, as left by the
  official app. Writing 40 then 23 and starting a cook heated the water towards 40 °C and 23 °C.
- Consequence: the driver used to convert setpoints to °F for a °F device. In °F mode every app
  setpoint would have been rejected (see 1.5). Fixed: the driver always writes and reads °C.

**1.3 Timer.** `start 40 120`:
- **The timer does not start until the water reaches the setpoint.** It changed to `running`
  when the water first read ≥ 23.0 °C.
- **When the timer completes, the cooker keeps cooking** (`mode` stays `cook`, timer
  `completed`). `timerStopsHeating = false`.
- **The first `stop` after a completed timer only reset the timer** to `idle`; the cook carried
  on. A second `stop` ended it. **The same happened at the end of cook 1 (no timer, 5 h cook): the
  first `stop` was ignored and the second worked.** A `stop` after short runs worked first time. So a
  single `stop` can't be trusted; the driver reads the state back and repeats `stop` (up to 3 times)
  until it reads `idle`.
- While the timer was `completed`, `current` stayed at exactly 24.97 °C for 4 minutes. That's the
  ~0.1 °C quantisation (1.7): a slowly cooling bath takes minutes to cross one step. It isn't a
  frozen reading.

**1.3b Pump.** Owner listening in the kitchen:
- Cooking, holding 36 °C: pump runs steadily.
- Cooking, setpoint dropped to 30 °C with the water at 36 °C (heater idle): **pump keeps running
  steadily.**
- After `stop`: **pump stops** and the water is still.

So the pump runs whenever the cooker is in `cook` mode, independent of the heater. Coasts must use
a low setpoint, not `stop`, which `fit-bath` and the Stage 2 procedures already assume. A Turbo
switch-down keeps the water circulating around the food.

**1.4 BLE drop.** Started a cook at 35 °C and disconnected the laptop for 5 minutes. **It kept
cooking:** 24.94 → 32.55 °C, still `cook` at 35 °C on reconnect. That's about 1.5 °C/min for 6 L
at 800 W; pure water would rise 1.9 °C/min, and the pot's steel and heat loss account for the rest.

**1.4b Mains power cut (cook 3, 2026-10-21).** Cooking at 63 °C, the house power went out for about
3.5 minutes (last reading 10:27:11, 62.95 °C). BLE dropped with it. Afterwards:
- `bluetoothctl connect` reconnected first try;
- STATE read **`idle`** (the cook does not resume by itself), with **SET_TEMPERATURE still 63**;
- the water read 63.44 °C while idle (pump off, warm water stratified at the sensor);
- after `start 63` it mixed down to **62.25 °C** within ~70 s, then was back at 63 °C ~45 s later.
Log: `tools/spike/runs/cook3-turkey-2026-10-21.csv` (empty rows t = 5116–5318 s).

**1.5 Setpoint limits.** On the idle cooker:
- Accepts **0 to 90 °C**: 90 is accepted; 91, 92, 92.5 and 95 are not.
- −1 is not accepted; 0 and 5 are.
- **Rejected values are ignored silently**: no error JSON, and the old setpoint stays.
- The device stores and returns 2 decimals (23.45 → 23.45).
- The driver now reads the setpoint back after `setSetpoint` and `start` and throws if it doesn't
  match. The session retries a failed switch-down on the next tick.

**1.6 Read rate.** 40 back-to-back reads of CURRENT_TEMPERATURE in 7.9 s (~5/s, limited by
`busctl` start-up), no failures. Polling every 2 s is fine. SET_TEMPERATURE, CURRENT_TEMPERATURE,
TIMER and STATE all advertise `notify`.

**1.7 Resolution.** `current` is printed with hundredths (raw JSON `24.950000`), but the
**effective step is about 0.1 °C**. During a steady heat-up it moved 34.04 → 34.15 → 34.26 →
34.35 → 34.55 → 34.67 → 34.75 …: steps of 0.08–0.12 (sometimes 0.2 between polls), with only
occasional 0.01 jumps (33.94 → 33.95, 36.35 → 36.34). That looks like a raw sensor count put
through a non-linear calibration. The hundredths carry no extra information. The code's 0.1 °C
assumption (`readingVarianceFloor`, `SimPhysics.resolutionC`) stands.

**°C double check (owner's request; the official app was used in °F).** In °F mode, `start 36`
with the water at 33.9 °C heated it and held at 36.3 °C (`runs/s1-celsius-hold-2026-10-05.csv`).
As °F, 36 would be 2.2 °C and the cooker would not have heated. That's four separate setpoints
(23, 35, 36, 40), all interpreted as °C, and the 58.33 left by the official app is 137 °F
converted. The official app converts °F to °C before sending.

**Heater power (7).** Owner confirms 800 W.

**GATT table** (`tools/spike/s1-gatt-2026-10-05.json`). Besides the six documented
characteristics, the Anova service has eight undocumented ones. **None have been written to.**

| Value handle | UUID | Flags |
|---|---|---|
| 0x000d | `1877e8fa-abed-437c-8ae5-f4ec89daa1c2` | write-without-response, write, notify |
| 0x0010 | `c7a9a65b-1e5b-4387-9c0d-d3f1f7e2e254` | read |
| 0x0012 | `7e29a154-3eae-4ba8-90c3-d0763d57baf5` | write-without-response, write, notify |
| 0x0015 | `511232d6-594e-4f90-8c57-c67b28505c6c` | write-without-response, write, notify |
| 0x0018 | `dca82f2c-9406-11ec-b909-0242ac120002` | write-without-response, write, notify |
| 0x001b | `9596bdb9-c194-4aa2-b226-2e10b8d901dc` | write-without-response, write, notify |
| 0x001e | `c6537d1c-e23b-48b6-8fa6-b0e544561810` | write-without-response, write, notify |
| 0x0033 | `59cff486-ffad-421c-8fc2-b1b246171751` | write-without-response, write |

(BlueZ reports declaration handles; the value handles on the air are one higher, so 0x0034 for
`59cff486`. `mini_spike.py gatt --json` now writes value handles.)

**What the official app does** (bug report `BTSNOOP_LOG_SUMMARY`, 2026-10-05, about 26 h of traffic
and 23 connections; this TCL phone left the full snoop file out of the report, so values are cut to
their first 3 bytes):
- On every connection, in this order:
  1. **Writes JSON (`{"…`) to `59cff486`** (write without response), before anything else.
  2. Reads SYSTEM_INFO, STATE, SET_TEMPERATURE, CURRENT_TEMPERATURE, TIMER.
  3. Writes SET_CLOCK (without response, although Anova's docs say with response).
  4. Enables notifications on STATE, TIMER, CURRENT_TEMPERATURE and SET_TEMPERATURE.
- After that it works on notifications: CURRENT_TEMPERATURE notifies on its own. A setpoint write is
  echoed as a SET_TEMPERATURE notification, and a start or stop as a STATE notification.
- **It never touched the six write+notify characteristics or `c7a9a65b`** in those 26 hours. They
  are the first-time setup and Wi-Fi provisioning flow (below).
- What it writes to `59cff486` is `{"sound": true, "led": true}` (IDENTIFY, from the app's code, below).
- **This phone deletes the snoop log whenever Bluetooth turns off** (logcat: `delete_btsnoop_files`
  at 17:03:28). Don't toggle Bluetooth between the cook and the bug report.

**What the undocumented characteristics are** (static reading of the official Android app,
`com.anovaculinary.android` 3.6.7 / versionCode 2148, 2026-10-05). The owner supplied the APK from
APKPure, so it was treated as untrusted: unpacked and read only, never installed or run. Every split's
APK Signature Scheme v2 signature was verified locally with openssl (signer cert SHA-256
`c9ce2b31e8a332bc19c28e56de6894690601cc6e4a13cf8626bfa886e62209e7`, issued 2015-02-27). The code's
UUID tables match the real cooker exactly. The Hermes bytecode was decompiled with `hermes-dec`
0.1.7 in a scratch venv.

The app's `GEN_3_CHARACTERISTICS` (service `910772a8-…`):

| Name in the app | UUID | Use in the app |
|---|---|---|
| SET_TEMPERATURE, CURRENT_TEMPERATURE, TIMER, STATE, SET_CLOCK, SYSTEM_INFO | as documented | as documented |
| **IDENTIFY** | `59cff486-…` | `identify()`: writes `{"sound": true, "led": true}` (write without response) on every connection, so the cooker beeps and flashes to show which one is connected |

Its `PairingServiceCharacteristics` (same service UUID), used only by `BluetoothPairingManager` in the
first-time setup flow:

| Name in the app | UUID | Use in the app |
|---|---|---|
| HELLO | `1877e8fa-…` | `writeHelloHandshake`: opening handshake (write with response + notify) |
| READ_PROOF_OF_POSSESSION_CODE | `c7a9a65b-…` | `readProofOfPossessionCode`: which button to press on the cooker |
| CONFIRM_PROOF_OF_POSSESSION | `7e29a154-…` | `writeConfirmationProofOfPossession`: the user presses one of `temp`, `timer`, `-`, `+`, `start` |
| GET_AVAILABLE_NETWORKS | `511232d6-…` | `startNetworkScan` / `subscribeForNetworksAvailableToCooker`: Wi-Fi scan |
| CONNECT_TO_NETWORK | `dca82f2c-…` | `writeConnectToNetworkHandshake`: sends Wi-Fi credentials |
| PAIRING | `9596bdb9-…` | `writePairUserId`: binds the cooker to an Anova account |
| SETUP_DONE | `c6537d1c-…` | `writeSetupDone`: ends setup |

What this means for risk:
- None of them is a firmware-update channel; app strings point to Gen 3 updates going over Wi-Fi.
  So "brick it over BLE" is unlikely.
- The real risks are **Wi-Fi reconfiguration, re-binding the cooker to an account, and flipping
  its setup state**, any of which could break it with the official app until it's set up again.
- OpenJoule needs none of them. IDENTIFY is harmless (beep and LED) and could become a "find my
  cooker" button. It is still undocumented, so it needs the owner's written approval first.

**Units, from the app's code:** `startCook` turns the user's `{value, unit}` into an object and sends
its `.celsius` as `setpoint`. That's independent confirmation that the Mini always takes °C.

No firmware-update service was listed. The write+notify ones could be a request/response channel
(possibly firmware update or Wi-Fi provisioning), so they stay untouched. Stage 3 (passive `watch`
during a cook, plus a snoop log of the official app) is the way to learn what they carry.
