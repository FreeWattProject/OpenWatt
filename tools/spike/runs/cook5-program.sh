#!/bin/bash
# Cook 5 (ribeye) three-stage warm-ageing Turbo, 45/30 holds, loose limits, no ice. Resumed after the laptop lost power:
# food-in taken from the cook5 log's cold-steak dip. Stage-1 drop moved 0:32 -> 0:29 for the ~1 h counter-warmed start
# (energy-balance estimate; scratch planner lost). Stage 3 is the 45/45 plan shifted 15 min earlier (shorter 120 F hold).
# Documented SET_TEMPERATURE writes only, each read back; a failed write is retried every 10 s until the device reads it.
cd "$(dirname "$0")/.."
M=F8:64:65:19:13:F0
T0=1793390910  # food-in 16:08:30
step() {  # step SECONDS_AFTER_T0 SETPOINT LABEL
    local at=$(( T0 + $1 ))
    while [ "$(date +%s)" -lt "$at" ]; do sleep 5; done
    for i in $(seq 1 30); do
        ./mini_spike.py setpoint $M "$2" >/dev/null 2>&1
        sleep 3
        got=$(./mini_spike.py info $M 2>/dev/null | grep SET_TEMPERATURE | grep -o '[0-9.]*}' | tr -d '}')
        if python3 -c "import sys; sys.exit(0 if abs(float('${got:-nan}')-$2)<0.06 else 1)" 2>/dev/null; then
            echo "$(date +%T) $3: setpoint $2 confirmed"; return
        fi
        echo "$(date +%T) $3: setpoint read back '${got}', retrying"; sleep 10
    done
    echo "$(date +%T) $3: FAILED to set $2"
}
echo "$(date +%T) program resumed (food-in 16:08:30)"
step 1740 39.4 "stage 1 drop (103 F)"
step 6780 55.4 "stage 2 Turbo (131.7 F)"
step 7440 48.9 "stage 2 drop (120 F)"
step 10680 60.8 "stage 3 Turbo (141.4 F)"
step 13080 58.3 "stage 3 drop (137 F), hold"
echo "$(date +%T) program complete; 8 log at the slow centre ~21:15:30, eat from 21:18"
