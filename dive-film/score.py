"""Original score + sound design, synthesised from scratch. Same clock as the picture: 72 BPM, bar = 80 frames."""
import numpy as np, sys, wave
from scipy.signal import fftconvolve, butter, sosfilt, sosfiltfilt
SR=48000; D=50.0; N=int(SR*D); BT=60/72; BARS=4*BT; rng=np.random.default_rng(11); F=lambda f:f/24.
def st(): return np.zeros((2,N+SR*6))
bus={k:st() for k in('dry','wet','sfx','water')}
hz=lambda m:440*2**((m-69)/12)
def add(b,x,t,g=1.,pan=0.):
    x=np.atleast_2d(x); x=np.repeat(x,2,0) if x.shape[0]==1 else x; i=int(t*SR); 
    if i<0: x=x[:,-i:]; i=0
    n=min(x.shape[1],bus[b].shape[1]-i); 
    if n>0: bus[b][0,i:i+n]+=x[0,:n]*g*np.sqrt(.5*(1-pan))*1.414; bus[b][1,i:i+n]+=x[1,:n]*g*np.sqrt(.5*(1+pan))*1.414
def T(d): return np.arange(int(d*SR))/SR
def lp(x,f,o=2): return sosfilt(butter(o,min(f,SR*.45)/(SR/2),output='sos'),x)
def hp(x,f,o=2): return sosfilt(butter(o,f/(SR/2),'high',output='sos'),x)
def bp(x,a,b,o=2): return sosfilt(butter(o,[a/(SR/2),b/(SR/2)],'band',output='sos'),x)
def env(n,a,r): e=np.ones(n); a=min(int(a*SR),n//2); r=min(int(r*SR),n//2); e[:a]=.5-.5*np.cos(np.linspace(0,np.pi,a)); e[n-r:]*=.5+.5*np.cos(np.linspace(0,np.pi,r)); return e
def sweep(x,f0,f1,shape=1.,bl=2048):          # time-varying lowpass by STFT
    n=len(x); w=np.hanning(bl); h=bl//4; y=np.zeros(n+bl); xx=np.r_[x,np.zeros(bl)]; fr=np.fft.rfftfreq(bl,1/SR)
    for i in range(0,n,h): c=f0*(f1/f0)**((i/n)**shape); y[i:i+bl]+=np.fft.irfft(np.fft.rfft(xx[i:i+bl]*w)/(1+(fr/c)**4))*w
    return y[:n]/1.5
def strings(m,d,bright=6.,a=.9,r=1.3,vib=.0025,seed=0,voices=5):
    t=T(d); g=np.random.default_rng(seed+m); out=np.zeros((2,len(t))); f=hz(m)
    for v in range(voices):
        det=1+g.normal(0,.0028); ph=2*np.pi*f*det*(t+vib/ (2*np.pi*5.1)*np.sin(2*np.pi*(4.6+g.random())*t+g.random()*6)*np.clip(t/1.2,0,1)); K=int(min(26,11000/f)); x=np.zeros_like(t); p0=g.random(K)*6
        for k in range(1,K+1): x+=np.sin(k*ph+p0[k-1])/k*np.exp(-k*f/(bright*330))
        p=(v/(voices-1)-.5)*1.3; out+=np.stack([x*np.sqrt(.5-.5*p*.7),x*np.sqrt(.5+.5*p*.7)])
    return out*env(len(t),a,r)/voices
def choir(m,d,seed=0,a=1.,r=1.5):
    x=strings(m,d,14,a,r,.006,seed,6); y=0
    for f,bw,g in((640,110,1.),(1080,130,.55),(2550,220,.16),(3300,260,.08)): y=y+bp(x,f-bw,f+bw,1)*g
    return y*3.2
def piano(m,d=5.,v=1.):
    t=T(d); f=hz(m); x=np.zeros_like(t); B=.0004*(1+(m-40)/40)
    for k in range(1,18):
        fk=k*f*np.sqrt(1+B*k*k)
        if fk>12000: break
        x+=np.sin(2*np.pi*fk*t+k)*(1/k**1.25)*np.exp(-t*(.55+.22*k)*(f/260)**.4)*(1+.4*np.sin(k*1.7))*np.exp(-k*(1-v)*.35)
    n=lp(rng.standard_normal(len(t)),1800)*np.exp(-t*70)*.12; return (x+n)*np.clip(t/.003,0,1)*env(len(t),.001,.5)*v
def boom(d=4.,f0=95,f1=31,v=1.):
    t=T(d); f=f1+(f0-f1)*np.exp(-t*7); x=np.sin(2*np.pi*np.cumsum(f)/SR)*np.exp(-t*1.25); x=np.tanh(x*2.2)*.8; n=lp(rng.standard_normal(len(t)),900)*np.exp(-t*9)*.55; c=bp(rng.standard_normal(len(t)),1500,6000)*np.exp(-t*38)*.18; return (x+n+c)*v*np.clip(t/.002,0,1)
def taiko(v=1.,f=68): t=T(1.4); x=np.sin(2*np.pi*(f*t+22*(1-np.exp(-t*24))/24*2))*np.exp(-t*5.2)+lp(rng.standard_normal(len(t)),700)*np.exp(-t*26)*.7+bp(rng.standard_normal(len(t)),900,3500)*np.exp(-t*60)*.25; return np.tanh(x*1.5)*v
def heart(v=1.):
    t=T(.55); o=np.zeros(int(SR*.9))
    for dt,g,f in((0,1.,52),(.24,.68,60)): i=int(dt*SR); x=np.sin(2*np.pi*(f*t+9*(1-np.exp(-t*40))/40*3))*np.exp(-t*12)+lp(rng.standard_normal(len(t)),140)*np.exp(-t*18)*1.6; o[i:i+len(t)]+=x[:len(o)-i]*g
    return np.tanh(o*1.3)*v
def riser(d,v=1.,lo=250,hi=9000,shape=1.6):
    t=T(d); u=t/d; x=np.stack([sweep(rng.standard_normal(len(t)),lo,hi,shape) for _ in(0,1)]); f=70*2**(3.2*u**1.7); s=sum(np.sin(2*np.pi*np.cumsum(f*k*(1+.004*q))/SR)/k for k in range(1,6) for q in(-1,1)); return (x*.55+s*.07)*(u**2.3)*v*np.clip((d-t)/.02,0,1)
def braam(m,d,v=1.):
    t=T(d); x=np.zeros((2,len(t))); g=np.random.default_rng(m)
    for mm,a in((m,1.),(m+12,.7),(m+7,.45),(m-12,.8)):
        for q in range(4):
            f=hz(mm)*(1+g.normal(0,.0035)); s=2*((f*t+g.random())%1)-1; p=g.uniform(-.8,.8); x+=np.stack([s*np.sqrt(.5-.5*p),s*np.sqrt(.5+.5*p)])*a*.25
    y=np.stack([sweep(np.tanh(c*1.6),2600,130,.55) for c in x]); return y*np.clip(t/.035,0,1)*np.exp(-t*.55)*env(len(t),.01,1.2)*v
bar=lambda b,bt=0.:((b-1)*4+bt)*BT
def chord(b,notes,nb=1.,g=.12,bright=5.,a=.9,r=1.4,where='wet',s=0):
    d=nb*BARS+r*.75
    for n in notes: add(where,strings(n,d,bright,a,r,seed=s+b*7),bar(b)-.10*(a>.5),g*(.9 if n<50 else 1))
# ---- I. the eye (bars 1-2)
add('dry',strings(26,bar(3)+1,1.4,1.6,1.,.0,voices=3),0,.20); add('wet',strings(38,bar(3)+.6,2.2,2.5,1.,voices=4),0,.13)
chord(1,(57,62,64),1,.055,3.2,2.2); chord(2,(58,62,65,69),1,.075,4.2,1.2)
for b,bt,m,v in((1,1,74,.42),(1,2.5,69,.34),(1,3,77,.40),(2,0,76,.46),(2,1,74,.38),(2,2,81,.50)): add('wet',piano(m,5,v),bar(b,bt),.17,.15*np.sin(m)); 
for k in range(8): add('dry',heart(.55+.045*k),bar(1,k),.46)
add('sfx',riser(BT*2.4,1.,180,8000),bar(3)-BT*2.4,.30)
# ---- II. black hole (bars 3-5)
add('dry',boom(5.,110,29,1.),bar(3),.62); add('wet',boom(4.,140,40,.5),bar(3),.30); add('wet',braam(26,BARS*1.1),bar(3),.34)
for b,ch,cg in((3,(38,45,50,57,62,65),(62,65,69)),(4,(34,46,53,58,62,65),(62,65,70)),(5,(31,43,50,55,58,62),(62,67,70))):
    chord(b,ch,1 if b<5 else .5,.105,5.+b*.6,.5,1.2)
    for n in cg: add('wet',choir(n,BARS*(1 if b<5 else .5)+1.,b,.8,1.2),bar(b)-.05,.085)
for n in(33,45,52,57,61,64): add('wet',strings(n,BT*2+.15,9,.5,.12,seed=55),bar(5,2)-.05,.12)
for n in(64,69,73): add('wet',choir(n,BT*2+.1,9,.4,.1),bar(5,2),.10)
add('wet',braam(34-12+4,BARS),bar(4),.20); add('wet',braam(31-7+0,BARS*.8),bar(5),.24)
for b in(3,4,5):
    for q,v in((0,1.),(1.5,.45),(2,.7),(3,.55),(3.5,.4)): 
        if not(b==3 and q==0): add('dry',taiko(v,58),bar(b,q),.30+.03*(b-3)); add('wet',taiko(v*.6,58),bar(b,q),.16)
for i in range(24): add('wet',strings((62,69,65,69)[i%4]+(0 if i<16 else (0,-2,-3,-5)[i%4]*0),.30,8,.012,.16,seed=i,voices=3),bar(4,i/3) if i<24 else 0,.05+.0022*i,.3*(-1)**i)
add('sfx',riser(BT*3.6,1.,120,11000,2.),bar(6)-BT*3.6-.06,.40)
# ---- III. Earth (bars 6-8): silence breaks, light
add('dry',boom(6.,80,27,1.),bar(6),.58); add('wet',boom(4.,60,36,.6),bar(6),.35)
for b,ch in((6,(29,41,48,57,60,65,69,72)),(7,(28,40,48,55,60,64,67,72))): chord(b,ch,1,.082,5.5,.7,1.5)
for n in(53,60,65,69): add('wet',choir(n,BARS*1.9,60,1.4,1.6),bar(6),.06)
for b,bt,m,v in((6,.5,72,.5),(6,1,77,.6),(6,2,81,.62),(6,3,79,.55),(7,0,76,.62),(7,1,79,.55),(7,2,84,.66),(7,3,83,.5),(8,0,81,.6),(8,1,77,.55),(8,2,76,.6)): add('wet',piano(m,5,v),bar(b,bt),.24,.12*np.cos(m)); add('wet',piano(m-12,5,v*.6),bar(b,bt),.14)
chord(8,(26,38,50,53,57,62,65),.5,.10,6.5,.4,.8)
for n in(33,45,52,57,61,64,69): add('wet',strings(n,BT*2+.12,10,.35,.10,seed=77),bar(8,2)-.03,.115)
for i in range(16): v=(i/16)**1.4; add('dry',taiko(.25+.75*v,62 if i%2 else 54),bar(8,i/4),.30); add('wet',strings((62,65,69,74)[i%4],.24,9,.01,.12,seed=i,voices=3),bar(8,i/4),.05+.05*v,.4*(-1)**i)
add('sfx',riser(BT*3.2,1.,150,12000,1.9),bar(9)-BT*3.2-.05,.46)
# ---- IV. hurricane (bars 9-10)
add('dry',boom(5.,120,28,1.),bar(9),.64); add('wet',boom(4.,150,38,.7),bar(9),.36); add('wet',braam(26,BARS*1.15),bar(9),.40); add('wet',braam(22,BARS),bar(10),.32); add('dry',boom(3.,100,30,.8),bar(10),.45)
chord(9,(26,38,50,57,62,65,69,74),1,.100,8.5,.15,.9); chord(10,(22,34,46,53,58,62,65,74),.5,.105,9,.2,.5)
for n in(33,45,49,52,57,61,64,73): add('wet',strings(n,BT*2-.10,11,.2,.06,seed=99),bar(10,2),.110)
for n in(62,69,74): add('wet',choir(n,BARS,9,.3,.8),bar(9),.10)
for n in(65,70,74): add('wet',choir(n,BARS*.5,10,.3,.4),bar(10),.10)
for n in(64,69,73,76): add('wet',choir(n,BT*2-.1,10,.2,.06),bar(10,2),.10)
for i in range(32):
    b=bar(9,i/4); ac=1. if i%4==0 else(.62 if i%4==2 else .4); add('dry',taiko(ac,56 if i%8<4 else 64),b,.34); add('wet',taiko(ac*.5,56),b,.16); ch=((62,69,74,69),(58,65,70,65),(57,64,69,73))[0 if i<16 else(1 if i<24 else 2)]; add('wet',strings(ch[i%4],.22,11,.008,.10,seed=i,voices=3),b,.10,.45*(-1)**i)
add('sfx',riser(BT*2.,1.,300,12000,1.6),bar(11)-BT*2-.10,.34)
# wind
t=T(8.2); u=t/8.2
for c in range(2):
    n=rng.standard_normal(len(t)); g=lp(rng.standard_normal(len(t)),.9,1); g=g/np.abs(g).max(); w=bp(n,140,900,1)*(1+.6*g)+bp(n,900,2600,1)*(.35+.35*np.roll(g,9000)); e=np.interp(t,(0,1.5,3.2,5.6,6.68,6.72,8.2),(0,1,.75,.42,.30,0,0)); x=np.zeros((2,len(t))); x[c]=w*e; add('sfx',x,bar(9)-1.55+1.55*0-0.0 if False else bar(9)-1.52,.62)
def thunder(v,d=3.6):
    t=T(d); x=lp(rng.standard_normal(len(t)),170)*3.2*(np.exp(-t*1.1)*(1+.8*np.abs(lp(rng.standard_normal(len(t)),5,1))*20)); k=bp(rng.standard_normal(len(t)),300,4200)*np.exp(-t*11)*.8; return np.tanh((x+k)*.9)*v
for f,v in((660,.8),(700,.55),(720,.8),(760,.65)): add('sfx',thunder(v),F(f)+.04,.34,rng.uniform(-.5,.5))
# ---- V. ocean (bars 11-13): everything above the surface is suddenly muffled
t=T(2.6); sp=hp(rng.standard_normal(len(t)),500)*np.exp(-t*7)*.8+bp(rng.standard_normal(len(t)),120,900)*np.exp(-t*3.2)*1.4; add('sfx',sp*np.clip(t/.004,0,1),bar(11)-.03,.42); add('dry',boom(4.5,70,26,1.),bar(11),.60)
t=T(BARS*3+.6); um=np.stack([lp(rng.standard_normal(len(t)),210)*2.2+bp(rng.standard_normal(len(t)),300,700,1)*.18 for _ in(0,1)])*env(len(t),.05,1.4)*np.interp(t,(0,1.2,4,11),(1,.6,.42,.32)); add('water',um,bar(11),.20)
for i in range(150):                                  # bubbles
    s=rng.exponential(.75); f=rng.uniform(320,1500); d=rng.uniform(.03,.10); q=T(d); 
    if s<4: add('water',np.sin(2*np.pi*(f*q+f*3.2*q*q))*np.sin(np.pi*q/d)**2,bar(11)+.05+s,.050*np.exp(-s*.5)+.008,rng.uniform(-.9,.9))
for b,ch in((11,(34,41,53,57,60,65,72)),(12,(31,43,50,58,62,65,69)),(13,(33,45,52,57,62,64,71))): chord(b,ch,1,.088,2.7,1.0,2.0,s=5)
for b,bt,m,v in((11,2,77,.34),(11,3,81,.38),(12,1,82,.36),(12,2,81,.4),(12,3.5,74,.32),(13,1,76,.36),(13,2,74,.34),(13,3,73,.34)): add('wet',piano(m,6,v),bar(b,bt),.20,.3*np.sin(m*2))
def song(pts,d,v=1.):                                 # whale voice: gliding harmonic call with a vocal wobble
    t=T(d); f=np.interp(t/d,*zip(*pts)); f=np.convolve(np.r_[np.full(2400,f[0]),f,np.full(2400,f[-1])],np.hanning(4801)/np.hanning(4801).sum(),'same')[2400:-2400]*(1+.012*np.sin(2*np.pi*5.5*t)); ph=2*np.pi*np.cumsum(f)/SR; x=sum(np.sin(k*ph+.5*np.sin(ph*.5))*g for k,g in((1,1.),(2,.55),(3,.28),(4,.16),(5,.08)))
    return x*env(len(t),.25,.6)*(.75+.25*np.sin(2*np.pi*1.7*t))*v
for f,p,d,v,pan in((868,((0,190),(.35,310),(.6,262),(1,410)),2.1,1.,-.5),(915,((0,420),(.4,295),(.75,330),(1,165)),2.4,.9,.1),(938,((0,620),(.5,820),(1,560)),1.1,.5,.4),(975,((0,240),(.5,196),(1,147)),2.6,.6,.5)): x=song(p,d,v); add('water',x,F(f),.055,pan); add('wet',x,F(f),.085,pan)
for k in range(4): add('dry',heart(.35+.13*k),bar(13,k),.44)
add('sfx',riser(BT*2.2,1.,120,3800,2.),bar(14)-BT*2.2,.20)
# ---- VI. the same eye (bars 14-15): resolves to D major
add('dry',boom(5.,85,29,.85),bar(14),.52); chord(14,(26,38,50,57,62,66,69,76),1.15,.092,5.5,.35,2.); chord(15,(26,38,50,57,62,66,69),.72,.070,3.6,.9,2.3)
for n in(62,66,69,74): add('wet',choir(n,BARS*1.05,14,.5,1.8),bar(14),.075)
for b,bt,m,v in((14,0,74,.6),(14,1,78,.55),(14,1.5,81,.5),(14,2.5,76,.45),(14,3,78,.48),(15,0,74,.5),(15,1,69,.36),(15,2,62,.40)): add('wet',piano(m,6,v),bar(b,bt),.23,.12*np.sin(m)); 
for k,v in enumerate((.75,.7,.65,.6,.56,.52,.46)): add('dry',heart(v),bar(14,k),.46)
add('wet',piano(38,6,.5),bar(15,2),.30)
# ---- mix
t=np.arange(int(SR*3.8))/SR; ir=np.stack([lp(rng.standard_normal(len(t)),6500,1)*np.exp(-t*1.75)*np.clip(t/.018,0,1) for _ in(0,1)]); ir/=np.sqrt((ir**2).sum(1,keepdims=True))
def rev(x): return np.stack([fftconvolve(hp(x[c],110,1),ir[c])[:x.shape[1]] for c in(0,1)])
mus=bus['wet']*.80+rev(bus['wet'])*.62+bus['dry']
# underwater: the music is heard through water, opening again as we surface in the eye
tt=np.arange(mus.shape[1])/SR; w=np.interp(tt,(bar(11)-.02,bar(11)+.06,bar(12),bar(13,2),bar(14)-.05,bar(14)+.05),(0,1,.80,.62,.45,0)); muff=np.stack([lp(c,520,2) for c in mus]); mus=mus*(1-w)+muff*w*1.25
mix=mus+bus['sfx']+rev(bus['sfx'])*.28+bus['water']+rev(bus['water'])*.5
# breath of silence right before the big landings
for f,d in((400,.10),(640,.085),(800,.12)): k=np.interp(tt,(F(f)-d-.05,F(f)-d,F(f)-.012,F(f)-.004),(1,.10,.10,1)); mix*=k
mix=np.stack([hp(c,24) for c in mix])[:,:N]; mix*=np.interp(np.arange(N)/SR,(0,.35,48.6,49.9,50),(0,1,1,0,0))
mix/=np.percentile(np.abs(mix),99.7); 
# glue: slow compressor then soft limiter with 2x oversampled ceiling
e=np.sqrt(lp((mix**2).mean(0),4,1).clip(1e-9)); g=np.where(e>.30,(e/.30)**-.30,1.); mix=mix*g; np.save('/tmp/premaster.npy',mix.astype(np.float32)) if 0 else None
from scipy.signal import resample_poly
from scipy.ndimage import minimum_filter1d, uniform_filter1d
mix=np.tanh(mix*.8)/.8*float(sys.argv[2] if len(sys.argv)>2 else 1.); CE=10**(-1.3/20)          # look-ahead true-peak limiter
for _ in range(2):
    pk=np.abs(resample_poly(mix,4,1,axis=1)).reshape(2,-1,4).max((0,2)); gr=np.minimum(1,CE/np.maximum(pk,1e-9)); gr=uniform_filter1d(minimum_filter1d(gr,481),241); mix=mix*gr
with wave.open(sys.argv[1],'wb') as w_: w_.setnchannels(2); w_.setsampwidth(3); w_.setframerate(SR); q=(np.clip(mix.T,-1,1)*8388607).astype('<i4').reshape(-1,1).view(np.uint8).reshape(-1,4)[:,:3]; w_.writeframes(q.tobytes())
