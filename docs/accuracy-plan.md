# Accuracy plan

Status as of 2026-10-05. Detailed study numbers are in [thermal-model.md](thermal-model.md),
"Bath calorimetry". Protocol notes and the Phase 0 checklist are in
[protocols/mini.md](protocols/mini.md).

**Principle:** every extra is optional. The app must work fully with only the cooker and a phone.
Anything that changes how a cook runs stays off until data shows it helps.

---

## Part 1: Where we are

### Where the error comes from

Core heating time scales roughly with thickness² / α.

| Unknown | Typical error | Effect on time |
|---|---|---|
| Thickness (ruler on a soft steak) | ±10 % | about ±20 % |
| α, thermal diffusivity (literature spread for beef) | ±16 % | about ±16 % |
| Bath (C, UA, heater power) | learned from the cooker's readings | small; affects coast-down timing |
| Heater duty cycle while holding | unknown on the Mini | blocks bath calorimetry |

### Bath calorimetry (built, off by default)

- `BathCalorimeter` fits the bath's energy balance over windows where the heater's contribution
  is known, with a profile-likelihood posterior over an α multiplier `s`.
  - The fit uses temperature levels within each run, with one offset per run, so each reading
    carries its own rounding error.
  - A gain `g` absorbs errors in litres, food mass and starting temperature.
- `FoodModels.calibrated` applies only *confident* estimates (enough data, interval narrower than
  1.6×, residuals consistent with the sensor, not at the edge of the search range), with
  one-way rules:
  - **slow** (pasteurization): only ever slower.
  - **nominal** (doneness): lower bound of the estimate.
  - **fast** (guard): upper bound.
- `CookSession(calorimetry = …, powerMeter = …)` turns it on.

**Simulation result** (non-ideal simulated cooker, target 56 °C). Core temperature at the moment
the app says "done":

| Setup | Core at "done" |
|---|---|
| Literature models (today) | 55.2–57.2 °C |
| Mini alone, even with heater-off pulses | no usable estimate |
| Heater energy known (meter or BLE) | 55.5–56.4 °C |

With heater energy known, the peak overshoot also drops from 57.2 to at most 56.7 °C.

**Why the Mini alone can't do it:**
- Turbo plans boost the bath only about 2 °C.
- The heater's duty cycle while holding is unknown, and the water temperature is flat then, so it
  carries no information.
- The food's signal (a few kJ) is about the same size as the uncertainty in the bath's heat loss.

The heater-off pulse controller was removed: it cost 3–7 min per cook and gave no benefit.

**Limits even with heater energy known:**
- The bath sees the food's *total* heat uptake, so a piece thicker than entered shows up only
  about halfway.
- Thickness remains the main safety input.

**Whether the Mini reports heater power, duty cycle or heater temperature is still unknown.**
Anova's documented characteristics don't include it; the cooker's full GATT table and the
official app's traffic haven't been checked yet (Stage 3). A plug meter is only the fallback.

### Tests in place

- End-to-end safety sweep across the literature envelope: never safe early, never past the guard,
  never above the plan's setpoint.
- Property tests of the calibration rules.
- Interval coverage tests.
- Mutation testing: deliberately breaking any safety rule makes a test fail.
- Simulator sanity checks.
- Python tests for the hardware tools.
- Run them with `./gradlew :core:test` (about 4 min) and
  `python3 -m unittest discover -s tools/spike`.

### Hardware tools (read-only)

- `tools/spike/btsnoop_att.py`: decodes an Android HCI snoop log of the official app and flags
  undocumented characteristics.
- `mini_spike.py gatt MAC [--read] [--read-unknown] [--json F]`: dumps BlueZ's cache and reads
  values.
- `mini_spike.py watch MAC SECONDS [--unknown]`: subscribes to notifications and prints them.
- **Safety:**
  - Nothing new is written.
  - Firmware-update services are never touched.
  - Never use `raw` on anything these tools find.

---

## Part 2: Where we go from here

The stages are in order, because each one feeds the next. Every stage lists what to send back.
Name files `<stage>-<what>-<date>`, e.g. `s2-coast-2026-10-12.csv`.

### Stage 0: Gather

| Item | Used for |
|---|---|
| Anova Mini, and a photo of its rating label | heater power (W) and mains voltage → `heaterPowerW` |
| The pot you normally use; its inner diameter and height | water volume, surface area for evaporation |
| Measuring jug, **or** sealed water bottles with printed volumes (e.g. 1.5 L) | exact litres: the bath's heat capacity |
| One sealed 500 mL plastic water bottle, frozen at least 24 h | ice calibration (Stage 2.4) |
| Ice cube tray | ice-at-switch test (Stage 6) |
| Freezer thermometer reading, if you have one (else we assume −18 °C) | ice energy correction |
| Room thermometer (any) | ambient temperature for the coast-down fits |
| Digital fever thermometer (optional) | sensor offset check near 37 °C |
| Linux laptop with Bluetooth (this machine) | `mini_spike.py` |
| Android phone with Developer options | snoop log; running the app |
| Credit card (85.6 × 54 mm) | scale reference for footprint photos |
| Kitchen scale (**optional**, about $15) | improves food volume and ice amounts to about 1 %; nothing requires it |
| A notebook | time, water level, room temperature for every run |

Setup on the laptop:

```bash
./gradlew :cli:installDist          # builds cli/build/install/cli/bin/cli
cd tools/spike
./mini_spike.py scan
./mini_spike.py pair MAC
```

Make sure the Anova phone app is **not** connected while the laptop is.

### Stage 1: Protocol facts (about 1 hour, cold water is fine)

These are items 1–8 and 11 of the Phase 0 checklist in protocols/mini.md. Record the answers
there under "Findings".

| # | Test | How | Sets in code |
|---|---|---|---|
| 1.1 | Info dump | `info MAC`; record every `state` value seen | `MiniDriver.isCooking`, docs |
| 1.2 | Units | Switch the device to °F; is `current` still °C? Is the setpoint read-back in °F? | `MiniDriver` conversions |
| 1.3 | **Timer stops heating?** | `start MAC 40 120` with cold water; after 2 min, does `state` go idle and the heater stop? | `Capabilities.timerStopsHeating` |
| 1.3b | Pump when stopped | After `stop` on a warm bath, listen: does the circulator keep running? Repeat with `setpoint MAC 25`. | how coasts are run in Stage 2 |
| 1.4 | BLE drop | Start a cook, turn the laptop's Bluetooth off for 5 min. Does it keep heating at the setpoint? Then reconnect. | session alarm logic |
| 1.5 | Setpoint limits | `setpoint MAC 95`, `setpoint MAC 5`; record the error JSON | `minSetpointC` / `maxSetpointC` |
| 1.6 | Read rate | `log MAC rate 0.5`, then `1.0`, then `2.0`; when do reads fail? | session poll interval |
| 1.7 | **Resolution** | In any log, does `water_c` ever have 2 or more decimals? | `readingVarianceFloor`; big effect on calorimetry |

Send back: the `info` output, `.csv` and `.capture` files, and answers 1.1–1.7.

### Stage 2: Bath calibration (water only, about half a day)

Use the same pot and a water level you'd really cook with, always uncovered (no lid). Measure
the litres with the jug, or fill the pot from labelled bottles and count them (factory fill is
about ±1 %). Note the litres.

**Coasting:** let the bath cool by setting a low setpoint (`setpoint MAC 25`, or the lowest the
cooker accepts per Stage 1.5), not with `stop`. That keeps the circulator pump running, so the
water stays mixed, while the heater is surely off. With `stop` the pump probably stops too, and
the sensor reads only its local, stratified spot (check in Stage 1.3b).

One continuous `log` per run:

```bash
./mini_spike.py log MAC s2-<name>
```

| # | Run | Procedure | Gives |
|---|---|---|---|
| 2.1 | Preheat + coast | Note litres and room temperature. `start MAC 65`. Hold 10 min at 65. `setpoint MAC 25`. Log the coast for 45 min. | P/C, UA, evaporation shape (from how the cooling rate falls with temperature) |
| 2.2 | Repeat 2.1 on another day | Same procedure, different room conditions | how much UA varies day to day |
| 2.3 | **Heater off above the setpoint** | Hold 60 °C for 10 min, `setpoint MAC 59.7`, log 10 min; then `setpoint MAC 59.0`, log 10 min | when the heater is really off → `offMarginC`; PI behaviour |
| 2.4 | **Ice calibration** | Hold 60 °C for 10 min. `setpoint MAC 25` (heater off, pump on) and log 3 min of plain coasting. Drop in the sealed frozen 500 mL bottle and note the time. It floats, so keep it fully under with a spoon or clip, away from the cooker's intake. Keep logging until the bottle has fully melted and the water inside is as warm as the bath (about 20–30 min; squeeze it to check for ice). Take it out, note the time, and log 10 more minutes. The heater stays off throughout. | **absolute** bath heat capacity C, see below |
| 2.5 | Sensor offset, 0 °C | A tall glass of crushed ice topped up with cold water, stirred 2 min. Cooker stopped, sensor in the slush. `info` × 5. | sensor offset at 0 °C |
| 2.6 | Sensor offset, 37 °C (optional) | Hold 37 °C for 10 min; fever thermometer in the water near the cooker, 3 readings | offset near body temperature |
| 2.7 | Room humidity (optional) | Note it if you have a hygrometer | evaporation term |

Run `cli fit-bath s2-<name>.csv --heater <label W> --litres <L>` on each log as a first check.

**Why the ice run matters:**
- From cooker readings alone, only the *ratios* P/C and UA/C can be measured. Heater power and
  heat capacity can't be separated.
- Ice puts in a precisely known amount of energy:

  ```
  Q = m_ice · (2.1 J/g·K · (0 − T_freezer) + 334 J/g + 4.186 J/g·K · T_final)
  ```

  `T_final` is the bath temperature once the bottle has equilibrated.
- With the heater off throughout:

  ```
  C · (T_before − T_final) = Q + ∫ UA·(T − T_amb) dt
  ```

  UA comes from the plain coast just before and after the drop, so C follows directly.
- **Numbers:**
  - A 500 mL bottle is 500 g of water (it stays 500 g once frozen, whatever the bulge).
  - From a −18 °C freezer into 5 L at 60 °C, Q ≈ 285 kJ: a drop of about 12 °C. A big drop is
    good: it dwarfs the 0.1 °C reading resolution.
  - The bottle stays sealed, so the bath volume doesn't change. The bottle's plastic (about
    20 g) adds less than 0.1 % to the energy.
  - The uncertainty is about 2 %: the fill tolerance plus an unknown freezer temperature of
    ±3 °C. That's ample, because the calorimeter's gain prior is ±30 %.
- No scale needed. With a scale, any ice in a zip bag works the same way.
- With P/C from the preheat (full power, far below the setpoint), absolute C gives the heater's
  **real full power P**, with no wall plug.
- Absolute C and P remove most of the uncertainty in the calorimeter's gain.
- They don't reveal the duty cycle while holding: that still needs Stage 3 or a meter.

Send back: all `.csv` and `.capture` files, the notebook (litres, ice bottle volume and drop time,
freezer temperature if known, room temperature), and the label photo.

**Engineering after Stage 2:**
- Add an "ice pulse" window type to the estimators (a known energy input).
- Add an evaporation term (saturation vapour pressure) if 2.1 vs 2.2 shows the loss isn't linear.
- Replace the guessed simulator parameters (`SimPhysics`) with the measured ones, and rerun
  `CalorimetryStudy` and `SafetySweepTest` against your real cooker's behaviour.

### Stage 3: Hidden data (GATT exploration, about 1 hour)

This is item 13 of the Phase 0 checklist; the safety rules are in protocols/mini.md, "GATT
exploration".

| # | Step | Command |
|---|---|---|
| 3.1 | Full table | `./mini_spike.py gatt MAC --json s3-gatt.json` |
| 3.2 | Read the Anova and standard characteristics | `./mini_spike.py gatt MAC --read` (idle), then again **while heating** |
| 3.3 | Read unknown vendor ones | `./mini_spike.py gatt MAC --read-unknown` (idle and while heating) |
| 3.4 | Notifications | `./mini_spike.py watch MAC 180` while heating from 40 to 60 °C, then 180 s while holding |
| 3.5 | Official app traffic | Android snoop log (steps below), then `./btsnoop_att.py btsnoop_hci.log --gatt s3-gatt.json > s3-snoop.txt` |

**Snoop log steps:**
1. Developer options → Bluetooth HCI snoop log → **Enabled** (not "Filtered").
2. Toggle Bluetooth off and on.
3. In the Anova app: connect, start 50 °C, change to 55 °C while heating, let it hold 2 min,
   stop. Note the time of each action.
4. Developer options → Take bug report, then share the zip.

**What to look for:** any characteristic whose value
- changes when the heater turns on or off,
- tracks heating rate rather than temperature,
- looks like a percentage, wattage, current or a second temperature (heater/triac),
- or shows up in the snoop log but isn't one of the 6 documented characteristics.

Send back: `s3-gatt.json`, the terminal output of 3.2–3.4, `s3-snoop.txt` and the raw
`btsnoop_hci.log`, with your action timestamps.

**Decision point:**
- **Heater power, duty cycle or heater temperature found:** implement it as the `PowerMeter` (a
  heater temperature becomes power via its own temperature rise over the water), validate it
  against the Stage 2 energy balance, then turn calorimetry on (Stage 5).
- **Nothing found:** calorimetry needs an external meter. Optional route: a Shelly Plus Plug S or a
  Tasmota plug with energy metering, read over the local network. Validate the same way.

### Stage 4: App testing

**4.1 Build and install.** Push to GitHub, download the `openjoule-debug-apk` artifact from the
Actions run, and sideload it.

**4.2 Demo mode** (simulated cooker, 30× speed). Run one Turbo cook and one standard cook. Check:
- [ ] The wizard accepts every food and shape; changing any input clears the plan.
- [ ] The plan shows high setpoint, switch time, done, and safe (with pasteurize on).
- [ ] Preheat → "Add the food" notification → "Food is in" → Turbo phase → cooling → holding →
      done notification.
- [ ] The chart updates; the predicted core band narrows over time.
- [ ] Kill the app mid-Turbo (swipe away); on reopening, the cook resumes with the same phase and
      a similar core estimate.
- [ ] Rotate the screen, lock it for 10 min, use split screen: nothing resets.
- [ ] Battery saver on: the foreground service keeps polling.

**4.3 Real cooker, water only.** Plan a Turbo cook for an imaginary 30 mm, 400 g steak at 56 °C.
- [ ] Scan → connect → pairing prompt → connected. The Anova app must be closed.
- [ ] Preheat reaches the high setpoint; the displayed temperature matches the cooker's own
      display.
- [ ] Tap "Food is in" with nothing in the water. The setpoint drops at the planned time (±1 min),
      and the cooker shows the new setpoint.
- [ ] Bluetooth off on the phone 3 min before the switch: the alarm appears. Bluetooth on: it
      reconnects and drops the setpoint.
- [ ] Set the target on the cooker itself during the Turbo phase: the app moves to "Cooling" and
      never raises it again.
- [ ] Stop on the cooker itself: the "Cooker is not heating" alarm appears.

**4.4 First real food: a cheap, uniform cut.** For example 2–3 cm pork chops or chicken breast,
non-pasteurized target, Normal mode.
- Measure thickness carefully (Stage 5.1 method), weigh, note the fridge temperature if you can.
- Cook, then cut through the thickest point when the app says done. Photograph the cross-section
  next to a ruler.
- Record: planned and actual switch time, done time, your verdict (under / right / over), gray band
  width in mm from the photo.

**Engineering before 4.3:** add a cook-log export to the app (a `RecordingLink` capture plus the
session status every minute, shared as a file). Every real cook should produce one.

### Stage 5: Food calibration cooks (no probe)

**5.1 Thickness from weight and area** (do this for every cook from now on; no scale needed):
1. Mass `m`: the weight printed on the package label. Supermarket labels are weighed to the gram;
   if you cut the piece, divide by the share you cook.
2. Photograph the food straight from above, on a flat surface next to a credit card, with the
   phone held parallel to the counter at about 40 cm. Measure the footprint area `A` from the
   pixels (any image tool; an in-app version comes later).
3. Thickness = `m / (ρ · A)`, with ρ = 1070 kg/m³ for meat (about ±3 % with fat content).
4. Also note the ruler thickness at the thickest point; the difference tells us how much the
   ruler misleads.
5. With a scale (optional), measure the volume by displacement instead: put a bowl of water on
   the scale, tare, and hang the bagged food fully under water on a string. Grams added equal
   cm³. That gives the real density too.

**5.2 Outcome cooks.** About 10 cooks across beef, pork and chicken; 20–50 mm; targets 54–63 °C;
Turbo Normal.
- Log: the app export, thickness by both methods, mass, density, fridge temperature, and a
  cross-section photo with a ruler at "done".
- Use: fit a per-user α correction and check whether the conservative "done" is consistently
  late. This is the outcome learning from the extras list.

**5.3 Calorimetry on (only after the Stage 3 decision gives us heater energy):** repeat a few 5.2
cooks with calorimetry enabled and compare the core-at-done estimates with the cross-sections.

### Stage 6: Ice at switch time (speed lever)

- Ice can drop the bath much faster than coasting: 100 g into 6 L drops it about 2 °C at once.
- **Test (water only first):** a Turbo plan at a 58–60 °C high. At the switch, drop in ice of
  mass `m = C · (high − target) / (2.1 · 18 + 334 + 4.186 · target)` grams. The app or CLI will
  compute it as a number of cubes. Log it.
- **Without a scale:** fill the ice cube tray from the measuring jug (or a labelled bottle) with a
  known volume, e.g. 300 mL. Count the cubes once frozen: each is 300 mL ÷ count grams. Use it
  for whole cubes.
- **Check:** how fast the bath reaches the target, overshoot below the target, and how quickly the
  cooker recovers.
- **Engineering:**
  - Add "drop N g of ice" as a planner action. It allows larger boosts, since the guard's limit
    comes from the slow coast-down.
  - Model the dip with the Stage 2.4 calibration.
  - Add safety tests: the bath must never go below the target long enough to matter, and
    lethality is computed from the measured water as now.

### Stage 7: Reference dataset from the Joule model (thousands of points)

**Goal:** fit our model's free parameters to theirs:
- nominal α per food, h, shape-match θ, and their implied bath and boost behaviour for Turbo
- check where the models disagree.

**7.1 Find where their computation lives:**
- Pull the Joule app's APK from a phone (`adb shell pm path <package>`, then `adb pull`) or an APK
  archive.
- Decompile with `jadx` (and `apktool` for resources). Search for the planner: terms like `turbo`,
  `diffusivity`, `alpha`, `beta`, `heat`, `thickness`, `cook_time`, `estimate`. Also check bundled
  native libraries (`lib/*/*.so`) with `strings`/Ghidra, and any JavaScript bundle (React Native or
  Hermes: `assets/index.android.bundle`, decompile with `hermes-dec` if Hermes bytecode).
- **If it's computed locally:** extract the algorithm and its constants, re-implement it as a
  reference oracle in a separate, unpublished `tools/reference/` module, and generate any number
  of points offline.
- **If it's computed by their service:** find the request and response format in the decompiled
  networking code (Retrofit interfaces, OkHttp calls, GraphQL documents). Confirm on a phone with
  `mitmproxy` (user CA plus a debuggable rebuild, or Frida to bypass certificate pinning).
  Write a rate-limited collector that stores raw responses.

**7.2 Sampling design** (for either route; about 3,000–5,000 points):
- Foods: every food type their app offers that maps to ours.
- Thickness 10–75 mm, log-spaced, 12 levels.
- Weight per thickness: 3 levels (small, typical, large footprint).
- Shapes their app offers (steak, roast, chop, fillet, etc.).
- Target: 50–70 °C, 1 °C steps where the app allows.
- Starting temperature: fridge, room temperature, frozen if offered (frozen is separate: we don't
  model phase change yet).
- Turbo on and off; boost or mode levels if exposed.
- Record **every** output field: total time, high setpoint, switch time, ready-by bands, any
  "safe" time.
- Keep 20 % as a hold-out set that's never used for fitting.

**7.3 Fitting:**
- New CLI command: `cli fit-reference ref.csv`.
- For standard cooks: fit nominal α per food, h and shape θ by least squares on log(time).
- For Turbo: compare their (high, switch, done) with our planner's. Fit their implied guard
  margins and bath parameters.
- Report residuals by food, thickness and target. Systematic structure (e.g. thick roasts off
  by a constant) tells us what their model has that ours lacks.
- Keep the slow/fast guard bands: their parameters set *nominal*, not the per-piece spread.

**7.4 Validation:**
- The hold-out set must match within ±5 % (median) with no food type worse than ±10 %.
- Baldwin's tables must still pass.
- `SafetySweepTest` must still pass.

Send back: the dataset (CSV plus raw responses or the extracted algorithm) and the app version
it came from.

---

## Order and dependencies

```
Stage 0 ──► Stage 1 ──► Stage 2 ──► Stage 3 ──► decision: heater energy?
                │           │                     ├─ yes ─► PowerMeter from BLE ─► 5.3
                │           │                     └─ no ──► (optional) plug meter ─► 5.3
                │           └──► measured SimPhysics, ice-pulse estimator, evaporation term
                └──► Stage 4.2 (demo; can run any time) ─► app log export ─► 4.3 ─► 4.4
Stage 5.1 (thickness by volume) from the first real cook on
Stage 6 after Stage 2.4
Stage 7 runs in parallel with everything
```

## Engineering backlog (code)

| Item | Needs |
|---|---|
| App cook-log export (capture + status) | nothing; do before Stage 4.3 |
| Ice-pulse windows in the estimators; absolute C and P | Stage 2.4 data |
| Evaporation term in the bath model | Stage 2.1/2.2 data (fit from the coast's curvature: no lid comparison needed) |
| `SimPhysics` from measurements; rerun study and sweep | Stage 2 data |
| BLE `PowerMeter` (heater power or heater temperature) | Stage 3 finding |
| Optional plug `PowerMeter` (local network) | Stage 3 "nothing found" |
| Thickness-from-volume and photo-area input in the wizard | Stage 5.1 procedure confirmed |
| Ice-at-switch planner action + tests | Stage 6 data |
| `cli fit-reference`, reference oracle module | Stage 7 data |
| Per-user α learning from outcomes | Stage 5.2 data |
