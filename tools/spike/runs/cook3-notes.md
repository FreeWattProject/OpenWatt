# Cook 3: ground turkey patties, 2026-10-21

Driven from the laptop (`mini_spike.py`). Single-stage Turbo with drop-at-done, ground poultry, centre pasteurized.

## Inputs
- 3 patties of plain ground turkey (fat % unknown, no add-ins), owner: 3/4" thick x 3" wide (19 x 76 mm).
  Weight not measured (no scale): ~92 g each from volume at 1.05 g/mL, so ~280 g total.
- Thawed, shaped, then chilled in the freezer "until pretty cold"; owner guesses 35 F (1.7 C). Planned at 0 C for margin.
  Latent heat of any surface ice is not modelled.
- Food model: chicken (no turkey entry). Shape: slab 19 mm (conservative for a 76 mm disc); --weight 280 is the
  total, so the bath model sees the whole load.
- Target 63.0 C (145.4 F), owner wants "medium". Pasteurization: 6D L. monocytogenes at the centre (slow model).
  At 63 C this is stricter than the USDA FSIS 7D Salmonella poultry table (12 % fat, ~13 min at 145 F).
- Bath: 6 L, same uncovered pot, cook 2's fit (850 W, C 26000 J/K, UA 0.35, E 4.6 W/kPa).

## Plan
```
cli plan --food chicken --target 63 --thickness 19 --weight 280 --shape slab --start 0 --litres 6 --heater 850 \
  --capacity 26000 --ua 0.35 --evap 4.6 --ambient 21 --rh 0.5 --pasteurize --drop-at-done --csv cook3-plan-slab.csv
```
| Case | Turbo program | Done | Safe | Standard (done / safe) |
|---|---|---|---|---|
| 19 mm, 0 C (used) | 72.0 C, drop to 63.0 at 0:05 | 0:27 | 0:54 | 0:46 / 1:01 |
| 19 mm, 1.7 C | 71.5 C, drop at 0:05 | 0:26 | 0:53 | 0:45 / 1:01 |
| 22 mm, 0 C | 72.5 C, drop at 0:07 | 0:33 | 1:01 | 0:57 / 1:11 |
| 25 mm, 0 C | 72.5 C, drop at 0:12 | 0:39 | 1:10 | 1:09 / 1:21 |

- Gray band 0.0 mm, edge excess 0 C·min, fast-model core peak 64.47 C.
- Safe call set at **1:05** (covers ~22 mm and some colder start), not the planned 0:54, because thickness and start
  temperature are guesses.
- Program: `cook3-program.sh` (start at food-in). Log: `cook3-turkey-2026-10-21.csv` / `.capture`.

## Timeline
- 09:02:02 preheat started from 49.5 C (water left in the pot), setpoint 72 read back, cooking.
- ~09:05 owner: **food was already in the bath** (before or at the preheat start), one bag, flat, water displacement.
  Water 6.5-7 L (not measured; modelled as 6.75 L, C = 29100 J/K). One patty has some ice crystals on its edges.
  The log fits this: water dipped 49.5 -> 48.6 C over the first ~95 s, then rose ~1.5 C/min.
  Food-in taken as **09:02:00** (log t = 0). Any earlier time in 49.5 C water only adds heating, so this errs safe.
- The planned "preheat, then add food" program no longer applies (`cook3-program.sh` was never run).
  Re-planned in a scratch slab simulator (`sim3.py`/`replan.py`): same slow/nominal/fast alpha and h as the
  planner, 6D Listeria at the centre. It matches the CLI exactly for a constant 63 C bath (done 0:46, safe 1:01).
  Water from the measured log up to now, then a coupled bath model (heater on below setpoint, coast after the drop).
- Re-plan at t = 610 s (water 61.15 C), keeping 72 C until the drop, then 63.0 C:

| Drop at (from food-in) | Water at drop | Done (nominal) | Nominal / fast core peak | Safe 19 mm | Ice (start -8 C equiv.) | Safe 22 mm |
|---|---|---|---|---|---|---|
| 14.0 min | 66.6 C | 0:46 | 62.95 / 62.95 C | 1:02 | 1:03 | 1:12 |
| 15.0 min | 68.0 C | 0:39 | 62.95 / 63.60 C | 1:00 | 1:01 | 1:10 |
| **15.3 min (used)** | 68.5 C | 0:33 | 62.95 / 64.04 C | 0:58 | 1:00 | 1:09 |
| 15.6 min | 69.3 C | 0:30 | 63.49 / 64.81 C (fails guard 64.5) | 0:56 | 0:58 | 1:08 |

- Trigger (`cook3-drop.sh`): setpoint 63.0 when the logged water reaches 68.3 C or at 09:17:20, whichever first.
- Ice: modelled crudely as the whole patty starting at -8 C (~latent heat of ~10 g of ice spread through 92 g).
- 09:17:15 trigger fired at water 68.35 C (t = 913 s, 15.2 min); 09:17:19 drop to 63.0 C confirmed first try.
- **Safe call: food-in + 1:10 = 10:12**, covering 22 mm and the ice case, if the water stays >= 62.9 C. To be
  re-checked on the measured water after the drop.
- ~09:30 owner: the bag **had been floating, partly above the water** (when and for how long unknown). Owner put it
  inside a second bag with a knife as a weight (double-bagged). The outer bag may trap an air layer, which lowers
  the surface heat transfer coefficient h.
- 09:32 water 63.64 C, still coasting to 63.0 (68.5 at the drop, ~0.65 C/min). It has never been below 63 since the drop.
- Worst-case re-plan (`worst.py`): **no credit for anything before re-submersion**. Taken as 09:33, the latest
  possible. The whole patty restarts cold in a 62.9 C bath, slow alpha, h lowered for the air gap:

| Thickness | h = 95 (normal) | h = 50 | h = 30 | h = 20 (bad air gap) |
|---|---|---|---|---|
| 19 mm, start 0 C / -8 C (ice) | 62 / 63 min | 82 / 84 | 109 / 112 | 140 / 145 |
| 22 mm, start 0 C / -8 C | 72 / 73 | 94 / 97 | 124 / 128 | 160 / 166 |
| 25 mm, start 0 C / -8 C | 82 / 84 | 107 / 110 | 140 / 145 | 180 / 186 |

- **New safe call: 12:15** (09:33 + 2:42). Covers 22 mm with a bad air gap (h = 20) from 0 C, and 19 mm with
  ice at h = 20. Replaces the 10:12 call. The danger-zone budget is not at risk: the patties
  were in from 09:02, and even a full restart passes 54.4 C at the centre within about an hour.
- ~09:40 owner: re-submerged **before 09:33** (exact time not given), and **used water displacement on the outer
  bag too**, so no large air layer. The h = 20-30 columns no longer apply. Kept: no credit before 09:33, cold
  restart, slow alpha. Assumed h = 50, half the normal minimum, to cover a thin film between the bags.
  22 mm with ice: 97 min. **Safe call moved to 11:10** (09:33 + 1:37). With h = 95 it would be 10:46;
  19 mm at h = 95 would be 10:36. The 12:15 call was set when the outer bag was assumed to hold air.
- **Power cut ~10:27.** Last good reading t = 5113 s (10:27:11, 62.95 C, cook). The cooker lost power and came
  back **idle** (setpoint kept at 63). The laptop logger kept running and logged empty rows (not connected).
  **My watcher missed it:** an empty reading failed its float parse, which it treated as "not low". Replaced with
  a watcher that also alarms on missing readings.
- 10:30 owner reported it. Reconnected; first reading 10:30:39, 63.44 C idle (pump off, unstirred). 10:30:55
  restart at 63.0 C confirmed (cook, setpoint 63). Water mixed back to 63.24 C within a minute. The bath barely
  moved during the ~3.5 min gap.
- Safety: no lethality credit taken for the gap, so the call moves by the gap plus margin: **11:10 -> 11:15**.
- 10:31-10:33 after the restart, the pump mixed the stratified bath: the reading fell from 63.34 (idle, unstirred,
  warm water at the sensor) to a **minimum of 62.25 C at t = 5407 s (10:32:05)**, back to 62.95 by 10:32:50,
  overshoot 63.45, then holding 62.82-62.85 C. The 62.8 watcher alarmed at 10:31:31 on the dip (as intended).
- Treat 10:27:11-10:32:50 (~5.7 min) as zero lethality, plus the hold at 62.85 rather than 62.9 (~1.5 % slower):
  **safe call 11:20**. Watcher re-armed: alarm below 62.6 C, on no readings for 30 s, or state != cook.
- ~10:40 owner asked for a **12:00** safe call for extra margin; watcher end moved to 12:00, push notification on alarm or at 12:00.
- ~11:22 owner asked for the log reduction at 12:00. `noon.py`: slow alpha, measured water to t = 8406 s, then 62.85 C;
  outage gap filled at 62.25 C with h/3. 6D L. monocytogenes kinetics (D70 = 20 s, z = 7.5).

| Case at 12:00 | 19 mm | 22 mm |
|---|---|---|
| Cold restart 09:33, h = 50, ice (-8 C) — **worst** | 25.6 log | **20.6 log** |
| Cold restart 09:33, h = 95, 0 C | 34.6 | 30.7 |
| From food-in 09:02 (float ignored), h = 95, 0 C | 47.0 | 42.6 |

  Requirement 6 log. Numbers far above ~7-8 log are kinetic extrapolation, not a measured kill.
- **12:00:03 safe call** (water 62.95 C, cook). Hold since 10:33: 62.82-63.45 C, no missing readings. Push notification sent. Cooker left holding until the owner pulls the bag.
- 12:07:18 first stop ignored (still cook; third cook in a row); 12:07:27 second stop -> idle, water 62.9 C. Logger stopped by SIGINT, files written (last row t = 11137 s, idle).

## Outcome (owner, 2026-10-21)
- "They were juicy and tender, no pink." All three patties eaten.
- Owner: "I think my pressing technique caused some issues despite the resting." Clarified: "I pressed it into a
  round silicone mold pretty hard. They didn't fall apart, but the bag had a lot of juice in it and they were
  SLIIIGHTLY tough. still good burgers tho". The resting was the freezer chill after shaping.
- Likely causes, not separable from one cook: (1) hard packing makes a denser, firmer patty and squeezes out
  liquid; (2) ~3 h in the bath (the cold restart and the 12:00 margin), against ~1 h planned. Ground meat purges
  more the longer it holds. Next ground-meat cook: pack gently, and keep the hold near the safe time.
- No cross-section photo, no thickness measurement after cooking, no note on whether the iced patty differed.

## Summary of what deviated from the plan
1. **Food went in during the preheat**, not after it (09:02, water 49.5 C). The "preheat to 72, add food, drop at
   0:05" program was never run. Re-planned on measured water: keep 72, drop at water 68.3 C (fired 09:17:15).
2. **Water 6.5-7 L**, not 6 L (modelled 6.75 L).
3. **One patty had ice crystals on its edges** (modelled as starting at -8 C).
4. **The bag floated, partly above the water**, before ~09:33. Re-bagged inside a second bag with a knife as a
   weight, air displaced. The safety clock was restarted cold from 09:33 with no credit for anything earlier.
5. **Power cut 10:27:11-~10:30:39.** The cooker came back idle (setpoint kept). Restarted 10:30:55. Mixing the
   stratified bath then dropped the reading to 62.25 C (10:32:05). Gap and dip given zero credit.
6. **Safe call moved** 10:12 -> 12:15 (assumed air gap) -> 11:10 (outer bag air displaced) -> 11:15 (outage) ->
   11:20 (dip) -> **12:00** (owner's choice, for extra margin). The worst case at 12:00 was 20.6 log (6 required).
7. **Watcher bug:** the first watcher treated an empty reading as "not low", so it stayed silent through the
   outage. The owner noticed first. Fixed in `cook3-watch.sh` (alarms on no readings for 30 s and on state != cook).
8. **Turbo's effect was small.** Ground poultry is pasteurization-limited, and Turbo cannot shorten a
   pasteurization hold at the target. Planned saving 12 %. The real cook ran ~3 h because of the restart and margins.

## Files
- `cook3-turkey-2026-10-21.csv` / `.capture`: full log 09:02-12:07. Empty rows at t = 5116-5318 s are the outage.
- `cook3-log.out`: logger console. `cook3-program.log`: drop trigger output.
- `cook3-plan-slab.csv`: CLI trajectory for the original (unused) plan. `cook3-program.sh`: that plan's script, never run.
- `cook3-drop.sh`: the drop trigger that ran. `cook3-watch.sh`: the fixed watcher.
- `cook3-sims/`: the re-plan simulators, copied from the session scratchpad. Run as `python3 -I X.py cook3-sims ...`.
  `sim3.py` (slab FD, checked against the CLI),
  `replan.py` (measured water plus a coupled bath model), `worst.py` (cold restart, low h), `noon.py` (log
  reduction on the measured water, gap filled at 62.25 C with h/3), `check.py` (constant-bath check against the CLI).
- Session close: a final read failed (BLE not connected); last confirmed state is idle at 12:07:27. Laptop BLE disconnected. Nothing left running.
