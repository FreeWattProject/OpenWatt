#!/bin/bash
# Cook 4 (filet) two-stage Turbo program, timed from food-in (when this script starts). Documented SET_TEMPERATURE
# writes only, each read back; a failed write is retried every 10 s until the device reads it.
cd "$(dirname "$0")/.."
M=F8:64:65:19:13:F0
T0=$(date +%s)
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
echo "$(date +%T) food in; program started"
step 0 51.9 "stage 1 Turbo (125.4 F)"
step 1800 48.9 "stage 1 drop (120 F), bath-timed hold"
step 5400 58.6 "stage 2 Turbo (137.5 F)"
step 9480 55.6 "stage 2 drop at done (132 F)"
echo "$(date +%T) program complete; done (nominal) at food-in + 2:45 ($(date -d @$((T0 + 9900)) +%T)); intact beef, surface pasteurized by the 137.5 F stage"
