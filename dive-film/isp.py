"""Builds the ISPC kernels on demand and loads them."""
import subprocess,os,ctypes,glob,numpy as np
from concurrent.futures import ThreadPoolExecutor
HERE=os.path.dirname(os.path.abspath(__file__)); W=os.environ.get('FILM_WORK','/tmp/film'); os.makedirs(W,exist_ok=True)
def load(name):
    so=f'{W}/{name}.so'; src=[f'{HERE}/{name}.ispc']+glob.glob(HERE+'/*.isph')
    if not os.path.exists(so) or os.path.getmtime(so)<max(map(os.path.getmtime,src)):
        subprocess.check_call(['ispc','-O3','--opt=fast-math','--pic','--target=avx512skx-x16','--woff','-I',HERE,src[0],'-o',f'{W}/{name}.o']); tmp=so+str(os.getpid()); subprocess.check_call(['gcc','-shared','-o',tmp,f'{W}/{name}.o','-lm']); os.replace(tmp,so)
    return ctypes.CDLL(so)
def fp(a): return a.ctypes.data_as(ctypes.c_void_p)
NTH=4; pool=ThreadPoolExecutor(NTH)
_n=None
def lib():
    global _n
    if _n is None: _n=load('noise')
    return _n
def _chunks(n): e=np.linspace(0,n,NTH*3+1).astype(int); return zip(e[:-1],e[1:])
def vn(p,o=1,s=0):
    L=lib(); P=np.ascontiguousarray(p,np.float32).reshape(-1,3); O=np.empty(len(P),np.float32)
    list(pool.map(lambda c:L.n_v(fp(P[c[0]:]),fp(O[c[0]:]),ctypes.c_int64(c[1]-c[0]),o,s),_chunks(len(P)))); return O.reshape(p.shape[:-1])
def wn(p,s=0):
    L=lib(); P=np.ascontiguousarray(p,np.float32).reshape(-1,3); O=np.empty((3,len(P)),np.float32)
    list(pool.map(lambda c:L.n_w(fp(P[c[0]:]),fp(O[0,c[0]:]),fp(O[1,c[0]:]),fp(O[2,c[0]:]),ctypes.c_int64(c[1]-c[0]),s),_chunks(len(P)))); return [o.reshape(p.shape[:-1]) for o in O]
