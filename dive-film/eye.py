"""The human eye. Every vertex, vein, pore and lash is generated here and path-traced in Cycles.
Units: 1 = 1 mm.  x right, y up, z toward camera (matches Blender's default camera orientation)."""
import numpy as np, bpy, math, os, sys, time
from scipy.interpolate import CubicSpline, PchipInterpolator
from scipy.ndimage import gaussian_filter, gaussian_filter1d
import cv2
HERE=os.path.dirname(os.path.abspath(__file__))
WORK=os.environ.get('FILM_WORK','/tmp/film')
IRIS_R=5.95; IRIS_Z=9.9; FOV=40.0
rng=np.random.default_rng(3)

# ---------- noise ----------
import isp
def vnoise(p,s=0): return isp.vn(np.broadcast_to(p,p.shape),1,s)
def fbm(p,o=4,s=0): return isp.vn(p,o,s)
def worley(p,s=0): return isp.wn(p,s)
def sstep(a,b,x): t=np.clip((x-a)/(b-a),0,1); return t*t*(3-2*t)
def smax(a,b,k): h=np.clip(.5+.5*(a-b)/k,0,1); return b*(1-h)+a*h+k*h*(1-h)

# ---------- eyeball / contact surface ----------
def ballz(x,y): return 12.*np.sqrt(np.maximum(.004,1-(x/17.)**2-(y/12.6)**2))
def scleraz(x,y):
    r=np.hypot(x,y); z=ballz(x,y); R=7.9; zl=ballz(np.full_like(r,5.9),0*r)
    corn=zl-.03+np.sqrt(np.maximum(R*R-r*r,0))-math.sqrt(R*R-5.9**2)
    w=sstep(5.5,6.5,r); return corn*(1-w)+z*w
MED=(-16.3,-1.9); LAT=(13.6,.35)
def contour(blink,n=1500):
    ux=[MED[0],-15.2,-13.0,-9.5,-5,-1,3.5,8,11.6,LAT[0]]; uy=[MED[1],-1.0,.35,2.55,4.25,4.85,4.6,3.35,1.75,LAT[1]]
    lx=[MED[0],-15.1,-13.0,-9.5,-5,0,4,8,11.4,LAT[0]]; ly=[MED[1],-2.45,-2.85,-3.85,-5.05,-5.7,-5.6,-4.4,-2.2,LAT[1]]
    U=PchipInterpolator(ux,uy); L=PchipInterpolator(lx,ly)
    x=MED[0]+(LAT[0]-MED[0])*(.5-.5*np.cos(np.linspace(0,np.pi,900)))
    yu,yl=U(x),L(x); mid=yl+ .16*(yu-yl)
    yu2=yu+(mid+.02-yu)*blink; yl2=yl+(mid-yl)*blink*.9
    px=np.concatenate([x,x[::-1][1:-1]]); py=np.concatenate([yu2,yl2[::-1][1:-1]])
    seg=np.hypot(np.diff(np.r_[px,px[0]]),np.diff(np.r_[py,py[0]])); s=np.r_[0,np.cumsum(seg)]
    t=np.linspace(0,s[-1],n,endpoint=False)
    cx=np.interp(t,s,np.r_[px,px[0]]); cy=np.interp(t,s,np.r_[py,py[0]])
    cx=gaussian_filter1d(cx,3,mode='wrap'); cy=gaussian_filter1d(cy,3,mode='wrap')
    dx=np.gradient(np.r_[cx[-2:],cx,cx[:2]])[2:-2]; dy=np.gradient(np.r_[cy[-2:],cy,cy[:2]])[2:-2]; l=np.hypot(dx,dy)
    nx,ny=-dy/l,dx/l                         # outward (contour runs clockwise: up over the top, left->right)
    up=(np.arange(n)/n*s[-1])<s[len(x)-1]     # upper lid flag
    return cx,cy,nx,ny,up,s[-1]
def facez(x,y):
    z=7.2+.02*x+ .13*np.maximum(y-9,0)+.0*y
    z=z+ 6.5*sstep(-14,-34,x)-5.*sstep(12,34,x) + 1.2*sstep(-9,-18,y)
    return z
Q0=None
def skin(blink,NT=1500,detail=True):
    cx,cy,nx,ny,up,per=contour(blink,NT)
    NS=430
    q=np.linspace(0,1,NS); a=np.where(q<.12,q/.12*.55,.55+(np.maximum(q-.12,0)/.88)**1.55*27.)     # outward distance
    # directions relax from contour normal to smooth radial field
    ns=np.stack([gaussian_filter1d(v,NT/40,mode='wrap') for v in(nx,ny)],1); ns/=np.linalg.norm(ns,axis=1)[:,None]
    n0=np.stack([nx,ny],1); w=sstep(.2,6,a)[None,:,None]; 
    ang=np.arctan2(cy+.4,cx/2.1); rad=np.stack([np.cos(ang),np.sin(ang)],1); 
    w2=sstep(4,22,a)[None,:,None]
    d=n0[:,None]*(1-w)+ns[:,None]*w; d=d*(1-w2)+rad[:,None]*w2; d/=np.linalg.norm(d,axis=2,keepdims=True)
    da=np.diff(a,prepend=0)[None,:,None]; P=np.stack([cx,cy],1)[:,None]+np.cumsum(d*da,1)
    X,Y=P[...,0],P[...,1]; A=np.broadcast_to(a[None],X.shape)
    U=gaussian_filter1d(up.astype(float),18,mode='wrap')[:,None]
    corner=np.exp(-((cx-MED[0])/2.6)**2)[:,None]+.6*np.exp(-((cx-LAT[0])/1.6)**2)[:,None]
    T=(1.75*U+1.35*(1-U))*(1-.45*np.clip(corner,0,1))
    shelf=-.55+(T+.55)*np.sin(np.clip(a/.62,0,1)*np.pi/2)**.62       # lid margin, rounded edge
    base=ballz(X,Y)+.05+shelf[...] if shelf.ndim==2 else 0
    base=ballz(X,Y)+.05+T*0+(-.55+(T+.55)*(np.sin(np.clip(a/.62,0,1)*np.pi/2)**.62)[None])
    z=smax(base,facez(X,Y),2.6*sstep(.8,5,A)+.02)
    z=np.where(A<.8,base,z)
    # upper lid crease and the fold that hangs above it (opens up as the lid closes)
    op=1-blink; cf=(1-np.exp(-((X-LAT[0]-1)/7.5)**2))*(1-np.exp(-((X-MED[0]+1)/6.)**2))
    cr=6.1+ .5*vnoise(np.stack([X*.12,0*X,0*X],-1),5)-1.7*sstep(3,13,X)-2.4*sstep(-6,-15,X)
    cr=np.maximum(cr*op+8.6*blink,2.2)
    e=A-cr
    fold=(-1.25*np.exp(-(e/.42)**2)+2.1*sstep(-.1,2.6,e)*np.exp(-np.maximum(e-2.2,0)/9.))*(.25+.75*op)*(1-.62*np.exp(-((X-MED[0]+1.5)/4.5)**2))*(1-.45*np.exp(-((X-LAT[0]-3)/5.)**2))
    z=z+U*fold*sstep(1.2,3.,cr)
    for k,(o,am) in enumerate(((-2.1,.16),(-3.3,.10),(2.4,.22),(4.6,.2))):     # secondary creases
        wv=.35*vnoise(np.stack([X*.3,0*X+k,0*X],-1),6); z=z-cf*U*am*op*np.exp(-((e-o-wv)/.2)**2)*np.clip(.5+vnoise(np.stack([X*.18,0*X+3*k,0*X],-1),8),0,1)
    # lower lid: soft bag + creases that sweep down and out
    z=z+(1-U)*(.55*np.exp(-((A-3.4)/2.2)**2)-.55*np.exp(-((A-7.6-.12*X)/1.1)**2))
    for k,o in enumerate((2.0,3.1,4.6,6.0,8.6,10.6)):
        wv=.5*vnoise(np.stack([X*.22,0*X+k*3.3,0*X],-1),16)+.11*X*(k/6); z=z-cf*(1-U)*(.08+.03*k)*np.exp(-((A-o-wv)/.17)**2)*np.clip(.35+1.2*vnoise(np.stack([X*.15,0*X+5*k,0*X],-1),18),0,1)
    phi=np.arctan2(Y-LAT[1],X-LAT[0]+1.5); rl=np.hypot(Y-LAT[1],X-LAT[0]+1.5)
    for k,p0 in enumerate((-.62,-.38,-.12,.16,.40)): z=z-.12*np.exp(-((phi-p0-.10*vnoise(np.stack([rl*.35,0*X+4*k,0*X],-1),44))*rl/.20)**2)*sstep(2.5,5,rl)*(X>LAT[0])
    Pm=np.stack([X,Y,z],-1); m=sstep(.55,1.6,A)
    if detail:
        # use blink-invariant coordinates so the texture sticks to the moving lid
        th=np.arange(NT)/NT*per
        global Q0
        if Q0 is None or Q0.shape[0]!=NT: 
            if blink==0: Q0=np.stack([X,Y,0*X],-1)
            else: Q0=np.stack([*skin(0,NT,False)[:2],0*X],-1)
        Q=Q0
        z=z+m*(.16*fbm(Q*.45,3,20)+.06*fbm(Q*np.array([1.5,2.8,1]),3,24))
        d1,d2,_=worley(Q*np.array([1.15,1.35,1])+.35*np.stack([vnoise(Q*1.3,31),vnoise(Q*1.3,32),0*X],-1),30)
        pore=np.exp(-(d1/.17)**2)
        z=z-m*.13*pore*np.clip(.6+vnoise(Q*.3,33),0,1)
        c1,c2,_=worley(Q*np.array([1.9,2.8,1])+.5*np.stack([vnoise(Q*.9,36),vnoise(Q*.9,37),0*X],-1),35)
        z=z+m*.075*(np.clip((c2-c1)*2.2,0,1)-.6)
    else: Q=None; pore=0*X
    return X,Y,z,A,U,Q,pore,(cx,cy,nx,ny,up,per)

# ---------- blender helpers ----------
def grid_faces(n,m,wrap):
    i=np.arange(n if wrap else n-1); j=np.arange(m-1); I,J=np.meshgrid(i,j,indexing='ij'); I2=(I+1)%n
    return np.stack([I*m+J,I*m+J+1,I2*m+J+1,I2*m+J],-1).reshape(-1,4)
def mesh(name,co,quads,mat,flip=False,attrs={},cols={}):
    if flip: quads=quads[:,::-1]
    me=bpy.data.meshes.new(name); nv,nf=len(co),len(quads)
    me.vertices.add(nv); me.vertices.foreach_set('co',np.asarray(co,np.float32).ravel())
    me.loops.add(nf*4); me.loops.foreach_set('vertex_index',np.asarray(quads,np.int32).ravel())
    me.polygons.add(nf); me.polygons.foreach_set('loop_start',np.arange(nf,dtype=np.int32)*4)
    me.update(calc_edges=True); me.polygons.foreach_set('use_smooth',np.ones(nf,bool))
    for k,v in attrs.items(): a=me.attributes.new(k,'FLOAT','POINT'); a.data.foreach_set('value',np.asarray(v,np.float32).ravel())
    for k,v in cols.items():
        a=me.attributes.new(k,'FLOAT_COLOR','POINT'); v=np.asarray(v,np.float32).reshape(-1,3); a.data.foreach_set('color',np.c_[v,np.ones(len(v))].astype(np.float32).ravel())
    ob=bpy.data.objects.new(name,me); bpy.context.collection.objects.link(ob); me.materials.append(mat); return ob
def curves(name,strands,radii,mat):
    cu=bpy.data.hair_curves.new(name); cu.add_curves([len(s) for s in strands])
    cu.points.foreach_set('position',np.concatenate(strands).astype(np.float32).ravel()); 
    r=cu.attributes.get('radius') or cu.attributes.new('radius','FLOAT','POINT'); r.data.foreach_set('value',np.concatenate(radii).astype(np.float32))
    ob=bpy.data.objects.new(name,cu); bpy.context.collection.objects.link(ob); cu.materials.append(mat); return ob
class NT:
    def __init__(s,name):
        s.m=bpy.data.materials.new(name); s.m.use_nodes=True; s.t=s.m.node_tree; s.t.nodes.clear()
    def n(s,ty,**k):
        o=s.t.nodes.new('ShaderNode'+ty)
        for a,v in k.items(): setattr(o,a,v)
        return o
    def l(s,a,b): s.t.links.new(a,b)
    def out(s,sh): o=s.n('OutputMaterial'); s.l(sh,o.inputs['Surface'])
def bsdf(t,**k):
    b=t.n('BsdfPrincipled')
    for a,v in k.items(): b.inputs[a.replace('_',' ')].default_value=v
    return b
def image(name,arr):
    h,w=arr.shape[:2]; im=bpy.data.images.new(name,w,h,float_buffer=True,is_data=True)
    if arr.ndim==2: arr=np.repeat(arr[...,None],3,2)
    im.pixels.foreach_set(np.concatenate([arr,np.ones((h,w,1))],2).astype(np.float32).ravel()); im.pack(); return im

# ---------- textures ----------
def vein_tex(n=3072):
    """blood vessels of the sclera, x,y in +-17mm"""
    f=WORK+'/veins.npy'
    if os.path.exists(f): return np.load(f)
    r=np.random.default_rng(12); im=np.zeros((n,n),np.float32); S=n/34.
    fine=[pn for pn in(np.random.default_rng(5).standard_normal((60,60)),np.random.default_rng(6).standard_normal((60,60)))]
    fine=[cv2.resize(a.astype(np.float32),(n,n),interpolation=cv2.INTER_CUBIC) for a in fine]
    def walk(p,d,w,st,depth):
        pts=[p]; L=int(r.uniform(30,110)/(1+depth*.4)); bend=0
        for i in range(L):
            bend=bend*.86+r.normal(0,.13); d=d+bend*.55
            xi,yi=int((p[0]+17)*S)%n,int((p[1]+17)*S)%n; 
            v=np.array([math.cos(d)+.30*fine[0][yi,xi],math.sin(d)+.30*fine[1][yi,xi]]); v/=np.linalg.norm(v)
            p=p+v*.11; rr=math.hypot(*p)
            if rr<6.25: break
            pts.append(p)
            if depth<4 and r.random()<.075: walk(p,d+r.choice([-1,1])*r.uniform(.35,1.),w*.68,st*.85,depth+1)
        q=np.array(pts); 
        if len(q)<3: return
        m=np.zeros((n,n),np.uint8) if False else None
        for a in range(len(q)-1):
            ww=max(w*(1-.6*a/len(q)),.6); c=st*(1-.55*a/len(q))
            A=((q[a]+17)*S*16).astype(int); B=((q[a+1]+17)*S*16).astype(int)
            cv2.line(tmp,tuple(int(v) for v in A),tuple(int(v) for v in B),float(c),max(int(round(ww)),1),cv2.LINE_AA,4)
    for g,(cnt,w,st) in enumerate(((60,4.2,.8),(170,2.2,.55),(330,1.2,.4))):
        tmp=np.zeros((n,n),np.float32)
        for i in range(cnt):
            a=r.uniform(0,2*np.pi); 
            if r.random()<.75: a=r.choice([0,np.pi])+r.normal(0,.5)
            R0=r.uniform(8.5,16.5) if g else r.uniform(12.5,16.8); p=np.array([math.cos(a)*R0,math.sin(a)*R0*.72]); 
            walk(p,math.atan2(-p[1],-p[0])+r.normal(0,.55),w,st*r.uniform(.5,1.2),0)
        im=np.maximum(im,cv2.GaussianBlur(tmp,(0,0),(1.7,1.1,.8)[g]))
    np.save(f,im); return im

# ---------- materials ----------
def skin_height():
    """pores, the fine polygonal relief between them, and hairline creases; 80 px per mm"""
    f=WORK+'/skinh.npy'
    if os.path.exists(f): return np.load(f)
    w,h=5120,3200; X,Y=np.meshgrid((np.arange(w)+.5)/w*64-32,(np.arange(h)+.5)/h*40-20); P=np.stack([X,Y,0*X],-1).astype(np.float32)
    wx=np.stack([fbm(P*.8,3,101),fbm(P*.8,3,111),0*X],-1)
    ang=np.arctan2(Y,X/1.6); r=np.hypot(X/1.6,Y); D=np.stack([r*1.0,ang*7.,0*X],-1)          # relief runs around the eye
    d1,d2,i=worley(P*np.array([2.3,3.1,1])+.45*wx,120); poly=np.clip((d2-d1)*2.4,0,1)
    e1,e2,_=worley(P*np.array([5.6,7.2,1])+.35*wx+3,121); poly2=np.clip((e2-e1)*2.2,0,1)
    p1,p2,pi=worley(P*1.55+.5*wx+7,122); pore=np.exp(-(p1/(.10+.08*pi))**2)*np.clip(.55+.8*fbm(P*.25,2,123),.1,1)
    cre=np.exp(-(np.abs(fbm(D*np.array([1.1,.22,1])+.25*wx,3,124))/.05)**2)*np.clip(.4+fbm(P*.3,2,125),0,1)
    H=.42*poly+.20*poly2-.75*pore-.30*cre+.16*fbm(P*6,4,126)+.10*fbm(P*22,2,127); H=(H-H.min())/(H.max()-H.min()); H=H.astype(np.float32); np.save(f,H); return H
def m_skin():
    t=NT('skin'); b=bsdf(t,Roughness=.46,IOR=1.42); b.subsurface_method='RANDOM_WALK'
    b.inputs['Subsurface Weight'].default_value=1; b.inputs['Subsurface Radius'].default_value=(1.,.38,.22); b.inputs['Subsurface Scale'].default_value=.6
    c=t.n('Attribute',attribute_name='col'); t.l(c.outputs['Color'],b.inputs['Base Color'])
    w=t.n('Attribute',attribute_name='rough'); t.l(w.outputs['Fac'],b.inputs['Roughness'])
    q=t.n('Attribute',attribute_name='quv')
    im=image('skinh',skin_height()); mp=t.n('Mapping'); mp.inputs['Scale'].default_value=(1/64,1/40,1); mp.inputs['Location'].default_value=(.5,.5,0); t.l(q.outputs['Vector'],mp.inputs['Vector'])
    tx=t.n('TexImage',image=im,extension='EXTEND',interpolation='Cubic'); t.l(mp.outputs['Vector'],tx.inputs[0]); M['skintex']=tx
    bu=t.n('Bump'); bu.inputs['Strength'].default_value=.8; bu.inputs['Distance'].default_value=.075; t.l(tx.outputs[0],bu.inputs['Height']); t.l(bu.outputs[0],b.inputs['Normal'])
    b.inputs['Coat Weight'].default_value=0; k=t.n('Attribute',attribute_name='wet'); t.l(k.outputs['Fac'],b.inputs['Coat Weight']); b.inputs['Coat Roughness'].default_value=.09
    t.out(b.outputs[0]); return t.m
def m_sclera():
    t=NT('sclera'); b=bsdf(t,Roughness=.35,IOR=1.38); b.inputs['Subsurface Weight'].default_value=1; b.inputs['Subsurface Radius'].default_value=(1.,.55,.4); b.inputs['Subsurface Scale'].default_value=.7
    c=t.n('Attribute',attribute_name='col'); t.l(c.outputs['Color'],b.inputs['Base Color']); 
    co=t.n('TexCoord'); no=t.n('TexNoise'); no.inputs['Scale'].default_value=1.7; no.inputs['Detail'].default_value=3; t.l(co.outputs['Object'],no.inputs['Vector'])
    bu=t.n('Bump'); bu.inputs['Strength'].default_value=.35; bu.inputs['Distance'].default_value=.05; t.l(no.outputs['Fac'],bu.inputs['Height']); t.l(bu.outputs[0],b.inputs['Coat Normal'])
    b.inputs['Coat Weight'].default_value=1; b.inputs['Coat Roughness'].default_value=.025; b.inputs['Coat IOR'].default_value=1.36
    # limbus is a soft gradient: sclera fades to clear cornea
    a=t.n('Attribute',attribute_name='alpha'); tr=t.n('BsdfTransparent'); mx=t.n('MixShader'); t.l(a.outputs['Fac'],mx.inputs[0]); t.l(tr.outputs[0],mx.inputs[1]); t.l(b.outputs[0],mx.inputs[2]); t.out(mx.outputs[0]); return t.m
def m_cornea():
    t=NT('cornea'); g=t.n('BsdfGlossy'); g.inputs['Roughness'].default_value=.012; tr=t.n('BsdfTransparent'); f=t.n('Fresnel'); f.inputs['IOR'].default_value=1.376
    co=t.n('TexCoord'); no=t.n('TexNoise'); no.inputs['Scale'].default_value=.55; no.inputs['Detail'].default_value=2; t.l(co.outputs['Object'],no.inputs['Vector'])
    bu=t.n('Bump'); bu.inputs['Strength'].default_value=.02; bu.inputs['Distance'].default_value=.02; t.l(no.outputs['Fac'],bu.inputs['Height']); t.l(bu.outputs[0],g.inputs['Normal'])
    mx=t.n('MixShader'); t.l(f.outputs[0],mx.inputs[0]); t.l(tr.outputs[0],mx.inputs[1]); t.l(g.outputs[0],mx.inputs[2])
    lp=t.n('LightPath'); m2=t.n('MixShader'); t.l(lp.outputs['Is Shadow Ray'],m2.inputs[0]); t.l(mx.outputs[0],m2.inputs[1]); t.l(tr.outputs[0],m2.inputs[2]); t.out(m2.outputs[0]); return t.m
def m_iris(im):
    t=NT('iris'); b=bsdf(t,Roughness=.42,IOR=1.36); uv=t.n('Attribute',attribute_name='uvw'); tx=t.n('TexImage',image=im,extension='EXTEND',interpolation='Cubic'); t.l(uv.outputs['Vector'],tx.inputs[0])
    t.l(tx.outputs['Color'],b.inputs['Base Color']); b.inputs['Subsurface Weight'].default_value=.35; b.inputs['Subsurface Radius'].default_value=(.3,.25,.22); b.inputs['Subsurface Scale'].default_value=.3; b.inputs['Specular IOR Level'].default_value=.25
    t.out(b.outputs[0]); return t.m
def m_wet(col,ssr=.6):
    t=NT('wet'); b=bsdf(t,Roughness=.3); b.inputs['Subsurface Weight'].default_value=1; b.inputs['Subsurface Radius'].default_value=(1,.35,.25); b.inputs['Subsurface Scale'].default_value=ssr; b.inputs['Coat Weight'].default_value=1; b.inputs['Coat Roughness'].default_value=.04
    c=t.n('Attribute',attribute_name='col'); t.l(c.outputs['Color'],b.inputs['Base Color']); t.out(b.outputs[0]); return t.m
def m_tear():
    t=NT('tear'); g=t.n('BsdfGlossy'); g.inputs['Roughness'].default_value=.02; tr=t.n('BsdfTransparent'); f=t.n('Fresnel'); f.inputs['IOR'].default_value=1.34; mx=t.n('MixShader'); t.l(f.outputs[0],mx.inputs[0]); t.l(tr.outputs[0],mx.inputs[1]); t.l(g.outputs[0],mx.inputs[2]); t.out(mx.outputs[0]); return t.m
def m_hair(col,rough=.3):
    t=NT('hair'); b=t.n('BsdfHairPrincipled'); b.model='CHIANG'; b.parametrization='MELANIN'; b.inputs['Melanin'].default_value=col; b.inputs['Melanin Redness'].default_value=.6; b.inputs['Roughness'].default_value=rough; b.inputs['Radial Roughness'].default_value=.4; t.out(b.outputs[0]); return t.m
def m_hold():
    t=NT('hold'); t.out(t.n('Holdout').outputs[0]); return t.m

M={}
def build_static():
    sc=bpy.context.scene
    for o in list(bpy.data.objects): bpy.data.objects.remove(o)
    d=np.load(WORK+'/iris.npz'); M['ihgt']=d['hgt'].astype(np.float32); col=d['col'].astype(np.float32)
    col=np.concatenate([col,col[:,:8]],1); M['iris']=m_iris(image('iriscol',col))
    M.update(skin=m_skin(),sclera=m_sclera(),cornea=m_cornea(),pink=m_wet(0),tear=m_tear(),lash=m_hair(.985,.28),vellus=m_hair(.16,.35),hold=m_hold())
    # sclera
    n,m=720,420; th=np.linspace(0,2*np.pi,n,endpoint=False); q=np.linspace(0,1,m); r=5.45+q**1.25*(1.2)+np.maximum(q-.35,0)*9.2
    R=np.broadcast_to(r[None],(n,m)); X=R*np.cos(th)[:,None]*np.where(r>6.6,1+(r-6.6)*.035,1)[None]; Y=R*np.sin(th)[:,None]*np.where(r>6.6,1-(r-6.6)*.004,1)[None]
    ex=np.maximum(np.sqrt((X/16.9)**2+(Y/12.5)**2),1); X=X/ex; Y=Y/ex; Z=scleraz(X,Y)
    v=vein_tex(); N=v.shape[0]
    # dense colour comes from a texture baked on vertices would blur veins -> use image
    g=np.linspace(-17,17,N,dtype=np.float32); gx,gy=np.meshgrid(g,g); rr=np.hypot(gx,gy)
    base=np.array([.70,.655,.60],np.float32)[None,None]*np.ones((N,N,1),np.float32)
    P=np.stack([gx[::4,::4],gy[::4,::4],0*gx[::4,::4]],-1); mott=cv2.resize(fbm(P*.35,4,70).astype(np.float32),(N,N),interpolation=cv2.INTER_CUBIC)[...,None]
    pinkw=np.clip(sstep(7,16,np.abs(gx))*.55+sstep(6,-14,gx)*0+.18*mott[...,0]+.25*sstep(-9,-15,gx),0,1)[...,None]
    base=base*(1-pinkw)+np.array([.62,.31,.25],np.float32)*pinkw; base=base*(1+.05*mott)
    bl=np.clip(1-sstep(5.7,7.2,rr),0,1)[...,None]*.85; base=base*(1-bl)+np.array([.12,.14,.16],np.float32)*bl
    vv=np.clip(v*(.55+.45*sstep(6.4,10,rr)),0,1)[...,None]; base=base*(1-.8*vv)+np.array([.50,.055,.040],np.float32)*vv*.8
    im=image('sclera',base); t=M['sclera'].node_tree; tx=t.nodes.new('ShaderNodeTexImage'); tx.image=im; tx.interpolation='Cubic'; tx.extension='EXTEND'
    uv=t.nodes.new('ShaderNodeAttribute'); uv.attribute_name='uvw'; t.links.new(uv.outputs['Vector'],tx.inputs[0])
    pb=[x for x in t.nodes if x.type=='BSDF_PRINCIPLED'][0]; t.links.new(tx.outputs[0],pb.inputs['Base Color'])
    ob=mesh('sclera',np.stack([X,Y,Z],-1).reshape(-1,3),grid_faces(n,m,True),M['sclera'],flip=False,attrs={'alpha':sstep(5.38,6.2,np.hypot(X,Y)+.10*fbm(np.stack([X,Y,0*X],-1)*1.1,3,77))},cols={'uvw':np.stack([(X+17)/34,(Y+17)/34,0*X],-1)}); M['o_sclera']=ob
    # cornea
    n,m=256,90; th=np.linspace(0,2*np.pi,n,endpoint=False); r=np.linspace(.0005,6.05,m); X=np.cos(th)[:,None]*r; Y=np.sin(th)[:,None]*r; Z=scleraz(X,Y)+.012
    M['o_cornea']=mesh('cornea',np.stack([X,Y,Z],-1).reshape(-1,3),grid_faces(n,m,True),M['cornea'],flip=False)
    # holdout behind the pupil
    c=np.array([[-5,-5,8.7],[5,-5,8.7],[5,5,8.7],[-5,5,8.7]]); mesh('hold',c,np.array([[0,1,2,3]]),M['hold'])
    # dark wall between iris root and sclera
    n=256; th=np.linspace(0,2*np.pi,n,endpoint=False); co=np.stack([np.stack([np.cos(th)*rr,np.sin(th)*rr,0*th+zz],-1) for rr,zz in((5.98,9.2),(6.25,10.4))],1).reshape(-1,3)
    mesh('wall',co,grid_faces(n,2,True),M['iris'],cols={'uvw':np.tile([0.,.999,0.],(len(co),1))})
    # light: a tall window to the upper left, a soft cool fill, and near-black surroundings
    w=bpy.data.worlds.new('w'); sc.world=w; w.use_nodes=True; bg=[x for x in w.node_tree.nodes if x.type=='BACKGROUND'][0]; bg.inputs[0].default_value=(.32,.40,.52,1); bg.inputs[1].default_value=.03
    def area(loc,size,power,col,tgt=(0,0,10)):
        l=bpy.data.lights.new('a','AREA'); l.shape='RECTANGLE'; l.size,l.size_y=size; l.energy=power; l.color=col; o=bpy.data.objects.new('a',l); bpy.context.collection.objects.link(o); o.location=loc
        import mathutils; o.rotation_euler=(mathutils.Vector(tgt)-mathutils.Vector(loc)).to_track_quat('-Z','Y').to_euler(); return o
    # window panes (2x3)
    P=6.6e5
    for i in range(2):
        for j in range(3):
            c=np.array([-150.,150.,185.]); u=np.array([.78,0,.63]); v=np.array([-.30,.80,-.37])*1; v=np.array([.30,.86,-.37]); v/=np.linalg.norm(v); u/=np.linalg.norm(u)
            p=c+u*(i-.5)*58+v*(j-1)*50; f=c; o=area(p,(50,44),P/6,(1.,.965,.90),tgt=p-(c-np.array([0,0,10]))); 
    area((210,30,120),(160,220),4.2e4,(.62,.78,1.)); area((20,-190,150),(260,120),1.9e4,(1.,.74,.58))
def lid_move(P,b):
    """slide the lids over the globe: lashes, skin and tear line ride along; the fold above unrolls"""
    x,y,z=P[...,0],P[...,1],P[...,2]; c0=contour(0); c1=contour(b); out=P.copy()
    n=len(c0[0]); up=c0[4]
    def prof(c,u): i=np.where(up==u)[0]; o=np.argsort(c[0][i]); return c[0][i][o],c[1][i][o]
    for u,reach in((True,10.5),(False,5.)):
        X0,Y0=prof(c0,u); X1,Y1=prof(c1,u); m0=np.interp(x,X0,Y0); m1=np.interp(x,X1,Y1); mid=.5*(np.interp(x,*prof(c0,True))+np.interp(x,*prof(c0,False)))
        side=(y>=mid) if u else (y<mid); s=np.maximum((y-m0) if u else (m0-y),0); w=1-sstep(0,1,s/reach); w=w*sstep(MED[0]-1.5,MED[0]+2.5,x)*(1-sstep(LAT[0]-1.2,LAT[0]+2.5,x))
        y1=y+(m1-m0)*w; hgt=z-np.maximum(ballz(x,y),0); near=1-sstep(1.,9.,s); z1=z+(ballz(x,y1)-ballz(x,y))*near
        if u: z1=z1+1.3*b*np.exp(-((s-5.6)/1.6)**2)*near-1.2*b*np.exp(-((s-8.6)/2.4)**2)
        if u: z1=np.maximum(z1,(scleraz(x,y1)+.40+.5*sstep(4,9,s))*b+z1*(1-b)) if b<.999 else np.maximum(z1,scleraz(x,y1)+.40+.5*sstep(4,9,s)); z1=np.where(s<.9,np.maximum(z,z1) if b>.3 else z1,z1)
        out[...,1]=np.where(side,y1,out[...,1]); out[...,2]=np.where(side,z1,out[...,2])
    return out
def pose(b):
    if 'rest' not in M:
        M['rest']={}
        for k in('o_skin','o_tear'): d=M[k].data; a=np.empty(len(d.vertices)*3,np.float32); d.vertices.foreach_get('co',a); M['rest'][k]=a.reshape(-1,3)
        d=M['o_lash'].data; a=np.empty(len(d.points)*3,np.float32); d.points.foreach_get('position',a); M['rest']['o_lash']=a.reshape(-1,3)
        d=M['o_vel'].data; a=np.empty(len(d.points)*3,np.float32); d.points.foreach_get('position',a); M['rest']['o_vel']=a.reshape(-1,3)
    for k in('o_skin','o_tear','o_vel'):
        P=lid_move(M['rest'][k].astype(np.float64),b).astype(np.float32); d=M[k].data
        if k=='o_vel': d.points.foreach_set('position',P.ravel())
        else: d.vertices.foreach_set('co',P.ravel())
        d.update_tag()
    # lashes are rigid: carried by their root, tipped forward as the lid drops
    R=M['rest']['o_lash'].astype(np.float64); L=M['lashn']; st=np.r_[0,np.cumsum(L)[:-1]]; root=R[st]; r1=lid_move(root,b); rep=np.repeat(np.arange(len(L)),L); v=R-root[rep]; u=np.repeat(M['lashu'],L); a=np.where(u,-1.05,.12)*b
    v2=np.stack([v[:,0],v[:,1]*np.cos(a)+v[:,2]*np.sin(a),-v[:,1]*np.sin(a)+v[:,2]*np.cos(a)],-1); d=M['o_lash'].data; d.points.foreach_set('position',(r1[rep]+v2).astype(np.float32).ravel()); d.update_tag()
def lid_objects(blink):
    for k in('o_skin','o_lash','o_vel','o_tear','o_car'):
        if k in M: 
            ob=M.pop(k); dt=ob.data; bpy.data.objects.remove(ob); (bpy.data.meshes if isinstance(dt,bpy.types.Mesh) else bpy.data.hair_curves).remove(dt)
    X,Y,Z,A,U,Q,pore,(cx,cy,nx,ny,up,per)=skin(blink)
    n,m=X.shape
    base=np.array([.56,.315,.205]); red=np.array([.52,.175,.125]); dark=np.array([.33,.155,.105]); marg=np.array([.60,.27,.215])
    a=fbm(Q*.35,4,50)[...,None]; b_=fbm(Q*1.7,3,55)[...,None]
    C=base*(1+.07*a+.035*b_)
    redw=np.clip(np.exp(-np.maximum(A-.8,0)/1.9)*.62+.13*np.clip(fbm(Q*.5,2,58),0,1)+.35*np.exp(-((X+16)/4.5)**2),0,1)[...,None]; C=C*(1-redw)+red*redw
    dk=np.clip(U*.30*np.exp(-((A-5.6)/3.2)**2)+(1-U)*.20*np.exp(-((A-6)/3.5)**2),0,1)[...,None]; C=C*(1-dk)+dark*dk
    mw=(1-sstep(.35,1.0,A))[...,None]; C=C*(1-mw)+marg*mw
    C=C*(1-.22*pore[...,None]*sstep(.8,2,A)[...,None])
    fd1,_,fid=worley(Q*np.array([.33,.33,1])+.2,60); fr=((fid>.62)*np.exp(-(fd1/(.05+.07*fid))**2)*.55*sstep(2,4,A))[...,None]; C=C*(1-fr)+np.array([.30,.125,.065])*fr
    # tiny blue-red veins under thin lid skin
    vn=np.abs(vnoise(Q*np.array([.5,.8,1])+.6*np.stack([vnoise(Q*1.1,61),vnoise(Q*1.1,62),0*X],-1),63)); vn=np.exp(-(vn/.035)**2)*np.clip(vnoise(Q*.35,64)+.1,0,1)[...]*.35
    C=C*(1-vn[...,None])+np.array([.42,.18,.24])*vn[...,None]
    M['alb']=np.clip(C,.02,1).reshape(-1,3)
    rough=np.clip(.47+.07*a[...,0]-.10*(1-sstep(.4,2.5,A))-.03*U,.25,.7); wet=(1-sstep(.30,.75,A))*1.0
    M['o_skin']=mesh('skin',np.stack([X,Y,Z],-1).reshape(-1,3),grid_faces(n,m,True),M['skin'],flip=True,attrs={'rough':rough,'wet':wet},cols={'col':np.clip(C,0,1),'quv':Q})
    # tear meniscus : concave wet strip where lid meets globe
    k=10; t=np.linspace(0,1,k); off=-.42+.62*t; TX=cx[:,None]+nx[:,None]*off; TY=cy[:,None]+ny[:,None]*off; TZ=ballz(TX,TY)+.03+.42*t**2.2
    M['o_tear']=mesh('tear',np.stack([TX,TY,TZ],-1).reshape(-1,3),grid_faces(n,k,True),M['tear'],flip=True)
    # caruncle + plica
    th=np.linspace(0,2*np.pi,160,endpoint=False); ph=np.linspace(.001,np.pi*.56,80); sx=np.sin(ph)[None]*np.cos(th)[:,None]; sy=np.sin(ph)[None]*np.sin(th)[:,None]; sz=np.broadcast_to(np.cos(ph)[None],sx.shape)
    d=np.stack([sx,sy,sz],-1); bmp=1+.09*fbm(d*1.6,2,80)+.022*fbm(d*5,2,84)
    cxr,cyr=-14.7,-1.75+0*blink; CX=cxr+sx*2.5*bmp; CY=cyr+sy*1.25*bmp-.10*(CX-cxr); CZ=ballz(np.full_like(sx,-13.9),CY)-.75+sz*1.35*bmp
    c2=np.array([.60,.21,.17])*(1+.25*fbm(d*3,3,86)[...,None]); M['o_car']=mesh('car',np.stack([CX,CY,CZ],-1).reshape(-1,3),grid_faces(160,80,True),M['pink'],flip=False,cols={'col':np.clip(c2,0,1)})
    # lashes
    r=np.random.default_rng(21); S,Rr=[],[]
    iU=np.where(up)[0]; iL=np.where(~up)[0]; jr=int(np.argmin(np.abs(A[0]-.62)))
    def lash(i,upper,row):
        j=min(jr+row,m-1); p0=np.array([X[i,j],Y[i,j],Z[i,j]-.12]); s=(X[i,j]-(-1.))/14.
        L=(r.uniform(6.8,11.4)*(1-.35*max(-s,0)**1.5)*(1+.10*s) if upper else r.uniform(3.2,5.4)*(1-.3*max(-s,0)))
        if r.random()<.14: L*=r.uniform(.4,.75)
        fan=s*.62+r.normal(0,.13); N=22; t=np.linspace(0,1,N)
        if upper: el0,el1=r.normal(-.46,.14)-.25*blink,r.normal(1.02,.20)-.9*blink
        else: el0,el1=r.normal(-.45,.12),r.normal(-1.12,.14)
        el=el0+(el1-el0)*t**(.95); az=fan*(1+.35*t)
        dv=np.stack([np.sin(az)*np.cos(el*.6),np.sin(el),np.cos(el)*np.cos(az)],-1); dv/=np.linalg.norm(dv,axis=1)[:,None]
        P=p0+np.cumsum(np.r_[np.zeros((1,3)),dv[:-1]*L/(N-1)],0); P+=np.cumsum(r.normal(0,.006,(N,3)),0)
        rad=(r.uniform(.050,.070) if upper else r.uniform(.026,.038))*np.clip(1-t**1.7,.03,1)*(1-.12*np.exp(-t*12)); return P,rad
    def plant(idx,cnt,upper):
        xs=cx[idx]; lo,hi=(-12.6,12.9) if upper else(-10.8,12.4); clump=None
        for c in range(cnt):
            x=lo+(hi-lo)*((c+r.uniform(-.35,.35))/cnt); i=idx[np.argmin(np.abs(xs-x))]; P,ra=lash(i,upper,int(r.integers(0,11)))
            if clump is not None and r.random()<.42:                      # tips lean together
                w=np.linspace(0,1,len(P))[:,None]**1.8*r.uniform(.3,.75); P=P+(clump[-1]-P[-1])*w
            else: clump=P
            S.append(P); Rr.append(ra)
    plant(iU,205,True); plant(iL,100,False); M['lashn']=np.array([len(q) for q in S]); M['lashu']=np.arange(len(S))<205; M['o_lash']=curves('lash',S,Rr,M['lash'])
    # vellus hair
    S,Rr=[],[]; NV=1500; ii=r.integers(0,n,NV); jj=r.integers(int(m*.24),m-4,NV)
    for i,j in zip(ii,jj):
        p=np.array([X[i,j],Y[i,j],Z[i,j]-.05]); u=U[i,0]; L=r.uniform(.7,2.0); t=np.linspace(0,1,8)
        a=(.55 if u>.5 else -.75)+r.normal(0,.35)+ .0; dirx=np.sign(X[i,j]+3)*np.cos(a); diry=np.sin(a); lift=.55
        dv=np.stack([dirx*(.6+.6*t),diry*(.6+.6*t),lift*(1-1.1*t)],-1); P=p+np.cumsum(dv*L/8,0); S.append(P); Rr.append(.0085*np.clip(1-t**2,.1,1))
    M['o_vel']=curves('vel',S,Rr,M['vellus'])
def iris_object(pr):
    if 'o_iris' in M: ob=M.pop('o_iris'); d=ob.data; bpy.data.objects.remove(ob); bpy.data.meshes.remove(d)
    n,m=2048,360; h=M['ihgt']; H,W=h.shape; q=np.linspace(0,1,m); th=np.arange(n)/n*2*np.pi
    hs=cv2.resize(cv2.GaussianBlur(h,(0,0),1.6),(n,m),interpolation=cv2.INTER_AREA).T.astype(np.float64)
    r=pr+(IRIS_R-pr)*q; wob=1+.006*np.sin(3*th+1)+.004*np.sin(5*th); R=r[None]*(1+(wob-1)[:,None]*(1-q[None]))
    z=IRIS_Z+.42*np.exp(-((q-.32)/.22)**2)-.30*(1-q)**6*0-.25*q**2-.35*sstep(.06,0,q)
    Zz=z[None]+(hs-.5)*.34*(1-sstep(.9,1,q))[None]
    M['o_iris']=mesh('iris',np.stack([R*np.cos(th)[:,None],R*np.sin(th)[:,None],Zz],-1).reshape(-1,3),grid_faces(n,m,True),M['iris'],flip=False,
        cols={'uvw':np.stack(np.broadcast_arrays((th/(2*np.pi)*W/(W+8))[:,None],q[None],0),-1)})
    # texture wraps: duplicate handled by 8px pad; last wedge uses u>W/(W+8)
def setup(res=(1920,1080),spp=64):
    sc=bpy.context.scene; r=sc.render; r.engine='CYCLES'; c=sc.cycles; c.device='CPU'; r.resolution_x,r.resolution_y=res; r.resolution_percentage=100
    c.samples=spp; c.use_adaptive_sampling=True; c.adaptive_threshold=.02; c.use_denoising=True; c.denoiser='OPENIMAGEDENOISE'; c.denoising_input_passes='RGB_ALBEDO_NORMAL'; c.denoising_prefilter='ACCURATE'
    c.max_bounces=6; c.diffuse_bounces=2; c.glossy_bounces=3; c.transmission_bounces=4; c.transparent_max_bounces=16; c.sample_clamp_indirect=4; c.caustics_reflective=False; c.caustics_refractive=False; c.use_light_tree=True
    r.film_transparent=True; r.use_persistent_data=True; r.hair_type='STRIP' if hasattr(r,'hair_type') else None; 
    sc.view_settings.view_transform='Raw'; r.image_settings.file_format='OPEN_EXR'; r.image_settings.color_mode='RGBA'; r.image_settings.color_depth='16'; r.image_settings.exr_codec='ZIP'
    cam=bpy.data.cameras.new('c'); o=bpy.data.objects.new('c',cam); bpy.context.collection.objects.link(o); sc.camera=o; cam.angle=math.radians(FOV); cam.clip_start=.05; cam.clip_end=2000; M['cam']=o
def camera(z,x=0,y=0,rx=0,ry=0,rz=0,focus=None,fnum_blur=.0):
    o=M['cam']; o.location=(x,y,z); o.rotation_euler=(rx,ry,rz); c=o.data
    c.dof.use_dof=fnum_blur>0
    if fnum_blur>0: c.dof.focus_distance=focus; f=c.sensor_width/2/math.tan(c.angle/2)/1000; c.dof.aperture_fstop=max(f/(2*fnum_blur),.0001)
def render(path): bpy.context.scene.render.filepath=path; bpy.ops.render.render(write_still=True)
def eye_state(gx,gy):
    for k in('o_sclera','o_cornea','o_iris'):
        if k in M: M[k].rotation_euler=(-gy,gx,0)
def bake_obj(ob,passes,spp):
    sc=bpy.context.scene; c=sc.cycles; c.samples=spp; c.use_denoising=False; c.use_adaptive_sampling=False; me=ob.data
    if 'bk' not in me.attributes: me.attributes.new('bk','FLOAT_COLOR','POINT')
    me.color_attributes.active_color=me.color_attributes['bk']
    for o in bpy.data.objects: o.select_set(False)
    ob.select_set(True); bpy.context.view_layer.objects.active=ob
    bpy.ops.object.bake(type='DIFFUSE',pass_filter=passes,target='VERTEX_COLORS')
    a=np.empty(len(me.vertices)*4,np.float32); me.attributes['bk'].data.foreach_get('color',a); return a.reshape(-1,4)[:,:3]
def flat_albedo(mat,v):
    t=mat.node_tree; b=[x for x in t.nodes if x.type=='BSDF_PRINCIPLED'][0]; l=b.inputs['Base Color'].links
    if l: t.links.remove(l[0])
    b.inputs['Base Color'].default_value=(*v,1)
SHAPE=dict(skin=(1500,430),iris=(2048,360),sclera=(720,420),car=(160,80))
def bake_all():
    sm=lambda a,n,s:np.stack([gaussian_filter(a.reshape(*SHAPE[n],3)[...,k],s,mode=('wrap','nearest')) for k in range(3)],-1).reshape(-1,3)
    b=[x for x in M['iris'].node_tree.nodes if x.type=='BSDF_PRINCIPLED'][0]; b.inputs['Subsurface Weight'].default_value=0
    for i,p in enumerate(PUP):
        iris_object(p); np.save(WORK+f'/bk_iris{i}.npy',sm(bake_obj(M['o_iris'],{'DIRECT','INDIRECT'},9),'iris',.9)); print('BAKED iris',flush=True)
    A=M['alb']; np.save(WORK+'/bk_skin.npy',A*sm(bake_obj(M['o_skin'],{'DIRECT','INDIRECT','COLOR'},13)/A,'skin',2.2)); print('BAKED skin',flush=True)
    np.save(WORK+'/bk_car.npy',sm(bake_obj(M['o_car'],{'DIRECT','INDIRECT','COLOR'},64),'car',.6))
    flat_albedo(M['sclera'],(.66,.6,.55)); np.save(WORK+'/bk_sclera.npy',sm(bake_obj(M['o_sclera'],{'DIRECT','INDIRECT','COLOR'},9),'sclera',1.8)/np.array([.66,.6,.55]))
PUP=(1.75,2.6)
def window_env(w=4096,h=2048):
    """what the cornea sees: a 2x3 paned window up and to the left, faint sky beyond it, the dark of the lids"""
    u=(np.arange(w)+.5)/w; v=(np.arange(h)+.5)/h; th=(u-.5)*-2*np.pi; ph=(v-.5)*np.pi; dx=np.cos(ph)[:,None]*np.cos(th+0)[None]; dy=np.cos(ph)[:,None]*np.sin(th)[None]*1.; dz=np.sin(ph)[:,None]*np.ones(w)[None]
    # Blender equirect: u=-atan2(y,x)/2pi+.5, v=atan2(z,hypot)/pi+.5
    c=np.array([-150.,150.,185.]); U=np.array([.78,0,.63]); V=np.array([.30,.86,-.37]); V/=np.linalg.norm(V); U/=np.linalg.norm(U); n=np.cross(U,V); k=(c@n)/np.where(np.abs(dx*n[0]+dy*n[1]+dz*n[2])<1e-6,1e-6,dx*n[0]+dy*n[1]+dz*n[2]); P=np.stack([dx*k,dy*k,dz*k],-1)-c; a=P@U; b=P@V; ok=k>0
    m=0
    for i in range(2):
        for j in range(3): m=m+sstep(26.5,24,np.abs(a-(i-.5)*58))*sstep(23.5,21.,np.abs(b-(j-1)*50))
    sky=np.clip(.72+.28*(b/90),.3,1.2)*(1+.10*np.sin(a*.09+np.sin(b*.05)*2)); img=(m*ok*sky)[...,None]*np.array([1.,.965,.92])*10.5; img=img+np.array([.32,.40,.52])*.05+.10*np.clip(dx*.8+dz*.3,0,1)[...,None]*np.array([.6,.78,1.])
    return cv2.GaussianBlur(img.astype(np.float32),(0,0),4.5)
def use_baked():
    """swap diffuse + subsurface for the pre-computed light; only highlights, lashes and the cornea stay live"""
    for k in('skin','sclera','pink','iris'):
        t=M[k].node_tree; b=[x for x in t.nodes if x.type=='BSDF_PRINCIPLED'][0]; at=t.nodes.new('ShaderNodeAttribute'); at.attribute_name='bk'; src=at.outputs['Color']
        if k in('sclera','iris'):
            l=b.inputs['Base Color'].links[0].from_socket; mx=t.nodes.new('ShaderNodeVectorMath'); mx.operation='MULTIPLY'; t.links.new(l,mx.inputs[0]); t.links.new(src,mx.inputs[1]); src=mx.outputs[0]
        for l in list(b.inputs['Base Color'].links): t.links.remove(l)
        b.inputs['Base Color'].default_value=(0,0,0,1); b.inputs['Subsurface Weight'].default_value=0; t.links.new(src,b.inputs['Emission Color']); b.inputs['Emission Strength'].default_value=1; M[k].cycles.emission_sampling='NONE'
    M['bk']={n:np.load(f'{WORK}/bk_{n}.npy') for n in('skin','car','sclera','iris0','iris1')}
    _,_,_,A,U,*_r=skin(0,detail=False); w=((1-sstep(.7,2.6,A))*U*.80)[...,None].reshape(-1,1); c=M['bk']['skin']; l=c@np.array([.30,.55,.15]); M['bk']['skin']=c*(1-w)+(l[:,None]*np.array([1.32,.90,.80])*.92)*w   # lid edge glows too red in the bake
    t=M['skin'].node_tree; b=[x for x in t.nodes if x.type=='BSDF_PRINCIPLED'][0]; l=b.inputs['Emission Color'].links[0].from_socket; ra=t.nodes.new('ShaderNodeMapRange'); ra.inputs['From Min'].default_value=.25; ra.inputs['From Max'].default_value=.75; ra.inputs['To Min'].default_value=.62; ra.inputs['To Max'].default_value=1.12
    t.links.new(M['skintex'].outputs[0],ra.inputs['Value']); mx=t.nodes.new('ShaderNodeVectorMath'); mx.operation='SCALE'; t.links.new(l,mx.inputs[0]); t.links.new(ra.outputs[0],mx.inputs['Scale']); t.links.new(mx.outputs[0],b.inputs['Emission Color'])
    c=bpy.context.scene.cycles; c.max_bounces=0; c.use_light_tree=False; c.denoising_prefilter="FAST"; c.diffuse_bounces=0; c.glossy_bounces=1; c.transmission_bounces=1; c.min_light_bounces=0
    # skin: baked light + one rough highlight
    t=M['skin'].node_tree; b=[x for x in t.nodes if x.type=='BSDF_PRINCIPLED'][0]; e=t.nodes.new('ShaderNodeEmission'); t.links.new(b.inputs['Emission Color'].links[0].from_socket,e.inputs[0])
    g=t.nodes.new('ShaderNodeBsdfGlossy'); t.links.new(b.inputs['Normal'].links[0].from_socket,g.inputs['Normal']); t.links.new(b.inputs['Roughness'].links[0].from_socket,g.inputs['Roughness'])
    f=t.nodes.new('ShaderNodeFresnel'); f.inputs['IOR'].default_value=1.42; t.links.new(b.inputs['Normal'].links[0].from_socket,f.inputs['Normal']); t.links.new(f.outputs[0],g.inputs['Color'])
    ad=t.nodes.new('ShaderNodeAddShader'); t.links.new(e.outputs[0],ad.inputs[0]); t.links.new(g.outputs[0],ad.inputs[1]); o=[x for x in t.nodes if x.type=='OUTPUT_MATERIAL'][0]; t.links.new(ad.outputs[0],o.inputs['Surface']); t.nodes.remove(b)
    # cornea: the window is looked up along the mirror direction, so the catch-light is noise free
    t=M['cornea'].node_tree; t.nodes.clear(); N=lambda n:t.nodes.new('ShaderNode'+n); tc=N('TexCoord'); en=N('TexEnvironment'); en.image=image('win',window_env()); t.links.new(tc.outputs['Reflection'],en.inputs[0]); f=N('Fresnel'); f.inputs['IOR'].default_value=1.376
    e=N('Emission'); t.links.new(en.outputs[0],e.inputs[0]); t.links.new(f.outputs[0],e.inputs[1]); tr=N('BsdfTransparent'); ad=N('AddShader'); t.links.new(e.outputs[0],ad.inputs[0]); t.links.new(tr.outputs[0],ad.inputs[1]); lp=N('LightPath'); mx=N('MixShader'); t.links.new(lp.outputs['Is Camera Ray'],mx.inputs[0]); t.links.new(tr.outputs[0],mx.inputs[1]); t.links.new(ad.outputs[0],mx.inputs[2]); o=N('OutputMaterial'); t.links.new(mx.outputs[0],o.inputs[0]); M['cornea'].cycles.emission_sampling='NONE'
def set_bk(ob,a):
    me=ob.data
    if 'bk' not in me.attributes: me.attributes.new('bk','FLOAT_COLOR','POINT')
    me.attributes['bk'].data.foreach_set('color',np.c_[a,np.ones(len(a))].astype(np.float32).ravel())
def attach(pr):
    f=(pr-PUP[0])/(PUP[1]-PUP[0]); B=M['bk']; set_bk(M['o_skin'],B['skin']); set_bk(M['o_car'],B['car']); set_bk(M['o_sclera'],B['sclera']); set_bk(M['o_iris'],B['iris0']*(1-f)+B['iris1']*f)
if __name__=='__main__' and sys.argv[1]=='bakeskin':
    build_static(); setup((960,540),8); lid_objects(0); iris_object(2.2); camera(66); A=M['alb']; r=bake_obj(M['o_skin'],{'DIRECT','INDIRECT','COLOR'},12); np.save(WORK+'/bk_skin.npy',A*np.stack([gaussian_filter((r/A).reshape(1500,430,3)[...,k],2.2,mode=('wrap','nearest')) for k in range(3)],-1).reshape(-1,3)); print('BAKED skin')
elif __name__=='__main__' and sys.argv[1]=='bake':
    t=time.time(); build_static(); setup((960,540),8); lid_objects(0); iris_object(2.2); camera(66); bake_all(); print('BAKED',time.time()-t)
elif __name__=='__main__' and sys.argv[1]=='baked':
    a=sys.argv[2:]; build_static(); setup((int(a[2]),int(a[2])*9//16),int(a[3])); use_baked(); lid_objects(0); iris_object(2.2); attach(2.2); camera(float(a[1])); t=time.time(); render(a[0]); print('build render',time.time()-t)
elif __name__=='__main__':
    a=sys.argv[1:]; z=float(a[1]); t=time.time(); build_static(); setup((int(a[3]),int(a[3])*9//16),int(a[4])); lid_objects(float(a[2])); iris_object(float(a[5]) if len(a)>5 else 2.2); camera(z,focus=z-IRIS_Z,fnum_blur=.0); t1=time.time(); render(a[0]); print('build',t1-t,'render',time.time()-t1)
