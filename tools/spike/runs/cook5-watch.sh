#!/bin/bash
# Cook 5 watcher, fail closed (a row whose time does not advance counts as no reading): exits (alarm) on no valid reading
# for 30 s, state not cook, water < 57.5 C after 19:56:30 (stage 3 hold settled), or at done (21:18).
cd "$(dirname "$0")"; T0=1793390910; END=$(( T0 + 18570 )); ARM=$(( T0 + 13680 )); last=$(date +%s)
while [ "$(date +%s)" -lt "$END" ]; do
    row=$(tail -1 cook5b-ribeye-2026-10-30.csv); w=$(echo "$row" | cut -d, -f2); st=$(echo "$row" | cut -d, -f3)
    t=$(echo "$row" | cut -d, -f1)
    if [ "$t" != "$pt" ] && python3 -c "float('$w')" 2>/dev/null; then pt=$t
        last=$(date +%s)
        if [ "$st" != "cook" ]; then echo "$(date +%T) STATE NOT COOK: $st, water $w C"; exit 1; fi
        if [ "$(date +%s)" -ge "$ARM" ] && python3 -c "import sys; sys.exit(0 if float('$w')<57.5 else 1)"; then echo "$(date +%T) WATER LOW: $w C"; exit 1; fi
    elif [ $(( $(date +%s) - last )) -ge 30 ]; then echo "$(date +%T) NO READINGS for 30 s (connection or power)"; exit 1; fi
    sleep 5
done
echo "$(date +%T) DONE: 8 log at the slow centre reached: $(tail -1 cook5b-ribeye-2026-10-30.csv | cut -d, -f1,2,3,5)"
