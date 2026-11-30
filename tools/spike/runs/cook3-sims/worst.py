# Worst case: no credit for anything before re-submersion; whole patty restarts at START C in a 63.0 C bath,
# slow alpha, outer-bag air gap modelled as a low surface h. Prints minutes to 6 log at the centre.
import sys; sys.path.insert(0,sys.argv[1]); import sim3
from sim3 import *
for L in (0.019,0.022,0.025):
    sim3.L=L
    for h in (95,50,30,20):
        for start in (4.0,0.0,-8.0):
            MODELS['w']=(1.08e-7,h)
            o,_,_=run('w',lambda t:62.9,14000,start=start)
            s=first(o,lambda r:r[2]>=6)
            print(f"{L*1000:.0f}mm h={h:3d} start {start:5.1f}: safe {s/60:6.1f} min")
