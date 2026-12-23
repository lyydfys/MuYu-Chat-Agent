#pragma once
#include <stdint.h>
#include <math.h>
#include <stdio.h>
#include <string.h>
#include "htp_dims.h"

enum { MLP_H=256, MLP_N=1024, MLP_D=3, MLP_OUT=MLP_D*(MLP_N+1) };
typedef struct {
    int32_t ids[MLP_N];
    int8_t embed[MLP_N][DIM];
    int8_t w[MLP_H][3*DIM];
    float scale[MLP_H], bias[MLP_H];
    int8_t out[MLP_OUT][MLP_H];
    float os[MLP_OUT], ob[MLP_OUT];
} Mlp;

static int mlp_load(Mlp *m,const char *file) {
    FILE *f=fopen(file,"rb");
    if(!f) return 0;
    char tag[4];
    int ok=fread(tag,1,4,f)==4 && !memcmp(tag,"NBT1",4) &&
           fread(m,sizeof(*m),1,f)==1 && fgetc(f)==EOF && !ferror(f);
    fclose(f);
    if(!ok) return 0;
    for(int i=0;i<MLP_N;i++) {
        if(m->ids[i]<0 || m->ids[i]>=VOCAB) return 0;
        for(int j=0;j<i;j++) if(m->ids[i]==m->ids[j]) return 0;
    }
    for(int i=0;i<MLP_H;i++)
        if(!(m->scale[i]>0) || !isfinite(m->scale[i]) || !isfinite(m->bias[i])) return 0;
    for(int i=0;i<MLP_OUT;i++)
        if(!(m->os[i]>0) || !isfinite(m->os[i]) || !isfinite(m->ob[i])) return 0;
    return 1;
}

static float mlp_dot(const int8_t *w,const float *x,int n) {
    float acc[8]={0};
    for(int i=0;i<n;i+=8)
        for(int k=0;k<8;k++) acc[k]+=x[i+k]*w[i+k];
    float sum=0;
    for(int i=0;i<8;i++) sum+=acc[i];
    return sum;
}

static int mlp_guess(const Mlp *m,const float *a,const float *b,int token,
                     int *out,float *confidence) {
    if(!a || !b) return -1;
    float x[3*DIM]={0},h[MLP_H];
    memcpy(x,a,DIM*sizeof(float));
    memcpy(x+DIM,b,DIM*sizeof(float));
    for(int i=0;i<MLP_N;i++) if(m->ids[i]==token) {
        for(int j=0;j<DIM;j++) x[2*DIM+j]=m->embed[i][j];
        break;
    }
    for(int i=0;i<3*DIM;i+=DIM) {
        float norm=0;
        for(int j=0;j<DIM;j++) norm+=x[i+j]*x[i+j];
        if(!isfinite(norm)) return -1;
        if(norm==0) continue;
        float scale=sqrtf(DIM/norm);
        for(int j=0;j<DIM;j++) x[i+j]*=scale;
    }
    for(int i=0;i<MLP_H;i++) {
        float v=mlp_dot(m->w[i],x,3*DIM)*m->scale[i]+m->bias[i];
        if(!isfinite(v)) return -1;
        h[i]=fmaxf(0,v);
    }
    for(int d=0;d<MLP_D;d++) {
        float z[MLP_N+1];
        int best=0;
        for(int i=0;i<=MLP_N;i++) {
            int j=d*(MLP_N+1)+i;
            z[i]=mlp_dot(m->out[j],h,MLP_H)*m->os[j]+m->ob[j];
            if(!isfinite(z[i])) return -1;
            if(z[i]>z[best]) best=i;
        }
        if(best==MLP_N) return d;
        float sum=0;
        for(int i=0;i<=MLP_N;i++) sum+=expf(z[i]-z[best]);
        confidence[d]=1/sum;
        out[d]=m->ids[best];
        if(out[d]==EOS) return d+1;
    }
    return MLP_D;
}

