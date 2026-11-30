#!/bin/bash
# Cook 8 hold watcher, fail closed: alarm on no new valid row for 30 s, state not cook, or (once the water has coasted
# down to <= 56.2 C) water < 55.9 C. Exits DONE at the safe time, 22:30 (log food-in 19:12:50 + 3:17).
cd "$(dirname "$0")"; F=cook8-burgers-2026-11-29.csv; END=$(date -d 22:30:00 +%s); last=$(date +%s); pt=; armed=0
while [ "$(date +%s)" -lt "$END" ]; do
    row=$(tail -1 $F); t=$(echo "$row" | cut -d, -f1); w=$(echo "$row" | cut -d, -f2); st=$(echo "$row" | cut -d, -f3)
    if [ "$t" != "$pt" ] && python3 -c "float('$w')" 2>/dev/null; then pt=$t; last=$(date +%s)
        if [ "$st" != "cook" ]; then echo "$(date +%T) STATE NOT COOK: $st, water $w C"; exit 1; fi
        python3 -c "import sys; sys.exit(0 if float('$w')<=56.2 else 1)" && armed=1
        if [ $armed = 1 ] && python3 -c "import sys; sys.exit(0 if float('$w')<55.9 else 1)"; then echo "$(date +%T) WATER LOW: $w C"; exit 1; fi
    elif [ $(( $(date +%s) - last )) -ge 30 ]; then echo "$(date +%T) NO READINGS for 30 s (connection or power)"; exit 1; fi
    sleep 5
done
echo "$(date +%T) DONE: safe time reached, water $(tail -1 $F | cut -d, -f2) C"
