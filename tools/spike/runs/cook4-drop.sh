#!/bin/bash
# Cook 4 (filet) two-stage Turbo program, timed from food-in (when this script starts). Documented SET_TEMPERATURE
# writes only, each read back; a failed write is retried every 10 s until the device reads it.
cd "$(dirname "$0")/.."
M=F8:64:65:19:13:F0
T0=1793313772  # food-in 18:42:52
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
step 10443 55.6 "stage 2 drop at done (132 F), re-planned after BLE drop"
echo "$(date +%T) drop complete; done (nominal) ~21:41:44"
