// bakes the global cloud map: noise advected backwards through a curl flow so it curls into real weather systems
#include "common.isph"
static V3 vel(V3 p,int s){ // tangent flow from a stream function on the sphere
  uniform float e=.01f; float c=pnoise(p*3.1f,s)+.5f*pnoise(p*7.3f,s+1)+.22f*pnoise(p*15.f,s+2);
  float gx=pnoise(v3(p.x+e,p.y,p.z)*3.1f,s)+.5f*pnoise(v3(p.x+e,p.y,p.z)*7.3f,s+1)+.22f*pnoise(v3(p.x+e,p.y,p.z)*15.f,s+2)-c;
  float gy=pnoise(v3(p.x,p.y+e,p.z)*3.1f,s)+.5f*pnoise(v3(p.x,p.y+e,p.z)*7.3f,s+1)+.22f*pnoise(v3(p.x,p.y+e,p.z)*15.f,s+2)-c;
  float gz=pnoise(v3(p.x,p.y,p.z+e)*3.1f,s)+.5f*pnoise(v3(p.x,p.y,p.z+e)*7.3f,s+1)+.22f*pnoise(v3(p.x,p.y,p.z+e)*15.f,s+2)-c;
  return cross(v3(gx,gy,gz)*(1/e),p);}
export void clouds(uniform uint8 O[],uniform int W,uniform int H,uniform int y0,uniform int y1){
  foreach(y=y0...y1,x=0...W){ float la=PI*(.5f-(y+.5f)/H),lo=2*PI*((x+.5f)/W-.5f); V3 p=v3(cos(la)*cos(lo),sin(la),cos(la)*sin(lo)); V3 q=p;
    for(uniform int i=0;i<12;i++){ V3 v=vel(q,200); v=v+cross(v3(0,1,0),q)*(-.35f*cos(3*asin(clamp(q.y,-1.f,1.f)))); q=norm(q-v*.0075f);}
    float al=abs(la)*57.3f; float n=.5f+.62f*(.8f*fbmp(q*5.f,4,300)+.42f*fbmp(p*26.f+q*14.f,5,305));
    float sys=fbmp(q*2.2f,4,320);                                                 // large systems
    float lat=.30f*exp(-sq((la*57.3f-7)/6.f))+.34f*exp(-sq((al-54)/15.f))-.22f*exp(-sq((al-24)/9.f))+.10f*ss(60,80,al);
    float c=n+.62f*sys+lat-.50f; float str=fbmp(v3(q.x*30+sys*4,q.y*30,q.z*30),5,340); c+=.08f*str;
    float cu=ss(.18f,.75f,.75f*pnoise(p*85.f,350)+.6f*pnoise(p*190.f,351)+.9f*fbmp(p*7.f,4,352)); // trade-wind cumulus
    c=ss(.0f,.50f,c); c=max(c,cu*.42f*exp(-sq((al-14)/16.f)));
    O[(int64)y*W+x]=(unsigned int8)(clamp(c,0.f,1.f)*255);} }
export void ground(uniform uint8 O[],uniform const uint8 LAND[],uniform const uint8 DIST[],uniform const float DES[],uniform int W,uniform int H,uniform int y0,uniform int y1){
  foreach(y=y0...y1,x=0...W){ int64 i=(int64)y*W+x; float la=PI*(.5f-(y+.5f)/H),lo=2*PI*((x+.5f)/W-.5f); V3 p=v3(cos(la)*cos(lo),sin(la),cos(la)*sin(lo)); float lat=la*57.3f; float al=abs(lat);
    float n=fbmp(p*14.f,7,400),n2=fbmp(p*60.f,5,410),big=fbmp(p*4.f,4,420); float land=LAND[i]*(1/255.f),near=DIST[i]*(1/255.f); // near: 1 at coast ->0 far out
    float des=sat(DES[i]+.35f*n*ss(.03f,.3f,DES[i])); float ridge=1-abs(fbmp(p*22.f,6,430))*2.6f; 
    V3 forest=mix(v3(.028f,.060f,.020f),v3(.055f,.085f,.030f),sat(.5f+n2)), grass=mix(v3(.10f,.115f,.045f),v3(.17f,.15f,.075f),sat(.5f+1.3f*n)), sand=mix(v3(.40f,.285f,.165f),v3(.52f,.41f,.27f),sat(.5f+n+n2*.6f));
    float dry=sat(.40f+.9f*big+.5f*n+.25f*ss(28,45,al)-.55f*exp(-sq(lat/9.f))); V3 c=mix(forest,grass,dry); c=mix(c,sand,des); 
    c=mix(c,v3(.20f,.155f,.11f),sat((ridge-.45f)*1.2f)*.5f*ss(-.05f,.35f,fbmp(p*5.f,3,440))*(1-des*.6f)); c=mix(c,v3(.16f,.15f,.11f),ss(58,70,al+4*n));
    float snow=ss(66,74,al+7*n+ (lat<-60?20.f:0.f)); c=mix(c,v3(.74f,.78f,.83f),sat(snow));
    c=c*(1+.35f*n2);
    V3 sea=mix(v3(.0045f,.017f,.046f),v3(.007f,.030f,.062f),sat(.5f+n)); float sh=near*near; 
    float bank=sat(1.6f*exp(-sq((lat-24.2f)/2.3f)-sq((lo*57.3f+76.8f)/2.6f))*ss(-.35f,.25f,n+n2)); sh=max(sh*.55f*ss(65,20,al),bank);
    sea=mix(sea,v3(.020f,.17f,.19f),sh); c=mix(sea,c,land);
    O[i*4]=(unsigned int8)(sqrt(sat(c.x))*255.f+.5f);O[i*4+1]=(unsigned int8)(sqrt(sat(c.y))*255.f+.5f);O[i*4+2]=(unsigned int8)(sqrt(sat(c.z))*255.f+.5f);O[i*4+3]=(unsigned int8)(land*255);} }
// tiling 3D cloud noise: ch0 perlin fbm, ch1 billow (inverted worley fbm)
static float pt(V3 p,int per,int s){ float fx=floor(p.x),fy=floor(p.y),fz=floor(p.z); int ix=(int)fx,iy=(int)fy,iz=(int)fz; float x=p.x-fx,y=p.y-fy,z=p.z-fz; float u=x*x*x*(x*(x*6-15)+10),v=y*y*y*(y*(y*6-15)+10),w=z*z*z*(z*(z*6-15)+10); float r=0;
  for(uniform int k=0;k<8;k++){uniform int a=k&1,b=(k>>1)&1,c=k>>2; r+=(a?u:1-u)*(b?v:1-v)*(c?w:1-w)*gradd(hash3((ix+a)%per,(iy+b)%per,(iz+c)%per,s),x-a,y-b,z-c);} return r;}
static float wt(V3 p,int per,int s){ float fx=floor(p.x),fy=floor(p.y),fz=floor(p.z); float d1=9; for(uniform int a=-1;a<2;a++)for(uniform int b=-1;b<2;b++)for(uniform int c=-1;c<2;c++){ unsigned int h=hash3(((int)fx+a+per)%per,((int)fy+b+per)%per,((int)fz+c+per)%per,s); float dx=fx+a+u01(h)-p.x,dy=fy+b+u01(hsh(h+1))-p.y,dz=fz+c+u01(hsh(h+2))-p.z; d1=min(d1,dx*dx+dy*dy+dz*dz);} return sqrt(d1);}
export void tile(uniform float O[],uniform int N,uniform int z0,uniform int z1){ foreach(z=z0...z1,y=0...N,x=0...N){ V3 p=v3(x+.5f,y+.5f,z+.5f)*(1.f/N); float a=0,b=0,am=1,s=0; int f=4;
    for(uniform int o=0;o<4;o++){a+=am*pt(p*(float)f,f,o);b+=am*(1-wt(p*(float)f,f,20+o));s+=am;am*=.5f;f*=2;} int64 i=(((int64)z*N+y)*N+x)*2; O[i]=a;O[i+1]=b/s;} }
