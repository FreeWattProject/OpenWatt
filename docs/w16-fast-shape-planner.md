# W16: Fast planner and 3-D cut templates

*Design doc. After approval, save a copy to `docs/w16-fast-shape-planner.md` and add a W16 entry to `docs/HANDOFF.md` §10. The implementer is Sonnet; every step lists its files, its signatures and how it is checked.*

## Context

The owner wants OpenJoule's cook-time maths to be **as fast as possible on every device** and **never unsafe**. They also want **real 3-D shapes** for cuts that aren't slabs or tubes (chicken breast, drumstick). A flat slab suits a burger; it is wrong for a drum or a breast.

What exists today (read before starting):
- `core/src/main/kotlin/openjoule/thermal/FoodSolver.kt` is a 1-D Crank–Nicolson solver with shape factor β (0 = slab, 1 = cylinder, 2 = sphere).
- `thermal/Shape.kt`: `FoodShape` (Slab, Cylinder, Sphere, Brick, `fromWeight`) and `ShapeFit.betaForBrick`. `betaForBrick` fits the β whose 1-D centre curve matches the **exact 3-D brick** (`Analytic.brickCenter`) at θ = 0.5 (CONSERVATIVE) or θ = 0.02 (LATE). **Steaks already use this 3-D brick** (`steak` = `fromWeight`). That is the precedent this design generalises.
- `planner/CookSimulation.kt`: `FoodModels.of` builds three models. **slow** (α_min, h = 95, CONSERVATIVE) decides "safe". **nominal** decides "done". **fast** (α_max, h = 155, LATE) is the overshoot guard. `simulate()` runs one program.
- `planner/TurboPlanner.kt`: for each `high` (0.5 °C steps), it bisects the switch time with `simulate()` (~12 full simulations per `high`, ~20–30 values of `high`).
- `planner/CookSession.kt`: the **runtime "safe" verdict** is the slow `FoodSolver`, driven by **measured** water (`o.lethality.done`). This design never changes it.

Measured today (cold JVM, CLI `planned in`): steak 681 ms, steak + pasteurize 909 ms, slab 429 ms. The shape fit (`betaForBrick`) costs about 250 ms of the steak number. The rest is the Turbo search.

Owner decisions: (1) JVM + Android only for now; keep `thermal/` and `planner/` portable (no `java.*`). (2) The safety model should be shape-aware (3-D templates), with the slab only for unknown shapes. (3) **Never install any Android SDK, emulator, adb or browser binary on this machine. The `:app` module is built only by GitHub Actions.** App changes are written blind, kept minimal and checked by CI after the owner pushes. **Commit only when the owner asks.**

## Safety rules for every phase (non-negotiable)

1. **The runtime verdict stays exact.** `CookSession` DONE and lethality keep coming from `FoodSolver` + `LethalityAccumulator` on measured water. Don't touch that logic.
2. **Speed-ups to the planner are exact.** Phase 1 changes must reproduce today's plans. The golden test (Phase 0) is the referee. If it fails, find the cause; never loosen the tolerance.
3. **Every approximation leans the safe way.** Table values for slow/nominal are rounded so they heat **slower** than the exact fit (smaller β). Values for the fast guard are rounded so they heat **faster** (larger β). A test enforces this.
4. **`Double` only** in `thermal/` and `planner/`. No `Float`, no fast-exp tricks, no reciprocal-multiply in place of a division (that changes rounding and breaks rule 2).
5. Keep `SafetySweepTest` green. Mutation-check new rules (HANDOFF §7.3).
6. Out of range means fall back: a shape outside a table's range becomes `Irregular` (slab, no Turbo). It never extrapolates.

## What we precompute (and why it is little)

Heating time depends on shape **proportions** and the Biot number Bi = h·(T/2)/k, not on actual size. So each table is small and dimensionless. The generator (`core/src/test/kotlin/openjoule/thermal/ShapeTableGenerator.kt`, `-Dgenerate=shape-tables`) writes `core/src/test/resources/shape-data/`:

| Item | Axes | Size | Status |
|---|---|---|---|
| 1-D reference curves: time to θ ∈ {0.5, 0.3, 0.2, 0.1, 0.05, 0.02} for β on a 0.005 grid | 21 Bi × 401 β | in memory only | done (2026-11-29) |
| `bricks.csv`: cons (θ = 0.5, floor) and late (θ = 0.02, ceil) β, plus smooth β for checks | 13 Bi × 33 q × 33 p | 14 157 rows | done |
| `templates.csv`: per cut × variant × aspect × Bi, coldest-point times, per-θ β, cons = min over θ (floor), late = max over θ (ceil), volume/T³ | 4 cuts × 4 variants × 6 a × 8 Bi | 768 rows | done |
| Per-cell max interpolation error (to allow "interpolate − margin") | as the tables | — | later; v1 uses slowest-corner lookup |
| Modal numbers (2–4 slowest heating rates and weights per shape) for any bath history | per cut × a × Bi | — | later phase; only if ShapeSafetyTest shows 1-D β isn't enough |

The β fit uses a grid of 1-D curves instead of bisection. **cons** = the largest grid β that heats no faster than the 3-D body; **late** = the smallest that heats no slower. So rounding is safe by construction, and the whole run takes minutes.

Cuts in v1: **breast** (taper × width), **drumstick** (shank width × bone as meat/insulator), **ribeye** (width × fat cap as meat/insulator), **T-bone** (width × bone as meat/insulator). Geometry is in the generator (one function per cut). Steaks gain least, because flat pieces are nearly slabs; compact cuts gain most.

## Shape ladder, input and interpolation rules

- **Ladder of nested bounds.** With a steady bath, a piece that fits inside shape S heats at least as fast as S, so S's safe time holds for the piece. The slab at the thickest point is the top rung; the cut templates are tighter rungs. A piece gets the tightest rung it fits inside, and every new cut only tightens bounds for pieces that look like it. For time-varying baths (Turbo) this is **not proven**: a template gets Turbo only after ShapeSafetyTest passes for it.
- **Input for normal people:** pick the cut from pictures, then enter weight and thickest point. Optionally choose one of 3 outlines (long and thin / typical / short and fat), which picks the variant axis. W6's card photo can do this automatically later. Spend the interface's effort on **thickness**: ±10 % thickness is ±20 % time, while shape detail is a few %.
- **Interpolation:**
  - Never plain-interpolate a safety time.
  - v1 lookup: take the slowest corner of the cell (cons) or the fastest corner (late). This is valid where β is monotone along each axis, which ShapeTableTest checks.
  - Later option: interpolate, then subtract the cell's stored maximum error.
  - Never extrapolate: outside the grid the piece is `Irregular` (slab, no Turbo).
- **Variants:** cons takes the minimum over a cut's variants (bone and fat modelled both ways). The outline picker may narrow the set of variants, but must never pick one that heats faster than the outline shown.

---

## Phase 0: Benchmark and golden baseline (before changing any code)

**0.1 Forward a new system property.** In `core/build.gradle.kts`, add `"generate"` to the list in `for (k in listOf("study", "only", "truths", "food"))`.

**0.2 `core/src/test/kotlin/openjoule/planner/PlannerBenchmark.kt`.** Pattern: `CalorimetryStudy`. It runs only when `System.getProperty("study") == "bench"`.
- Uses the shared case list `GoldenCases.plans` (0.3).
- For each case: 3 warm-up runs, then 10 timed runs (`System.nanoTime`). Print the median for `FoodModels.of(request)`, `TurboPlanner().plan(...)` and one `replanSwitch` call.
- Run: `./gradlew :core:test --tests '*PlannerBenchmark*' -Dstudy=bench`. Paste the baseline table into the design doc under "Results".

**0.3 `core/src/test/kotlin/openjoule/planner/GoldenPlansTest.kt` plus `GoldenCases` (same file).**
- Two baths:
  - `A = WaterParams.guess(5.0, 800.0)`;
  - `B = WaterParams.guess(6.0, 850.0).copy(heatCapacity = 26000.0, lossCoefficient = 0.35, evaporation = 4.6, ambient = 21.0, relativeHumidity = 0.5)` (the owner's pot).
- Cases, about 30:
  - beef `fromWeight` 20 mm/250 g, 30/400 and 45/1000; `Slab(0.03)`; `Cylinder(0.04)`; `Sphere(0.05)`. Each × target {56, 62} × pasteurize {no, LISTERIA_6D}, on bath A. That is 24 cases.
  - Bath B: beef 30/142 at 56.1, pasteurize, `--guard 2.2 --overshoot 2.2` equivalents, with and without `maxEdgeExcessCMin = 120.0` and `dropByDone = true`. That is 4 cases.
  - Chicken 30/250 at 62 pasteurize; fish 25/200 at 52.
- 4 replan cases. Take the Turbo plan. Advance `CookState.start(req, water, plan.highC)` by `step(10.0, plan.highC)` until t = 1200 s. Then record `planner.replanSwitch(req, state, plan.highC, plan.standard.readyAt(req)!!)`.
- Recorded fields: `highC, switchAfter, outcome.{doneAt, safeAt, bandMm, corePeak, guardBandMm, guardCorePeak, maxWater, edgeExcessCMin, edgePeak}, standard.{doneAt, safeAt}, trajectory.size`, and the sums of `coreSlow`, `coreNominal`, `coreFast` and `water` over the trajectory. Nulls are written as `null`. Format: `"%.17g"`.
- With `-Dgenerate=golden`, the test writes `core/src/test/resources/golden/plans-v0.csv`; otherwise it compares against it. Paths are relative to the module directory, which is Gradle's test working dir.
- Comparison: equal within `1e-9 * max(1, |x|)`; nulls must match.
- Generate it **now, from unmodified code**, and keep the file forever. After Phase 3 the test calls the planner with `BetaSource.EXACT` (3.2) so it still compares like with like.

## Phase 1: Exact planner speed-ups

Each change must leave `GoldenPlansTest` passing unchanged.

**1.1 `FoodSolver.step`: reuse the tridiagonal factorisation.** After the first 4 steps, a/b/c depend only on `(dt, th)`.
- Add fields `factorDt = NaN`, `factorTh = NaN` and arrays `m` (the pivots) and `cpCached`.
- When `dt`/`th` change, fill a/b/c and compute `cp` and `m` **with exactly the expressions in `solveTridiagonal`**.
- Per step, compute only the rhs, then `dp[0] = rhs[0] / b[0]`, `dp[i] = (rhs[i] - a[i]*dp[i-1]) / m[i]`, then the back substitution.
- Keep the divisions. Leave `solveTridiagonal` in place; other callers may use it (grep first).

**1.2 `FoodSolver.mean`: cache it.** Keep `private var meanNow` and recompute it at the end of `step` and in the constructors with the same loop. `step` uses the cached value as `before`. The `copy()` constructor recomputes it.

**1.3 `simulate(..., feasibilityOnly: Boolean = false)`** in `CookSimulation.kt`. Also add `val abandoned: Boolean = false` to `Outcome`, and put `!abandoned &&` first in `feasible()`. When `feasibilityOnly`:
- (a) On its own copy, set `s.trackSlow = false`. `CookState` gets `var trackSlow = true`, and `advanceFood` skips `slow.step` and `lethality.add` when it is false. `feasible()` never reads `safeAt` or the slow model, and `foodHeatFlow` comes from nominal only.
- (b) After each step, stop with `abandoned = true` as soon as any **monotone** limit is already broken. All use the same `+1e-9` as `feasible()`:
  - `corePeak > target + maxCoreOvershoot`;
  - `guardPeak > target + guardCoreC`;
  - `edgeCap != null && edgeExcess > edgeCap`;
  - `s.nominal.bandDepthAbove(bandAt)*1000 > maxBandMm`;
  - `s.fast.bandDepthAbove(bandAt)*1000 > maxBandMm + guardBandMm`;
  - `dropByDone && doneAt != null && switchAt > doneAt`.
- (c) The `settled` test drops the `(pasteurize == null || safeAt != null)` term. It adds `(edgeCap == null || (s.water.temperature <= target && edge <= target))`. The ideal bath then holds exactly at the target (`Water.kt` line 91), so the edge excess can't grow.
- `TurboPlanner.longestFeasibleSwitch`'s `feasible(sw)` passes `feasibilityOnly = true`. Every other call stays the same.

**1.4 Gate.** Run the benchmark. Target: warm median `plan()` at least 3× faster than the Phase 0 baseline. **Only if it misses**, do 1.5 next; skip it otherwise.
- **1.5 (conditional) Parallel `high` candidates.** Compute each candidate's `(switchAt, outcome)` independently on `Dispatchers.Default` (`runBlocking` + `async`; JVM-only is fine). Then **replay the sequential selection loop over the results in ascending `high`**, including the `ready < bestReady - 1.0` rule, so the winner is identical.

## Phase 2: 3-D reference solver (test source)

**`core/src/test/kotlin/openjoule/thermal/VoxelSolver.kt`**: explicit finite-volume heat conduction on a voxel grid. It is used by the generator (Phase 3) and the safety tests (Phase 4). It never ships.
- `enum class Cell { FOOD, WATER, INSULATOR }`. Constructor: `(nx, ny, nz, d: Double /* m */, cells: Array<Cell>, alpha, k, h, mirror: BooleanArray(3), initial: Double)`. `mirror[a]` makes the low face of axis a adiabatic, for symmetric half or quarter models. Faces off the grid otherwise count as WATER.
- Per FOOD cell, precompute up to 6 neighbours:
  - FOOD neighbour: coefficient `alpha/d²`;
  - WATER face: `alpha*U/(k*d)` with `U = 1/(1/h + d/(2k))`;
  - INSULATOR or mirror face: 0.
- `dt = 0.9 / max(Σ coefficients)`. That makes the scheme monotone, with a discrete maximum principle, so it never invents overshoot.
- `fun run(waterAt: (Double) -> Double, until: Double, onStep: (t: Double, temps: DoubleArray) -> Unit)` uses double-buffered arrays. Helpers:
  - `coldest()`: min over FOOD cells;
  - `hottestPeak()`: the per-cell running max;
  - `lethality(pathogen)`: per-cell trapezoid, skipped below 50 °C, as in `LethalityAccumulator`.
- `VoxelSolverTest`:
  - (i) a 1×1×N column with mirror x, y matches `Analytic.slabCenter` within 0.15 °C (60 °C bath, 5 °C start);
  - (ii) an octant box 20×30×50 mm with 1 mm cells matches `Analytic.brickCenter` within 0.2 °C;
  - (iii) β fitted from voxel curves (3.3) for 3 boxes matches `ShapeFit.betaForBrick` within 0.04;
  - (iv) halving `d` changes the time-to-θ = 0.1 by less than 2 %.

## Phase 3: Shape tables (offline 3-D, on-device lookup)

The idea: 3-D physics runs **once, offline**, per cut template. The device keeps the fast 1-D solver with a table-looked-up β. The planner, session and calibration code stay the same.

**3.1 New shapes** (`Shape.kt`):
```kotlin
/** A known cut. [thickness] = thickest point (gap between two flat plates pressing it). */
data class Template(val template: ShapeTemplate, override val thickness: Double, val massKg: Double) : FoodShape
/** Nothing describes it: slab bound at the thickest point, and the planner refuses Turbo. */
data class Irregular(override val thickness: Double) : FoodShape
```
`enum class ShapeTemplate(val id: String, val displayName: String)` contains `BREAST("breast", "Chicken breast (boneless)")` and `DRUMSTICK("drumstick", "Drumstick (bone-in)")`. Steaks stay on `Brick`/`fromWeight`, which is already exact 3-D.

**3.2 `BetaSource { EXACT, TABLE }`.** Add a parameter `betaSource: BetaSource = TABLE` to `ShapeFit.modelFor`, `FoodModels.of(request, betaSource)` and the `TurboPlanner(..., betaSource)` constructor, and thread it through. Mapping in `modelFor`:
- `Brick`: TABLE uses the brick table. EXACT, or Bi outside the table range, uses `betaForBrick` (today's code).
- `Template`: compute the aspect `a` from the mass (3.4) and look up β. If `a` or Bi is out of range, treat the piece as `Irregular`. EXACT is not available for templates (it's offline-only); use TABLE.
- `Irregular`: CONSERVATIVE β = 0.0 (slab); LATE β = 2.0 (sphere).
- Slab, Cylinder and Sphere stay as they are.

Also:
- In `TurboPlanner.plan`, return the standard plan right after computing it when `request.shape is FoodShape.Irregular`.
- `GoldenPlansTest` uses `TurboPlanner(betaSource = EXACT)`.
- `CookScenario`/`TurboPlannerTest` truths call `modelFor(..., betaSource = EXACT)`, so truths stay exact.

**3.3 Generator:** `core/src/test/kotlin/openjoule/thermal/ShapeTableGenerator.kt`. It runs with `-Dgenerate=shape-tables` and writes `core/src/main/kotlin/openjoule/thermal/ShapeTables.kt`. Run the solves in parallel with `parallelStream`; expect about 10–30 min on the laptop.

First refactor: pull the bisection on β out of `betaForBrick` into `internal fun ShapeFit.betaMatchingTime(targetTime, half, alpha, h, k, theta): Double`. `betaForBrick` calls it, so its results are bit-identical and the golden test still passes.

- **Brick table.** Axes:
  - Bi = `H_NOMINAL*(x/2)/k`: 13 log-spaced points over [0.25, 25];
  - q = x/y ∈ [0, 1] and p = x/z ∈ [0, 1]: 33 points each. Compute p ≤ q and mirror, because β(q, p) = β(p, q).
  - Values: `betaForBrick(doubleArrayOf(x, x/q, x/p), 1.25e-7, H_NOMINAL, 0.48, θ)` with x = 2·Bi·0.48/H_NOMINAL. Use ∞ when q or p is 0.
- **Template tables.** Axes: Bi as 8 points {0.5, 1, 2, 3, 5, 8, 12, 18}; aspect `a` as 6 points over the template's range.
  - For each template variant, voxelise at T = 0.03 m with about 16 cells across the thickness (mirror planes per template). Take h from Bi and k = 0.48. Run water = 1, start = 0 until the coldest FOOD cell reaches θ = 0.015.
  - Record the time to θ_j for θ_j ∈ {0.5, 0.3, 0.2, 0.1, 0.05, 0.02}, interpolating linearly between steps. Fit β_j with `betaMatchingTime`.
  - **CONSERVATIVE** = min over all j and all variants (the 1-D model is never faster than any variant at any stage of heating). **LATE** = max over all j and variants.
  - Also store `v(a)` = food volume / T³ (voxel count × d³ / T³, best variant-averaged), which turns weight into aspect.
- **Encoding** (portable Kotlin, no resources):
  - β is quantised to integer 1e-4 units, **floor for CONSERVATIVE, ceil for LATE**, and written as 4 hex digits per value.
  - One `const val` string per table and calibration. Each must stay under 65 535 bytes; the brick table is about 57 KB.
  - The file header states the generator version, the grid and `H_NOMINAL`. Generated file: "do not edit".
- **Lookup** (`ShapeTables.kt` runtime half; hand-written `ShapeTable` class in `thermal/ShapeTable.kt`):
  - Parse lazily once into a `DoubleArray`.
  - Find the cell on each axis (log for Bi).
  - Return the **min over the cell's 2^dims corners** for CONSERVATIVE and the **max** for LATE. There is no interpolation, so there is no rounding toward danger.
- **Template geometry** (dimensionless, thickness T = 1; the voxel cell is FOOD if its centre is inside):
  - **BREAST.** Length L = a (range 3–8), with u = x/L.
    - Footprint ellipse width `w(u) = W·sqrt(1-(2u-1)²)`, W = 0.55·L (variants 0.45, 0.65).
    - Thickness profile t(u): 0.7 at u = 0, rising linearly to 1 at u = 0.35, then falling linearly to `taper` at u = 1 (variants 0.25, 0.45).
    - Inside if `0 ≤ z ≤ t(u)·sqrt(max(0, 1-(2y/w(u))²))`, with the flat bottom at z = 0. Mirror the y = 0 plane.
  - **DRUMSTICK.** Axis x ∈ [0, L], L = a (range 2.5–4.5), u = x/L.
    - Radius: `r(u) = 0.5·sqrt(1-((0.35-u)/0.35)²)` for u < 0.35. For u ≥ 0.35, `r(u) = 0.5·(1-(1-narrow)·(u-0.35)/0.65)` (narrow variants 0.35, 0.5).
    - Bone: a cylinder of radius 0.1 on the axis, u ∈ [0.1, 1.0], with its end exposed at u = 1. Two variants: bone as FOOD, and bone as INSULATOR.
    - Mirror y = 0 and z = 0.
  - **Adding a cut later** means adding an enum entry, a geometry function and its variants, then regenerating. No other code changes.

**3.4 Weight to aspect.** `a = v⁻¹(m/(ρ·T³))`. `v` increases monotonically in `a`, so invert it linearly between grid points. Outside the grid, treat the piece as `Irregular` (rule 6).

**3.5 `ShapeTableTest`:**
- (i) Staleness: the header constants equal the current `Convection.H_NOMINAL` and the grid constants.
- (ii) For 150 random brick points: TABLE CONSERVATIVE ≤ exact, TABLE LATE ≥ exact, and |difference| ≤ 0.05. If not, refine the grid and regenerate.
- (iii) Lookups at the table's grid points equal the generated values.
- (iv) A breast of 30 mm / 200 g and a drumstick of 45 mm / 120 g give β strictly between 0 and 2, with CONSERVATIVE < LATE.
- (v) Out-of-range inputs map to `Irregular`.
- (vi) `FoodModels.of` takes ≤ 20 µs warm on the bench.

**3.6 Surfaces.**
- CLI `Main.kt`: `--shape breast|drumstick|irregular`, using `--thickness` (thickest point) and `--weight`. Update `USAGE`.
- App (CI-only build, write minimal code):
  - `Prefs.kt` `toRequest()` maps `"breast"`, `"drumstick"` and `"irregular"`;
  - `Screens.kt` gets three more `Chips` entries ("Chicken breast", "Drumstick", "Odd shape"), plus a one-line hint: "Thickness = the thickest point".
- **Don't** install an SDK to check these; CI builds them.

## Phase 4: Shape safety tests (the evidence)

**`core/src/test/kotlin/openjoule/planner/ShapeSafetyTest.kt`.** It replays planner programs into the 3-D voxel truth. The water history comes from `simulate(..., sampleEvery = 10.0)` trajectories (linear interpolation), the same way `TurboPlannerTest.replay` works. Cases: BREAST and DRUMSTICK, every variant, 2 sizes each, with pasteurize (chicken, 62 °C), Turbo allowed, bath A.
- **Safe:** truth at α_min, h = 95. The minimum over FOOD cells of the true log reduction at `plan.outcome.safeAt` must be ≥ 6 − 0.05. Do the same for the standard program at `standard.safeAt`.
- **Guard:** truth at α_max, h = 155. The coldest-point peak must be ≤ target + `guardCoreC` + 0.05.
- **Done:** truth at nominal α, h = 110. At `doneAt`, the coldest cell must be ≥ target − `coreTolerance` − 0.3. This is a quality check, so it reports a margin.
- **Irregular:** a wedge prism and an L-shaped prism that fit between plates 30 mm apart, entered as `Irregular(0.03)`. The plan must not be Turbo, and the true log reduction at `safeAt` must be ≥ 6. Doneness at `doneAt`: coldest cell ≥ target − tolerance.
- Keep the total run under about 3 min: about 16 cells across the thickness and parallel cases. Add it to the HANDOFF §7.2 test map.

If a template fails "Safe", its CONSERVATIVE fit is wrong: add a variant or tighten the θ set, then regenerate. **Never** loosen the test. A ~4-mode 3-D reduced-order model is the upgrade path if the 1-D-β idea proves too inaccurate. It's not part of this work.

## Phase 5: Guards, docs, mutation checks

- `PortabilityTest` (core test): scan `src/main/kotlin/openjoule/{thermal,planner}`. Fail on any `import java.` or the word `Float`.
- `docs/thermal-model.md`: a new section on shapes (templates, how to measure, the slab bound, what isn't supported: hollow cavities, frozen pieces, stacked pieces counted as one piece, rolled = non-intact so pasteurize, bone-in warning). The Results table from the benchmark goes in the W16 doc.
- `docs/HANDOFF.md`: the W16 entry, the test map and the mutation count.
- Mutations (§7.3), each needing a named failing test:
  1. table CONSERVATIVE uses max;
  2. quantisation ceil↔floor;
  3. abort check ignores the guard band;
  4. feasibility `settled` drops the edge condition (golden, case with edge cap);
  5. Irregular allows Turbo;
  6. template CONSERVATIVE uses the θ = 0.5 β only (ShapeSafetyTest or ShapeTableTest);
  7. `trackSlow=false` leaks into a full simulation (golden `safeAt`).

## Verification (end to end)

```bash
./gradlew :core:test :cli:installDist          # all tests incl. Golden, Voxel, ShapeTable, ShapeSafety, SafetySweep
./gradlew :core:test --tests '*PlannerBenchmark*' -Dstudy=bench
cli/build/install/cli/bin/cli plan --food chicken --shape breast --thickness 30 --weight 220 --target 62 --pasteurize
cli/build/install/cli/bin/cli plan --food chicken --shape drumstick --thickness 40 --weight 120 --target 74 --pasteurize
cli/build/install/cli/bin/cli plan --shape irregular --thickness 30 --target 56 --pasteurize   # must say no Turbo
```
Then, when the owner asks, push and let CI build the APK. Never build it locally.

## Explicitly not doing

- Closed-form or preview tables for whole plans: the app plans on a button press, and after Phases 1 and 3 that is milliseconds.
- On-device 3-D solves, Kotlin Multiplatform (deferred), photo shape estimation (W6, can later supply the aspect).
- Thigh, fish fillet and roast templates (the mechanism supports them; add later).

**Already done (2026-11-29):** the precompute itself (generator plus CSVs, see "What we precompute"). The generator's brick and template code paths replace the bisection-based generator described in 3.3. Run time is 2.7 min on 12 cores. `summary.txt` holds the checks.

Findings and the encoder rules they set:
- **Bricks match the exact fit.** At Bi 1.16 / 2.50 / 5.39, `betaForBrick` gives 1.3995 / 0.2814 / 0.0001 and the table's cons gives 1.395 / 0.280 / 0.000, so the table is never above the exact value.
- **The voxel solver is slightly fast.** On a 2:3:5 box at Bi 2, it gives β = 0.3198 at 16 cells and 0.3166 at 24, against 0.3141 exact. **Encoder rule:** template cons = table value − 0.01, floored at 0.
- **cons = NaN means "no slower than a slab".** The worst case is time/slab-time ≤ 1.00001 for bricks and ≤ 1.0004 for templates (near-slab ribeye and T-bone at large aspect), which is numerical noise. A piece can't be slower than the slab it fits in, so **encode NaN cons as 0** (slab).
- **Drumsticks heat up to 23 % faster than a ball of the same thickness** when the bone blocks heat (the meat is a thick tube). Late is then NaN: no β ≤ 2 is fast enough for the guard. **v1: drumsticks get no Turbo** (standard cook, safe time from cons). The upgrade is a fast model with a reduced R; slab/ball time ratios are in the CSV columns `ball05` and `ball002`.

Phase 3's remaining work is to encode the CSVs into `ShapeTables.kt` (aggregate variants: min cons, max late; v = mean vol) and to add the ribeye and T-bone templates alongside breast and drumstick.
