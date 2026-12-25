// One continuous world. Local frame at the storm: x east, y up, z south, kilometres, origin on the sea surface in the middle of the eye.
#include "sky.isph"
#define RE 6371.f
struct Ctx{ const uniform uint8 * uniform alb; const uniform uint8 * uniform cl; const uniform uint8 * uniform city; const uniform uint8 * uniform lo; const uniform float * uniform tile; float P[64]; };
// P: 0-14 camera like bh, 13 time, 16 seed, 17 weight, 18 sky gain, 20-22 sun dir, 23 sun power, 24-32 local->globe rows(east,up,south), 33..36 flash1 xyz,I 37..40 flash2
static V3 globe(const uniform Ctx &C,V3 p){return v3(p.x*C.P[24]+p.y*C.P[27]+p.z*C.P[30],p.x*C.P[25]+p.y*C.P[28]+p.z*C.P[31],p.x*C.P[26]+p.y*C.P[29]+p.z*C.P[32]);}
static float tx(const uniform Ctx &C,V3 p,uniform int ch){ // tiling noise, period 1
  p=p*128.f; float fx=floor(p.x),fy=floor(p.y),fz=floor(p.z); float u=p.x-fx,v=p.y-fy,w=p.z-fz; int x0=((int)fx)&127,y0=((int)fy)&127,z0=((int)fz)&127; int x1=(x0+1)&127,y1=(y0+1)&127,z1=(z0+1)&127;
  #define F(a,b,c) C.tile[(((c)*128+(b))*128+(a))*2+ch]
  #pragma ignore warning(perf)
  float r=mix(mix(mix(F(x0,y0,z0),F(x1,y0,z0),u),mix(F(x0,y1,z0),F(x1,y1,z0),u),v),mix(mix(F(x0,y0,z1),F(x1,y0,z1),u),mix(F(x0,y1,z1),F(x1,y1,z1),u),v),w);
  #undef F
  return r;}
static inline float b1(const uniform uint8 * uniform T,float x,float y,uniform int ch,uniform int n){ // bilinear equirect 8192x4096
  float fx=floor(x),fy=floor(y); float u=x-fx,v=y-fy; int x0=((int)fx)&8191,x1=((int)fx+1)&8191,y0=clamp((int)fy,0,4095),y1=clamp((int)fy+1,0,4095);
  #pragma ignore warning(perf)
  float r=mix(mix((float)T[(y0*8192+x0)*n+ch],(float)T[(y0*8192+x1)*n+ch],u),mix((float)T[(y1*8192+x0)*n+ch],(float)T[(y1*8192+x1)*n+ch],u),v); return r*(1.f/255.f);}
static inline float bl(const uniform Ctx &C,float x,float y,uniform int ch,uniform int n,const uniform uint8 * uniform T,float fp){ // fine map up close, prefiltered map from afar (lo: r,g,b,land,cloud,city at 1024x512)
  float w=ss(4.f,22.f,fp); float a=0; if(w<.99f) a=b1(T,x,y,ch%4,n); if(w>.01f){ float X=(x+.5f)*.25f-.5f; float Y=(y+.5f)*.25f-.5f; float fx=floor(X),fy=floor(Y); float u=X-fx,v=Y-fy; int x0=((int)fx)&2047,x1=((int)fx+1)&2047,y0=clamp((int)fy,0,1023),y1=clamp((int)fy+1,0,1023);
    #pragma ignore warning(perf)
    float r=mix(mix((float)C.lo[(y0*2048+x0)*6+ch],(float)C.lo[(y0*2048+x1)*6+ch],u),mix((float)C.lo[(y1*2048+x0)*6+ch],(float)C.lo[(y1*2048+x1)*6+ch],u),v)*(1.f/255.f); a=mix(a,r,w);} return a;}
static void ll(const uniform Ctx &C,V3 n,float &x,float &y){V3 g=globe(C,n); x=(atan2(g.z,g.x)/(2*PI)+.5f)*8192-.5f; y=(.5f-asin(clamp(g.y,-1.f,1.f))/PI)*4096-.5f;}
static inline float alt(V3 p){float t=p.x*p.x+p.z*p.z+p.y*p.y+2*RE*p.y; return t/(sqrt(RE*RE+t)+RE);}
static inline float wallr(float h){float k=max(h,0.f)/15.f; return 11.5f+12.f*k*sqrt(k)+1.0f*k;}
// cloud density. lod 0 = full detail, 1 = medium, 2 = coarse.  skip = safe empty distance
static float dens(const uniform Ctx &C,V3 p,float h,int lod,float fp,float &skip){
  skip=0; if(h<-.05f||h>17.5f) return 0;
  float r=sqrt(p.x*p.x+p.z*p.z); float d=0; uniform float tm=C.P[13];
  if(r<720){
    float rw=wallr(h);
    if(r<rw-3.2f&&h>2.1f){skip=min((rw-3.2f-r)*.8f,h-2.05f);return 0;}
    float ph=atan2(-p.z,p.x)+tm*-.0f; float lr=log(max(r,2.f)/12.f); float th=ph+2.35f*lr-tm*.030f;        // log-spiral frame, turning
    float c=cos(th),s=sin(th);
    float big=tx(C,v3(c*.17f+.3f,s*.17f+.1f,lr*.34f),0), band=tx(C,v3(c*.30f+.6f,s*.30f,lr*.85f+h*.004f),0);
    float fil=tx(C,v3(c*.62f,s*.62f+.4f,lr*2.7f),0)+.6f*tx(C,v3(c*1.5f,s*1.5f+.2f,lr*6.5f),0); float top=15.6f+(1.9f*fil+1.6f*band)*ss(22,70,r)-2.2f*ss(22,150,r)-4.6f*ss(150,560,r)+1.1f*band*ss(20,60,r)+.35f*big;
    float cov=1.0f-1.05f*ss(60,600,r)+ (big*.9f+band*1.05f)*(.18f+.95f*ss(35,260,r)) + .30f*fil*ss(50,300,r) - .50f*exp(-sq((r-112-26*big)/17.f));
    float hh=h/top; 
    float prof=ss(1.0f,.90f,hh)*mix(1.f,ss(.0f,.05f+.45f*ss(200,520,r),hh),ss(25,90,r));
    d=cov*prof;
    // the wall of the eye: fluted, rotating columns
    float rr=r-rw; 
    if(rr<9){ float a2=ph-tm*.052f; float q=a2*2.2f; float ca=cos(a2),sa=sin(a2);
      float fl=tx(C,v3(ca*.75f+h*.010f,sa*.75f,h*.020f+.2f),0)*1.9f+tx(C,v3(ca*2.1f,sa*2.1f+h*.03f,h*.055f),0)*.8f; 
      d*=ss(-.9f,1.5f,rr+fl*1.05f);}
    // low broken cloud floating on the floor of the eye
    if(h<2.1f){ float a3=ph-tm*.045f+.9f*lr; float l=tx(C,v3(cos(a3)*r*.026f,sin(a3)*r*.026f,.37f+h*.03f),0)+.35f*(tx(C,v3(p.x,h,p.z)*.11f,1)-.48f)*2; float lc=ss(.22f,.60f,l)*ss(.55f,.85f,h)*ss(1.95f,1.3f,h)*.85f*ss(6.f,10.f,r); d=max(d,lc*ss(rw+1,rw-2,r)); }
    d*=ss(720,520,r);
  }
  if(r>430){ float x,y; V3 n=norm(v3(p.x,p.y+RE,p.z)); ll(C,n,x,y); float g=bl(C,x,y,4,1,C.cl,fp); float tp=2.2f+9.f*g; float e=mix(ss(.03f,.95f,g),g*g*1.15f+.10f*g,ss(.7f,3.f,fp))*ss(tp,tp*.72f,h)*ss(.6f,1.4f,h); d=max(d,e*ss(430,640,r)*1.0f); }
  if(d<=.01f) return 0;
  // billows
  float e=0; V3 w=v3(p.x,h*1.25f,p.z); { uniform float a=tm*.030f; uniform float ca=cos(a),sa=sin(a); if(r<400) w=v3(p.x*ca-p.z*sa,h*1.25f,p.x*sa+p.z*ca);}
  if(lod<3) e=(tx(C,w*.052f,1)-.48f)*1.5f*ss(1.5f,.45f,fp); if(lod<2&&fp<.34f){ e+=(tx(C,w*.171f+.3f,1)-.48f)*.95f*ss(.34f,.12f,fp); } if(lod<1&&fp<.10f){ e+=(tx(C,w*.61f+.7f,1)-.48f)*.50f*ss(.10f,.036f,fp); if(fp<.034f) e+=(tx(C,w*1.9f+.1f,1)-.48f)*.26f*ss(.034f,.012f,fp);}
  float x=d-.42f*mix(ss(30.f,10.f,fp),ss(1.1f,.25f,fp),ss(450,700,r))+e*mix(.80f,.42f,ss(.12f,.9f,fp)); return sat(x*mix(4.2f,2.4f,ss(.05f,1.5f,fp)))*(.55f+.45f*sat(d));}
static inline float hg(float c,uniform float g){return (1-g*g)/(4*PI*pow(max(1+g*g-2*g*c,1e-4f),1.5f));}
static const uniform V3 BR={5.8e-3f,13.5e-3f,33.1e-3f};
static float airmass(float h,float mu){ float m=mu+sqrt(max(h,0.f)*2/RE)*.92f; float th=acos(clamp(m,-1.f,1.f))*57.2958f; if(th>=93.f) return 200; return min(1.f/(max(m,0.f)+.15f*pow(93.885f-th,-1.253f)),40.f);}
static V3 suntr(V3 p,float h,V3 S){ V3 n=norm(v3(p.x,p.y+RE,p.z)); float am=airmass(h,dot(n,S)); float e=exp(-max(h,0.f)/8.f),m=exp(-max(h,0.f)/1.3f); return expv((BR*(8.f*e)+v3(1,1,1)*(.0052f*m+.0f))*-am);}
// ray vs sphere of altitude H. returns near/far
static bool shell(V3 o,V3 d,float H,float &t0,float &t1){ float b=o.x*d.x+(o.y+RE)*d.y+o.z*d.z; float c=dot(o,o)+2*RE*o.y-(2*RE*H+H*H); 
  // perpendicular distance form keeps precision from far away
  V3 oc=v3(o.x,o.y+RE,o.z); V3 q=oc-d*b; float R=RE+H; float D=R*R-dot(q,q); if(D<0)return false; float s=sqrt(D); if(b<0){t1=-b+s;t0=c/t1;}else{t0=-b-s;t1=(t0!=0)?c/t0:2*s;} return true;}
static V3 atmos(V3 o,V3 d,float ta,float tb,V3 S,uniform float sp,V3 &Tr,uniform int N,float jit){
  float dt=(tb-ta)/N; V3 od=v3(0,0,0); V3 L=v3(0,0,0); float mu=dot(d,S); float pr=.0597f*(1+mu*mu),pm=hg(mu,.76f);
  for(uniform int i=0;i<N;i++){ float t=ta+dt*(i+.25f+.5f*jit); V3 p=o+d*t; float h=max(alt(p),0.f); float r=exp(-h/8.f),m=.0036f*exp(-h/1.3f); V3 k=BR*r+v3(m,m,m); V3 Ti=expv((od+k*(dt*.5f))*-1.f); L=L+Ti*suntr(p,h,S)*(BR*(r*pr)+v3(m,m,m)*pm+BR*(r*.012f))*dt; od=od+k*dt; }
  Tr=expv(od*-1.f); return L*sp;}
// ---- sea surface (metres). iterative peaked waves; fp = pixel footprint
static float wave(V2 p,uniform float t,float fp,uniform int N){
  float it=0,fr=.085f,w=1,sum=0,ws=0; uniform float ta=1.05f; p.x+=5.f*vnoise(v3(p.x*.021f,3,p.y*.021f),690)+.9f*vnoise(v3(p.x*.13f,5,p.y*.13f),691); p.y+=5.f*vnoise(v3(p.x*.021f,9,p.y*.021f),692)+.9f*vnoise(v3(p.x*.13f,2,p.y*.13f),693);
  for(uniform int i=0;i<N;i++){ uniform float rn=sin(i*12.9898f+1.3f)*43758.547f; rn=rn-floor(rn); uniform float a=.7f+(rn-.5f)*(1.9f+.05f*i); uniform V2 D={cos(a),sin(a)}; float x=(D.x*p.x+D.y*p.y)*fr+t*ta+rn*17.f; float s=sin(x); float e=exp(s-1); float dx=e*cos(x); float lf=1-ss(.7f,2.4f,fr*fp); 
    p.x-=D.x*dx*w*.42f/fr*.35f; p.y-=D.y*dx*w*.42f/fr*.35f; sum+=mix(.40f,e,lf)*w; ws+=w; w*=.815f; fr*=1.17f+.08f*rn; ta*=1.07f;}
  return sum/ws;}
#define WA 3.4f
static V3 wnorm(V2 p,uniform float t,float fp,uniform int N){ float e=max(fp*.6f,.02f); V2 px=p,pz=p; px.x+=e; pz.y+=e; float h=wave(p,t,fp,N); V3 n=v3((h-wave(px,t,fp,N))*WA/e,1,(h-wave(pz,t,fp,N))*WA/e);
  float f=.8f,a=.075f; for(uniform int k=0;k<4;k++){ float lf=1-ss(.25f,.9f,f*fp); if(lf>0){ n.x+=a*lf*pnoise(v3(p.x*f+k*3.7f,t*(.7f+k*.5f),p.y*f),680+k); n.z+=a*lf*pnoise(v3(p.x*f+k*9.1f,t*(.7f+k*.5f)+31,p.y*f),684+k);} f*=2.37f; a*=.92f; } return norm(n);}
static V3 envsky(V3 d,V3 S,uniform float sp){ // cheap surroundings for reflections: eyewall below ~48 deg, open sky above
  float e=d.y; V3 sk=mix(v3(.16f,.27f,.46f),v3(.05f,.13f,.33f),sat(e)); V3 wl=mix(v3(.13f,.17f,.22f),v3(.62f,.60f,.56f),ss(.12f,.78f,e)*(.35f+.65f*sat(.5f-.5f*(d.x*S.x+d.z*S.z)))); return mix(wl,sk,ss(.68f,.86f,e+.05f*sin(atan2(d.z,d.x)*5)))*(sp*.052f);}
static V3 seacol(const uniform Ctx &C,V3 o,V3 d,float t,V3 n,V3 S,uniform float sp,V3 sunT,float shad,float h01,float foam,float rough,V3 body){
  float c=sat(-dot(d,n)); float F=.02f+.98f*pow(1-c,5)*(1-rough*.55f); V3 R=d-n*(2*dot(d,n)); R.y=abs(R.y); R=norm(R);
  V3 H=norm(S-d); float nh=max(dot(n,H),1e-3f); float a2=max(rough*rough,.0009f); float D=exp((nh*nh-1)/(a2*nh*nh))/(PI*a2*nh*nh*nh*nh); float sl=max(dot(n,S),0.f); float spec=min(D*F*.25f/max(c,.30f),14.f)*sl;
  V3 bd=body*(sp*.30f*(.28f+.72f*sl*shad*sunT.x)) + v3(.010f,.085f,.085f)*(sp*.055f*ss(.45f,.8f,h01)*(.3f+.7f*shad));
  V3 col=bd*(1-F)+envsky(R,S,sp)*F+sunT*(spec*sp*.55f*shad);
  V3 fc=(v3(.5f,.56f,.62f)*.30f+sunT*(sl*shad))*(sp*.20f); return mix(col,fc,foam);}
// ---- clouds seen along a ray; returns colour, T; depth
static void storm(const uniform Ctx &C,V3 o,V3 d,float ta,float tb,V3 S,uniform float sp,float jit,V3 &L,float &T,float &dep,uniform int maxs,float pw){
  L=v3(0,0,0);T=1;float dw=0;dep=tb; if(tb<=ta) return; float span=tb-ta; float mu=dot(d,S); float ph=.62f*hg(mu,.72f)+.38f*hg(mu,-.18f)+.012f; float t=ta; bool first=true; float ds=0;
  for(uniform int i=0;i<maxs;i++){
    float dt=clamp(.0055f*t,.035f,1.1f); dt=min(dt,.6f); dt=max(dt,min(span*.0045f,t*.010f)); dt=min(dt,max(span/44.f,.05f)); 
    if(first){t+=dt*jit;first=false;}
    if(t>=tb||T<.012f) break;
    V3 p=o+d*t; float h=alt(p); float sk; float px=t*pw; int lod=px>26.f?3:(px>1.6f?2:(px>.30f?1:0)); float rho=dens(C,p,h,lod,px,sk);
    if(rho>.004f){
      float k=rho*mix(1.f,mix(1.f,.16f,ss(70,330,sqrt(p.x*p.x+p.z*p.z))*ss(680,480,sqrt(p.x*p.x+p.z*p.z))),ss(90.f,300.f,t))*mix(13.f,mix(4.f,.62f,ss(1.2f,8.f,px)*ss(420,640,sqrt(p.x*p.x+p.z*p.z))),ss(40.f,160.f,t));
      // sunlight reaching this point
      float od=0,sl=.16f+.0f*t,dst=0; sl=max(sl,min(dt*.35f,.5f));
      for(uniform int j=0;j<6;j++){ dst+=sl*.5f; V3 q=p+S*dst; float z; float hq=alt(q); if(hq>16.6f)break; od+=dens(C,q,hq,j<2?max(lod,1):max(lod,2),px,z)*sl; dst+=sl*.5f; sl*=1.95f; }
      od*=3.4f; float ms=exp(-od)+.36f*exp(-od*.25f)*.62f+.16f*exp(-od*.05f)*.34f; V3 st=suntr(p,h,S); float pow_=1-.55f*exp(-rho*3.2f);
      V3 li=st*(ms*(ph*.62f+.075f)*pow_*3.3f); 
      float amb=(.20f+.80f*sat(h/14.f)); float up=dot(norm(v3(p.x,p.y+RE,p.z)),S); float day=ss(-.12f,.25f,up); float r=sqrt(p.x*p.x+p.z*p.z); float inner=r<wallr(h)+4?.70f+.5f*sat(h/15.f):1.f;
      float ao=1; if(r<60&&lod<2){ uniform float a=C.P[13]*.030f; uniform float ca=cos(a),sa=sin(a); V3 w=v3(p.x*ca-p.z*sa,h*1.25f,p.x*sa+p.z*ca); float q=(tx(C,w*.052f,1)-.48f)*2.4f+(tx(C,w*.171f+.3f,1)-.48f)*2.6f+(tx(C,w*.61f+.7f,1)-.48f)*1.6f; float a2=atan2(-p.z,p.x)-C.P[13]*.052f; q+=1.5f*tx(C,v3(cos(a2)*1.4f,sin(a2)*1.4f+h*.02f,h*.03f),0); ao=clamp(1.f+q*.9f,.30f,1.9f); }
      V3 am=v3(.25f,.36f,.56f)*(ao*amb*.125f*day*inner)*(1-.45f*rho); 
      V3 e=(li+am)*sp;
      for(uniform int f=0;f<2;f++){ uniform int b=33+f*4; if(C.P[b+3]>0){ V3 q=p-v3(C.P[b],C.P[b+1],C.P[b+2]); float r2=dot(q,q); e=e+v3(.62f,.74f,1.f)*(C.P[b+3]*sp*exp(-sqrt(r2)*.42f)/(r2+1.2f)); } }
      float al=1-exp(-k*dt); L=L+e*(T*al); dw+=T*al; ds+=T*al*t; T*=1-al; t+=dt;
    } else t+=max(dt,sk)*(.72f+.4f*u01(hash3((int)(jit*65536.f),i,7,3)));
  }
  if(dw>1e-3f) dep=ds/dw; }
static V3 air(const uniform Ctx &C,V3 o,V3 d,float jit,float pw,uniform float skyg,bool nosea){
  uniform V3 S={C.P[20],C.P[21],C.P[22]}; uniform float sp=C.P[23]; uniform float tm=C.P[13];
  float a0,a1; V3 col=v3(0,0,0); bool hitA=shell(o,d,90,a0,a1)&&a1>0;
  if(!hitA) return sky(d,pw,1.f)*skyg;
  a0=max(a0,0.f); float g0,g1; bool gr=shell(o,d,0,g0,g1)&&g0>0; float tend=gr?g0:a1; V3 bg;
  // clouds
  float c0,c1; V3 cl=v3(0,0,0); float cT=1,cd=tend; if(shell(o,d,17.4f,c0,c1)&&c1>0){ c0=max(c0,0.f); storm(C,o,d,c0,gr?g0:c1,S,sp,jit,cl,cT,cd,300,pw); }
  if(gr&&cT>.01f){ V3 p=o+d*g0; V3 n=norm(v3(p.x,p.y+RE,p.z)); float x,y; ll(C,n,x,y); float kp=g0*pw; V3 a=v3(bl(C,x,y,0,4,C.alb,kp),bl(C,x,y,1,4,C.alb,kp),bl(C,x,y,2,4,C.alb,kp)); a=a*a; float land=bl(C,x,y,3,4,C.alb,kp); float r=sqrt(p.x*p.x+p.z*p.z);
    if(r<60) land=0; float mu=dot(n,S); V3 st=suntr(p,0,S); float sh=1; { float od=0,dst=0,sl=.8f; for(uniform int j=0;j<6;j++){ dst+=sl*.5f; V3 q=p+S*dst; float z; od+=dens(C,q,alt(q),2,g0*pw,z)*sl; dst+=sl*.5f; sl*=1.7f; } sh=exp(-od*1.1f); }
    float day=ss(-.10f,.22f,mu); float fp=g0*1000*pw; 
    V3 sea; { V2 q={p.x*1000,p.z*1000}; V3 wn=n; float rough=.23f; float h01=.4f,foam=0; 
      if(r<60&&fp<40){ // near the water: real wave geometry
        float tw=g0*1000; V3 om=o*1000.f; 
        if(om.y<900){ float A=WA*.9f; float tt=(A-om.y)/min(d.y,-1e-4f); float te=(-.05f*WA-om.y)/min(d.y,-1e-4f); tt=max(tt,0.f); te=min(te,tw*1.15f+20); float prev=tt; 
          for(uniform int i=0;i<44;i++){ V3 w=om+d*tt; V2 s={w.x,w.z}; float hh=wave(s,tm,tt*pw,16)*WA; float gap=w.y-hh; if(gap<.008f+tt*.0006f||tt>te) break; prev=tt; tt+=max(gap*.62f,.01f+tt*.0015f);} V3 w=om+d*tt; q.x=w.x;q.y=w.z; fp=tt*pw; h01=w.y/WA;}
        float fe=fp/max(-d.y,.08f)*.5f+fp*.5f; wn=wnorm(q,tm,fe*.5f,34); if(om.y>=900) h01=wave(q,tm,fe,20); rough=.065f+.12f*ss(.05f,14.f,fe); 
        float fn=fbmp(v3(q.x*.055f,tm*.05f,q.y*.055f),5,700)+.5f*fbmp(v3(q.x*.5f,tm*.2f,q.y*.5f),4,710)*ss(2.f,.3f,fe); foam=ss(.50f,.95f,.55f*h01+.62f*fn+.0f)*.36f*ss(5.f,.5f,fe); float st2=ss(.30f,.62f,fbmp(v3(q.x*.012f,0,q.y*.003f),5,720)); foam=max(foam,st2*.045f);
      } 
      V3 body=mix(a*1.5f,v3(.0050f,.036f,.066f),ss(400,40,r)); sea=seacol(C,o,d,g0,wn,S,sp,st,sh,h01,foam,rough,body); }
    float dif=max(mu,0.f); V3 ld=a*(st*(dif*sh*sp*.30f)+v3(.25f,.36f,.56f)*(sp*.030f*day)); 
    bg=mix(sea*day,ld,land); 
    if(mu<.08f){ float c=bl(C,x,y,5,1,C.city,g0*pw); bg=bg+v3(1.f,.62f,.27f)*(c*c*1.5f*ss(.06f,-.08f,mu)); }
  } else if(!gr) { bg=skyg>0?sky(d,pw,1.f)*skyg*(o.y<60?0.f:1.f):v3(0,0,0); float sd=dot(d,S); bg=bg+v3(1,.95f,.85f)*(sp*14*ss(.99985f,.99997f,sd)); } else bg=v3(0,0,0);
  float th=mix(cd,tend,cT); V3 Tr; V3 ins=atmos(o,d,a0,max(cT>.98f?tend:cd,a0+1e-3f),S,sp,Tr,14,jit); 
  col=cl*Tr+ins; if(cT>.004f){ V3 T2; V3 i2=atmos(o,d,a0,tend,S,sp,T2,12,jit); col=cl*Tr+bg*T2*cT+ins*(1-cT)+i2*cT; }
  return col;}
#include "deep.isph"
export void render(uniform float O[],uniform int W,uniform int H,uniform int y0,uniform int y1,uniform float P[],uniform uint8 alb[],uniform uint8 cl[],uniform uint8 city[],uniform float tile[],uniform uint8 lo[],uniform uint8 MASK[]){
  uniform Ctx C; C.alb=alb;C.cl=cl;C.city=city;C.tile=tile;C.lo=lo; for(uniform int i=0;i<64;i++)C.P[i]=P[i]; uniform float asp=(uniform float)H/W, pw=2*P[12]/W; uniform float tm=P[13];
  foreach_tiled(y=y0...y1,x=0...W){ int64 o=((int64)y*W+x)*4; if(MASK[(int64)y*W+x]>0){
    float sx=((x+P[14])/W*2-1)*P[12], sy=(1-(y+P[15])/H*2)*P[12]*asp;
    V3 d=norm(v3(P[3]*sx+P[6]*sy+P[9],P[4]*sx+P[7]*sy+P[10],P[5]*sx+P[8]*sy+P[11])); V3 p=v3(P[0],P[1],P[2]);
    float jit=u01(hash3(x,y,(int)P[16],77)); V3 col; bool wet=false; float edge=0;
    if(P[1]<.02f){ V3 q=p*1000.f+d*.32f; V2 s={q.x,q.z}; float g=q.y-wave(s,tm,.004f,30)*WA; wet=g<0; edge=exp(-sq(g/.012f)); }
    if(wet) col=deep(C,p*1000.f,d,jit,pw,x,y); else col=air(C,p,d,jit,pw,P[18],false);
    col=col*(1-.55f*edge)+v3(.5f,.6f,.62f)*(.10f*edge*P[23]*.1f);
    uniform float w=P[17]; O[o]+=max(col.x,0.f)*w;O[o+1]+=max(col.y,0.f)*w;O[o+2]+=max(col.z,0.f)*w;O[o+3]+=w; } } }
