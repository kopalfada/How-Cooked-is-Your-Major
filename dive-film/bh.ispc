#include "sky.isph"
static V3 heat(float t){ // t 0..1 : ember -> white
  V3 c=mix(v3(.42f,.055f,.006f),v3(1.f,.30f,.045f),ss(0,.35f,t)); c=mix(c,v3(1.f,.62f,.26f),ss(.3f,.65f,t)); return mix(c,v3(1.f,.93f,.82f),ss(.62f,1.f,t));}
// P: 0-2 pos,3-5 right,6-8 up,9-11 fwd,12 tan(hfov/2),13 time,14 jx,15 jy,16 seed,17 weight,18 sky gain,19 disk gain
export void render(uniform float O[],uniform int W,uniform int H,uniform int y0,uniform int y1,uniform float P[]){
  uniform float asp=(uniform float)H/W, pw=2*P[12]/W;
  foreach_tiled(y=y0...y1,x=0...W){ if(sq(x+.5f-W*.5f)+sq(y+.5f-H*.5f)<P[20]*P[20]){
    float sx=((x+P[14])/W*2-1)*P[12], sy=(1-(y+P[15])/H*2)*P[12]*asp;
    V3 d=norm(v3(P[3]*sx+P[6]*sy+P[9],P[4]*sx+P[7]*sy+P[10],P[5]*sx+P[8]*sy+P[11]));
    V3 p=v3(P[0],P[1],P[2]); V3 hv=cross(p,d); float h2=dot(hv,hv); V3 col=v3(0,0,0); float T=1, cap=0;
    float jit=u01(hash3(x,y,(int)P[16],77)); uniform float time=P[13];
    V3 v=d; bool first=true;
    for(uniform int i=0;i<420;i++){
      float r2=dot(p,p); float r=sqrt(r2);
      if(r<1.0f){cap=1;break;}
      if(r>90 && dot(p,v)>0)break;
      float rho=sqrt(p.x*p.x+p.z*p.z); float hd=.026f*rho+.045f;                       // disk half thickness
      float st=.075f*r*ss(.8f,3.5f,r)+.028f; 
      float ay=abs(p.y); if(rho<17&&rho>1.9f) st=min(st,max(ay*.45f,hd*.42f));
      if(first){st*=jit;first=false;}
      // velocity verlet on the photon orbit equation
      V3 a=p*(-1.5f*h2/(r2*r2*r)); V3 pn=p+v*st+a*(.5f*st*st); float rn2=dot(pn,pn); V3 an=pn*(-1.5f*h2/(rn2*rn2*sqrt(rn2))); v=v+(a+an)*(.5f*st); 
      // disk sample
      if(ay<hd*2.6f&&rho>2.2f&&rho<16.f){
        float vert=exp(-sq(p.y/hd)*1.6f); float edge=ss(2.45f,3.3f,rho)*(1-ss(8.f,15.8f,rho));
        float phi=atan2(p.z,p.x), lr=log(rho), om=1.9f/(rho*sqrt(rho));
        float dens=0; 
        // two advected layers cross-faded so shear never winds up
        for(uniform int k=0;k<2;k++){ uniform float ph=time*.045f+k*.5f; uniform float fr=ph-floor(ph); uniform float w=1-abs(2*fr-1); 
          float a1=phi+om*(fr-.5f)*22.f+ k*2.1f; float c=cos(a1),s=sin(a1);
          float arms=lr*3.4f; float n=0; 
          V3 q=v3(c*1.6f+k*9,s*1.6f,lr*9.f+.0f); n=fbmp(q,3,100+k*20); 
          V3 q2=v3(c*rho*.42f+n*.35f,s*rho*.42f+k*5,lr*24.f+p.y*2.2f/hd*.35f+n*1.6f); n=n*.62f+.85f*fbmp(q2,6,130+k*20); V3 q3=v3(c*rho*.55f,s*rho*.55f+k*3,lr*70.f+n*3.2f+p.y*1.5f/hd); n+=.42f*fbmp(q3,4,170+k*20);
          dens+=w*max(.36f+1.45f*n,0.f);}
        dens=dens*dens*1.25f*vert*edge;
        if(dens>.002f){
          float vk=sqrt(.5f/max(rho-1.f,.6f)); V3 vd=v3(p.z,0,-p.x)*(vk/rho); V3 vh=norm(v);      // orbit direction; photon travels camera->disk
          float g=sqrt(max(1-1.f/rho,.02f)); float gam=1/sqrt(max(1-vk*vk,.05f)); float dop=1/(gam*(1+dot(vd,vh)));
          float sh=mix(1.f,dop,.72f)*mix(1.f,g,.6f);
          float te=pow(3.0f/rho,.80f)*sh; float I=pow(te,2.8f)*3.6f+.045f*te;
          V3 e=heat(sat(te*.90f-.06f+.12f*dens))*I;
          float k=dens*1.5f; float al=1-exp(-k*st*1.7f/ max(hd*3.0f,.2f)); 
          col=col+e*(T*al*P[19]); T*=1-al*.93f; if(T<.004f){break;}
        }}
      // thin hot gas haze close to the hole
      if(rho<9){ float hz=exp(-sq(p.y/(.30f*rho)))*exp(-(r-1.5f)*.55f)*ss(1.6f,2.8f,r); col=col+v3(1.f,.45f,.16f)*(T*hz*st*.016f*P[19]); }
      p=pn;
    }
    if(cap<.5f&&T>.004f) col=col+sky(norm(v),pw*1.15f,1.f)*(T*P[18]);
    uniform float w=P[17]; int64 o=((int64)y*W+x)*4; O[o]+=col.x*w;O[o+1]+=col.y*w;O[o+2]+=col.z*w;O[o+3]+=cap*T*w;
  }}}
