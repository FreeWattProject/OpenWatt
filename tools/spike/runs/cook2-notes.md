# Cook 2 (E1): mechanically tenderized top sirloin, 2026-10-06

Driven from the laptop (`mini_spike.py`). Tests the cook 1 ring explanation (section 11 of HANDOFF.md):
same cut, single stage, Turbo with drop-at-done.

## Inputs
- Same cut as cook 1: tenderized top sirloin, 142 g, 30 mm round puck, from the fridge (4 °C). Centre pasteurized (6 log).
- Bath: 6.0 L, same uncovered stainless pot, measured fit (850 W, C 26000 J/K, UA 0.35, E 4.6 W/kPa).
- Target 133 °F (56.1 °C); owner accepts up to 137 °F, so guard and overshoot 2.2 °C.
- Room temperature: _to record_. Water line marked before food-in: _to record_.

## Plan
```
cli plan --thickness 30 --weight 142 --target 56.1 --start 4 --litres 6 --heater 850 --capacity 26000 \
  --ua 0.35 --evap 4.6 --ambient 21 --rh 0.5 --pasteurize --shape slab|steak --guard 2.2 --overshoot 2.2 --drop-at-done
```
| Shape | Turbo program | Done | Safe | Edge excess | Fast core peak |
|---|---|---|---|---|---|
| slab (used) | 59.1 °C, drop to 56.1 at 0:58 | 0:58 | 3:26 | 33 °C·min | 58.26 °C |
| steak | 58.6 °C, drop at 0:52 | 0:53 | 3:20 | 21 °C·min | 58.30 °C |

- Cook 1 carried 322 °C·min of edge excess, so the prediction is that the ~3 °F ring mostly disappears.
- Option B was also considered (103 °F hold 30 min with a +3 °C boost, then a Turbo finish at 60.2 °C, dropping to 134 °F; done 2:00, safe 4:44 with 8 log, danger zone 1.96 h; scratch simulator). The owner chose A.
- Program: `cook2-program.sh` (start at food-in). Predicted trajectories: `cook2-plan-slab.csv`, `cook2-plan-steak.csv`.

## Timeline
- Room 68–71 °F (20–21.7 °C), owner. 6 L in, Anova app disconnected.
- 13:32:23 preheat started from 43.8 °C (water already warm), setpoint 59.1 read back. Log: `cook2-sirloin-2026-10-06.csv` / `.capture`.
- 13:42:31 bath at 59.06 °C (preheat ~10 min from 43.8 °C). Waiting for food-in.
- **14:13:40 food in**; `cook2-program.sh` started, 59.1 confirmed 14:13:47. Bath had held at setpoint ~31 min before food-in; water read 59.48 °C at food-in (above the 59.1 setpoint).
- Scheduled: drop to 56.1 at 15:11:40; done ~15:12; **safe call 17:39:40** (3:26), if the water holds.
- 14:14–14:19 water fell from 59.45 to 59.04 °C and settled there (pre-food mean 59.10). The 59.48 reading was a short transient; no re-plan needed.
- 15:11:50 drop to 56.1 confirmed first try (scheduled 15:11:40). Turbo-phase water 59.04–59.25 °C, mean 59.09.
- 15:12 check on measured water (scratch slab sim, `verify2.py`): 6-log at 3:23, fast-centre peak 58.24 °C (136.8 °F). Keeping the planned 17:39:40 call.
- Water after the drop: reached 56.2 °C ~15:25 (coast ~13 min); 55.94–56.25 °C from then on.
- 16:45 owner asked how conservative the call is. On measured water: 6-log at 3:25 (slow), 2:59 (nominal, 7.5 log by 3:26), 2:32 (fast). Conservatism is in the slow model, slab shape (brick model: 6 min earlier) and no lethality credit in the plan; the main risk the other way is thickness (32–33 mm would add ~15–25 min).
- 17:36 final check on measured water: 6-log (slow) at 3:25 = 17:38:40; fast-centre peak 58.27 °C (136.9 °F).
- **17:39:42 safe call** (water 56.05 °C). Cooker left holding until the owner pulls the steak.
- 17:40:57 first `stop` ignored again (still `cook`); second stop at 17:41:06 → idle. Log stopped, laptop disconnected.

## Outcome (owner, 2026-10-06 evening)
- **Edge: "much better. Practically no gradient."** The ~3 °F ring from cook 1 is essentially gone. This
  supports the cook 1 explanation: the ring came from edge excess (322 °C·min with no drop), and
  `--drop-at-done` (planned 33 °C·min) removes it. One cook, so a strong hint, not a proof.
- Water line dropped "about the same" as cook 1 (~1 cm). The bath fit (E = 4.6 W/kPa, 50 % RH)
  predicts ~465 mL ≈ 11 mm over this cook's 4.15 h, mostly at 56–59 °C: an independent check of the
  evaporation term, fitted on cook 1.
- No cross-section photo (eaten before one was taken).
- First `stop` ignored again (twice in two cooks): stop must always be repeated until `idle`.
