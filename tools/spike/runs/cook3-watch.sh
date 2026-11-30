#!/bin/bash
# Cook 3 watcher: exits (alarm) if the water is below 62.6 C, or if there has been no valid reading for 30 s, or at the safe call.
cd "$(dirname "$0")"; END=$(date -d 12:00 +%s); last=$(date +%s)
while [ "$(date +%s)" -lt "$END" ]; do
    row=$(tail -1 cook3-turkey-2026-10-21.csv); w=$(echo "$row" | cut -d, -f2); st=$(echo "$row" | cut -d, -f3)
    if [ -n "$w" ]; then
        last=$(date +%s)
        if python3 -c "import sys; sys.exit(0 if float('$w')<62.6 else 1)"; then echo "$(date +%T) WATER LOW: $w C"; exit 1; fi
        if [ "$st" != "cook" ]; then echo "$(date +%T) STATE NOT COOK: $st, water $w C"; exit 1; fi
    elif [ $(( $(date +%s) - last )) -ge 30 ]; then echo "$(date +%T) NO READINGS for 30 s (connection or power)"; exit 1; fi
    sleep 5
done
echo "$(date +%T) safe call reached: $(tail -1 cook3-turkey-2026-10-21.csv | cut -d, -f1,2,3,5)"
