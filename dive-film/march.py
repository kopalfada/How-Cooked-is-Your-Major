import numpy as np,ctypes,isp
from cam import *
def run(lib,P,W,H,buf,threads=isp.NTH):
    P=np.asarray(P,np.float32); rows=range(0,H,24)
    list(isp.pool.map(lambda y:lib.render(isp.fp(buf),W,H,y,min(y+24,H),isp.fp(P)),rows))
# ---- black hole camera 
_r=key((60,58),(160,34),(240,20),(310,12),(350,9.6),(380,7.1),(400,5.3),(408,3.5),(414,1.9),kind='p')
_el=key((60,.20),(160,.17),(260,.115),(330,.12),(372,.30),(400,.55)); _az=key((60,-.6),(200,-.25),(300,.35),(400,1.25)); _rl=key((60,-.30),(160,-.22),(280,.06),(400,.42))
_yaw=key((60,0),(160,0),(230,.05),(300,.07),(350,.0),(400,0),kind='p')
def bh_cam(f):
    r,e,a=float(_r(f)),float(_el(f)),float(_az(f)); p=r*np.array([np.cos(e)*np.sin(a),np.sin(e),np.cos(e)*np.cos(a)])
    C=look(p,np.zeros(3),roll=float(_rl(f))); y=float(_yaw(f)); C[9:12]+=C[3:6]*y; C[9:12]/=np.linalg.norm(C[9:12]); C[3:6]=np.cross(C[9:12],C[6:9]); return C
_bh=None
def black_hole(f,W,H,ns=4,rad=1e5):
    global _bh; _bh=_bh or isp.load('bh'); b=np.zeros((H,W,4),np.float32)
    for i in range(ns):
        t=f+(i+.5)/ns*.5; run(_bh,[*bh_cam(t),np.tan(np.radians(27)),t/FPS,*HALTON[i],f*8+i,1/ns,1.,1.,rad],W,H,b)
    return b
# ---- Earth -> hurricane -> ocean. Storm sits just east of the Bahamas.
LAT,LON=np.radians(23.6),np.radians(-70.5)
_up=np.array([np.cos(LAT)*np.cos(LON),np.sin(LAT),np.cos(LAT)*np.sin(LON)]); _ea=np.array([-np.sin(LON),0,np.cos(LON)]); _no=np.array([-np.sin(LAT)*np.cos(LON),np.cos(LAT),-np.sin(LAT)*np.sin(LON)])
SUN_EL,SUN_AZ=np.radians(31),np.radians(248)      # late afternoon light from the west-south-west
SUN=np.array([np.cos(SUN_EL)*np.sin(SUN_AZ),np.sin(SUN_EL),-np.cos(SUN_EL)*np.cos(SUN_AZ)])
_la=key((370,np.log(2.4e6)),(400,np.log(5.2e5)),(430,np.log(9.5e4)),(462,np.log(33000)),(500,np.log(21000)),(540,np.log(8200)),(575,np.log(2000)),(605,np.log(430)),(622,np.log(98)),(640,np.log(19)),(656,np.log(10.5)),(684,np.log(5.6)),(722,np.log(2.1)),(752,np.log(.62)),(776,np.log(.14)),(792,np.log(.022)),kind='p')
def altitude(f):
    if f<=792: return float(np.exp(_la(f)))
    return float(PchipInterpolator((792,797,800,806,820,850,890,935,960,985,1010,1045),np.array((22,8.5,2.2,-3.0,-7,-10,-13.5,-17.6,-24.5,-46,-80,-108))/1000)(min(f,1045)))
_tilt=key((370,.72),(462,.66),(520,.42),(570,.14),(605,0),(640,0),kind='p')          # angle away from the zenith
_pit=key((626,-1.5707),(640,-1.30),(660,-.62),(688,-.10),(715,.15),(742,.22),(764,.13),(786,-.26),(800,-.50),(812,.05),(832,.62),(856,.50),(884,.06),(920,-.05),(948,-.20),(985,-.80),(1015,-.842),(1050,-.842),kind='p')
SW_AZ=np.arctan2(SUN[0],-SUN[2]); _hs=np.hypot(SUN[0],SUN[2])/1.333; SW_EL=np.arccos(_hs)          # refracted sun
_head=key((626,0.),(642,-.10),(664,-.42),(700,-1.02),(742,-1.66),(775,-1.93),(812,-1.98),(840,SW_AZ+.03),(884,SW_AZ+.55),(925,SW_AZ+.95),(960,SW_AZ+1.6),(1000,SW_AZ+np.pi),(1050,SW_AZ+np.pi),kind='p')
_px=key((626,0),(690,2.0),(760,5.3),(780,5.592),(800,5.6),(1050,5.63)); _pz=key((626,0),(690,-.6),(760,-1.92),(780,-2.046),(800,-2.05),(1050,-2.08))
_rollS=key((370,.5),(460,.33),(540,.12),(600,-.25),(626,-.40),(640,-.34),(690,0),(1050,0),kind='p')
def storm_cam(f):
    h=altitude(f); 
    if f<626:
        a=float(_tilt(f)); D=np.array([-np.sin(a)*.22,np.cos(a),-np.sin(a)*.30]); D/=np.linalg.norm(D)
        c=np.array([0,-6371.,0]); p=c+D*(6371+h) if a>0 else np.array([0,h,0.])
        w=float(ss(500,590,f)); tgt=c*(1-w); fw=tgt-p; fw/=np.linalg.norm(fw)
        if a<1e-4: fw=np.array([0,-1.,0])
        H=np.array([0,0,-1.])
    else:
        k=1 if f<800 else 1; p=np.array([float(_px(f)),h,float(_pz(f))]); pt,hd=float(_pit(f)),float(_head(f)); H=np.array([np.sin(hd),0,-np.cos(hd)]); fw=H*np.cos(pt)+np.array([0,np.sin(pt),0])
        up=-H*np.sin(pt)+np.array([0,np.cos(pt),0]); r=np.cross(fw,up); rl=float(_rollS(f)); c_,s_=np.cos(rl),np.sin(rl); return np.concatenate([p,r*c_+up*s_,up*c_-r*s_,fw])
    up=H*(-fw[1])+np.array([0,1,0])*np.dot(fw,H); r=np.cross(fw,up); r/=np.linalg.norm(r); up=np.cross(r,fw); rl=float(_rollS(f)); c_,s_=np.cos(rl),np.sin(rl)
    return np.concatenate([p,r*c_+up*s_,up*c_-r*s_,fw])
FLASH=[(660,60,9,-1),(664,60,9,-.5),(700,150,8,1.),(720,95,7,1.),(724,95,7,.6),(741,30,8,.7),(760,170,9,1.1)]      # (frame, bearing deg from heading, height, strength) on the beat
_st=None; TAN=np.tan(np.radians(27))
_wo=key((850,-1.15),(868,-.80),(890,-.33),(915,-.06),(942,.10),(975,.45),(1010,1.2),kind='p'); _wd=key((850,23),(890,18.5),(930,15.5),(1010,17),kind='p')
def _wp(f,do=0.,dd=0.):
    a=float(_head(f))+float(_wo(f))+do; d=float(_wd(f))+dd; return np.array([_px(f)*1000+d*np.sin(a),_pz(f)*1000-d*np.cos(a)])
def whales(f):
    # bar 12: a mother and calf pass, the camera drifts with them
    o=[]
    for do,dd,y,sc in((0,0,-15.6,1.),(-.055,-3.2,-12.7,.44)):
        c=_wp(f,do,dd); v=_wp(f+2,do,dd)-_wp(f-2,do,dd); t=(f-880)/24; o+=[c[0],y-.95*t+.25*np.sin(t*1.1+do*20),c[1],np.arctan2(v[1],v[0]),-.03+.04*np.sin(t+do*9),sc]
    return o
_ca=None
def _carry(t):   # the plunge outruns the sunbeams: let their pattern travel with the camera, easing to rest by frame 880
    global _ca
    if _ca is None:
        g=np.arange(798,881,.25); q=np.array([[_px(x)*1000,_pz(x)*1000] for x in g],float).reshape(len(g),2); w=.92*(1-ss(836,880,(g[1:]+g[:-1])/2)); st=np.diff(q,axis=0)*np.asarray(w)[:,None]
        _ca=g,np.vstack([np.cumsum(st[::-1],axis=0)[::-1],np.zeros((1,2))])
    return [np.interp(t,_ca[0],_ca[1][:,i]) if t<880.5 else 0. for i in(0,1)]
def storm(f,W,H,ns=4,mask=None):
    global _st
    if _st is None:
        _st=isp.load('storm'),*[np.load(f'{isp.W}/{n}.npy') for n in('alb','cl','city','tile','lo')]
    L,*T=_st; b=np.zeros((H,W,4),np.float32); m=np.ones((H,W),np.uint8) if mask is None else np.ascontiguousarray(mask,np.uint8)
    for i in range(ns):
        t=f+(i+.5)/ns*(.5-.34*float(ss(560,590,f)*(1-ss(640,660,f)))-.36*float(ss(752,772,f)*(1-ss(799,802,f)))-.41*float(ss(930,945,f))); P=np.zeros(64,np.float32); P[:12]=storm_cam(t); P[12]=TAN; P[13]=t/FPS; P[14:16]=HALTON[i%8]; P[16]=f*8+i; P[17]=1/ns; P[18]=1.; P[20:23]=SUN; P[23]=3.4*(1-.32*float(ss(800,812,t)))
        P[24:27]=_ea; P[27:30]=_up; P[30:33]=-_no
        k=0
        for(ff,brg,ht,s) in FLASH:
            if 0<=t-ff<14 and k<2:
                a=float(_head(ff))+np.radians(brg)*.35; r=20+6*(k); e=np.exp(-(t-ff)/2.6)*(1+.6*np.sin((t-ff)*2.6))*abs(s); P[33+k*4:37+k*4]=[P[0]+r*np.sin(a),ht,P[2]-r*np.cos(a),e*3.2]; k+=1
        P[41]=float(np.interp(t,(799,801,808,822,846),(1,1,.72,.32,0))); P[42]=float(np.interp(t,(800,830,950,1010),(.8,.9,.95,1.))); P[43]=1 if 850<t<1010 else 0; P[44]=float(ss(1000,1045,t)); P[45]=float(ss(938,1005,t))
        P[46:58]=whales(t); P[58:60]=_carry(t)
        A=[isp.fp(x) for x in T]; rows=list(range(0,H,8)); PP=isp.fp(P); BF,MM=isp.fp(b),isp.fp(m)
        list(isp.pool.map(lambda y:L.render(BF,W,H,y,min(y+8,H),PP,*A,MM),rows))
    return b
