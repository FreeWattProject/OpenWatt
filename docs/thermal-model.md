# Thermal model and Turbo planner

## Sources

- **US12144454B2** "Cooking device" (ChefSteps / Breville; Baldwin, Klonoff, Young; priority
  2018-08-29; parent US11213158B2). It describes the method:
  - a 1-D food heat equation with shape factor β (Eq. 2–4)
  - a lumped water energy balance fitted online (Eq. 1)
  - a search over setpoint and heater-on time, constrained by core temperature and an
    "acceptable temperature gradient"
- **Baldwin, D. E., "Sous Vide Cooking: A Review", IJGFS 2012** (preprint at douglasbaldwin.com).
  It provides:
  - the same model with numerical values: α ranges per food (Table A.4), h = 95–155 W/m²·K, and
    β for common shapes
  - heating times (Table 1) and pasteurization times (Table 2) computed with that model

## Food (core/thermal)

```
τ_t = α (τ_rr + β/r τ_r),  τ_r(0)=0,  k τ_r(R) = h (T_water − τ(R))
```

- `FoodSolver` is a finite-volume Crank–Nicolson solver on r^β-weighted control volumes. It is
  exactly conservative and handles r = 0 for any β, and starts with a few backward-Euler steps.
- It is validated against the analytic series solutions for slab and sphere (< 0.1 °C) and against
  energy conservation.

**Shape:**
- `ShapeFit.betaForBrick` finds the β whose centre curve matches the exact 3-D brick solution
  (product of three slab series) at a reference temperature θ.
- Matched at θ = 0.5, it reproduces Baldwin's values: cube 1.21 (his 1.25), square cylinder 0.70
  (0.70), 2:3:5 brick 0.32 (0.28).
- Matched at θ = 0.02 it gives larger β, because the far faces of a brick only contribute late.
- We use θ = 0.5 for doneness and safety, which is conservative, and θ = 0.02 for the overcook
  guard.

**Reproducing Baldwin's tables** (`BaldwinTablesTest`):
- Table 1, heating times: within 15 % across slab, cylinder-like and sphere-like columns. The
  columns correspond to β = 0, 0.70 and 1.25.
- Table 2, pasteurization: within −5 %/+15 %, never claims "safe" early. At 25–30 mm the model is
  up to 12 % slower than the table, i.e. conservative.

## Water

`C dT/dt = u·P − UA (T − T_amb) − F_food`, with an ideal controller: full power below the setpoint,
hold at the setpoint, coast above it.

The patent fits this from measured heater power. The Mini doesn't report power, so
`WaterEstimator` uses only the regimes where power is known anyway:
- heating towards a distant setpoint: u = 1
- coasting with the heater off: u = 0

It integrates each 60 s window into a regression that is linear in [P/C, UA/C] and solves it by
recursive least squares from a prior. `cli fit-bath` does the same offline from a spike log.

## Planner

The program is: preheat to `high`, food in, hold until `switchAt`, then set the target. The
cooker can't cool, so the bath coasts down.

For each `high` (0.5 °C steps up to target + `maxBoostC`), bisection finds the latest feasible
`switchAt`. Feasibility is monotone. The program with the earliest ready time wins.

Three food models run on the same bath:

| Model | α | h | Shape β | Decides |
|---|---|---|---|---|
| slow | min of literature | 95 | conservative | pasteurization ("safe at") |
| nominal | typical | 110 | conservative | "done", gray band ≤ limit, core ≤ target + 0.5 |
| fast | max of literature | 155 | late | guard: core ≤ target + 1.5, band ≤ limit + 2 mm |

The fast model's guard is what makes the planner safe without a probe. It is also why plans give
about 30 % rather than the patent's about 50 %. `TurboPlannerTest` shows that with the guard
disabled the patent's example comes back (≥ 65 °C for 15–45 min, ≥ 40 % faster).

`CookSession` runs the plan:
- The food models run as an observer driven by the measured water temperature.
- The water estimator is updated continuously.
- The switch time is re-solved every 60 s.
- Alarms fire if the setpoint drop can't be delivered (cooker out of range).

## Bath calorimetry (optional, off by default)

Heat that flows into the food leaves the water, so the water temperature carries information about
the food. `BathCalorimeter` fits the bath's energy balance over windows where the heater's
contribution is known:

```
ΔT = a·(heater term) − b·∫(T − T_amb) dt − g·ΔQ_food(s)/C
```

ΔQ_food(s) is the heat taken up by the nominal food model with its α multiplied by `s`, driven by
the measured water. For each `s` on a grid, (a, b, g) is a linear least-squares problem with weak
priors; the misfit across the grid gives a posterior over `s`.
- The fit is done on temperature *levels* within each contiguous run, with one offset per run.
  Every reading then carries its own independent rounding error (0.1 °C → variance 0.1²/12).
  Fitting differences instead overstates the noise on slow trends, which is where the
  information is.
- The gain `g` absorbs errors in litres, food mass and starting temperature.

**Heater term.** With an energy meter on the plug (`PowerMeter`, e.g. a smart plug), every window
is usable. Without one, only windows where the heater is surely off (water ≥ 0.3 °C above the
setpoint) or surely at full power (≥ 2 °C below) are used.

**Applying it** (`FoodModels.calibrated`). Only a *confident* estimate is applied: enough data, a
95 % interval narrower than 1.6×, residuals consistent with the sensor, and not at the edge of the
search range. Then:
- **slow** (pasteurization): only ever slower.
- **fast** (guard): moves to the upper bound.
- **nominal** (doneness): moves to the lower bound.

### What the simulation study found

`CalorimetryStudy` (see its header for how to run it) runs full cooks against a non-ideal simulated
cooker: PI controller, heater and sensor lag, noise, 0.1 °C readings. The meat differs from what
was entered (α ±20 %, thickness ±15 %, starting temperature, litres). Target 56 °C.

| Setup | Estimate | Core at "done" across cases |
|---|---|---|
| No calorimetry (literature models) | — | 55.2 – 57.2 °C |
| Mini only, no meter | none (no usable windows) | unchanged |
| Mini only, heater-off pulses during the hot phase | intervals ~0.4–1.6× and biased, never confident, even with an ideal controller; pulses cost 3–7 min | unchanged |
| **Energy meter, 400 g steak in 5 L** | ±5 %, always confident | **55.9 – 56.4 °C** |
| **Energy meter, 1 kg roast in 3 L** | ±5 %, always confident | **55.5 – 56.2 °C** |

With a meter, the peak core overshoot also drops from up to 57.2 °C to at most 56.7 °C.

**Why the Mini alone cannot do it.**
- Turbo plans for typical cuts boost the bath by only about 2 °C, so heater-off windows are short.
- While the cooker holds its setpoint, the heater's duty cycle is unknown.
- The food's signal (a few kJ) is the same size as the uncertainty in the bath's ~260 W heat loss
  over the same period.

The heater-off pulse controller was therefore removed. It changed setpoints mid-cook without
benefit.

**Limits even with a meter.**
- The bath sees the food's *total* heat uptake. A piece thicker than entered (same weight, smaller
  footprint) shows up only partly: about half of its effect on the core.
- Calorimetry never shortens the pasteurization time, so thickness errors remain a safety input.
  Measure thickness carefully.

**Safety tests** (`SafetySweepTest`, `CalibrationTest`, `CalorimetryTest`):
- Across the literature envelope, the app never declares food safe before a true 6-log reduction,
  never overshoots beyond the guard, and never commands a setpoint above the plan's.
- The calibration rules hold for any estimate (property test).
- 95 % intervals cover the truth in ≥ 17 of 20 noise realisations.
- Each safety rule was mutation-tested: deliberately breaking it makes a test fail.

## Known limitations

- Frozen food (phase change) is not modelled.
- Bags must be fully submerged and not crowded (Baldwin's caveat for h).
- Food added before preheat finishes is treated as added at the moment you tap "Food is in".
