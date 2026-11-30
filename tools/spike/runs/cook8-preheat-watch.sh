#!/bin/bash
# Cook 8 preheat watcher, fail closed: exits on water >= 65.4 C (ready), no new valid row for 30 s, or state not cook.
cd "$(dirname "$0")"; F=cook8-burgers-2026-11-29.csv; last=$(date +%s); pt=
while true; do
    row=$(tail -1 $F); t=$(echo "$row" | cut -d, -f1); w=$(echo "$row" | cut -d, -f2); st=$(echo "$row" | cut -d, -f3)
    if [ "$t" != "$pt" ] && python3 -c "float('$w')" 2>/dev/null; then pt=$t; last=$(date +%s)
        if [ "$st" != "cook" ]; then echo "$(date +%T) STATE NOT COOK: $st, water $w C"; exit 1; fi
        if python3 -c "import sys; sys.exit(0 if float('$w')>=65.4 else 1)"; then echo "$(date +%T) READY: water $w C"; exit 0; fi
    elif [ $(( $(date +%s) - last )) -ge 30 ]; then echo "$(date +%T) NO READINGS for 30 s (connection or power)"; exit 1; fi
    sleep 5
done
