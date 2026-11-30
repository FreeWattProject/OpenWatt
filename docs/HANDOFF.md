# OpenJoule: engineering handoff

As of **2026-11-30** for section 0's top block, W16 and W19. Sections not mentioning cook 3 or 2026-11 are as of 2026-10-06; cooks 4–5 (2026-10-29/30) are recorded only in `tools/spike/runs/` (see §0). This is the entry point for whoever picks the project up next, person or agent.

**Reading order:**
1. Section 0 (where things stand).
2. Section 2 (rules) and section 3 (how to work with the owner) before doing anything.
   Section 12 records past decisions and their reasons.
3. Sections 4–6 before changing code.
4. Section 8 before touching anything safety-related.

The full narrative of the first hardware day and first real cook is in
[session-2026-10-05.md](session-2026-10-05.md). This document is the reference; that one is the story.

| Companion document | Contents |
|---|---|
| [session-2026-10-05.md](session-2026-10-05.md) | Chronological record of Stage 1, the undocumented-characteristic investigation, cook 1 and the planner follow-up |
| [session-2026-10-21.md](session-2026-10-21.md) | Cook 3 (ground turkey): the questions, decisions, deviations and the owner's verdict |
| [protocols/mini.md](protocols/mini.md) | Anova Mini BLE protocol, **hardware Findings**, the official app's behaviour, what the 8 undocumented characteristics are |
| [accuracy-plan.md](accuracy-plan.md) | Error budget, study results, **hardware runbook (Part 2)**, older backlog (section 10 of this file supersedes its workstream list) |
| [thermal-model.md](thermal-model.md) | Physics, planner, bath calorimetry method and simulation results |
| [adding-a-device.md](adding-a-device.md) | How to add the Nano / A2 / A3 drivers |
| `tools/spike/runs/cook1-notes.md` | Cook 1 inputs, plans, timeline, outcome |
| [../README.md](../README.md) | Product summary, layout, build |

---

## 0. Where things stand (read this first)

### 0.0 Latest session (2026-11-29/30): read this before anything below

**The machine was shut down mid-stream. Nothing from this session is committed.** The owner commits;
don't commit unless asked. Two pieces of work are in the tree:

**A. The Linux desktop app plus shared UI (W19). Code done, desktop tested, Android untested.**
- The owner's order of priorities: Linux desktop app and Android app now. **The web app is tabled**
  (see "Web app" below). W16 implementation comes after the apps.
- Architecture: one shared source folder, two shells.
  ```
  shared/src/main/kotlin/openjoule/app/      (not a Gradle module: compiled by both shells)
    Platform.kt        interface Platform { store, scan(), link(addr), elapsedMillis(), keepCookAlive(hub), pairingHint }
                       interface KeyValueStore; data class FoundCooker(address, name, rssi?, model)
    CookerHub.kt       was app/: now takes a Platform instead of an Android Context
    store/Prefs.kt     was app/: JSON strings (kotlinx.serialization.json) in a KeyValueStore; no org.json
    ui/Screens.kt, ui/Chart.kt   was app/: Compose code, identical on both (uses hub.platform.scan())
  app/ (Android, CI-only)      AndroidPlatform.kt (SharedPreferences "openjoule2", AndroidGattLink,
                               CookService for keepCookAlive), via sourceSets.main.java.srcDir("../shared/...")
  desktop/ (Compose Desktop)   Main.kt: DesktopPlatform, FileStore (~/.config/openjoule/prefs.properties,
                               atomic rewrite), window + "cook is running" close confirmation
                               Bluez.kt: BluezGattLink + scanBluez over busctl/bluetoothctl subprocesses
  ```
- Why a shared srcDir and not Kotlin Multiplatform: both targets are JVM, so `String.format`, `java.util.UUID`
  and the androidx Compose package names work unchanged. That avoided a KMP module with an Android
  target, which would need the SDK locally (rule 3). The cost: an IDE may complain that two modules
  own one folder. Upgrade to KMP (`jvm()` + `androidTarget()` gated on the SDK) if that bites.
- Versions: Compose Multiplatform plugin `org.jetbrains.compose` 1.7.3 (catalog `compose-multiplatform`),
  with Kotlin 2.1.0 and `kotlinx-coroutines-swing`. Compose Desktop renders with Skia (a graphics library,
  which Android also uses), not Chromium. Rule 2 still holds.
- BlueZ link details (`desktop/src/main/kotlin/openjoule/desktop/Bluez.kt`):
  - connect: if not `Paired`, `bluetoothctl --timeout 30 pair` and `trust` (single-command mode
    registers an agent, as in the spike); then `Device1.Connect`; wait ≤ 30 s for `ServicesResolved`;
    build the service→characteristic→path table from `busctl tree --list` and `get-property UUID`.
  - read is `GattCharacteristic1.ReadValue a{sv} 0`; write is `WriteValue aya{sv} … type s command|request`.
    One mutex; every busctl call has `--timeout=15`, so nothing hangs. A failure re-reads `Connected`.
  - scan keeps one `bluetoothctl` open with `scan on` (BlueZ stops discovery when the client exits) and
    polls the object tree every 1.5 s for devices advertising the Mini service or named "anova".
  - Only adapter `hci0` (`shortcut:` comment in the code). No notifications are used (the driver only polls).
- **Status:**
  - `./gradlew :desktop:test` passes 5/5 (`BluezTest`: path format, WriteValue args, ReadValue
    parsing, GATT table grouping, Prefs round trip through FileStore). `:core:test` passes.
  - `./gradlew :desktop:run` opens the window with no errors.
  - **Real cooker: not yet connected.** The owner's Mini `F8:64:65:19:13:F0` is paired in BlueZ.
    The read-only `BluezHardwareCheck` (it runs only when `OJ_HW_ADDRESS` is set, and never writes)
    gave "Connection timed out" with no RSSI: the cooker was off or held by the phone.
  - **The Android build is unverified.** It compiles only in CI after the owner pushes. Changed:
    the shared srcDir, `AndroidPlatform.kt`, `FoundCooker` now in `openjoule.app` holding an address,
    `CookerHub(AndroidPlatform(this))`, and the `serialization-json` dependency. Saved bath and wizard
    values on the phone reset once (new prefs file).
  - CI: `.github/workflows/ci.yml` now runs `:desktop:test` in the JDK-only job. Unverified: AGP plus
    the Compose plugin on one root classpath in the Android job.
- **Next steps for W19, in order:**
  1. Owner pushes; fix whatever CI reports, especially the Android job.
  2. Cooker on, phone app closed:
     `OJ_HW_ADDRESS=F8:64:65:19:13:F0 ./gradlew :desktop:test --tests '*HardwareCheck*' --rerun`
     should print the characteristic count and three decoded reads.
  3. In the desktop window: connect, then the Cooker tab with Start/Set/Stop **only with the owner
     present and approving** (rules 8 and 10 still apply; MiniDriver already reads back and repeats stop).
  4. A first real cook driven from the desktop app. That supersedes most of W14 (laptop cook
     runner): `CookSession` drives it with fail-closed monitoring. Check the cook-3 requirements
     (power-loss recovery, early food, floating bag) against what `CookSession` does.
  5. Desktop alerts (alarms show only inside the window today; consider `notify-send` or a tray icon).
- **Staging trap:** the four `git mv` renames are staged, but the new files are untracked
  (`desktop/`, `shared/src/main/kotlin/openjoule/app/Platform.kt`,
  `app/src/main/kotlin/openjoule/app/AndroidPlatform.kt`). A commit of only the staged changes breaks
  the build. Add them explicitly. Never `git add -A` (personal files in the root, rule 14).

**B. W16 fast planner and 3-D cut templates. Design done, precompute done, implementation not started.**
- Design doc for the implementer (written so Sonnet can execute it phase by phase):
  `docs/w16-fast-shape-planner.md`. Phases:
  - 0: golden-plan baseline and benchmark, **before any code change**;
  - 1: exact speed-ups;
  - 2: voxel 3-D reference solver;
  - 3: shape tables + `FoodShape.Template`/`Irregular` + `BetaSource`;
  - 4: shape safety tests;
  - 5: guards and mutations.
- Precompute already run (`core/src/test/kotlin/openjoule/thermal/ShapeTableGenerator.kt`,
  `-Dgenerate=shape-tables`, ~2.7 min on 12 cores). Output is in `core/src/test/resources/shape-data/`:
  - `bricks.csv` (14 157 rows) and `templates.csv` (768 rows: breast, drumstick, ribeye, T-bone variants);
  - `summary.txt`.
  - The findings and encoder rules are in the doc's "Already done (2026-11-29)" section. In short:
    - bricks match the exact fit;
    - the voxel solver is slightly fast, so template conservative values get −0.01;
    - a NaN conservative value means the shape is no slower than a slab, so encode it as 0;
    - drumsticks heat faster than a ball (late NaN), so **no Turbo for drumsticks in v1**.
- Next: encode the CSVs into `ShapeTables.kt` (min cons / max late / mean volume per cell) and work
  through the phases. `core/build.gradle.kts` already forwards `-Dgenerate`.

**Web app: tabled by the owner (2026-11-30).** The goal was "open a link, control the cooker, no server".
- Only Chromium browsers have Web Bluetooth. Firefox and iOS Safari don't.
- A Firefox extension can only reach BLE through native messaging to a separately installed helper,
  which defeats the link idea.
- Reopening it needs the owner to relax rule 2 for end users' browsers (never this machine).
- If reopened: plain sous vide only on the web (a killed tab can't drop a Turbo setpoint) and the
  same core maths compiled for the browser (KMP/JS).

**Other untracked material from Oct–Nov not summarized in this handoff:**
- Cooks 4 (filet, 2026-10-29) and 5 (ribeye, 2026-10-30) logs, captures and scripts in
  `tools/spike/runs/` (`cook5-notes.md`; cook 4 has no notes file);
- `docs/session-2026-10-21.md`, `docs/w8-reference-data-plan.md`;
- `fB.txt`/`fS.txt` (unknown; ask the owner);
- ribeye photos (personal; don't commit).
- Read `cook5-notes.md` before planning another steak cook.

### 0.1 Earlier state (2026-10-06 to 2026-10-21)

**Proven on real hardware (2026-10-05):**
- Stage 1 protocol facts are verified.
- Five driver and tool bugs were found and fixed (section 5).
- The 8 undocumented characteristics are identified without writing to any.
- **One real cook** succeeded: a staged 103 °F → 120 °F → 136.6 °F Turbo program on a mechanically
  tenderized sirloin, driven from the laptop. The owner's verdict: very tender, close to the wanted
  doneness, a subtle ~3 °F more-done ring at the edges; 8/10 for the speed-up.

**Evening follow-up (2026-10-05/06), committed in `4a01e5f`:**
- Evaporation in the bath model.
- An edge-doneness metric and cap.
- A "drop by done" Turbo option.
- New CLI flags.

All 61 core tests pass, including `SafetySweepTest`, and all 5 new mutations are caught.
**Commit only when the owner asks.**

**The app has still never run against the real cooker.** Every real interaction so far went
through `tools/spike/mini_spike.py` on the laptop.

**Scope reality:** every measured number is from **one Anova Mini (firmware 01.00.00) in one
uncovered stainless pot, 6 L**. Nothing measured may become a global default (section 4.4).

**Cook 3 (2026-10-21), ground turkey patties, laptop-driven** (`tools/spike/runs/cook3-notes.md`):
- 3 patties, 3/4" x 3", plain ground turkey, centre-pasteurized at 63 °C with Turbo. Owner: "juicy and tender, no
  pink", but "the bag had a lot of juice in it and they were SLIIIGHTLY tough". Owner's cause: pressing them
  hard into a silicone mould. The ~3 h hold (against ~1 h planned) probably added to it; one cook can't tell which.
- Almost nothing went to plan, and every deviation was handled by re-planning on measured water:
  - food went in during the preheat;
  - the bath held 6.5–7 L, not 6;
  - one patty had ice crystals on its edges;
  - the bag floated partly out of the water (cold restart of the safety clock, no credit before re-submersion);
  - **a power cut** brought the cooker back idle (section 4.1).
- **A watcher bug (mine) failed open:** an empty reading counted as "water not low", so the outage went unnoticed
  until the owner reported it. W14 must fail closed (section 13).
- Safe call 12:00 at the owner's request; worst-case centre log reduction then was 20.6 (6 required).
- Turbo saved little (12 % planned): ground poultry is pasteurization-limited.
- The model has no turkey or ground-meat entry; chicken was used (W15).

A vanilla infusion (2026-10-08/09, no Turbo, not food safety) is recorded in `tools/spike/runs/vanilla-notes.md`.

**Recommended next actions, in order:**
1. ~~Cook 2~~ **done 2026-10-06** (`tools/spike/runs/cook2-notes.md`): `--drop-at-done` on the
   measured bath; owner: edge "much better, practically no gradient", so the ring explanation holds
   (one cook). Water loss matched the evaporation fit (~11 mm). Still open: pot weight or a plug meter (E3).
2. W14 (laptop cook runner), so real cooks use the tested `CookSession` instead of ad-hoc scripts. Cook 3
   added requirements: fail-closed monitoring, power-loss recovery, and re-planning when food goes in early
   or a bag floats.
3. W11 (multi-stage planner) before any further staged/ageing cook.
4. W12 (configuration layering) and W1 (log export) before the app's first real cook.

---

## 1. What this is

- An offline Android app, plus a JVM core and CLI, that controls an **Anova Precision Cooker Mini**
  over Bluetooth LE.
- It adds a probe-free **Turbo** mode: heat the bath above the target, then drop it back so the
  centre arrives at the target sooner. It brackets the uncertainty in the food's properties with
  three models.
- The physics is the published sous vide model: Baldwin, *Sous Vide Cooking: A Review* (2012), and
  ChefSteps/Breville US12144454B2.
- "OpenJoule" is a working name. It will be published under a different name, so don't spread the
  name further than it already is (package `openjoule`, application ID `io.github.openjoule`).
- The work is being documented for a **video**. Keep records complete and honest, mistakes included.

**Owner's hardware:**
- One Anova Mini: label 800 W, measured ~840–856 W, firmware 01.00.00, BLE address
  `F8:64:65:19:13:F0`, advertises as `6UU0NvNO`.
- A TCL Android phone (Android 11), a Pixel, an iPhone, and a Linux laptop with Bluetooth
  (Debian, systemd 257).
- The pot: stainless steel, 21 cm tall × 23.5 cm across, used with 6 L. **No lid: always uncovered.**
- **No** probe thermometer (and would rather not buy one). **No** kitchen scale.

---

## 2. Standing rules (non-negotiable)

**Tooling and platform**
1. **Never install Playwright, Puppeteer, Chromium or any headless browser or browser binary**, by
   any route. If screenshots are needed, ask the owner how to take them.
2. **Native Kotlin only: the Android app plus the Linux desktop app (`desktop/`, Compose Desktop, added
   2026-11-30 at the owner's request).** Nothing Chromium-based (no Web Bluetooth, PWA or Electron). The web app is tabled (§0.0).
3. **No Android SDK on the owner's machine** (and no `adb` without explicit approval). The `:app`
   module is only included when `ANDROID_HOME`/`ANDROID_SDK_ROOT` is set. The APK is built only in
   GitHub Actions. Core and CLI build with a plain JDK 17+. Keep logic in `core` so it's testable
   locally.
4. **The app is offline.** No `INTERNET` permission. Separate tools may use the network; the app may
   not, unless the owner explicitly approves an opt-in feature (e.g. a local-network plug meter).
5. **Never connect to Google Play** in any way: no downloads, API calls, page fetches or scraping.
6. **Third-party APKs are untrusted.** The owner supplies them. Unpack and read them only; never
   install or run them. Verify the APK v2 signature locally (openssl) before trusting conclusions.
   Keep decompiled output out of the repo (scratch directory only). **Never copy secrets found in an
   app (API keys and the like) into the repo or the docs.**
7. Ask before any web search that sends identifiers (package names, fingerprints, device IDs).

**Hardware**

8. **Never write a value to an undocumented BLE characteristic** without the owner's **written
   approval for that specific write, after verifying it is safe, every time.** The tool enforces
   this:
   - value writes are limited to `SET_TEMPERATURE`, `STATE` and `SET_CLOCK` (no override);
   - undocumented characteristics need an explicit flag even to be read or subscribed to.
9. Never touch firmware-update services.
10. **Never trust a single command.** Read back every setpoint and every stop (section 4.1).

**Product and safety**

11. **Every accuracy extra is optional.** The app must work fully with only the cooker and a phone.
    Anything that changes cook behaviour stays off by default until data shows it helps.
12. **Safety asymmetry.** Model errors must fall back towards ordinary sous vide timing. Never claim
    "safe" early, never overshoot beyond the guard (section 8).
13. **Non-intact meat** (mechanically tenderized, ground, injected) needs **centre** pasteurization.
    Staged low-temperature cooks need the danger-zone budget and extra log reduction (section 8.5).

**Process**

14. **Git:** commits `e893bf3`, `4a01e5f`, `bfedd4d` (doc fix); the 2026-11 work is uncommitted (§0.0). **Commit only when the owner asks.** Never stage the
    owner's personal files (bug reports, APKs, photos).
15. Legal and IP questions (e.g. collecting reference data from a vendor's service) are the owner's
    and their counsel's call. Engineering work doesn't need to raise them beyond saying so once.
16. `hyper-optimization-analysis-prompt.md` in the repo root belongs to a **different project**.
    It's untracked and deliberately not committed. Don't act on it; ask the owner whether to remove it.

---

## 3. Working with the owner

These came from explicit owner feedback and corrections. Follow them.

- **The owner is often in another room.** If you need eyes or ears in the kitchen, **say so
  directly** ("go to the kitchen and tell me when you're there"). Never assume someone is watching.
  Then give one step at a time and say exactly what to look or listen for.
- Use a push notification for events the owner must act on while away (e.g. "safe to eat").
- **Ask, then act, for anything physical:** putting food in, swapping water, measuring.
- Don't infer behaviour from vague observations. "Running on and off" was not evidence that the pump
  follows the heater; the test showed otherwise. Test it, or ask a precise question.
- When the owner states an intent (e.g. "Turbo on all three stages"), plan exactly that. Restate it
  before acting if it's ambiguous.
- Give the owner **options with numbers and a recommendation**, then let them choose (e.g. the
  A/B/C staged programs).
- Report mistakes plainly and correct the record (e.g. the 0.01 °C resolution claim).
- The owner wants **everything written down** for the video. Update the session record and cook
  notes as you go.

---

## 4. Hardware facts and configuration layers

### 4.1 Verified facts about the Anova Mini (fw 01.00.00)

Full detail is in protocols/mini.md, "Findings".

| Fact | Consequence in code |
|---|---|
| Setpoints are **°C in both directions**, whatever `temperatureUnit` says (proven four ways, plus Anova's own app code) | `MiniDriver` never converts units |
| STATE reads `{"mode": "idle"\|"cook", …}` (docs say `state`) | Driver reads `mode`, falls back to `state` |
| TIMER reads `{"mode": "idle"\|"running"\|"completed", "initial", "startedAtTimestamp"}` | Remaining time computed from the start timestamp |
| Timestamps are space-padded: `"2026-10- 5T20:16: 9Z"` | `MiniDriver.parseDeviceTimestamp` |
| The timer starts only when the water reaches the setpoint, and **doesn't stop the cook** | `timerStopsHeating = false`; the app doesn't rely on the device timer |
| Setpoint range **0–90 °C**; out-of-range writes are **silently ignored** | `verifySetpoint` after `setSetpoint` / `start`; a mismatch throws, and the session retries next tick |
| **`stop` is sometimes ignored** (after a completed timer, at the end of the 5 h cook 1, and the first `stop` at the end of cooks 2 and 3) | `stop()` reads back and repeats up to 3 times |
| The pump runs whenever in `cook` mode, even with the heater idle; it stops when stopped | Coast with a low setpoint, never `stop` |
| It keeps cooking through a Bluetooth disconnect | Session alarm logic is valid |
| **After a mains power cut it comes back `idle`**, keeping the setpoint (cook 3: ~3.5 min out, setpoint 63 kept). BLE drops with it; BlueZ reconnects with `bluetoothctl connect` | The session must detect `idle` and missing readings, alarm, and restart only with a read-back |
| With the pump off, warm water stratifies at the sensor: 63.4 °C read idle, then 62.25 °C once mixing resumed (cook 3) | Don't trust readings taken while idle; judge recovery on stirred readings |
| Hold accuracy at 63 °C: 62.82–63.45 °C over 1.5 h (cook 3, after the outage) | Safety margin uses the measured water |
| Reading resolution is ~0.1 °C (printed with hundredths) | `readingVarianceFloor` stays 0.1²/12 |
| Hold accuracy: +0.3 °C at 36 °C; 0.0–0.04 °C at 58 °C | Not corrected for yet; watch it in future logs |
| 40 reads in 8 s without failure; four characteristics notify | 2 s polling is fine; notifications are an option |
| The official app subscribes to notifications and writes IDENTIFY on connect | Not needed by us (section 4.3) |

### 4.2 Measured bath (one pot; cook 1 log)

Room assumed 21 °C / 50 % RH; the fit barely changes between 19–23 °C and 40–60 % RH.

| Quantity | Value | Basis |
|---|---|---|
| Heat capacity C | ~25,800–26,300 J/K | 6.0 L poured plus a stainless pot of unknown mass |
| Heater power P | **~840–856 W** (label 800 W) | Preheat slope 1.84 °C/min at 46 °C, plus losses. The spread is the pot mass. |
| Evaporation E | **~4.6 W/kPa**: ≈ 77 W at 58 °C, 28 W at 40 °C | ~430 mL lost (1 cm on 434 cm²) over 5 h 17 min |
| Linear loss UA | ~0.2–0.5 W/K | Coast-downs minus evaporation |
| Coast time constant | ~11,500 s around 40–45 °C | 45.0 → 42.7 °C in 20 min, heater off |

**About 85 % of the uncovered pot's heat loss is evaporation.** The old 7 W/K guess predicted
≈ 260 W at 58 °C, against ≈ 90 W real.

CLI line for this pot:
```
--litres 6 --heater 850 --capacity 26000 --ua 0.35 --evap 4.6 --ambient 21 --rh 0.5
```

### 4.3 The undocumented characteristics (identified, never written)

All in service `910772a8-…`. Names come from the official app's code (`GEN_3_CHARACTERISTICS` and
`PairingServiceCharacteristics`).

| UUID prefix | App's name | Purpose |
|---|---|---|
| `59cff486` | IDENTIFY | `{"sound": true, "led": true}`: beep and flash; the official app sends it on every connection |
| `1877e8fa` | HELLO | Setup handshake |
| `c7a9a65b` | READ_PROOF_OF_POSSESSION_CODE | Which button the user must press |
| `7e29a154` | CONFIRM_PROOF_OF_POSSESSION | Button-press confirmation |
| `511232d6` | GET_AVAILABLE_NETWORKS | Wi-Fi scan |
| `dca82f2c` | CONNECT_TO_NETWORK | Wi-Fi credentials |
| `9596bdb9` | PAIRING | Links the cooker to an Anova account |
| `c6537d1c` | SETUP_DONE | Ends setup |

**Risk:** none is a firmware-update channel (updates appear to go over Wi-Fi). Stray writes could
change Wi-Fi, re-link the account, or alter the setup state.

**None reports heater power or energy**, so W3 is closed (section 10).

### 4.4 Configuration layers (architecture principle)

Values belong to exactly one layer. **Never promote a measurement to a broader layer.**

| Layer | Examples | Where it lives now | Status |
|---|---|---|---|
| Physics and literature | α ranges, h range, Listeria kinetics, saturation pressure | `Foods`, `Convection`, `Pathogen`, `WaterParams.saturationKPa` | ✓ |
| Cooker model (per driver) | Setpoint range, timer behaviour, command quirks, rated power | `MiniDriver.CAPABILITIES`, driver logic | ✓ except rated power: `heaterPowerW = null`, and **800 W is a separate default in the CLI, app and simulator** (W12) |
| Pot / bath (per user, learned) | C, P, UA, E | App `BathProfile` stores C, UA, P (learned after 10 windows). **E is not stored or learned** (W2, W12). | Partial |
| Cook (per request) | Target, allowances, edge cap, drop-by-done, pasteurization | `CookRequest` | ✓ |
| Generic priors | `WaterParams.guess` (UA 7 W/K, no E) | `Water.kt` | Known poor for uncovered pots; should scale evaporation by water surface area (W12) |

---

## 5. Architecture

### 5.1 Modules

> **2026-11-30:** `CookerHub`, `Screens`, `Chart` and `Prefs` moved to `shared/` and `desktop/` was added. The diagram below predates that; §0.0 has the current layout.

```
┌──────────────────────────── app (Android, CI-only build) ────────────────────────────┐
│ ui/Screens.kt (Compose)   CookerHub (app state, single-threaded session dispatcher)  │
│ service/CookService (foreground: ticks session, notifications)                       │
│ ble/AndroidGattLink (GattLink impl), ble/Scanner   store/Prefs (bath, wizard, resume)│
└───────────────────────────────────────┬──────────────────────────────────────────────┘
                                        │ depends on
┌──────────────────────────── core (pure Kotlin/JVM, JDK only) ────────────────────────┐
│ protocol/  Cooker.kt: GattLink, CookerDriver, Capabilities, CookerState, PowerMeter   │
│            mini/MiniDriver + MiniProtocol (JSON→UTF-8→Base64 over GATT; read-back,     │
│                 repeated stop, °C only, padded timestamps)                            │
│            sim/SimulatedMini (real-device format) + SimPhysics (PI, lags, noise, evap) │
│            Recording.kt: RecordingLink / ReplayLink (capture files)                   │
│ thermal/   FoodSolver (1-D FV Crank–Nicolson, r^β; temperatureAtDepth),               │
│            Shape/ShapeFit, Analytic, Foods, Pasteurization,                           │
│            Water (WaterParams with optional evaporation, lossAt; WaterBath),          │
│            WaterEstimator (RLS on P/C, UA/C; subtracts known evaporation),            │
│            Calorimetry (BathCalorimeter; linear loss only, see W2)                    │
│ planner/   CookRequest (+ edge cap, dropByDone), TurboPlanner, CookSimulation          │
│            (Outcome + edge metrics, switchAt), CookSession, Calibration               │
└───────────────────────────────────────┬──────────────────────────────────────────────┘
                                        │
┌── cli (JVM) ──────────────────────────┴─┐   ┌── tools/spike (Python 3, stdlib only) ──────┐
│ plan …  (evap, edge, drop, overshoot,   │   │ mini_spike.py   BlueZ via busctl/bluetoothctl│
│          log-reduction options)         │   │   per-characteristic safety gate, write list │
│ fit-bath …                              │   │ btsnoop_att.py  snoop files + bug-report     │
└─────────────────────────────────────────┘   │                 in-memory summaries          │
                                              │ runs/  real logs, captures, cook 1 program   │
                                              └──────────────────────────────────────────────┘
```

### 5.2 Key abstractions

| Type | Role | Notes |
|---|---|---|
| `GattLink` | Minimal GATT I/O | Android: `AndroidGattLink`. Tests: `SimulatedMini`, `ReplayLink`. **No BlueZ implementation in Kotlin yet** (W14). |
| `CookerDriver` | Model-independent cooker API, all °C | Only implementation: `MiniDriver`. `setSetpoint`/`start` verify the read-back; `stop` repeats. |
| `Capabilities` | What a model can do; the planner and UI read only this | Mini: 0–90 °C measured; `timerStopsHeating = false`; `heaterPowerW` null |
| `PowerMeter` | Optional cumulative heater energy (J) | No implementation. **Only a plug meter can provide it** (W4). |
| `WaterParams` / `WaterBath` | Bath energy balance, `lossAt(T) = UA(T−Tamb) + E·(psat(T) − RH·psat(Tamb))` | `evaporation = 0` by default: old behaviour |
| `WaterEstimator` | Online RLS for P/C, UA/C from heater-known windows | Subtracts a known E and carries it into the estimate; **cannot learn E** |
| `FoodModels` | slow / nominal / fast bracket | Section 8 |
| `CookState` / `simulate()` | Forward prediction: bath + 3 foods, **two-stage program only** | Reports done, safe, band, peaks, **edge excess and peak**, switch time |
| `TurboPlanner` | Searches (high, switchAt), bisection on switch time | Feasibility stays monotone in switch time with the new constraints |
| `CookSession` | Closed loop: phases, observer, estimator, replans, alarms, snapshot/restore | Respects the new `CookRequest` constraints through `replanSwitch` |
| `BathCalorimeter` | Food α multiplier from the bath energy balance | Off by default; useless without heater energy |

### 5.3 Data flow of a cook (app)

```
Wizard → WizardInput.toRequest() → CookRequest
       → TurboPlanner.plan(request, BathProfile.water(), deviceMax) → Plan (high, switchAfter, outcome, standard)
CookSession.begin(): driver.start(high)              PREHEATING
tick() every 2 s:
  driver.refresh() → water T, setpoint, cooking
  WaterEstimator.add(...)                                       (bath params)
  BathCalorimeter.add(..., HeaterState, PowerMeter energy?)     (if calorimetry on)
  observer.advanceFood(measured water)                          (3 food models + lethality)
  recalibrate() every 60 s → FoodModels.calibrated(est) → replay observer if α moved > 1 %
  phase logic: READY_FOR_FOOD → (user) HOT → switch: setSetpoint(target) → COASTING → HOLDING → DONE
     HOT: if the device setpoint is already ≤ target, go to COASTING and never raise it
     HOT: every 60 s replanSwitch(live state)
     setSetpoint failure (read-back mismatch) → stay HOT, retry next tick
  prediction (simulate) every 60 s → Status (StateFlow) → UI + notifications
Snapshot (phase, foodInAt, switchAt, water log) persisted every tick → restore() replays it after process death
```

### 5.4 Data flow of a laptop-driven cook (how cook 1 actually ran)

```
cli plan (... --csv)             → plan + predicted trajectory
mini_spike.py log MAC stem       → stem.csv + stem.capture (poll ~4 s)
program script (bash)            → timed setpoint writes, each read back and retried
Monitor/notifications            → step confirmations, water deviations, stale-log alerts
scratch re-simulation            → re-check limits against the measured water mid-cook
stop: repeat until mode == idle
```

This is ad hoc. **W14 replaces it with `CookSession` driving the cooker from the CLI.**

### 5.5 Threading and persistence (app)

- `CookerHub` (process-wide) owns the driver, the session and polling. `CookService`
  (foreground) drives `runSession()` and notifications.
- `Prefs` (JSON in SharedPreferences): the bath profile (litres, heater W, learned C and UA), the
  last wizard input, the last device, the active cook snapshot. **No evaporation, no edge cap, no
  drop-by-done yet.**
- Demo mode: `SimulatedMini` with a 30× clock.

---

## 6. Current state

### 6.1 Done and tested

- Driver, codec and simulator matching the real Mini (section 4.1); a real-capture replay test.
- Thermal model reproducing Baldwin's Tables 1 and 2.
- Turbo planner, closed-loop session, restore after process death.
- Android app: scan, connect, manual control, wizard, plan card, cook screen, chart, foreground
  service, demo mode (not yet run against hardware).
- Calorimetry machinery (off by default) and the one-way calibration rules.
- `mini_spike.py`: scan and per-object reads fixed for BlueZ/systemd 257; real log fields;
  per-characteristic safety gate; hard write allow-list; value-handle fix.
- `btsnoop_att.py`: reads snoop files, bug-report zips and Android's in-memory snoop summary.
- CLI `plan`: `--overshoot`, `--log-reduction`, `--evap`, `--ambient`, `--rh`, `--edge-cap`,
  `--edge-depth`, `--drop-at-done`.

### 6.2 Repository state

Commits: `e893bf3` (initial: code, tools, hardware day) and `4a01e5f` (evaporation, edge cap,
drop-by-done, this handoff). The working tree is clean apart from the files below.

Untracked and **not to be committed**: two `.xapk` files, `p70w4v.zip`, `txlo99.tmp` (owner deleting
them), `hyper-optimization-analysis-prompt.md` (another project). `Steak 1 Doneness.jpg` is
git-ignored.

### 6.3 Not done

- The app has never run against the cooker; no log export (W1).
- Nothing implements `PowerMeter`; calorimetry unused in practice.
- Evaporation can't be learned online or stored in the app; `fit-bath` doesn't fit it (W2).
- No multi-stage planner; staged cooks were planned with a scratch script (W11).
- Per-model rated power isn't wired into defaults (W12).
- Edge cap and drop-by-done aren't in the app UI (W13).
- No Kotlin BlueZ link for laptop cooks (W14).
- Nano and A2/A3 drivers; the rename.

### 6.4 Conclusions so far

**From simulation** (thermal-model.md):
- Bath calorimetry **without heater energy gives no usable estimate**. The heater-off pulser was
  removed; don't reintroduce it without new hardware evidence.
- **With heater energy known**, the centre at "done" narrows from 55.2–57.2 °C to 55.5–56.4 °C
  (target 56 °C), and overshoot from ≤ 57.2 to ≤ 56.7 °C.
- Calorimetry only partly sees thickness errors, so thickness stays a safety input.
- The conservative nominal model declares "done" late for typical meat.

**From hardware and cook 1:**
- **On small or thin food, the Turbo gain is set almost entirely by the allowance:** 9 % at
  +0.5 °C, ~30 % at +2.2 °C (142 g, 30 mm puck, pasteurized).
- **Pasteurization-limited Turbo keeps the bath high until safe** unless told otherwise. Cook 1's
  plan carried **322 °C·min** of edge excess (≈ 2 °C over target for 2.5 h), which matches the
  owner's subtle ~3 °F ring on all faces. The gray-band check (> target + 3 °C) can't see this.
  `--drop-at-done` cuts it to ~33 °C·min at the cost of a later safe time.
- **The uncovered bath coasts ~3× slower than the old model**, because evaporation dominates and the
  linear loss is small. Every "drop" takes longer than the old model predicted.
- The closed-loop pattern worked: five timed setpoint writes, each read back, all first try.
  Mid-cook re-simulation against measured water confirmed the plan instead of changing it.

---

## 7. Build, run, test

```bash
./gradlew :core:test :cli:installDist        # ~4–5 min; 61 tests (SafetySweepTest ~220 s)
python3 -m unittest discover -s tools/spike  # 12 tests, <1 s
./gradlew :desktop:test                       # desktop BlueZ/prefs tests, <1 min
./gradlew :desktop:run                        # the Linux desktop app (demo cooker needs no hardware)

# Plan on the owner's measured pot (section 4.2), e.g. cook 2:
cli/build/install/cli/bin/cli plan --thickness 30 --weight 142 --target 56.1 --start 4 \
    --litres 6 --heater 850 --capacity 26000 --ua 0.35 --evap 4.6 --ambient 21 --rh 0.5 \
    --pasteurize --shape slab --guard 2.2 --overshoot 2.2 --drop-at-done [--edge-cap 120] [--csv out.csv]

cli/build/install/cli/bin/cli fit-bath run.csv --heater 850 --litres 6
```

`--shape slab` ignores edge heating: it's conservative for the safe time on a round puck. The
`steak` (brick) shape is conservative for the overshoot guard. For safety, use the slab time.

**APK:** push to GitHub, then download `openjoule-debug-apk` from the Actions run
(`.github/workflows/ci.yml`; job `core` runs the JVM and Python tests, job `android` builds the APK).

### 7.1 Laptop hardware runbook (until W14)

1. Make sure the official app is **not** connected. `cd tools/spike`.
2. `./mini_spike.py scan` (finds it as `6UU0NvNO` / `Anova`), then `pair MAC` if not yet bonded,
   then `info MAC`.
3. Start the log in the background: `./mini_spike.py log MAC runs/<stem>` (stops on SIGINT).
   With `pkill`, use a pattern like `"[m]ini_spike.py log"`, which doesn't match its own shell.
4. Commands: `start MAC C`, `setpoint MAC C`, `stop MAC`. **After each, read `info` back.** Repeat
   `stop` until `mode` is `idle`.
5. Disconnect afterwards (`bluetoothctl disconnect MAC`) so the phone can connect.

### 7.2 Test map

| Test class | Guards | Runtime |
|---|---|---|
| `FoodSolverTest`, `ShapeFitTest`, `BaldwinTablesTest` | Physics against analytic solutions and published tables | ~2 s |
| `WaterEstimatorTest` | Bath identification; **evaporation physics; estimator with known evaporation** | ~1 s |
| `TurboPlannerTest` | Feasibility, patent reproduction, robustness; **edge cap; drop by done** | ~10 s |
| `MiniDriverTest` | Codec, clock, °C-only, ignored setpoint, timer waits/doesn't stop, repeated stop, padded timestamps, **real hardware capture replay** | <1 s |
| `SimPhysicsTest` | Simulator sanity | <1 s |
| `CalorimetryTest` | Estimator accuracy, 95 % coverage, gates | ~10 s |
| `CalibrationTest` | One-way rules (5000-case property test) | <1 s |
| `CookSessionTest` | End-to-end session, alarms, restore, device-side drop, flaky meter | ~15 s |
| `BluezTest` (desktop) | busctl argument building and reply parsing, GATT table grouping, Prefs round trip through `FileStore` | <1 s |
| `BluezHardwareCheck` (desktop) | Read-only connect and read against a real Mini; skipped unless `OJ_HW_ADDRESS` is set | ~10 s |
| `SafetySweepTest` | Full cooks across the literature envelope × {off, calorimetry, +meter}; mis-entered inputs | ~220 s |
| `CalorimetryStudy` | Not a test: prints the study (`-Dstudy=true`) | skipped |
| `test_spike_tools.py` | Snoop parsing, **bug-report summary parsing**, safety classification, **per-characteristic gate**, **write allow-list**, gdbus parsing | <1 s |

### 7.3 Mutation testing

When you add or change a safety or planner rule, break it deliberately and confirm a named test
fails:
1. Replace a string.
2. Run `./gradlew :core:test --tests '<Class>' -q`.
3. Parse `core/build/test-results/test/*.xml` for `<failure>`.

- Delete `core/build/test-results/test` first.
- Don't grep Gradle console output.
- Restore the file afterwards, and **rebuild before using the CLI again** (a mutated build lingers
  otherwise).

**Caught so far:** 11 mutations of calorimetry, calibration and session rules, plus 5 new ones (edge
cap ignored, drop-by-done ignored, edge excess not accumulated, evaporation left out of the loss,
estimator ignores evaporation). Total 16.

### 7.4 Study harness

`CookScenario` (core/src/test) runs whole cooks: `SimulatedMini` with `SimPhysics`, the real
driver and session, and a "true" `FoodSolver` steak, with `Truth` vs `entered`. Use it for any new
behaviour that affects cooks, including W11.

---

## 8. Safety architecture (must be preserved)

### 8.1 Three-model bracket (`FoodModels.of`)
- **slow:** minimum α, minimum h, conservative shape. Decides pasteurization ("safe at"); matches
  Baldwin's Table 2.
- **nominal:** typical α and h, conservative shape. Decides "done"; must meet the gray-band,
  core-overshoot and (if set) edge-excess limits. Drives the water model.
- **fast:** maximum α, maximum h, late shape. Guard: core ≤ target + `guardCoreC` (default 1.5 °C),
  band ≤ limit + 2 mm.

### 8.2 Calibration is one-way (`FoodModels.calibrated`)
Applies only to a `confident` estimate:
- slow α = min(literature, lower bound);
- nominal α = lower bound, clamped between slow and fast;
- fast α = upper bound.

### 8.3 Calorimeter gates
- interval ratio ≤ 1.6, and not at the edge of the search range;
- ≥ 600 s of heater-known data with food in;
- reduced χ² ≤ 6;
- minimum half-width 5 %;
- reading-variance floor 0.1²/12.

### 8.4 Session and driver rules
- The only setpoints ever commanded are `high` and `target`.
- If the device setpoint is ≤ target during HOT, go to COASTING and never raise it again.
- **A setpoint write counts only after the device reads it back**; a failure keeps the phase and
  retries.
- **`stop` repeats until the device reads `idle`.**
- Lethality integrates the slow model driven by **measured** water. DONE is sticky.

### 8.5 Food-safety rules for non-intact meat and staged cooks
Used for cook 1. W11 must encode these.
- Non-intact meat (mechanically tenderized, ground, injected) needs **centre** pasteurization
  (`--pasteurize`), judged on the slow model.
- Staged low-temperature stages (below ~54.4 °C / 130 °F):
  1. keep the cumulative time the **slow-model centre** spends between 4.4 and 54.4 °C **well under
     4 h**, counted from food-in;
  2. raise the final requirement to **8 log** (from 6) to cover worst-case growth during the stages;
  3. tell the user to eat immediately (no cook-chill: pasteurization doesn't kill *C. perfringens*
     spores).
- **Intact whole muscle** (not tenderized, injected or ground): contamination is on the surface and the
  interior is effectively sterile, so rules 1–2 are judged at the **slow-model surface**, not the centre.
  Any centre time at the final temperature is the user's doneness/texture choice, not a safety requirement.
  Rule 3 still applies, and so does the 4 h budget: neither the hold nor a sear destroys heat-stable toxins
  (*S. aureus*, *B. cereus*) from growth during the stages. The sear is extra margin, never planner credit.
  Time out of the fridge before food-in counts toward the budget.
  Cook 5 (intact ribeye) ended on this basis about 20 min after the centre reached 137 °F.
- Cook 1's choice (program B): 30/30 holds, timed from when the nominal centre arrives. Danger
  zone 2.84 h; 8 log reached at 4:48.
- 45/45 is estimated at ~3.3 h of danger-zone time: the most to consider on tenderized meat.
  60/60 (~3.8 h) is too close to the limit.
- **This is engineering judgement from standard guidance, not an authority's ruling.** Say so to
  the user.
- Cook 3 rules (ground poultry), applied by hand; W14/W15 must encode them:
  - **A bag that floats or sticks out of the water loses all lethality credit.** Restart the safety clock with
    the food cold, from the latest possible re-submersion time.
  - **A power cut or `idle` state counts as zero lethality** for its whole length, plus the mixing dip after
    restart.
  - A double bag may trap air: lower h (cook 3 used h = 50, half the literature minimum, with air displaced;
    h = 20–30 if air may be trapped).
  - Surface ice: modelled crudely as the whole piece starting at −8 °C (latent heat spread through the mass).
- `CookRequest` keeps its 40 °C minimum target. Sub-40 °C stages must go through a separate, explicit
  staged-request type (W11), never by loosening that guard.

### 8.6 Quality constraints (not safety)
`maxEdgeExcessCMin` and `dropByDone` limit doneness quality. They only make plans slower or later
for safety (pasteurization still judged on slow), so they can't make a plan unsafe.

### 8.7 Invariants tested end to end (`SafetySweepTest`)
For meat anywhere in the literature envelope, with or without calorimetry or a meter:
- true log reduction at "done" ≥ 6;
- true core peak ≤ target + guard + 0.05;
- no setpoint above the plan's high;
- water ≤ high + 0.5;
- no spurious alarms.

For mis-entered inputs, calorimetry never leaves the core further below target than the
uncalibrated app (within tolerance).

**Any change** to the planner, session, food models or calibration must keep `SafetySweepTest`
green and be mutation-checked (7.3).

---

## 9. Assumptions

| Assumption | Status | Where | Next |
|---|---|---|---|
| Setpoint range 0–90 °C | ✓ verified | `MiniDriver.CAPABILITIES` | — |
| Units | ✓ °C both ways | `MiniDriver` | — |
| State and timer names | ✓ `mode`, timer modes | `MiniDriver` | — |
| Timer stops heating | ✓ no | `Capabilities` | — |
| Reading resolution | ✓ ~0.1 °C | `readingVarianceFloor`, `SimPhysics.resolutionC` | — |
| Pump when stopped | ✓ off; runs in cook mode | coast procedures | — |
| Heater power | ~ measured 840–856 W (pot mass unknown) | `Capabilities.heaterPowerW` null, CLI/app default 800 | Pot weight, plug meter, or ice test; W12 |
| Bath loss linear | ✗ evaporation dominates (E ≈ 4.6 W/kPa) | `WaterParams` (now supports E) | Learn E per pot (W2) |
| Room temperature / humidity | assumed 21 °C / 50 % | cook 1 fit | Record a room reading next cook |
| Hold offset | +0.3 °C at 36, ~0 at 58 | — | More logs; maybe a per-model correction |
| Heater surely off ≥ 0.3 °C above setpoint after 20 s | unverified | `CalorimetryOptions.offMarginC`, `settleSeconds` | Stage 2.3 |
| Full power ≥ 2 °C below setpoint | unverified | `onBandC`; estimator uses 0.3 | Stage 2.1/2.3 |
| `SimPhysics` defaults (PI band 1 °C, Ti 120 s, heater lag 8 s, sensor lag 5 s) | unverified | `SimPhysics` | Refit from cook 1 and Stage 2 logs |
| Meat density 1070 kg/m³ | consistent (cook 1 puck: 1.07 g/cm³) | `Foods` | — |
| Undocumented characteristics | ✓ identified (4.3) | — | Never written |

---

## 10. Workstreams

Status key: **NEW** (added after cook 1), **PARTIAL**, **CLOSED**. Each lists goal, design, tests
and done-when.

### W1. App cook-log export (before the app's first real cook)
Unchanged from the previous handoff.
- **Design:** wrap the link in `RecordingLink` in `CookerHub.connect`; write a JSON status line each
  minute; share a zip (capture + jsonl + request + plan) through a `FileProvider`. No network.
- **Core:** `CookSession.Status` → JSON.
- **Tests:** status JSON round-trip; replay a recorded `SimulatedMini` cook.
- **Done when:** a demo cook exports a zip and `cli replay LOG.zip` summarises it.

### W2. Bath calibration ingestion — PARTIAL
- **Done:** `WaterParams.evaporation` / `relativeHumidity`, and `lossAt` used by `WaterBath`,
  `SimulatedMini` and `WaterEstimator` (known E subtracted and carried).
- **Remaining:**
  - `cli fit-bath` fits UA and E over coast windows by least squares, optionally constrained by a
    measured water-level drop (`--level-drop-mm`, `--surface-cm2`), and outputs
    `--capacity --ua --heater --evap`.
  - `--events FILE` for ice runs (`ice_in,500`, `ice_out`, `freezer,-18`) to get absolute C, then
    P = (P/C)·C.
  - `BathCalorimeter`'s loss regressor uses `lossAt`.
  - Refit `SimPhysics` from the cook 1 log.
- **Tests:** synthetic `SimPhysics` logs with known C, UA, E, P and an ice event, each recovered
  within 3 %; existing suite unchanged with E = 0.
- **Done when:** the cook 1 log plus a Stage 2 run give consistent C (±3 %), and `CalorimetryStudy`
  and `SafetySweepTest` are rerun with the fitted simulator.

### W3. Heater energy from BLE — CLOSED
All 8 undocumented characteristics are identified (4.3); none carries power, duty cycle or heater
temperature. Don't pursue this on the Mini.

### W4. Plug meter — now the only route to heater energy
- **Value:** measured P every cook; holding power = bath loss; C from energy ÷ temperature rise;
  makes calorimetry work (6.4).
- **Options:**
  - **(a) Read by eye:** a non-networked meter gives wattage, offline. That's enough to fix P.
    Its energy steps of 0.01 kWh ≈ 1.4 °C of bath are too coarse for live calorimetry.
  - **(b) Logging plug on the local network** (Shelly Gen2 `Switch.GetStatus` → `aenergy.total`,
    Tasmota `Status 8`), read by the laptop CLI first.
  - **(c) In the app**, only behind a separate flavour or setting **with the owner's explicit
    approval** for the `INTERNET` permission.
- **Measure only, never switch.** Don't use a smart plug's relay to control heating:
  - cutting mains power drops the Mini's electronics, BLE link and cook state, and whether it resumes
    is untested;
  - a stuck relay or network fault leaves food uncontrolled;
  - relay cycling wears the relay and reboots the cooker.

  No hardware modification (opening the unit, heater circuitry) either.
- **Other uses of a meter:**
  - track mains voltage (P ∝ V², so P can change between cooks);
  - holding power = bath loss (continuous E/UA calibration);
  - identify the cooker's own PI controller (power vs setpoint gap), which W11's setpoint shaping
    needs;
  - **safety alarms**: setpoint above water but no power drawn means a heater fault; power while it
    should be coasting is an anomaly.
- **Tests:** a `PowerMeter` fake in `CookScenario`; the `SafetySweepTest` meter scenarios already
  exist.

### W5. Calorimetry in the app (after W4)
A Settings toggle shown only with a `PowerMeter`; session wiring; a calibration state on the cook
screen. **Done when** Stage 5.3 cooks agree with cross-section photos.

### W6. Thickness from mass and photo
Unchanged: card-scaled footprint polygon (homography), m/(ρ·A), ruler fallback, on-device.

### W7. Ice at switch time
Unchanged. **Harder in this pot:** the slow coast makes ice more valuable, but the ice-free fallback
must stay feasible.

### W8. Reference dataset (Joule model)
- **Step 1, before anything else:** find out whether the Joule app computes cook times **on the
  phone** or **on Breville's servers**. The owner supplies the APK (never via Google Play); verify
  its signature; read only.
- If local: an offline reference oracle, no server load.
- If server: whether and how much to collect is the **owner's/counsel's call**. Any collection must
  be small and rate-limited.
- **Use:** fit **nominal** parameters only (α per food, h, shape θ, Turbo behaviour); hold out 20 %.
  Slow and fast stay tied to the literature, so a reference error can't make plans less safe.
- **Acceptance:** hold-out median error ≤ 5 %, no food worse than 10 %; Baldwin and safety tests
  pass.

### W9. Per-user learning from outcomes
Unchanged: Bayesian log-α offset per food, **nominal only**. Add cook verdicts to the inputs: edge
ring (none / subtle / obvious) and centre doneness. Cook 1's verdict is the first data point.

### W10. More devices and the rename
Unchanged. Each new model gets its own driver, measured `Capabilities` (including rated power),
captures and simulator. **Assume nothing from the Mini carries over.**

### W11. Multi-stage planner (staged / ageing cooks) — NEW
- **Goal:** plan programs like 103 °F → 120 °F → finish in core, tested, replacing the scratch
  `stages.py`.
- **Design:**
  - A new `StagedRequest`: a list of stages `(targetC, holdMinutes, kind = AGEING | FINISH)`, plus the
    safety parameters `dangerZoneBudgetH` (default 3.5, hard max 4) and `finalLogReduction`
    (default 8 when any stage is below 54.4 °C).
  - Stages below 40 °C are allowed **only** here.
  - `simulateProgram(setpoint schedule)` generalises `simulate()` to N setpoint segments, with the
    same three models and the same bath.
  - **Ageing stages:** a small boost (`maxAgeingBoostC`, default 1.0) and **drop when the nominal
    centre arrives**. The hold clock starts at arrival. Fast-model peak ≤ stage + allowance.
  - **Finish stage:** existing Turbo logic (with drop-by-done or the edge cap).
  - **Constraints:**
    - slow-centre time in 4.4–54.4 °C ≤ budget;
    - final log reduction on slow ≥ `finalLogReduction`;
    - every per-stage overshoot limit.
  - Search: per stage (boost, switch) by bisection, in order. Re-plan the remaining stages from the
    live state in `CookSession` (receding horizon).
  - **Setpoint shaping (the only power control available).** The cooker's controller sets heater
    power from the setpoint–water gap:
    - well above: full power;
    - slightly above: partial power;
    - at the water: hold;
    - below: off, with the pump still mixing.

    So the planner may command short setpoint sequences instead of single steps:
    - a staged approach near the end to prevent controller overshoot (cook 1 peaked at 58.45 °C on
      a 58.1 setpoint);
    - ramps for ageing stages;
    - eventually, edge-limited trajectories (section 10, W15).

    Each write is still read back. Needs the cooker's controller identified first: `SimPhysics`
    refit (W2), ideally with meter data (W4). Power can never exceed the heater's rating, and cooling
    stays limited to coasting, ice or a water swap.
- **Tests:**
  - reproduce cook 1's program B within a few minutes using the measured bath;
  - `SafetySweepTest`-style sweep over the literature envelope for staged programs;
  - danger-zone budget and log-reduction mutations caught.
- **Done when:** a planned 30/30 and 45/45 program agree with the scratch results (section 4.2 bath),
  and the sweep passes.

### W12. Configuration layering — NEW
- **Rated power per model:** use `Capabilities` (Mini: 800 W rated) as the default in the CLI, app
  and simulator, instead of three separate 800 W literals. The UI asks the user to confirm or
  measure.
- **Pot profile:**
  - persist E (and RH, ambient) in `BathProfile`;
  - a `WaterParams.guess` that takes the water surface area (pot diameter) and scales evaporation
    by area: cook 1 gives ≈ 106 W/(kPa·m²) as a *prior*, not a constant;
  - per-pot learning via W2.
- **Hold offset:** if more logs confirm a per-unit offset, store it per device, not per model.
- **Tests:** defaults come from capabilities; `BathProfile` round-trips E; the guess scales with area.

### W13. Edge doneness and drop-by-done in the app — NEW
- Wizard options: "Even doneness (slower)" maps to `dropByDone`; an "Edge ring" slider maps to
  `maxEdgeExcessCMin`. The plan card shows edge excess alongside done and safe times.
- Pick defaults after cooks 2+ correlate edge excess with the owner's ring verdicts.
- `CookSession` already respects both through the planner.

### W14. Laptop cook runner — NEW (recommended next)
- **Goal:** real cooks run the tested `CookSession` and driver from the laptop, instead of bash
  scripts and manual monitoring.
- **Design:**
  - a Kotlin `BluezGattLink` (shelling out to `busctl`/`bluetoothctl` as `mini_spike.py` does, or a
    D-Bus library if acceptable);
  - `cli cook --plan … --mac …` runs the session, records a `RecordingLink` capture and a status
    log, and prints prompts ("put the food in", "safe to eat") with a terminal bell.
- **Safety:** the same driver rules (read-back, repeated stop); Ctrl-C asks before stopping the cooker.
- **Tests:** the runner against `SimulatedMini` through the same link interface; a replay of cook 1's
  capture.

### W15. Poultry and ground-meat food types — NEW (from cook 3)
- `Foods` has no turkey or ground-meat entry; cook 3 used chicken.
- Ground meat's diffusivity varies with fat and packing; it needs a literature range like the others.
- Consider the USDA FSIS poultry Salmonella table (7D, fat-dependent) next to the 6D Listeria criterion.
  At 60–63 °C the Listeria criterion is the stricter of the two, so it stays the default.

### Research directions beyond calorimetry — NEW (ranked by expected value)

The error budget (accuracy-plan.md Part 1) is dominated by **thickness (±10 %, so ±20 % time)** and
**α (±16 %)**. These attack the biggest terms first. All stay probe-free and opt-in, with safety
still judged on the slow model.

#### W15. Edge-limited optimal control (speed and evenness)
- **Idea:** the two-stage Turbo is not optimal under an edge constraint. Optimal-control theory says
  the fastest program, under a cap on how hot the outer layer may get, rides that cap: heat at full
  power until the 2 mm layer reaches its allowed temperature, then steer the bath so the layer stays
  exactly at the limit while the centre rises, then coast.
- **Needs:** setpoint shaping (W11) and an identified cooker controller (W2/W4).
- **Expect:** a faster done time for the same edge excess, or less ring for the same time.
- **Tests:** as W11, plus a comparison against the two-stage optimum on the same constraints.

#### W19. Linux desktop app (started 2026-11-30)

- `desktop/` is a Compose Desktop app: `./gradlew :desktop:run`. It compiles the same `shared/src/main/kotlin` folder as `:app` (CookerHub, Screens, Chart, Prefs), so a cook behaves identically on both. Platform differences sit behind `openjoule.app.Platform` (`AndroidPlatform`, `DesktopPlatform`).
- Bluetooth: `desktop/.../Bluez.kt` drives BlueZ through `busctl`/`bluetoothctl` subprocesses, like `tools/spike/mini_spike.py`. No D-Bus library, nothing Chromium. Settings live in `~/.config/openjoule/prefs.properties`.
- Android prefs moved to the SharedPreferences file `openjoule2` (JSON strings). Saved bath and wizard values from older builds are not migrated.
- Read-only hardware check: `OJ_HW_ADDRESS=<mac> ./gradlew :desktop:test --tests '*HardwareCheck*' --rerun`. First try (2026-11-30): BlueZ reached, cooker not responding (off or held by the phone). A real cook on desktop has not been run yet.
- Not yet on desktop: desktop notifications (alarms show in the window only). Closing the window mid-cook asks first, because nothing turns a Turbo setpoint down once it's closed.
- The web app is tabled by the owner.

#### W16. Better geometry (attacks the largest error)
- W6 (card-scaled footprint) first.
- Then optional phone 3D: two photos from known angles, or a depth sensor if the owner's phone has
  one. Get a real shape, and solve it with a 2-D (axisymmetric) or 3-D thermal model instead of the
  1-D slab/brick fit. A round 3 cm puck heats measurably faster than a slab.
- **Acceptance:** shape-solver agreement with analytic solutions; cook verdicts improve.
- **Implementation plan (2026-11-29): `docs/w16-fast-shape-planner.md`.** It covers exact planner
  speed-ups (golden-tested), 3-D voxel reference solver, offline cut templates (chicken breast,
  drumstick) turned into conservative β tables, an `Irregular` slab fallback with no Turbo, and
  3-D shape safety tests. Written for Sonnet to implement; not started.

#### W17. Active identification and known-object calibration (needs W4)
- **Known-object h calibration:** with a meter, drop a sealed object of known heat capacity and
  geometry (e.g. a 500 mL water bottle from the fridge) into the bath and fit its heat uptake over
  time. That gives the **effective h for this pot and pump position**, the h half of the α–h
  uncertainty, with no probe in food.
- **Active perturbation:** small planned setpoint steps during a cook (within all limits). The
  timing of the food's heat uptake identifies L²/α, which separates thickness from α better than
  passive calorimetry (which sees only about half of a thickness error). Simulate identifiability
  in `CalorimetryStudy` **before** building anything (lesson: the heater-off pulser).

#### W18. Fusion and learning
- One posterior per cook, combining:
  - the literature prior;
  - the reference-data fit (W8);
  - the measured geometry (W16);
  - calorimetry and perturbation (W4/W17);
  - the user's past verdicts (W9).
- Still **nominal only**; slow and fast stay tied to the literature unless evidence widens them.

**The floor:** without a measurement inside the food, residual uncertainty about each piece remains.
These tricks narrow the bracket; they never replace the slow model for safety.

---

## 11. Dependencies, order and experiments

```
Cook 2 (drop-at-done) ─► W13 defaults
W14 (laptop runner) ─► all further real cooks
W11 (multi-stage) ──► next staged/ageing cook
W12 + W1 ───────────► app's first real cook
W2 (fit E, ice) ────► refit SimPhysics ─► rerun study + sweep
W4 (plug meter) ────► W5 (calorimetry in app), W17 (known-object h, perturbation)
W2 + W4 + W11 ──────► W15 (edge-limited control)
W6 ─────────────────► W16 (3-D geometry)          W8/W9/W16/W17 ─► W18 (fusion)
W8 step 1 (local vs server) ─► decision ─► W8 fit ─► W9
```

**Experiment queue** (owner's hardware; standard commands only):

| # | Experiment | Purpose | Record |
|---|---|---|---|
| E1 | **Cook 2:** same cut (142 g, 30 mm puck, tenderized), `--drop-at-done`, measured bath, 133 °F | Does the ring fade as predicted (edge excess 322 → ~33)? | **Done 2026-10-06:** ring essentially gone ("practically no gradient"); room 20–22 °C; ~1 cm water drop (fit predicted 11 mm); no photo |
| E2 | Same cut, `--edge-cap 120` | Map edge excess to visible ring | as E1 |
| E3 | Pot weight (listing or a scale) **or** plug-meter wattage at full power | Pin P to ±1 % | value |
| E4 | Stage 2 bath run with the frozen 500 mL bottle (ice test) | Absolute C, then P | log + events |
| E5 | 2 h hold at 58 °C, water level before and after, room temp and humidity | Separate E from UA cleanly | log + mm |
| E6 | Staged cook with W11 (ageing boost ≤ 1 °C, drop at arrival) | Enzyme-friendly staging | as E1 |
| E7 | **Cook 3:** 3 ground turkey patties, 63 °C, Turbo, drop-at-done | First poultry and ground-meat cook | **Done 2026-10-21:** "juicy and tender, no pink", lots of purge, slightly tough (hard-pressed in a mould; ~3 h hold); food in early, float, power cut; safe 12:00 |

**Cook hygiene learned from cook 1, and free physics:**
- Keep bags fully exposed on both faces: no stacking, not touching each other or the walls. h
  depends on circulation, and blocked areas heat slowly (a candidate cause of one-sided overcooking).
- Press out all the air. Air pockets insulate the meat and lower the effective h.
- Measure thickness at the thickest point, gently, without squashing. Thickness error dominates the
  error budget.
- Clip the bag away from the cooker and pot wall.
- Dry the surface well; consider 60 s in ice water before searing.
- Sear hot and short (the owner's burner is weak).
- Eat staged or tenderized cooks immediately.
- **Pack ground-meat patties gently.** Cook 3's hard-pressed patties were slightly tough and purged a lot.
- **Weigh down ground-meat bags** (cook 3 floated). Check that the bag stays fully under before leaving it.
- **Confirm when the food goes in**, and whether it's in during the preheat, before planning (cook 3).

---

## 12. Decisions and owner Q&A (2026-10-05/06)

The reasoning behind decisions, so nobody re-litigates them without new evidence.

| Question | Answer and decision |
|---|---|
| Is the setpoint really always °C? (the owner typed °F in the Anova app) | Yes: four hold/heat tests, the 58.33 = 137 °F reading, and Anova's own code (`startCook` sends `.celsius`). The driver never converts. |
| What are the dangers of writing to the 8 undocumented characteristics? | Identified (4.3). Not firmware update; the risks are Wi-Fi reconfiguration, account re-linking, setup state. Writing needs the owner's written approval, every time. |
| Where does the snoop log go? Why was it missing? | The TCL phone omits it from bug reports and deletes it when Bluetooth restarts. The in-memory summary still had the essentials. The Pixel likely includes the full file. Not needed now. |
| Can APKPure APKs be trusted? | Treated as untrusted: read-only, v2 signatures verified locally, characteristic tables matched the real cooker. Never contact Google Play. |
| Is a raw tenderized steak OK in the fridge overnight? | Yes: sealed, ≤ 4 °C / 40 °F, within its use-by. Use the stricter ground-beef guideline: cook within 1–2 days of purchase. Cooked leftovers: chill within 2 h, keep 3–4 days. Staged or tenderized sous vide cooks: eat immediately. |
| Why the ~3 °F ring on all faces? | Most likely the Turbo trade-off. Pasteurization was the bottleneck, so the bath held 58.1 °C (inside the 137 °F allowance) for 2.5 h; edge excess 322 °C·min. Not the sear (gentle, and the sides weren't seared) and not a contact hot spot (it was on every face). Tested by cook 2 (E1). |
| Shouldn't Turbo drop once the centre is at temperature? | Yes, that's the intent. `dropByDone` / `--drop-at-done` now enforces it. Without it, a pasteurization-limited plan legitimately stays high. |
| Are we hardcoding anything we shouldn't? | No measured value is in the code. Fix the 800 W literals (take them from `Capabilities`), store E per pot, scale the evaporation prior by surface area (W12). Everything measured is one Mini in one pot. |
| How much would a plug meter improve things? | Measured P every cook (voltage-aware), holding power = loss, C from energy, and **calorimetry starts working** (centre at done 55.2–57.2 → 55.5–56.4 °C in the study). Read by eye it fixes P only; logging is needed for calorimetry. Network use stays out of the app without approval (W4). |
| Can we control power dynamically? | **Not by switching the plug** (state loss, unsafe, wear). Yes **through setpoint shaping**: the setpoint–water gap sets the heater power. Power can't exceed the rating; cooling is coasting only (W11, W15). |
| Should staged-cook peaks and drops be computed beforehand? | Yes, in the core (W11), with re-planning against measured water. Ageing stages: small boost (≤ 1 °C), drop when the centre arrives, then start the hold clock. Finish: Turbo with drop-by-done or an edge cap. |
| How much longer can the 103 / 120 °F holds be? | Set by the danger-zone budget (8.5): 30/30 comfortable (2.8 h), **45/45 the maximum on tenderized meat (~3.3 h)**, 60/60 too close (~3.8 h). Recompute with W11 and the measured bath. Thinner or intact cuts allow more. |
| Should we collect thousands of Joule calculations? | Valuable for the **nominal** model (per-cut done times), not for safety. Step 1: is the computation local or server-side? Collection decisions are the owner's/counsel's (W8). |
| What beats calorimetry? | Ranked: better geometry (W16), edge-limited optimal control (W15), known-object h calibration and active identification (W17), fusion of all sources (W18). Without in-food measurement the slow model still decides "safe". |
| What would a Joule have that we don't? | Probably measured heater power and a large probe-tested database (an informed guess about a closed product). The meter (W4) and reference data (W8) close most of it. Real geometry, edge-limited control and explicit conservative safety maths could go beyond it. |

---

## 13. Lessons

**From the simulation sessions:**
- **Study before building control logic.** The heater-off pulser was built, then shown useless by
  `CalorimetryStudy`.
- **Profile the statistics, not only the code**: grid spacing, independent-window fits, zero-noise
  holds.
- **Recheck conclusions after fixing an estimator.**
- **Test that a feature does something**, not only that nothing breaks.
- **Read Gradle results from the XML.**

**From the first hardware day and cook 1:**
- **Vendor documentation was wrong in four places** (field names, units, timer, stop). Treat every
  documented fact as unverified until hardware confirms it.
- **Never trust a command; read it back.** Silent ignores (out-of-range setpoints, occasional
  stops) were the most dangerous findings.
- **The °F bug would have stranded a Turbo bath hot.** Unit handling is a safety issue.
- **Don't conclude from a handful of readings.** "0.01 °C resolution" came from too few samples; the
  full log showed 0.1 °C.
- **Small test fixtures catch big config mistakes.** A broad `captures/` ignore rule would have kept
  the real-device fixture out of git and broken CI.
- **An uncovered bath is evaporation-dominated.** Linear-loss models mispredict coasting by about 3×.
- **The Turbo allowance is a doneness trade-off the user feels.** Report edge excess, not only the
  gray band.
- **Pasteurization-limited plans behave differently from doneness-limited ones.** Check which
  constraint binds before explaining a plan.
- **Re-plan against measured data mid-cook.** It turned a model error (cooling 3× slower) into a
  confirmed plan instead of a surprise.
- **Tools on modern Linux break in small ways.** BlueZ ends discovery when its client exits; systemd
  257 `busctl` JSON fails on integer-keyed dicts; `pkill -f` can match its own shell.
- **Phones differ:** the TCL left the snoop file out of bug reports and deleted the log on a
  Bluetooth restart; the in-memory summary still had the essentials.
- **Communicate explicitly with a remote owner.** Ask them to go and look; never assume.

**From cook 3 (2026-10-21):**
- **Monitors must fail closed.** The first watcher parsed an empty reading as "not low" and stayed silent
  through a power cut. A missing reading, a non-`cook` state and a stale log are all alarms.
- **Ask about the physical state before planning:** where the food is, how much water, frozen or not, how
  it's bagged and weighted. Each of these changed cook 3's plan after it started.
- **Partial exposure voids credit.** With an unknown float duration, the only defensible model is a cold
  restart from re-submersion.
- **Separate the conservative assumption from the overcautious one.** The 12:15 call assumed an air gap that
  the owner had already removed; asking about it brought the call to 11:10. State each assumption so the owner
  can correct it.
- **`pkill -f` matched its own shell again** (stopping the logger). Use the background task's own stop, or
  `pgrep` with an exact pattern first.

---

## 14. File index

| Path | What |
|---|---|
| `core/src/main/kotlin/openjoule/protocol/mini/MiniDriver.kt` | Driver: °C, `mode`, timer, read-back, repeated stop, capabilities |
| `core/src/main/kotlin/openjoule/protocol/mini/MiniProtocol.kt` | UUIDs, codec, commands |
| `core/src/main/kotlin/openjoule/protocol/sim/SimulatedMini.kt` | Simulator in the real format + `SimPhysics` |
| `core/src/main/kotlin/openjoule/thermal/Water.kt` | `WaterParams` (evaporation, `lossAt`), `WaterBath` |
| `core/src/main/kotlin/openjoule/thermal/WaterEstimator.kt` | Online bath identification |
| `core/src/main/kotlin/openjoule/thermal/FoodSolver.kt` | Solver, `temperatureAtDepth`, band depth |
| `core/src/main/kotlin/openjoule/planner/CookRequest.kt` | Request incl. edge cap and drop-by-done |
| `core/src/main/kotlin/openjoule/planner/CookSimulation.kt` | `FoodModels`, `CookState`, `simulate`, `Outcome` |
| `core/src/main/kotlin/openjoule/planner/TurboPlanner.kt` | Planner and `replanSwitch` |
| `core/src/main/kotlin/openjoule/planner/CookSession.kt` | Closed loop |
| `core/src/main/kotlin/openjoule/thermal/Calorimetry.kt` | `BathCalorimeter` |
| `core/src/main/kotlin/openjoule/planner/Calibration.kt` | One-way calibration |
| `core/src/test/resources/captures/mini-fw010000-timer-2026-10-05.capture` | Real-device replay fixture |
| `core/src/test/kotlin/openjoule/planner/SafetySweepTest.kt` | Safety invariants |
| `core/src/test/kotlin/openjoule/planner/CookScenario.kt` | End-to-end harness |
| `cli/src/main/kotlin/openjoule/cli/Main.kt` | `plan` and `fit-bath` |
| `shared/src/main/kotlin/openjoule/app/` | Shared by Android and desktop: `Platform`, `CookerHub`, `store/Prefs`, `ui/Screens`, `ui/Chart` |
| `app/src/main/kotlin/openjoule/app/AndroidPlatform.kt` | Android storage, BLE, foreground service |
| `desktop/src/main/kotlin/openjoule/desktop/Main.kt` | Desktop window, `DesktopPlatform`, `FileStore` |
| `desktop/src/main/kotlin/openjoule/desktop/Bluez.kt` | `BluezGattLink`, `scanBluez` (busctl/bluetoothctl) |
| `docs/w16-fast-shape-planner.md` | W16 implementation plan and precompute findings |
| `core/src/test/kotlin/openjoule/thermal/ShapeTableGenerator.kt` | Offline 3-D shape precompute (`-Dgenerate=shape-tables`) |
| `core/src/test/resources/shape-data/` | Precompute output: bricks.csv, templates.csv, summary.txt |
| `tools/spike/mini_spike.py` | Laptop BLE tool (safety-gated) |
| `tools/spike/btsnoop_att.py` | Snoop and bug-report decoder |
| `tools/spike/s1-gatt-2026-10-05.json` | GATT table (value handles) |
| `tools/spike/runs/` | Stage 1 logs; cooks 1–3 and the vanilla infusion: logs, captures, plans, programs, notes |
| `tools/spike/runs/cook3-sims/` | Cook 3 re-plan simulators (slab FD, measured water, cold restart, log reduction) |
| `docs/session-2026-10-05.md` | The full record of 2026-10-05 |
| `docs/protocols/mini.md` | Protocol and Findings |

---

## 15. Glossary

| Term | Meaning |
|---|---|
| α | Thermal diffusivity of the food, m²/s |
| h | Surface heat-transfer coefficient, W/m²·K |
| β | Shape factor: 0 slab, 1 cylinder, 2 sphere |
| C | Bath heat capacity, J/K |
| UA | Linear heat-loss coefficient, W/K (includes evaporation when E = 0) |
| E | Evaporation coefficient, W per kPa of vapour-pressure difference |
| RH | Room relative humidity, 0–1 |
| P | Heater power, W |
| Turbo | Bath raised to `high` until `switchAt`, then set to the target |
| Drop by done | Turbo whose switch happens no later than the nominal centre being done |
| Guard | The fast model's limits on core overshoot and gray band |
| Gray band | Tissue whose peak exceeded target + `overTargetC` (3 °C by default) |
| Edge excess | ∫ max(0, T(2 mm deep) − target) dt on the nominal model, °C·min: the "slightly more done" ring |
| Log reduction | log10 kill of the reference pathogen (Listeria, Baldwin's criterion) at the slow centre |
| Danger zone | 4.4–54.4 °C (40–130 °F); cumulative slow-centre time is budgeted in staged cooks |
| Ageing stage | A low-temperature hold (e.g. 103 °F, 120 °F) for enzyme tenderising before the finish |
| IDENTIFY | The Mini's beep-and-flash characteristic (`59cff486`) |
| `s`, gain `g` | Calorimetry α multiplier and gain |
| Phase 0 / Stage N | Hardware checklist (protocols/mini.md) / runbook step (accuracy-plan.md Part 2) |
