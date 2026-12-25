import sys,time,numpy as np,cv2,march
def tm(x): x=np.maximum(x,0); return (x*(2.51*x+.03))/(x*(2.43*x+.59)+.14)
if __name__=='__main__':
    fn,out,w,ns=sys.argv[1],sys.argv[2],int(sys.argv[3]),int(sys.argv[4]); fr=[float(x) for x in sys.argv[5:]]; T=[]
    for f in fr:
        t=time.time(); b=getattr(march,fn)(f,w,w*9//16,ns); print(f,round(time.time()-t,2),'max',b.max(),'nan',np.isnan(b).sum(),flush=True); im=(np.clip(tm(b[...,2::-1]),0,1)**(1/2.2)*255).astype(np.uint8); T.append(im)
    c=2 if len(T)>1 else 1
    while len(T)%c: T.append(T[-1]*0)
    cv2.imwrite(out,np.vstack([np.hstack(T[i:i+c]) for i in range(0,len(T),c)]))
