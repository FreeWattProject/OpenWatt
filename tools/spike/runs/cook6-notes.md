# Cook 6: intact ribeye, three-stage Turbo 103 → 120 → 131 °F, 2026-11-02

Driven from the laptop (`mini_spike.py`). Owner's goal: Turbo on all three stages; centre to 103 °F and hold, to 120 °F and
hold (asked for 1 h each), then centre to 131 °F; maximise the two holds without passing 4 h in the danger zone; as
little overshoot as possible. Seared afterwards, eaten immediately.

## Inputs
- Grass-fed ribeye, **intact (not tenderized)**, 10 oz (283 g) label, fridge cold (4 °C assumed). Photos with a ruler:
  `Ribeye_Grassfed 1`, `Ribeye Grassfed 2.jpg` (repo root, owner's, not committed).
- Owner's outline: bottom face 6.5 in long, depth at 1/2/3/4/5/5.5/6.25 in = 2.5/3/3/3/3.25/2.5/2.25 in; top face 6 in
  long, depth at 1/2/3/4/5/5.5 in = 1.75/2.5/2.5/2.75/2.5/2.0 in.
- Thickness at side midpoints: left end 1 in, right end 1.5 in, top long edge 1 in, bottom long edge 1.5 in. Modelled as a
  plane (0.75 in at the top-left corner to ~1.75 in at the bottom-right).
- Outline volume 301 cm³ (~310–322 g) vs 283 g label: outline ~10 % large. Larger = slower = conservative for the
  danger-zone clock; overshoot is bounded by the bath setpoint, so it doesn't depend on geometry.
- Bath: 6 L, cook 2 fit (850 W, C 26000 J/K, UA 0.35, E 4.6 W/kPa, 21 °C, 50 % RH). Water was 39.2 °C from the tap.

## Planning method (scratchpad `cook6/`, not in the repo)
- **3-D finite-volume model** of the voxelised steak (1/8 in cells, 9404 cells), Robin boundary on every face, coupled to
  the WaterBath equations, batched over programs (scipy sparse).
- Checks: exact brick series (1.5×3×6 in) within 0.02 °C late in the cook (0.24 °C at 10 min); grid 1/8 → 1/16 in
  changes the cold spot's time to 54.4 °C by 0.3 min. Cold spot at ~(4.2, 1.7, 0.65) in: the thick bottom-right region.
- Three-model bracket (Foods.BEEF / Convection): slow drives hold timing and the danger zone; fast checks overshoot.
- "At temperature" = slow-model cold spot within 0.5 °C of the stage target. Danger zone = slow cold spot time below
  54.4 °C, counted from food-in.
- Finding: in 3-D, Turbo heats the thin parts to the high setpoint, so **the worst-case peak anywhere equals the high
  setpoint**. Overshoot limits therefore become caps on the high setpoint.
- Search per stage: every (high, drop time) pair, high = target + 0.2..8 °C, drop every 3 min; then chained.

## Options shown to the owner (cold-spot danger zone 4:00)
| Option | Holds | Notes |
|---|---|---|
| Recommended | 41 / 41 | stages 1–2 +3.6 °F, stage 3 +0.7 °F (55.4 °C) |
| Stage 3 +1.8 °F | ~45 / 45 | worst case anywhere 132.8 °F |
| Tighter stages 1–2 (+1.8 °F) | ~32 / 32 | estimate |
| Surface clock (HANDOFF 8.5 intact rule) | 48 / 48 | centre 4.24 h |
| 60 / 60 | — | ~4.6 h, over budget |

## Owner's choice: 45/45, stage 3 at +1.8 °F
Chained simulation: 45/45 gave 4.01 h, so the holds were trimmed to **44.5 / 44.5**. Cold-spot danger zone 239.4 min (slow),
233.5 (nominal), 225.2 (fast). Fast-model peak anywhere: 106.5 / 123.6 / 132.8 °F per stage.
- Surface Listeria 0.9 log at the end (slow). Owner asked about the sear: on intact meat the sear covers the surface
  (seconds above 70 °C); 8-log at 131 °F would need ~3.9 h more. The heat-stable-toxin risk is what the 4 h budget is
  for; judged low (Food Code 4 h limit, toxin formers need ~10+ doublings, little growth above ~120 °F). Engineering
  judgement, not an authority's ruling. Instruction: sear every face including edges and fat cap; eat immediately.

| From food-in | Setpoint | |
|---|---|---|
| 0:00 | 41.4 °C (106.5 °F) | |
| 1:00:00 | 39.4 °C (103 °F) | cold spot at temperature ~1:05 |
| 1:49:18 | 50.9 °C (123.6 °F) | |
| 2:28:18 | 48.9 °C (120 °F) | at temperature ~2:33 |
| 3:17:30 | 56.0 °C (132.8 °F) | |
| 3:59:30 | 55.0 °C (131 °F) | cold spot past 130 °F at 3:59:24 |
| ~4:01 | | sear and eat |

## Timeline
- 19:27:12 clock synced, `start` 41.4 °C, read back (water 39.24 °C). Logger `cook6-ribeye-2026-11-02.csv` from 19:27:20.
- 19:30:12 water 41.35 °C. 19:30:54 **food-in** (owner: "Bagged ribeye in"); `cook6-program.sh` started with that time.
- Watcher `cook6-watch.sh` (fail closed: no reading 30 s, not `cook`, or water > 2 °C under setpoint for 10 min).
- Owner asked whether holding at 131 °F until ~midnight is safe: yes (whole steak above 54.4 °C, no growth, slow extra kill, no extra doneness). Watcher restarted to run until 00:15 (optional END argument added).

## Owner's question during the cook: could the holds be 60/60? (~19:45–20:00)
- Owner pasted outside guidance. Checked (archived FSIS copies and state health sheets):
  - FSIS Appendix A cautions against slow cooks where the interior takes more than **6 h from 50 °F to 130 °F** (*S. aureus*
    heat-stable toxin). Written for continuous come-up, not for parking at 103 °F (near *S. aureus*'s optimum).
  - FSIS cooked/roast-beef table: **131 °F for 89 min** (6.5-log *Salmonella*), 97 min (7-log), held in all parts of the meat.
    That is a ready-to-eat roast standard. It isn't needed for an intact steak that is seared, but it would be if the sear were skipped.
- 60/60 simulated (3-D chain): cold-spot danger zone **270.7 min** slow / 264.7 nominal / 256.4 fast, counted from food-in;
  stage 3 high 56.0 °C, drop 42 min. Same overshoot as 44.5/44.5.
- **Predictive-growth check** (scratchpad `cook6/micro.py`): Rosso cardinal-temperature model for 10 pathogens, driven by
  the per-minute temperature of every cell (all three food models); worst case = no lag, fastest broth rate, warmest
  surface point; stress test = Tmax + 2 °C and rates × 1.5. Parameters are approximate literature values from memory,
  not looked up; the stress test covers that. Log10 growth at the worst surface point:

| Organism | 44.5/44.5 | 60/60 | Added | Stress, 60/60 |
|---|---|---|---|---|
| C. perfringens | 6.73 | 7.82 | +1.09 | 12.70 |
| B. cereus | 2.40 | 2.76 | +0.36 | 4.54 |
| S. aureus | 1.67 | 1.91 | +0.23 | 3.33 |
| Salmonella | 1.66 | 1.89 | +0.23 | 3.29 |
| E. coli O157/STEC | 1.68 | 1.91 | +0.23 | 2.93 |
| L. monocytogenes | 0.79 | 0.90 | +0.11 | 1.39 |
| Y. enterocolitica | 0.48 | 0.53 | +0.05 | 0.98 |
| C. botulinum I / II | 1.08 / 0.54 | 1.23 / 0.60 | +0.15 / +0.06 | 2.12 / 1.00 |
| Campylobacter | 0.52 | 0.58 | +0.06 | 0.90 (can't grow in vacuum) |

- Reading: toxin formers (S. aureus, B. cereus) stay well under ~10^5–10^6 CFU/g from typical raw-beef counts
  (≤ 10^2/g) except in the stress test from a high start; vacuum also suppresses their toxin. C. perfringens is the
  fastest grower (mostly in the 120 °F stage), makes no toxin in the food, and is killed by the sear. Salmonella, STEC and
  Listeria are killed by the sear. Botulinum spores need far longer than 4.5 h to germinate and make toxin.
  Switching adds ~0.2–0.4 log for toxin formers, ~1.1 log for C. perfringens.
- Suggested check: run the same temperature histories through ComBase Predictor.
- **Owner's decision: stay on 44.5/44.5 for this steak.** Program unchanged.
- 20:31:01 stage 1 drop to 39.4 °C confirmed (planned 20:30:54).
- Coast after the stage-1 drop matched the model within 0.1 °C (measured 41.04/40.64/40.24/39.84/39.44 °C at 65/70/75/80/85 min vs model 40.96/40.55/40.14/39.75/39.44). At 90 min the water read 39.15 °C, 0.25 °C under the setpoint (controller settling).
- 21:20:19 stage 2 Turbo 50.9 °C confirmed (planned 21:20:12).
- Stage 2 heat-up 39.4 → 50.9 °C in ~6 min (40.97 at 111 min, 46.47 at 114, 51.15 at 117, 50.94 at 120). The controller briefly overshot to 51.15 °C (+0.25 °C); the model assumes none. Harmless at this stage; at the stage-3 high the same would mean ~133.2 °F briefly at the surface.
- 21:59:20 stage 2 drop to 48.9 °C confirmed (planned 21:59:12).
- 22:48:31 stage 3 Turbo 56.0 °C confirmed (planned 22:48:24).
- Stage 3 heat-up 48.9 → 56 °C in ~5 min; brief overshoot to 56.25 °C (133.25 °F) at 202.8 min, then settled near 56.0–56.1 °C.
- ~23:1x owner asked about running an hour longer at 131 °F: safe (no growth, slow kill, no extra doneness). Watcher restarted to run until 01:30.
- 23:30:33 stage 3 drop to 55.0 °C confirmed (planned 23:30:24); program complete. Cold spot past 130 °F at 23:30:18 (slow model, plan).
- 00:09:23 watcher alarm: NO READINGS for 30 s. Logger had died ("STATE not found": BLE disconnected); its last row is
  at 15068 s. The gap between that row and the alarm hasn't been explained yet (laptop sleep suspected, not checked).
  00:11:40 reconnected with `bluetoothctl connect`: STATE cook, water 54.94 °C, setpoint 55 °C, so the cooker held through the drop.
- 00:11:5x owner: "ready to sear, stop the cooker". First stop ignored again (STATE still cook at 00:11:59); second
  confirmed `idle` at 00:12:05. Sear and eat from ~00:12, ~41 min after the planned 23:31 (steak at 131 °F throughout).
