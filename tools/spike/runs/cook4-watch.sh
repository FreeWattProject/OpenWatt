#!/bin/bash
# Cook 4 watcher, fail closed (a row whose time does not advance counts as no reading): exits (alarm) on no valid reading for 30 s, state not cook, water < 55.0 C after 20:42:52, or at done.
cd "$(dirname "$0")"; T0=$1; END=$(( T0 + 10732 )); ARM=$(( T0 + 7200 )); last=$(date +%s)
while [ "$(date +%s)" -lt "$END" ]; do
    row=$(tail -1 cook4b-filet-2026-10-29.csv); w=$(echo "$row" | cut -d, -f2); st=$(echo "$row" | cut -d, -f3)
    t=$(echo "$row" | cut -d, -f1)
    if [ "$t" != "$pt" ] && python3 -c "float('$w')" 2>/dev/null; then pt=$t
        last=$(date +%s)
        if [ "$st" != "cook" ]; then echo "$(date +%T) STATE NOT COOK: $st, water $w C"; exit 1; fi
        if [ "$(date +%s)" -ge "$ARM" ] && python3 -c "import sys; sys.exit(0 if float('$w')<55.0 else 1)"; then echo "$(date +%T) WATER LOW: $w C"; exit 1; fi
    elif [ $(( $(date +%s) - last )) -ge 30 ]; then echo "$(date +%T) NO READINGS for 30 s (connection or power)"; exit 1; fi
    sleep 5
done
echo "$(date +%T) DONE (nominal) reached: $(tail -1 cook4b-filet-2026-10-29.csv | cut -d, -f1,2,3,5)"
