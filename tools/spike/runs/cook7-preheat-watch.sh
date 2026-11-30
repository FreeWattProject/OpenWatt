#!/bin/bash
# Cook 7 preheat watcher, fail closed: exits READY at water >= 65.3 C, or alarms on no new row for 30 s / state != cook.
cd "$(dirname "$0")"; CSV=cook7-turkey-2026-11-07.csv; last=$(date +%s); pt=
while true; do
    row=$(tail -1 $CSV); t=${row%%,*}; w=$(echo "$row" | cut -d, -f2); st=$(echo "$row" | cut -d, -f3)
    if [ "$t" != "$pt" ] && python3 -c "float('$w')" 2>/dev/null; then pt=$t; last=$(date +%s)
        [ "$st" != "cook" ] && { echo "$(date +%T) STATE NOT COOK: $st, water $w C"; exit 1; }
        python3 -c "import sys; sys.exit(0 if float('$w') >= 65.3 else 1)" && { echo "$(date +%T) READY: water $w C"; exit 0; }
    elif [ $(( $(date +%s) - last )) -ge 30 ]; then echo "$(date +%T) NO READINGS for 30 s"; exit 1; fi
    sleep 5
done
