#!/bin/bash
# Cook 8 (2 x 1/2 lb beef burgers, 25.4 mm, 0 C start): Turbo 65.6 C, drop to 56.1 C (133 F) at food-in + 7:00; safe at food-in + 3:17.
# Documented SET_TEMPERATURE writes only, each read back; a failed write is retried every 10 s until the device reads it.
cd "$(dirname "$0")/.."
M=F8:64:65:19:13:F0
T0=${1:-$(date +%s)}  # food-in, epoch s (default: now)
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
echo "$(date +%T) food in at $(date -d @$T0 +%T); program started"
step 420 56.1 "drop to target (133 F) at 0:07"
echo "$(date +%T) program complete; done ~$(date -d @$((T0+3120)) +%T); safe to eat at $(date -d @$((T0+11820)) +%T) if water held >= 56.0 C"
