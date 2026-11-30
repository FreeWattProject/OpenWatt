import sys, csv, math; sys.path.insert(0, sys.argv[1]); from sim3 import *
import sim3
log=[(float(r[0]),float(r[1])) for r in csv.reader(open(sys.argv[2])) if r and r[0][0].isdigit()]
tnow=log[-1][0]; T0off=float(sys.argv[3]) if len(sys.argv)>3 else 0  # food-in relative to log t=0
C=26000+0.75*4186; UA=0.35; E=4.6; P=850; A=6*45.6e-4/2*2  # 3 patties x 2 faces x 45.6 cm2
def meas(t):
    for i in range(1,len(log)):
        if log[i][0]>=t: a,b=log[i-1],log[i]; return a[1]+(b[1]-a[1])*(t-a[0])/(b[0]-a[0])
    return log[-1][1]
def bath_traj(high, drop_at, t_end, dt=0.5):
    # coupled water + nominal food surface (approx food uptake from h*A*(Tw-Ts) with nominal model)
    a,h=MODELS['nom']; dx=(L/2)/N; T=[0.0]*(N+1); Tw=meas(tnow); w={}
    t=0
    while t<=t_end:
        if t<=tnow: Tw=meas(t)
        else:
            sp = high if t<drop_at else 63.0
            q = P if Tw<sp-0.05 else 0
            loss=UA*(Tw-21)+E*(psat(Tw)-0.5*psat(21))+h*A*(Tw-T[N])
            Tw+= (q-loss)/C*dt
            if q==0 and Tw<sp: Tw=max(Tw, sp-0.05)  # thermostat holds
        w[round(t*2)]=Tw
        new=T[:]
        for i in range(N+1):
            if i==0: lap=2*(T[1]-T[0])/dx**2
            elif i==N: ghost=T[N-1]+2*dx*h/k*(Tw-T[N]); lap=(ghost-2*T[N]+T[N-1])/dx**2
            else: lap=(T[i+1]-2*T[i]+T[i-1])/dx**2
            new[i]=T[i]+a*dt*lap
        T=new; t+=dt
    return lambda t: w[min(round(t*2), max(w))]
def evaluate(high, drop_at, t_end=6000):
    wf=bath_traj(high, drop_at, t_end)
    on,np_,ne=run('nom',wf,t_end); of,fp,_=run('fast',wf,t_end)
    os_,_,_=run('slow',wf,t_end); oi,_,_=run('slow',wf,t_end,start=-8)
    sim3.L=0.022; o22,_,_=run('slow',wf,t_end); sim3.L=0.019
    s=lambda o: (first(o,lambda r:r[2]>=6) or 1e9)/60
    return dict(done=(first(on,lambda r:r[1]>=62.5) or 1e9)/60, nompk=np_, fastpk=fp, edge=ne,
                safe=s(os_), safe_ice=s(oi), safe22=s(o22), wpeak=max(wf(t) for t in range(0,t_end,10)))
print('now t=%.0f s, water %.2f'%(tnow, log[-1][1]))
for high in [float(x) for x in sys.argv[4].split(',')]:
    for d in [int(x) for x in sys.argv[5].split(",")]:
        r=evaluate(high,d)
        ok = r['nompk']<=63.5 and r['fastpk']<=64.5
        print(f"high {high} drop@{d/60:5.1f}m  done {r['done']:5.1f} nomPk {r['nompk']:.2f} fastPk {r['fastpk']:.2f} edge {r['edge']:4.0f} safe {r['safe']:5.1f} ice-8 {r['safe_ice']:5.1f} 22mm {r['safe22']:5.1f} wpk {r['wpeak']:.1f} {'OK' if ok else '--'}")
