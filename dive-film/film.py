"""film.py world|eye|encode ...  Frames are kept as linear half-float so the grade can change without re-rendering.
The scenes are nested, never cut: BH is seen through the pupil, Earth inside the BH shadow, the abyss inside the pupil again."""
import sys,os,time,numpy as np,subprocess
import isp; from cam import *
W,H=1920,1080; WK=isp.W; OUT=os.environ.get('FILM_FRAMES',WK+'/frames'); os.makedirs(OUT,exist_ok=True)
# --- eye camera
EYE_A=(0,160); EYE_B=(1040,1200); PLANE=9.9
_dA=key((0,np.log(58)),(40,np.log(52)),(80,np.log(38)),(115,np.log(21)),(142,np.log(10.5)),(160,np.log(5.6)),kind='p')
_dB=key((1040,np.log(5.6)),(1056,np.log(9.5)),(1080,np.log(21)),(1108,np.log(38)),(1140,np.log(49)),(1200,np.log(55)),kind='p')
_pr=key((0,1.95),(78,1.95),(88,2.12),(98,2.08),(110,2.28),(140,2.50),(160,2.55),(1040,2.55),(1080,2.40),(1120,2.05),(1132,1.92),(1200,2.0),kind='p')
_bl=key((0,0),(1164,0),(1168,.10),(1172,.55),(1176,.92),(1179,1.),(1200,1.),kind='p')
def eye_state(f):
    d=float(np.exp((_dA if f<600 else _dB)(f))); s=float(ss(5.6,40,d)); w=lambda a,b,c:np.sin(f*a+b)*c
    return dict(z=PLANE+d,x=s*(w(.021,0,.35)+w(.05,2,.10)),y=s*(w(.017,1,.28)+w(.043,.5,.08))-.15*s,roll=s*.012*np.sin(f*.013+.4),pr=float(_pr(f)),blink=float(_bl(f)),gx=0.,gy=0.)
def eye_range(a): return EYE_A[0]<=a<=EYE_A[1] or EYE_B[0]<=a<EYE_B[1]
def bh_gain(f): return float(ss(66,132,f))
def pupil_px(f):      # nothing outside the pupil can be seen while the iris is still in frame
    if not(EYE_A[0]<=f<=EYE_A[1] or EYE_B[0]<=f<EYE_B[1]): return 1e5
    s=eye_state(f); return s['pr']/(np.tan(np.radians(20))*(s['z']-PLANE))*W/2*1.06+W*.02
def subs(f):
    if f<414: return 4
    if f<570: return 8
    if f<664: return 8
    if f<770: return 4
    if f<802: return 10
    if f<840: return 6
    return 4 if f<935 else 6
def world(f):
    b=np.zeros((H,W,3),np.float32); import march
    if 60<=f<414:
        k=march.black_hole(f,W,H,subs(f),pupil_px(f)); pulse=1+.16*np.exp(-((f-160)%BEAT)/7.)*(f>=160)
        b=k[...,:3]*bh_gain(f)*pulse; cap=k[...,3:4]
        if f>=366:
            g=float(ss(366,392,f)); m=(cap[...,0]>.004); s=march.storm(f,W,H,8,m)[...,:3] if m.any() else 0; b=b+s*cap*g
    elif 414<=f<1100:
        m=None
        if f>=1040: yy,xx=np.mgrid[:H,:W]; m=(np.hypot(xx-W/2,yy-H/2)<pupil_px(f))
        b=march.storm(f if f<1046 else 1046+(f-1046)*.15,W,H,subs(f),m)[...,:3]
        if f>=1046: b=b*float(1-ss(1046,1092,f))
    return b
# --- finishing
def aces(x):
    M1=np.array([[.59719,.35458,.04823],[.07600,.90834,.01566],[.02840,.13383,.83777]],np.float32); M2=np.array([[1.60475,-.53108,-.07367],[-.10208,1.10813,-.00605],[-.00327,-.07276,1.07602]],np.float32)
    v=x@M1.T; v=(v*(v+.0245786)-.000090537)/(v*(.983729*v+.4329510)+.238081); return np.clip(v@M2.T,0,1)
_ex=key((0,1.),(1200,1.),kind='p')
def grade(f,x):
    import cv2
    ex=np.interp(f,(0,60,150,175,300,360,400,440,520,600,640,690,770,800,812,880,960,1035,1050,1130,1200),(1.9,1.9,1.7,1.45,1.25,1.15,1.4,1.75,1.6,1.22,1.40,1.75,1.7,1.7,1.45,1.6,2.05,2.1,1.9,1.9,1.9)); x=x*ex
    h2=cv2.resize(x,(W//4,H//4),interpolation=cv2.INTER_AREA); h2=np.minimum(h2,30); bl=0
    for s,w in((2.,.40),(6,.30),(17,.19),(46,.11)): bl=bl+cv2.GaussianBlur(h2,(0,0),s)*w
    k=float(np.interp(f,(0,140,180,380,420,560,640,800,840,1000,1060),(.05,.05,.16,.14,.12,.06,.07,.09,.12,.08,.05))); x=x*(1-k)+cv2.resize(bl,(W,H),interpolation=cv2.INTER_CUBIC)*k; x=np.maximum(x,0)
    global _vg,_mx
    try: _vg
    except NameError:
        yy,xx=np.mgrid[0:H,0:W].astype(np.float32); xx=(xx-W/2)/(W/2); yy=(yy-H/2)/(W/2); r2=xx*xx+yy*yy; _vg=(1-.30*np.clip(r2/1.3,0,1)**1.25)[...,None]
        s=1+.0011*r2; _mx=((xx*s+1)*W/2,(yy*s+H/W)*W/2),((xx/s+1)*W/2,(yy/s+H/W)*W/2)
    x=np.ascontiguousarray(x); x=np.stack([cv2.remap(x[...,0],*_mx[1],cv2.INTER_LINEAR,borderMode=cv2.BORDER_REFLECT),x[...,1],cv2.remap(x[...,2],*_mx[0],cv2.INTER_LINEAR,borderMode=cv2.BORDER_REFLECT)],-1)*_vg       # faint lens fringing + falloff
    y=aces(x*1.05); y=np.where(y<=.0031308,12.92*y,1.055*np.power(np.maximum(y,1e-8),1/2.4)-.055)
    l=y.mean(-1,keepdims=True); y=l+(y-l)*1.02
    g=np.random.default_rng(f).standard_normal((H,W)).astype(np.float32); g=cv2.GaussianBlur(g,(0,0),.65)*1.9; y=y+(g*(.0085+.012*np.sqrt(np.clip(l[...,0],0,1))*(1-l[...,0])))[...,None]
    y*=float(ss(-1,16,f))*float(1-ss(1172,1190,f)); return y
def wload(f):        # re-rendered frames win; a missing frame must stop the encode
    for d in os.environ.get('FILM_PATCH','').split(':')+[OUT]:
        p=f'{d}/w{f:04d}.npy'
        if d and os.path.exists(p): return np.load(p).astype(np.float32)
    raise FileNotFoundError(f'world frame {f}')
def final(f):
    b=wload(f) if 60<=f<1092 else np.zeros((H,W,3),np.float32)
    if 480<=f<626:   # the fast fall: close the gaps between motion-blur samples
        import motionfill; b=motionfill.fill(b,wload(f+1),subs(f),.5-.34*float(ss(560,590,f)))
    if eye_range(f):
        from prev import rd; e=rd(f'{OUT}/e{f:04d}.exr'); b=e[...,:3]+b*(1-e[...,3:4])
    return grade(f,b)
if __name__=='__main__':
    m=sys.argv[1]; fr=range(int(sys.argv[2]),int(sys.argv[3]),int(sys.argv[4]) if len(sys.argv)>4 else 1)
    if m=='world':
        for f in fr:
            p=f'{OUT}/w{f:04d}.npy'
            if os.path.exists(p) or not 60<=f<1092: continue
            t=time.time(); np.save(p+'.tmp.npy',world(f).astype(np.float16)); os.replace(p+'.tmp.npy',p); print(f,round(time.time()-t,1),flush=True)
    elif m=='eye':
        import eye,bpy; eye.build_static(); eye.setup((W,H),int(os.environ.get('SPP','10'))); eye.use_baked(); lb=None; lp=None
        for f in fr:
            p=f'{OUT}/e{f:04d}.exr'
            if os.path.exists(p) or not eye_range(f): continue
            t=time.time(); s=eye_state(f)
            if lb is None: eye.lid_objects(0); lb=0.
            if s['blink']!=lb: eye.pose(s['blink']); lb=s['blink']
            if s['pr']!=lp: eye.iris_object(s['pr']); lp=s['pr']
            eye.attach(s['pr']); eye.camera(s['z'],s['x'],s['y'],-(s['y'])/s['z']*0,0,s['roll'],focus=s['z']-10.2,fnum_blur=.35 if s['z']>30 else .12); bpy.context.scene.cycles.seed=f; eye.render(p); print('EYE',f,round(time.time()-t,1),flush=True)
    elif m=='still':
        import cv2
        for f in fr: cv2.imwrite(f'{WK}/f{f:04d}.jpg',(np.clip(final(f),0,1)[...,::-1]*255).astype(np.uint8),[1,92])
    elif m=='encode':   # film.py encode a b step out.mp4 audio
        from concurrent.futures import ThreadPoolExecutor
        out,aud=sys.argv[5],sys.argv[6]; p=subprocess.Popen(['ffmpeg','-y','-loglevel','error','-f','rawvideo','-pix_fmt','rgb48le','-s',f'{W}x{H}','-r','24','-i','-']+(['-i',aud] if aud!='-' else [])+['-vf','scale=out_color_matrix=bt709:out_range=tv,format=yuv420p','-c:v','libx264','-preset','medium','-crf','15','-profile:v','high','-colorspace','bt709','-color_primaries','bt709','-color_trc','bt709','-c:a','aac','-b:a','320k','-movflags','+faststart',out],stdin=subprocess.PIPE)
        L=list(fr); final(L[0])      # build the shared grading tables before the threads start
        with ThreadPoolExecutor(3) as ex:
            for i in range(0,len(L),12):
                for y in ex.map(final,L[i:i+12]): p.stdin.write((np.clip(y,0,1)*65535+.5).astype('<u2').tobytes())
        p.stdin.close(); p.wait()
