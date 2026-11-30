#!/bin/bash
# Vanilla infusion (glass jars in the bath), 2026-10-08. No Turbo. Gentle stepped ramp from the
# current water temperature (40.4 C) to 60.0 C (140 F) over ~24 min, then hold indefinitely
# (12-18 h, owner stops it). Documented writes only (STATE start, SET_TEMPERATURE), each read back;
# a failed write is retried every 10 s until the device reads it.
cd "$(dirname "$0")/.."
M=F8:64:65:19:13:F0
T0=$(date +%s)
readback() { ./mini_spike.py info $M 2>/dev/null | grep SET_TEMPERATURE | grep -o '[0-9.]*}' | tr -d '}'; }
step() {  # step SECONDS_AFTER_T0 SETPOINT_C LABEL
    local at=$(( T0 + $1 ))
    while [ "$(date +%s)" -lt "$at" ]; do sleep 5; done
    for i in $(seq 1 30); do
        if [ "$1" -eq 0 ]; then ./mini_spike.py start $M "$2" >/dev/null 2>&1
        else ./mini_spike.py setpoint $M "$2" >/dev/null 2>&1; fi
        sleep 3
        info=$(./mini_spike.py info $M 2>/dev/null)
        got=$(echo "$info" | grep SET_TEMPERATURE | grep -o '[0-9.]*}' | tr -d '}')
        water=$(echo "$info" | grep CURRENT_TEMPERATURE | grep -o '[0-9.]*}' | tr -d '}')
        mode=$(echo "$info" | grep '^STATE' | grep -o '"mode": "[a-z]*"')
        if echo "$mode" | grep -q cook && python3 -c "import sys; sys.exit(0 if abs(float('${got:-nan}')-$2)<0.06 else 1)" 2>/dev/null; then
            echo "$(date +%T) $3: setpoint $2 C confirmed, cooking, water ${water} C"; return
        fi
        echo "$(date +%T) $3: read back setpoint '${got}' ${mode}, retrying"; sleep 10
    done
    echo "$(date +%T) $3: FAILED to set $2"
}
echo "$(date +%T) program started"
step    0 43.0 "step 1/8 (109.4 F)"
step  180 45.5 "step 2/8 (113.9 F)"
step  360 48.0 "step 3/8 (118.4 F)"
step  540 50.5 "step 4/8 (122.9 F)"
step  720 53.0 "step 5/8 (127.4 F)"
step  900 55.5 "step 6/8 (131.9 F)"
step 1080 58.0 "step 7/8 (136.4 F)"
step 1260 60.0 "step 8/8 hold (140.0 F)"
echo "$(date +%T) ramp complete; holding 60.0 C (140 F) with no timer until stopped"
