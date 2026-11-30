# sanity: constant 63 C bath, start 0 -> compare to CLI standard (done 0:46 nominal, safe 1:01 slow)
import sys; sys.path.insert(0,sys.argv[1]); from sim3 import *
o,_,_=run('nom',lambda t:63.0,5000); print('nom done',first(o,lambda r:r[1]>=62.5)/60)
o,_,_=run('slow',lambda t:63.0,6000); print('slow safe',first(o,lambda r:r[2]>=6)/60)
