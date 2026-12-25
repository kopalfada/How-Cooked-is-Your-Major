"""camera helpers + shot timing. 24 fps, 72 BPM: a beat = 20 frames, a bar = 80 frames, 15 bars = 50 s exactly."""
import numpy as np
from scipy.interpolate import PchipInterpolator, CubicSpline
FPS=24; BEAT=20; BAR=80; N=1200
PUPIL_IN,HORIZON,CLOUDS,SPLASH,PUPIL_OUT=2*BAR,5*BAR,8*BAR,10*BAR,13*BAR
def key(*k,kind='c'):
    x,y=zip(*k); return (CubicSpline(x,y,bc_type='natural') if kind=='c' else PchipInterpolator(x,y))
def ss(a,b,x): t=np.clip((x-a)/(b-a),0,1); return t*t*(3-2*t)
def look(pos,tgt,up=(0,1,0),roll=0.):
    f=np.asarray(tgt,float)-pos; f/=np.linalg.norm(f); r=np.cross(f,up); r/=np.linalg.norm(r); u=np.cross(r,f)
    c,s=np.cos(roll),np.sin(roll); return np.concatenate([pos,r*c+u*s,u*c-r*s,f])
HALTON=np.array([[.5,.333],[.25,.667],[.75,.111],[.125,.444],[.625,.778],[.375,.222],[.875,.556],[.0625,.889]])
