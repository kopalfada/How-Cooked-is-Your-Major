import numpy as np,cv2,json,isp,ctypes,sys,time
G=sys.argv[1]; W,H=8192,4096; L=isp.load('planet'); fp=isp.fp; wk=isp.W
px=lambda r:np.stack([(np.array(r)[:,0]+180)/360*W,(90-np.array(r)[:,1])/180*H],1)
im=np.zeros((H,W),np.uint8); polys=json.load(open(G+'/land.json'))
for p in polys:
    q=[np.c_[np.degrees(np.unwrap(np.radians(np.array(r)[:,0]))),np.array(r)[:,1]] for r in p]; m=q[0][:,0].mean(); q=[np.c_[a[:,0]+360*np.round((m-a[:,0].mean())/360),a[:,1]] for a in q]
    if abs(q[0][0,0]-q[0][-1,0])>180: im[int(H*.93):][:]=np.maximum(im[int(H*.93):],0); q=[np.r_[a,[[a[-1,0],-91]],[[a[0,0],-91]]] for a in q[:1]]
    for k in(-360,0,360):
        if q[0][:,0].max()+k>-180 and q[0][:,0].min()+k<180: cv2.fillPoly(im,[np.round(px(a+[k,0])*16).astype(np.int32) for a in q],255,cv2.LINE_AA,4)
im[int(H*.96):]=255
d=cv2.distanceTransform((im<128).astype(np.uint8),cv2.DIST_L2,5); near=(np.exp(-d/9)*255).astype(np.uint8)
lon=(np.arange(W)+.5)/W*360-180; lat=90-(np.arange(H)+.5)/H*180; D=np.zeros((H,W),np.float32)
for la,lo,sa,so,a in((23,5,8,22,1.25),(25,25,7,14,1.2),(22,46,8,10,1.2),(32,56,6,10,.9),(42,62,5,10,.7),(41,92,5,16,.95),(27,71,5,5,.7),(-25,133,8,15,1.05),(-23,17,8,5,.85),(-23,-69,8,2.6,1.),(-45,-69,7,4,.65),(33,-113,6,6,.9),(26,-104,5,5,.75),(39,-114,5,5,.55),(9,45,5,6,.7),(16,-3,3,20,.5)):
    D+=(a*np.exp(-((lat-la)/sa)**2)[:,None]*np.exp(-((lon-lo)/so)**2)[None]).astype(np.float32)
alb=np.zeros((H,W,4),np.uint8); cl=np.zeros((H,W),np.uint8); T=np.zeros((128,128,128,2),np.float32)
rows=[(y,min(y+64,H)) for y in range(0,H,64)]
list(isp.pool.map(lambda r:L.ground(fp(alb),fp(im),fp(near),fp(D),W,H,*r),rows)); t=time.time()
list(isp.pool.map(lambda r:L.clouds(fp(cl),W,H,*r),rows)); print('clouds',time.time()-t)
list(isp.pool.map(lambda z:L.tile(fp(T),128,z,z+4),range(0,128,4)))
c=np.array(json.load(open(G+'/cities.json'))); city=np.zeros((H,W),np.float32); r=np.random.default_rng(1)
for lo,la,pop in c:
    x=(lo+180)/360*W; y=(90-la)/180*H; k=int(min(3+pop/9000,260)); s=.35+.55*(pop/1e6)**.42
    X=(x+r.normal(0,s,k)/max(np.cos(np.radians(la)),.2)).astype(int)%W; Y=np.clip((y+r.normal(0,s,k)).astype(int),0,H-1); np.add.at(city,(Y,X),min(pop/k/9000,1.5))
city=cv2.GaussianBlur(city,(0,0),.7)+.35*cv2.GaussianBlur(city,(0,0),2.5); city=(np.clip(1-np.exp(-city*1.1),0,1)*255).astype(np.uint8)
for n,a in dict(alb=alb,cl=cl,tile=T,city=city).items(): np.save(f'{wk}/{n}.npy',a)
print('tile',T.reshape(-1,2).min(0),T.reshape(-1,2).max(0),T.reshape(-1,2).mean(0),T.reshape(-1,2).std(0))
v=np.clip(alb[...,2::-1].astype(np.float32)/255*1.7,0,1); v=v*(1-cl[...,None]/255.)+cl[...,None]/255.; v=np.maximum(v,city[...,None]/255*.0); cv2.imwrite(wk+'/planet.jpg',cv2.resize((v*255).astype(np.uint8),(2048,1024),interpolation=cv2.INTER_AREA))
# lo.only
lo=np.concatenate([alb,cl[...,None],city[...,None]],2); lo=np.concatenate([cv2.resize(cv2.GaussianBlur(lo[...,k:k+3],(0,0),1.6),(2048,1024),interpolation=cv2.INTER_AREA) for k in(0,3)],2); np.save(wk+'/lo.npy',np.ascontiguousarray(lo.astype(np.uint8)))
