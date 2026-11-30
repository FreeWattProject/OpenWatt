# Cook 5: intact ribeye, three-stage warm-ageing Turbo, 2026-10-30

Driven from the laptop (`mini_spike.py`). Owner's goal: Turbo on all three stages, 103 °F → 120 °F → 137 °F, with as much
of the steak as possible actually at each ageing temperature, then a centre at 137 °F for 1–2 h.

## Inputs
- Ribeye, **intact whole muscle (not tenderized)**, 1.20 lb (544 g), 6.75 × 3.75 × 1.25 in (171 × 95 × 31.75 mm).
- Modelled as a 31.75 mm slab (conservative), Foods.BEEF bracket, cook 2's bath fit (850 W, C 26000 J/K, UA 0.35,
  E 4.6 W/kPa, 21 °C, 50 % RH), fridge start 4 °C, 6 L. Litres, start temperature and room: _to confirm at setup_.

## Planning method
- Scratch planner (scratchpad `cook5/stages.py`, then batched `cook5/fast.py`): 1-D slab FD, three-model bracket coupled to
  the WaterBath equations. Checked against the CLI on cook 2: safe 205.5 vs 206 min, fast peak 58.22 vs 58.26 °C.
  `fast.py` reproduces `stages.py` exactly on 60/60 tight (4.57 h); it simulates every (high, drop) candidate of a
  stage in one array (exhaustive grid: high = target + 0–20 °C in 0.5 steps, drop at nominal centre = target − 0.2..8 °C).
- "At temperature" = slow-model centre within 0.5 °C of the stage target; the hold clock starts there.
- Danger zone = slow-model time between 4.4 and 54.4 °C from food-in; budget 3.5 h default, 4 h hard max (HANDOFF 8.5).
- Final requirement 8 log (staged cook) at the slow centre, plus ≥ 60 min at 137 °F (owner).
- The first search took ~6 min per run (pure-Python stepping per candidate); the owner objected, and the batched version
  cut it to ~1 min with identical results.

## Options computed (start 4 °C, 6 L)
| Holds 103/120 | Limits | Ice | Centre danger zone | Total |
|---|---|---|---|---|
| 60/60 | tight | no | 4.57 h | 6:18 |
| 60/60 | loose | no | 4.09 h | 5:49 |
| 45/30 | loose | no | 3.35 h | 5:07 |
| **45/45** | **loose** | **no** | **3.60 h** | **5:21** |
| 60/30 | loose | no | 3.59 h | 5:21 |
| 60/45 | loose | no | 3.85 h | 5:36 |

- Tight: fast core ≤ target + 1 °C, nominal ≤ + 0.5 °C, every stage. Loose: stages 1–2 allow + 2 / + 1 °C
  (fast ≤ 106.6 °F and 123.5 °F); stage 3 stays tight (fast ≤ 138.7 °F).
- **Ice at the drop makes every case 15–17 min worse**: it throws away the coast heat that finishes the centre. Rejected.
- Full output: scratchpad `cook5/results.txt`.

## Owner's choice: 45/45 loose, no ice
- Intact meat: pathogens are on the surface, so the surface is the relevant clock. Slow-model surface: **3.33 h**
  in the danger zone (centre 3.60 h); surface 10.3 log at the end (centre 8.0). 60/45 would be 3.58 h at the surface.
- Planned program (4 °C, 6 L; to be re-planned on the measured setup):

| Time from food-in | Setpoint | |
|---|---|---|
| preheat | 43.9 °C (111.0 °F) | food in when reached |
| 0:32 | 39.4 °C (103 °F) | slow centre at temperature 1:08 |
| 1:53 | 55.4 °C (131.7 °F) | |
| 2:04 | 48.9 °C (120 °F) | at temperature 2:28 |
| 3:13 | 60.8 °C (141.4 °F) | |
| 3:53 | 58.3 °C (137 °F) | centre at 137 °F ~4:03 |
| ~5:21 | hold | 8 log at the slow centre; eat immediately (no cook-chill) |

## Timeline
- Steak had been out of the fridge ~1 h before food-in (still cold to the touch). Strict danger-zone count therefore
  ~1 h over plan; owner accepted the counter hour and chose 45/30 holds (option 1) to claw back ~15 min.
- ~16:08:30 food-in (inferred: the cook5 log opens 16:09:05 on a cold-steak dip, water 40.5 °C and falling).
- 16:09:47 laptop lost power; logger and planner scratchpad (`stages.py`, `fast.py`, `results.txt`) lost. Cooker kept
  heating: back at 43.95 °C by 16:15. Logging resumed 16:16 as `cook5b-ribeye-2026-10-30.csv`.
- 16:19:53 `cook5-program.sh` resumed, timed from 16:08:30. Stage-1 drop moved 0:32 → 0:29 for the warmer start
  (energy-balance estimate, ~14 % less heat needed; not simulated). Stage 3 = 45/45 plan shifted 15 min earlier.

| Clock | From food-in | Setpoint |
|---|---|---|
| 16:37:30 | 0:29 | 39.4 °C (103 °F) |
| 18:01:30 | 1:53 | 55.4 °C (131.7 °F) |
| 18:12:30 | 2:04 | 48.9 °C (120 °F) |
| 19:06:30 | 2:58 | 60.8 °C (141.4 °F) |
| 19:46:30 | 3:38 | 58.3 °C (137 °F), hold |
| 21:15:30 | 5:07 | 8 log at the slow centre; eat from 21:18 |
- 20:15:12 stop sent; first stop did not take (STATE still `cook` 4 s later), second confirmed `idle` ~20:15:40.
  Ended early on owner's call: intact meat, surface judged pasteurized by the 137 °F stage plus the sear; the 8-log
  centre requirement (HANDOFF 8.5) only applies to non-intact meat. Centre at 137 °F ~19:56 (estimated), ~20 min held.
