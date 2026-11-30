#!/bin/bash
# Cook 6 (ribeye, intact) three-stage Turbo: 103 F hold 44.5 min, 120 F hold 44.5 min, 131 F (stage 3 high +1.8 F).
# Planned on the 3-D model (scratchpad cook6/), cold-spot danger zone 3:59:24 on the slow model.
# usage: cook6-program.sh FOOD_IN_EPOCH
# Documented SET_TEMPERATURE writes only, each read back; a failed write is retried every 10 s until the device reads it.
cd "$(dirname "$0")/.."
M=F8:64:65:19:13:F0
T0=${1:?food-in epoch seconds}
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
echo "$(date +%T) program started (food-in $(date -d @$T0 +%T))"
step 3600  39.4 "stage 1 drop (103 F)"
step 6558  50.9 "stage 2 Turbo (123.6 F)"
step 8898  48.9 "stage 2 drop (120 F)"
step 11850 56.0 "stage 3 Turbo (132.8 F)"
step 14370 55.0 "stage 3 drop (131 F), hold"
echo "$(date +%T) program complete; cold spot past 130 F at $(date -d @$((T0+14364)) +%T), sear from $(date -d @$((T0+14450)) +%T)"
