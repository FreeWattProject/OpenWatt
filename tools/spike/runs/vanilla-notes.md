# Vanilla infusion, 2026-10-08/09 (non-food-safety cook, no Turbo)

- Glass jars of vanilla in the bath. Owner asked for a slow stepped build to 140 F over 20-30 min
  (thermal shock on the glass), then hold 12-18 h overnight. No Turbo.
- Program: `vanilla-program.sh`, output `vanilla-program.log`. Log: `vanilla-2026-10-08.csv` / `.capture`.
- 23:18:33 start, water 40.34 C. Eight steps every 3 min (43.0 -> 60.0 C, ~2.5 C each), all read back.
  Water tracked ~2.5 C behind the setpoint at ~1.6 C/min; initial dip 40.3 -> 39.6 C (mixing around jars).
- ~23:41 water first >= 59.9 C (log t = 1390 s). Hold to 06:59: 59.3-60.5 C, never left cook mode, no log gaps.
- 06:43 (t ~ 26670 s): 0.7 C dip to 59.34 C, recovered in ~2 min with ~0.2 C overshoot (60.25 C).
  Owner confirmed: they topped up with cooler water.
- 07:12 logger stopped cleanly (SIGINT, files written; last row t = 28433.6 s, 59.93 C). Cooker read back afterwards: cook, setpoint 60, water 59.93 C. Left cooking; owner shutting the laptop down.
- 2026-10-09 18:03 reconnected: still cook, setpoint 60, water 60.05 C (~18.4 h at 140 F since ~23:41).
- 18:03:47 cool-down: setpoint 23.9 C (75 F), read back, still cook (heater off, pump stirring so the water
  around the jars stays even). Owner chose this over `stop`. Log: `vanilla-cooldown-2026-10-09.csv` / `.capture`.
- Cooling: slow first ~2 min (60.0 -> 59.84 C by t=87 s), then ~0.6 C/min by t~300 s (58.1 C at 18:09). Owner confirmed nothing was changed around 18:05 (no cover off, no water added), so the slow start is the cooker/pot giving up stored heat, not an intervention.
- 18:56:30 bath reached 43.24 C (110 F), t = 3163 s after the setpoint drop (~53 min from 60 C). Rate then 0.21 C/min over the last 10 min. No water swaps.
- ~19:03 owner began removing hot water and adding cooler water (rate jumped ~0.2 -> ~0.6 C/min).
- 19:22:54 cooker stopped (first stop accepted this time); read back idle, water 36.25 C (97.3 F). Cool-down logger stopped cleanly (SIGINT, files written); cooker re-read idle afterwards; laptop disconnected.
