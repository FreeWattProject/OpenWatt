# Cook 1: mechanically tenderized top sirloin, 2026-10-05

First real cook. Driven from the laptop (`mini_spike.py`); the Android app was not used.

## Inputs (owner)
- Mechanically tenderized top sirloin, so the **centre must be pasteurized** (treat as non-intact).
- 5 oz (142 g), about 3 cm thick, round, 7.5 cm across (density works out to 1.07 g/cm³).
- Zip-lock bag with the air pressed out; from the fridge (planned at 4 °C).
- Bath: 6.0 L (12 × 500 mL, poured for the Stage 1 tests the same day), uncovered stainless steel pot
  (Walmart listing), 21 cm tall × 23.5 cm across: surface ≈ 434 cm², depth ≈ 13.8 cm, **1 mm of
  level ≈ 43 mL**. 800 W. Cooker clipped in between min and max. Water line marked before food-in.
- Target core 133 °F (56.1 °C); owner accepts up to 137 °F (58.3 °C), so overshoot and guard are 2.2 °C.

## Plan
```
cli plan --thickness 30 --weight 142 --target 56.1 --guard 2.2 --overshoot 2.2 --start 4 \
         --litres 6 --heater 800 --pasteurize --shape steak|slab
```
| Shape | Standard done / safe | Turbo done / safe | Turbo program |
|---|---|---|---|
| steak (brick 3 × 5.4 × 8.1 cm) | 1:23 / 3:37 | 0:56 / 2:31 | 58.1 °C, switch after safe |
| slab (no edge heating) | 1:36 / 3:48 | 1:05 / 2:42 | 58.1 °C, switch after safe |

- Predicted core peak 58.10 °C (136.6 °F). The real puck sits between the two shapes.
- Call "safe" on the slab time (2:42 after food in), provided the measured water holds ≥ 58.1 °C.
- Predicted trajectories: `cook1-plan-steak.csv`, `cook1-plan-slab.csv`.

## Timeline
- 17:51:22 preheat started at 34.42 °C, setpoint 58.1. Log: `cook1-sirloin-2026-10-05.csv` / `.capture`.

## Change of plan: staged "low-temperature ageing" cook, Turbo on every stage (owner's request)
Owner asked for the modernist 103 °F → 120 °F → final sequence, with Turbo on all three stages.
- Safety reasoning: tenderized, so growth at 39 °C (and *C. perfringens* up to ~50 °C) is possible
  inside. Kept the cumulative time below 54.4 °C (cautious centre) well under the usual ~4 h, and
  raised the final requirement from 6 to **8 log** reduction at the centre (`cli plan --log-reduction 8`,
  added today). Eat immediately; don't cook-chill.
- Bacon wrapped around the sides only, so the slab model (no edge heating) still holds for safety.
- 18:05:57 setpoint 39.4; owner swapped ~2.5 L hot for cold; bath settled at 45.9 °C.
- Stages 1–2 planned with a scratch slab simulator (`stages.py`, the planner's slow/nominal/fast
  α and h, the measured 1.88 °C/min heat-up, coast-down τ = 3800 s), because `CookRequest` rejects
  targets under 40 °C. A stage counts as reached when the typical (nominal) centre is within 0.5 °C;
  safety uses the slow model.

| Program | Holds | Danger-zone time | Safe at |
|---|---|---|---|
| A meat-timed 45/45 | 45 + 45 | 3.34 h | 5:18 |
| **B meat-timed 30/30 (chosen)** | 30 + 30 | 2.84 h | 4:49 |
| C bath-timed 45/45 | ~0 + ~15 | 2.01 h | 4:00 |

Program B (from food-in), run by `cook1-program.sh` (setpoint writes are read back and retried):

| t | Clock | Setpoint |
|---|---|---|
| 0:00 | 18:18:11 food in | 42.4 °C (stage 1 Turbo) |
| 0:45 | 19:03 | 39.4 °C (stage 1 hold; centre reaches it ~0:49) |
| 1:19 | 19:37 | 51.9 °C (stage 2 Turbo) |
| 1:49 | 20:07 | 48.9 °C (stage 2 hold; centre reaches it ~1:51) |
| 2:21 | 20:39 | 58.1 °C (stage 3 Turbo until safe) |
| 4:49 | **23:07** | safe to eat (8 log, slow model); predicted fast-centre peaks 40.9 / 50.1 / 58.1 °C |

## What happened
- Every setpoint change confirmed first try (`cook1-program.log`): 18:18:17, 19:03:22, 19:37:22, 20:07:20, 20:39:18.
- The bath coasts about 3× slower than assumed: 45.0 → 42.7 °C in 20 min with the heater off, so
  τ ≈ 11500 s and effective UA ≈ 2.3 W/K, not the 7 W/K guess. Re-planned at 18:40 with the measured
  τ: program B still within every limit, so no change.
- Water held 58.04–58.14 °C in stage 3 (about +0.0 to +0.04 °C over the setpoint, not the +0.3
  seen at 36 °C).
- Final check from the measured water (22:40): danger zone ended 21:08 (2.84 h after food-in);
  6-log at 22:40, **8-log at 23:06**; fast-centre peak 58.10 °C (136.6 °F).
- **23:07:13 safe call** (water 58.05).
- 23:08:50 cooker stopped. The **first `stop` was ignored** (still `cook`); the second worked. Log stopped, laptop disconnected.

## Outcome (owner, 23:2x)
- Water level dropped ~1 cm (≈ 430 mL over 5 h 17 min).
- Verdict: very tender, very close to the wanted doneness; one edge and the top slightly overcooked,
  bottom much less. 8/10 for the speed-up. Photo: `Steak 1 Doneness.jpg` (repo root).
- Bath stage 3 range 57.94–58.45 °C (58.04–58.14 settled), below beef's ~60 °C greying point;
  planner predicted a 0 mm band from the bath. So the grey band is from the sear (top/bottom), and
  probably bag contact with the cooker or pot wall (single edge). Open questions sent to the owner.
- Full narrative: docs/session-2026-10-05.md.
- Owner follow-up: subtle even ring (~3 °F) on all edges, not sear-like; bag mostly floating, fully
  submerged; gentle sear (ceramic nonstick, weak burner, ~1 min/side). Revised cause: the Turbo
  trade-off. The bath held 58.1 °C for the whole final stage (pasteurization-limited, so no drop to
  56.1), so the outer layers spent hours ~2 °C above target while the centre caught up only at the end.
  The planner's band check (> target + 3 °C) doesn't see a 2 °C excess. Proposed: an edge-doneness
  metric and cap in the planner.
