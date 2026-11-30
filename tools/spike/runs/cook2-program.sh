#!/bin/bash
# Cook 2 (E1) single-stage Turbo, drop-at-done, timed from food-in (when this script starts). Documented SET_TEMPERATURE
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
step 0 59.1 "Turbo (preheat setpoint, 138.4 F)"
step 3480 56.1 "drop to target (133 F) at done"
echo "$(date +%T) program complete; done ~food-in + 0:58; safe-to-eat call at food-in + 3:26 ($(date -d @$((T0 + 12360)) +%T)), if water held >= 56.0 C"
