#!/bin/bash
# Cook 7 watcher, fail closed (a row whose time does not advance counts as no reading). Exits (alarm) on:
# no valid reading for 30 s, state not cook, or water more than 2 C below the device setpoint for 10 min straight
# (the longest planned heat-up, 120 -> 132.8 F, takes ~6 min). Ends at the safe time (food-in + 1:20).
# usage: cook6-watch.sh FOOD_IN_EPOCH [END_EPOCH]
cd "$(dirname "$0")"; T0=${1:?food-in epoch}; END=${2:-$(( T0 + 4800 ))}; last=$(date +%s); low_since=
CSV=${CSV:-cook7-turkey-2026-11-07.csv}
while [ "$(date +%s)" -lt "$END" ]; do
    row=$(tail -1 $CSV); t=$(echo "$row" | cut -d, -f1); w=$(echo "$row" | cut -d, -f2)
    st=$(echo "$row" | cut -d, -f3); sp=$(echo "$row" | cut -d, -f5)
    if [ "$t" != "$pt" ] && python3 -c "float('$w'); float('$sp')" 2>/dev/null; then pt=$t; last=$(date +%s)
        if [ "$st" != "cook" ]; then echo "$(date +%T) STATE NOT COOK: $st, water $w C"; exit 1; fi
        if python3 -c "import sys; sys.exit(0 if float('$w') < float('$sp') - 2 else 1)"; then
            low_since=${low_since:-$(date +%s)}
            if [ $(( $(date +%s) - low_since )) -ge 600 ]; then echo "$(date +%T) WATER LOW: $w C vs setpoint $sp for 10 min"; exit 1; fi
        else low_since=; fi
    elif [ $(( $(date +%s) - last )) -ge 30 ]; then echo "$(date +%T) NO READINGS for 30 s (connection or power)"; exit 1; fi
    sleep 5
done
echo "$(date +%T) DONE: safe time. Last row: $(tail -1 $CSV | cut -d, -f1,2,3,5)"
