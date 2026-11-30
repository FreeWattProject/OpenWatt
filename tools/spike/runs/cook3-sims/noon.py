# Centre log reduction at 12:00 on the measured water. Gaps (no reading) filled with the dip minimum 62.25 C and h/3
# (pump off). After the last reading, water held at 62.85 C. Restart cases: cold at 09:33 (log t = 1862 s).
import sys, csv; sys.path.insert(0, sys.argv[1]); import sim3; from sim3 import *
rows=[r for r in csv.reader(open(sys.argv[2])) if r and r[0][0].isdigit()]
pts=[(float(r[0]), float(r[1]) if r[1] else None) for r in rows]
NOON=float(sys.argv[3]); last=pts[-1][0]
def water(t):
    if t>last: return 62.85, False
    lo,hi=0,len(pts)-1
    while hi-lo>1:
        m=(lo+hi)//2
        if pts[m][0]<=t: lo=m
        else: hi=m
    a,b=pts[lo],pts[hi]
    if a[1] is None or b[1] is None: return 62.25, True
    return a[1]+(b[1]-a[1])*(t-a[0])/max(1e-9,b[0]-a[0]), False
def run_case(alpha,h,start,t0,L):
    sim3.L=L; dx=(L/2)/N; T=[start]*(N+1); lr=0; t=t0; dt=0.5
    while t<NOON:
        Tw,gap=water(t); hh=h/3 if gap else h
        new=T[:]
        for i in range(N+1):
            if i==0: lap=2*(T[1]-T[0])/dx**2
            elif i==N: ghost=T[N-1]+2*dx*hh/k*(Tw-T[N]); lap=(ghost-2*T[N]+T[N-1])/dx**2
            else: lap=(T[i+1]-2*T[i]+T[i-1])/dx**2
            new[i]=T[i]+alpha*dt*lap
        if T[0]>=50: lr+=dt*lr_rate(T[0])
        T=new; t+=dt
    return lr
print("last reading t=%.0f"%last)
for name,t0 in (("from food-in 09:02 (ignores the float)",0),("cold restart 09:33",1862)):
    for L in (0.019,0.022):
        for h in (95,50):
            for start in (0,-8):
                print(f"{name:40s} {L*1000:.0f}mm h={h:3d} start {start:3d}: {run_case(1.08e-7,h,start,t0,L):6.1f} log")
