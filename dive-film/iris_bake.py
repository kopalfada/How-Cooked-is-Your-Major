"""Paints the iris (colour + height) in polar space, strand by strand. x = angle, y = radius (0 pupil -> 1 limbus)."""
import numpy as np, cv2, sys
from scipy.ndimage import gaussian_filter1d, gaussian_filter
W,H=8192,1536
rng=np.random.default_rng(7)
def pnoise1(n,cells,seed):          # periodic smooth 1D noise
    r=np.random.default_rng(seed).standard_normal(cells)
    x=np.arange(n)/n*cells; i=x.astype(int); f=x-i; f=f*f*(3-2*f)
    return r[i%cells]*(1-f)+r[(i+1)%cells]*f
def pnoise2(cx,cy,seed,w=W,h=H):
    r=np.random.default_rng(seed).standard_normal((cy+2,cx)).astype(np.float32)
    r=np.concatenate([r[:,-2:],r,r[:,:3]],1)
    X,Y=np.meshgrid((np.arange(w)/w*cx+2).astype(np.float32),(np.arange(h)/h*cy).astype(np.float32))
    return cv2.remap(r,X,Y,cv2.INTER_CUBIC,borderMode=cv2.BORDER_REPLICATE)
def main(out):
    PAD=512
    hgt=np.zeros((H,W+2*PAD),np.float32); col=np.zeros((H,W+2*PAD,3),np.float32); cov=np.zeros((H,W+2*PAD),np.float32)
    ang=np.arange(W)
    collar=0.30+0.035*pnoise1(W,23,1)+0.02*pnoise1(W,61,2)+0.012*pnoise1(W,140,3)     # collarette radius
    # crypts: lens shaped holes that push strands aside
    ncr=30; crx=rng.uniform(0,W,ncr); cry=np.concatenate([rng.uniform(.33,.48,20),rng.uniform(.5,.78,10)]); 
    crw=rng.uniform(22,58,ncr); crh=rng.uniform(.03,.10,ncr)
    wander=[pnoise2(c,r,s) for c,r,s in((40,3,11),(120,6,12),(420,10,13))]
    def path(x0,y0,y1,n=40,amp=1.):
        t=np.linspace(0,1,n); y=y0+(y1-y0)*t; x=np.full(n,float(x0))
        yi=np.clip((y*H).astype(int),0,H-1); xi=(x.astype(int))%W
        x=x+amp*(30*wander[0][yi,xi]+13*wander[1][yi,xi]+5*wander[2][yi,xi])
        for k in range(ncr):
            dx=(x-crx[k]+W/2)%W-W/2
            m=np.exp(-((y-cry[k])/crh[k])**2); near=int(np.argmin(np.abs(y-cry[k])))
            x=x+np.sign(dx[near]+1e-6)*crw[k]*m*np.exp(-np.abs(dx)/(crw[k]*1.3))*np.clip(np.abs(dx)/(crw[k]*.35),0,1)
        return x,y
    def strand(x,y,w,h,c,alpha=1.):
        strand1(x,y,w,h,c,alpha)
        if x.min()<PAD: strand1(x+W,y,w,h,c,alpha)
        if x.max()>W-PAD: strand1(x-W,y,w,h,c,alpha)
    def strand1(x,y,w,h,c,alpha=1.):
        pts=np.stack([(x+PAD)*16,y*H*16],1).astype(np.int32)[None]
        x0=max(int(x.min()+PAD-w-4),0); x1=min(int(x.max()+PAD+w+4),W+2*PAD); y0=max(int(y.min()*H-w-4),0); y1=min(int(y.max()*H+w+4),H)
        if x1-x0<3 or y1-y0<3: return
        off=np.array([x0*16,y0*16],np.int32)
        m=np.zeros((y1-y0,x1-x0),np.uint8); cv2.polylines(m,pts-off,False,255,max(int(round(w)),1),cv2.LINE_AA,4)
        prof=m.astype(np.float32)/255
        if w>2.5:
            m2=np.zeros_like(m); cv2.polylines(m2,pts-off,False,255,max(int(round(w*.45)),1),cv2.LINE_AA,4)
            k=int(w)|1; prof=.55*prof+.45*cv2.GaussianBlur(m2.astype(np.float32)/255,(k,k),w*.28)*prof
        a=np.clip(prof*1.8,0,1)*alpha
        S=np.s_[y0:y1,x0:x1]
        nh=h*(.55+.45*prof)
        hgt[S]=hgt[S]*(1-a)+np.maximum(nh,hgt[S]*.75)*a
        col[S]=col[S]*(1-a[...,None])+np.asarray(c,np.float32)*(.45+.55*prof[...,None])*a[...,None]
    # palette, linear light
    deep=np.array([.012,.030,.050]); blue=np.array([.085,.215,.335]); ice=np.array([.235,.37,.45]); teal=np.array([.060,.200,.235])
    amber=np.array([.46,.185,.035]); gold=np.array([.60,.31,.075]); brown=np.array([.11,.036,.010])
    col[:]=deep; 
    sect=np.clip(.95+.45*pnoise1(W,7,91)+.25*pnoise1(W,29,92),.08,1)
    def zone(x,y): return np.clip((y-collar[int(x)%W])/.07+.5,0,1)
    # three layers from deep to surface
    for L,(N,wr,hr) in enumerate(((6500,(2,5),(.10,.30)),(7500,(1,4),(.30,.60)),(4200,(2,6),(.55,1.0)))):
        xs=rng.uniform(0,W,N)
        for i,x0 in enumerate(xs):
            inner=rng.random()<(.42 if L<2 else .38)
            c0=collar[int(x0)]
            if inner: y0=rng.uniform(0,.04); y1=c0+rng.uniform(-.05,.05)
            else:
                y0=c0+rng.uniform(-.05,.05); y1=rng.uniform(.75,1.02)
                if rng.random()<.35: y0=rng.uniform(c0,.75); y1=y0+rng.uniform(.12,.4)
            x,y=path(x0,y0,min(y1,1.))
            sh=(.35+.33*L)*rng.lognormal(0,.24)
            mid=.5*(y0+y1)
            if inner:
                c=amber*(1-rng.random()*.5)+gold*rng.random()*.35
                sv=sect[int(x0)]*rng.uniform(.5,1.1); sv=min(sv,1); c=c*sv+(blue*.7+teal*.5)*(1-sv)
                c=c*(.75+.25*rng.random())
            else:
                k=rng.random(); c=blue*(1-k)+(teal if rng.random()<.45 else ice)*k
                am=np.exp(-((y0-c0)/.16)**2)*rng.random()*.9*sect[int(x0)]
                c=c*(1-am)+amber*am
                if mid>.8: c=c*.7
            w=rng.uniform(*wr); h=rng.uniform(*hr)
            strand(x,y,w,h,c*sh*1.25,.9)
            if not inner and L==2 and rng.random()<.5:     # forks
                k=rng.integers(8,28); d=rng.choice([-1,1])*rng.uniform(6,26); t=np.clip((np.arange(len(x))-k)/8,0,1)
                strand((x+d*t)[k:],y[k:],w*.7,h*.95,c*sh*1.2,.9)
    # collarette: thick braided ridge
    for q in range(150):
        x0=rng.uniform(0,W); ln=rng.uniform(90,420); xx=np.linspace(x0,x0+ln,30); ii=xx.astype(int)%W
        yy=collar[ii]+rng.uniform(-.022,.022)+.012*np.sin(np.linspace(0,rng.uniform(3,9),30)+rng.uniform(0,6))
        c=(gold*.55+ice*.35)*rng.uniform(.5,1.0)
        strand(xx,yy,rng.uniform(4,10),rng.uniform(.8,1.),c,.62)
    # fold padding back
    fold=lambda a:a[:,PAD:-PAD].copy()
    hgt=fold(hgt); col=fold(col)
    yy=(np.arange(H)/H)[:,None].astype(np.float32)
    # crypts darken, sink
    for k in range(ncr):
        dx=(np.arange(W)-crx[k]+W/2)%W-W/2
        e=np.exp(-((dx/(crw[k]*.7))**2+((yy-cry[k])/(crh[k]*.8))**2)).astype(np.float32)
        hgt*=1-.5*e; col*=(1-.35*e)[...,None]
    # contraction furrows
    fur=np.zeros((H,W),np.float32)
    for q in range(5):
        yc=.56+.085*q+.012*pnoise1(W,17,40+q)[None]; amp=np.clip(.6+.7*pnoise1(W,9,60+q),0,1.2)[None]
        fur+=amp*np.exp(-((yy-yc)/.011)**2)
    hgt-=.22*fur; col*=(1-.16*np.clip(fur,0,1))[...,None]
    soft=cv2.GaussianBlur(col,(0,0),2.2); col=.6*col+.4*soft; soft=cv2.GaussianBlur(col,(0,0),14); col=col*.8+.2*soft
    macro=pnoise2(26,4,71)*.11+pnoise2(90,8,72)*.08
    col*=np.clip(1+macro,.4,1.7)[...,None]
    # small pigment freckles
    for q in range(26):
        cx,cy=rng.uniform(0,W),rng.uniform(.4,.95); r=rng.uniform(7,26)
        dx=(np.arange(W)-cx+W/2)%W-W/2
        e=np.exp(-((dx/r)**2+((yy-cy)*H/r/1.4)**2)).astype(np.float32)*rng.uniform(.4,.85)
        col=col*(1-e[...,None])+brown*e[...,None]
    # pupillary ruff + limbal ring
    ruff=np.clip(1-yy/(.022+.007*pnoise1(W,210,81)[None]+.004*pnoise1(W,90,82)[None]),0,1); ruff=np.clip(ruff*3,0,1).astype(np.float32)
    col=col*(1-ruff[...,None])+brown*.35*ruff[...,None]; hgt=hgt*(1-ruff)+(.75+.2*pnoise1(W,210,83)[None])*ruff
    limb=np.clip((yy-.84-.02*pnoise1(W,31,84)[None])/.16,0,1).astype(np.float32); limb=limb*limb*(3-2*limb)
    col=col*(1-.90*limb[...,None])+np.array([.010,.018,.026],np.float32)*limb[...,None]
    col=col*1.5; np.savez(out,col=np.clip(col,0,1).astype(np.float16),hgt=np.clip(hgt,-.3,1.1).astype(np.float16))
    a=np.linspace(0,2*np.pi,1); 
    n=1400; Y,X=np.mgrid[:n,:n]; X=(X-n/2)/(n/2)*1.05; Y=(Y-n/2)/(n/2)*1.05; r=np.hypot(X,Y); t=np.arctan2(Y,X)%(2*np.pi)
    rho=(r-.36)/(1-.36)
    im=cv2.remap(col.astype(np.float32),(t/(2*np.pi)*(W-1)).astype(np.float32),(rho*(H-1)).astype(np.float32),cv2.INTER_AREA)
    im[(rho<0)|(rho>1)]=0
    cv2.imwrite(out.replace('.npz','.png'),(np.clip(im*1.2,0,1)[...,::-1]**(1/2.2)*255).astype(np.uint8))
main(sys.argv[1])
