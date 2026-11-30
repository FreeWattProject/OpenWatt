# Adding a cooker model

The planner, cook session and UI only use `openjoule.protocol.CookerDriver` and its
`Capabilities`. To support another Anova (or another brand):

1. **Protocol notes.** Write `docs/protocols/<model>.md` in the same format as `mini.md`, citing
   sources. Anova publishes:
   - the Nano protocol: protobuf, `nano.proto` in github.com/anova-culinary/developer-project-nano
   - the A2/A3 protocol: ASCII commands ending in `\r` on service `0000ffe0-…`, characteristic
     `0000ffe1-…`, in developer-project-a2a3
2. **Driver.** Add `core/src/main/kotlin/openjoule/protocol/<model>/<Model>Driver.kt` implementing
   `CookerDriver` on top of `GattLink`.
   - Report all temperatures in °C.
   - Fill in `Capabilities` honestly. Leave unknowns `null` until they're verified.
   - Models with a request/response style (A2/A3 notifications, Nano protobuf) need notification
     support. Add `suspend fun notifications(service, characteristic): Flow<ByteArray>` to
     `GattLink` and implement it in `AndroidGattLink` (enable the CCCD descriptor).
3. **Simulator (optional but encouraged).** A `GattLink` fake like `SimulatedMini` lets the session
   tests and the app's demo mode run against your model.
4. **Captures.** Record real traffic with `RecordingLink` (app) or a spike script, put it in
   `core/src/test/resources/captures/<model>/`, and add replay tests like `MiniDriverTest`.
5. **Scanning.** Add the advertised service UUID → model name to `KNOWN_SERVICES` in
   `app/.../ble/Scanner.kt`, and pick the driver in `CookerHub.connect`.

The Nano's `SET_CHANGE_POINT` message suggests it can store a setpoint change on the device itself.
If so, set `onDeviceSchedule = true`. The session could then hand the setpoint drop to the cooker
and stay safe even if the phone disconnects.
