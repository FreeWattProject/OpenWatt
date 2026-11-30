# Cook 3 re-plan: 1-D slab FD (half thickness, symmetric), Robin BC, bath model, Listeria 6D at centre.
import sys, csv, math
L=0.019; N=15; k=0.48; rho=1050; cp=3600
MODELS={'slow':(1.08e-7,95),'nom':(1.35e-7,110),'fast':(1.48e-7,155)}
def psat(T): return 0.61094*math.exp(17.625*T/(T+243.04))
def lr_rate(T): return 10**((T-70)/7.5)/20.0
def run(model, water_fn, t_end, start=0.0, dt=0.5):
    a,h=MODELS[model]; dx=(L/2)/N; T=[start]*(N+1)  # i=0 centre, i=N surface
    lr=0; out=[]; t=0; peak=-99; edge_ex=0; e_i=N-round(0.002/dx)
    while t<=t_end:
        Tw=water_fn(t)
        new=T[:]
        for i in range(N+1):
            if i==0: lap=2*(T[1]-T[0])/dx**2
            elif i==N:
                ghost=T[N-1]+2*dx*h/k*(Tw-T[N]); lap=(ghost-2*T[N]+T[N-1])/dx**2
            else: lap=(T[i+1]-2*T[i]+T[i-1])/dx**2
            new[i]=T[i]+a*dt*lap
        if T[0]>=50: lr+=dt*lr_rate(T[0])
        T=new; peak=max(peak,T[0]); edge_ex+=max(0,T[e_i]-63)*dt/60
        out.append((t,T[0],lr,T[e_i])); t+=dt
    return out,peak,edge_ex
def first(out,cond):
    for r in out:
        if cond(r): return r[0]
    return None
