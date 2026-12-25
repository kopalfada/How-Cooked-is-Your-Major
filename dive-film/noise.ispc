#include "common.isph"
export void n_v(uniform float P[],uniform float O[],uniform int64 n,uniform int oct,uniform int s){foreach(i=0...n){int64 k=i*3;O[i]=oct==1?vnoise(v3(P[k],P[k+1],P[k+2]),s):fbmv(v3(P[k],P[k+1],P[k+2]),oct,s);}}
export void n_w(uniform float P[],uniform float A[],uniform float B[],uniform float C[],uniform int64 n,uniform int s){foreach(i=0...n){int64 k=i*3;float a,b,c;worley(v3(P[k],P[k+1],P[k+2]),s,a,b,c);A[i]=a;B[i]=b;C[i]=c;}}
