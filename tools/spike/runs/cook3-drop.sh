#!/bin/bash
# Cook 3 re-plan (food was already in during the preheat ramp): drop the setpoint to 63.0 C when the logged
# water reaches 68.3 C or at 09:17:20, whichever first. SET_TEMPERATURE only, read back, retried until confirmed.
cd "$(dirname "$0")/.."
M=F8:64:65:19:13:F0; DEADLINE=$(date -d 09:17:20 +%s)
until tail -1 runs/cook3-turkey-2026-10-21.csv | awk -F, '{exit !($2>=68.3)}' || [ "$(date +%s)" -ge "$DEADLINE" ]; do sleep 2; done
echo "$(date +%T) trigger: water $(tail -1 runs/cook3-turkey-2026-10-21.csv | cut -d, -f2) C"
for i in $(seq 1 30); do
    ./mini_spike.py setpoint $M 63.0 >/dev/null 2>&1; sleep 3
    got=$(./mini_spike.py info $M 2>/dev/null | grep SET_TEMPERATURE | grep -o '[0-9.]*}' | tr -d '}')
    if python3 -c "import sys; sys.exit(0 if abs(float('${got:-nan}')-63.0)<0.06 else 1)" 2>/dev/null; then
        echo "$(date +%T) drop to 63.0 C confirmed"; exit 0; fi
    echo "$(date +%T) read back '${got}', retrying"; sleep 10
done
echo "$(date +%T) FAILED to set 63.0"
