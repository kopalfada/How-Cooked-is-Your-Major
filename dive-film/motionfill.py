# fill the gaps between sub-frame samples: blur along measured motion, one sub-step long
import cv2,numpy as np
def tone(x): return (np.clip(x/(1+x),0,1)**.45*255).astype('u1')[...,1]
def fill(x,nxt,ns,shutter=.5,taps=7):
    h,w=x.shape[:2]; a=cv2.resize(tone(x),(w//2,h//2),interpolation=3); b=cv2.resize(tone(nxt),(w//2,h//2),interpolation=3)
    fl=cv2.DISOpticalFlow_create(2).calc(a,b,None)
    # camera motion only: robust affine fit
    yy,xx=np.mgrid[8:h//2:24,8:w//2:24]; p=np.stack([xx,yy],-1).reshape(-1,2).astype('f4'); q=p+fl[p[:,1].astype(int),p[:,0].astype(int)]
    g=a[p[:,1].astype(int),p[:,0].astype(int)]>12
    if g.sum()<60: return x
    M,inl=cv2.estimateAffine2D(p[g],q[g],ransacReprojThreshold=1.5)
    if M is None or inl.mean()<.4: return x
    Y,X=np.mgrid[:h,:w].astype('f4'); u=(M[0,0]-1)*X+M[0,1]*Y+2*M[0,2]; v=M[1,0]*X+(M[1,1]-1)*Y+2*M[1,2]
    k=shutter/ns; o=0
    for t in np.linspace(-.5,.5,taps): o=o+cv2.remap(x,(X+u*k*t).astype("f4"),(Y+v*k*t).astype("f4"),1,borderMode=cv2.BORDER_REPLICATE)
    return (o/taps).astype('f4')
