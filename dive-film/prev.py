import sys,numpy as np,cv2,OpenEXR
def rd(f):
    c=OpenEXR.File(f).channels(); k='RGBA' if 'RGBA' in c else 'RGB'; return c[k].pixels.astype(np.float32)
if __name__=='__main__':
    i=rd(sys.argv[1])[...,:3]; e=float(sys.argv[3]) if len(sys.argv)>3 else 1; x=np.maximum(i*e,0); x=(x*(2.51*x+.03))/(x*(2.43*x+.59)+.14)
    print('mean',i.mean((0,1)),'max',i.max()); cv2.imwrite(sys.argv[2],(np.clip(x,0,1)[...,::-1]**(1/2.2)*255).astype(np.uint8))
