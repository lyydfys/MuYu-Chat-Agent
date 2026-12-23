// Isolated Android LiteRT 2.5 probe. Each graph owns its buffers until process exit.
#include <math.h>
#include "litert/c/litert_model.h"
#include "litert/c/litert_options.h"
#include "litert/c/litert_tensor_buffer.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "litert/c/litert_compiled_model.h"
#include "litert/c/litert_environment.h"
#include "litert/c/litert_opaque_options.h"
#include "litert/c/litert_tensor_buffer_requirements.h"

#define REQUIRE(x) do { if (!(x)) { fprintf(stderr,"NB2 failure line %d: %s\n",__LINE__,#x); exit(2); } } while (0)
#define OK(x) do { LiteRtStatus s_=(x); if (s_!=kLiteRtStatusOk) { fprintf(stderr,"NB2 line %d status %d\n",__LINE__,s_); exit(2); } } while (0)
enum { W=3072, H=128, V=166144, L=128, PAIRS=11 };
typedef LiteRtTensorBuffer Buffer;
typedef struct {
    LiteRtModel model;
    LiteRtCompiledModel exec;
    int ni, no;
    Buffer in[8], out[5], second[4];
} Block;

static LiteRtEnvironment env;
static LiteRtOptions options;
static Block pre[PAIRS], dec[2*PAIRS], head[11];
static float norm[W], scales[V];
static FILE *embedding;
static int stride=2;
static bool fixed;
static float cache[88][8*(L-1)*H];

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000. + t.tv_nsec / 1e6;
}

static void *map(Buffer b, size_t count, LiteRtTensorBufferLockMode mode) {
    size_t size;
    void *ptr = NULL;
    OK(LiteRtGetTensorBufferPackedSize(b, &size));
    REQUIRE(size == count * sizeof(float));
    OK(LiteRtLockTensorBuffer(b, &ptr, mode));
    REQUIRE(ptr);
    return ptr;
}

static void write_data(Buffer b, const float *src, size_t n) {
    memcpy(map(b,n,kLiteRtTensorBufferLockModeWrite),src,n*sizeof(float));
    OK(LiteRtUnlockTensorBuffer(b));
}

static Buffer allocate(Block *b, LiteRtSignature sig, int i, bool input) {
    LiteRtTensorBufferRequirements req;
    LiteRtTensor tensor;
    if (input) {
        OK(LiteRtGetCompiledModelInputBufferRequirements(b->exec,0,i,&req));
        OK(LiteRtGetSignatureInputTensorByIndex(sig,i,&tensor));
    } else {
        OK(LiteRtGetCompiledModelOutputBufferRequirements(b->exec,0,i,&req));
        OK(LiteRtGetSignatureOutputTensorByIndex(sig,i,&tensor));
    }
    LiteRtTensorBufferType type;
    LiteRtRankedTensorType dims;
    size_t size;
    Buffer buf;
    OK(LiteRtGetRankedTensorType(tensor,&dims));
    OK(LiteRtGetTensorBufferRequirementsSupportedTensorBufferType(req,0,&type));
    OK(LiteRtGetTensorBufferRequirementsBufferSize(req,&size));
    OK(LiteRtCreateManagedTensorBuffer(env,type,&dims,size,&buf));
    return buf;
}

static void load(Block *b, const char *path, int inputs, int outputs) {
    OK(LiteRtCreateModelFromFile(env,path,&b->model));
    LiteRtSignature sig;
    LiteRtParamIndex ni, no;
    OK(LiteRtGetModelSignature(b->model,0,&sig));
    OK(LiteRtGetNumSignatureInputs(sig,&ni));
    OK(LiteRtGetNumSignatureOutputs(sig,&no));
    REQUIRE(ni==inputs && no==outputs);
    b->ni=inputs;
    b->no=outputs;
    OK(LiteRtCreateCompiledModel(env,b->model,options,&b->exec));
    bool accelerated=false;
    OK(LiteRtCompiledModelIsNonCpuFullyAccelerated(b->exec,&accelerated));
    REQUIRE(accelerated);
    for (int i=0;i<inputs;i++) b->in[i]=allocate(b,sig,i,true);
    for (int i=0;i<outputs;i++) b->out[i]=allocate(b,sig,i,false);
    if (!fixed && inputs>=6) {
        for (int i=0;i<inputs-4;i++) {
            b->second[i]=allocate(b,sig,i+4,true);
            for (int pass=0;pass<2;pass++) {
                Buffer v=pass ? b->second[i] : b->in[i+4];
                size_t n=8*(L-1)*H;
                memset(map(v,n,kLiteRtTensorBufferLockModeWrite),0,n*sizeof(float));
                OK(LiteRtUnlockTensorBuffer(v));
            }
        }
    }
    fprintf(stderr,"NB2 accelerated %s\n",path);
}

static void release(Block *b) {
    if (!b->exec) return;
    LiteRtDestroyCompiledModel(b->exec);
    for (int i=0;i<b->ni;i++) LiteRtDestroyTensorBuffer(b->in[i]);
    for (int i=0;i<b->no;i++) LiteRtDestroyTensorBuffer(b->out[i]);
    if (!fixed) for (int i=0;i<b->ni-4;i++) LiteRtDestroyTensorBuffer(b->second[i]);
    LiteRtDestroyModel(b->model);
}

static void execute(Block *b, int pass, Buffer previous) {
    Buffer inputs[8];
    memcpy(inputs,b->in,sizeof(inputs));
    if (previous) inputs[0]=previous;
    if (!fixed && pass && b->ni>=6) memcpy(inputs+4,b->second,(b->ni-4)*sizeof(Buffer));
    OK(LiteRtRunCompiledModel(b->exec,0,b->ni,inputs,b->no,b->out));
}

static void append(Buffer dst, Buffer src, int pos, int valid, int batch, float *host) {
    if (pos==L-1) return;
    int rows=valid < L-1-pos ? valid : L-1-pos;
    const float *kv=map(src,8*batch*H,kLiteRtTensorBufferLockModeRead);
    float *rows_out=host ? host : map(dst,8*(L-1)*H,kLiteRtTensorBufferLockModeReadWrite);
    for (int h=0;h<8;h++)
        memcpy(rows_out+(h*(L-1)+pos)*H,kv+h*batch*H,rows*H*sizeof(float));
    if (!host) OK(LiteRtUnlockTensorBuffer(dst));
    OK(LiteRtUnlockTensorBuffer(src));
}

static void normalize(float *x) {
    double sum=0;
    for (int j=0;j<W;j++) sum+=(double)x[j]*x[j];
    double inv=1./sqrt(sum/W+1e-5);
    for (int j=0;j<W;j++) x[j]=(float)(x[j]*inv*norm[j]);
}

static int project(float *x) {
    int id=-1;
    float best=-INFINITY;
    for (int i=0;i<11;i++) {
        Block *b=head+i;
        write_data(b->in[0],x,W);
        execute(b,0,NULL);
        int n=i<10 ? 16384 : V-10*16384;
        const float *y=map(b->out[0],n,kLiteRtTensorBufferLockModeRead);
        for (int j=0;j<n;j++) {
            REQUIRE(isfinite(y[j]));
            if (y[j]>best) {
                best=y[j];
                id=i*16384+j;
            }
        }
        OK(LiteRtUnlockTensorBuffer(b->out[0]));
    }
    return id;
}

static float hidden[L*W], cosine[L*H], sine[L*H], mask[L*6*L];

static int step(int *ids, int pos, int valid, int batch, bool logits) {
    double start=now(), graph_ms=0, kv_ms=0;
    bool copy=fixed || getenv("NB_COPY_HIDDEN")!=NULL;
    REQUIRE(pos>=0 && valid>0 && valid<=batch && pos+valid<=L && (batch==1 || pos==0));
    int masks=batch==1 ? L : batch*6*batch;
    for (int t=0;t<batch;t++) {
        int id=ids[t<valid ? t : valid-1];
        REQUIRE(id>=0 && id<V);
        unsigned char bytes[W];
        REQUIRE(fseek(embedding,(long)id*W,SEEK_SET)==0 && fread(bytes,1,W,embedding)==W);
        for (int j=0;j<W;j++) hidden[t*W+j]=(bytes[j]-128)*scales[id];
        for (int j=0;j<H;j++) {
            double angle=(pos+t)*pow(120000000.,-(j%64)/64.);
            cosine[t*H+j]=cos(angle);
            sine[t*H+j]=sin(angle);
        }
        if (batch==1) {
            for (int k=0;k<L;k++) mask[k]=(k<pos || k==L-1) ? 0 : -10000;
        } else {
            for (int h=0;h<6;h++)
                for (int k=0;k<batch;k++) mask[(6*t+h)*batch+k]=k<=t ? 0 : -10000;
        }
    }
    for (int pass=0;pass<2;pass++) {
        Buffer previous=NULL;
        int width=batch==1 ? stride : 2;
        for (int i=0;i<2*PAIRS/width;i++) {
            Block *b=batch==1 ? dec+i : pre+i;
            if (copy && previous) {
                memcpy(hidden,map(previous,batch*W,kLiteRtTensorBufferLockModeRead),batch*W*sizeof(float));
                OK(LiteRtUnlockTensorBuffer(previous));
                previous=NULL;
            }
            if (!previous) write_data(b->in[0],hidden,batch*W);
            write_data(b->in[1],cosine,batch*H);
            write_data(b->in[2],sine,batch*H);
            write_data(b->in[3],mask,masks);
            if (fixed && batch==1) {
                for (int j=0;j<width*2;j++)
                    write_data(b->in[4+j],cache[pass*44+i*2*width+j],8*(L-1)*H);
            }
            double before=now();
            execute(b,pass,previous);
            double after=now();
            graph_ms+=after-before;
            previous=b->out[0];
            for (int j=0;j<2*width;j++) {
                int slot=i*2*width+j;
                Block *target=dec+slot/(2*stride);
                int local=slot%(2*stride);
                Buffer dst=pass ? target->second[local] : target->in[4+local];
                append(dst,b->out[j+1],pos,valid,batch,fixed ? cache[pass*44+slot] : NULL);
            }
            kv_ms+=now()-after;
        }
        memcpy(hidden,map(previous,batch*W,kLiteRtTensorBufferLockModeRead),batch*W*sizeof(float));
        OK(LiteRtUnlockTensorBuffer(previous));
        for (int t=0;t<batch;t++) normalize(hidden+t*W);
    }
    double body=now();
    if (!logits) return -1;
    int id=project(hidden+(valid-1)*W);
    fprintf(stderr,"NB2 pos=%d id=%d body=%.3f head=%.3f run=%.3f kv=%.3f\n",
            pos+valid-1,id,body-start,now()-body,graph_ms,kv_ms);
    return id;
}

// Compare every output row against autoregressive execution with real KV updates.
static void check_pair(int batch) {
    REQUIRE(batch>1);
    Block *a=pre, *d=dec;
    for (int t=0;t<batch;t++) {
        for (int j=0;j<W;j++) hidden[t*W+j]=0.05f*sinf((t+1)*(j+1)*0.003f);
        for (int j=0;j<H;j++) {
            double r=t*pow(120000000.,-(j%64)/64.);
            cosine[t*H+j]=cos(r);
            sine[t*H+j]=sin(r);
        }
        for (int h=0;h<6;h++)
            for (int k=0;k<batch;k++) mask[(6*t+h)*batch+k]=k<=t ? 0 : -10000;
    }
    write_data(a->in[0],hidden,batch*W);
    write_data(a->in[1],cosine,batch*H);
    write_data(a->in[2],sine,batch*H);
    write_data(a->in[3],mask,batch*6*batch);
    execute(a,0,NULL);
    double error[5]={0}, total[5]={0};
    for (int t=0;t<batch;t++) {
        write_data(d->in[0],hidden+t*W,W);
        write_data(d->in[1],cosine+t*H,H);
        write_data(d->in[2],sine+t*H,H);
        for (int k=0;k<L;k++) mask[k]=k<t || k==L-1 ? 0 : -10000;
        write_data(d->in[3],mask,L);
        execute(d,0,NULL);
        for (int j=0;j<5;j++) {
            int width=j ? 8*H : W;
            const float *x=map(a->out[j],batch*width,kLiteRtTensorBufferLockModeRead);
            const float *y=map(d->out[j],width,kLiteRtTensorBufferLockModeRead);
            for (int r=0;r<width;r++) {
                int idx=j ? (r/H*batch+t)*H+r%H : t*W+r;
                double delta=x[idx]-y[r];
                error[j]+=delta*delta;
                total[j]+=(double)y[r]*y[r];
            }
            OK(LiteRtUnlockTensorBuffer(d->out[j]));
            OK(LiteRtUnlockTensorBuffer(a->out[j]));
            if (j) append(d->in[j+3],d->out[j],t,1,1,NULL);
        }
    }
    for (int j=0;j<5;j++) {
        double rel=sqrt(error[j]/total[j]);
        fprintf(stderr,"NB2 output=%d relativeL2=%g\n",j,rel);
        REQUIRE(rel<0.02);
    }
}

static void read_file(const char *name, float *dst, size_t n) {
    FILE *f=fopen(name,"rb");
    REQUIRE(f && fread(dst,sizeof(float),n,f)==n && fgetc(f)==EOF);
    fclose(f);
}

static int number(const char *str) {
    char *end;
    long n=strtol(str,&end,10);
    REQUIRE(end!=str && !*end && n>=0 && n<V);
    return (int)n;
}

int main(int argc, char **argv) {
    REQUIRE(argc>=5);
    bool check=argc==5 && !strcmp(argv[4],"check");
    fixed=!check && getenv("NB_FIXED");
    if (!check && getenv("NB_SINGLE")) stride=1;
    int batch=number(argv[2]), mode=number(argv[3]), limit=check ? 1 : number(argv[4]), n=argc-5;
    REQUIRE(batch==1 || batch==64 || batch==128);
    REQUIRE(mode<=9 && limit>0 && n+limit-1<=L && (batch==1 || n<=batch));
    int ids[L];
    for (int i=0;i<n;i++) ids[i]=number(argv[5+i]);
    read_file("normalization.f32",norm,W);
    read_file("embed.scales",scales,V);
    embedding=fopen("embed.u8","rb");
    REQUIRE(embedding);
    double start=now();
    LiteRtEnvOption dir={.tag=kLiteRtEnvOptionTagDispatchLibraryDir,
        .value={.type=kLiteRtAnyTypeString,.str_value=argv[1]}};
    OK(LiteRtCreateEnvironment(1,&dir,&env));
    OK(LiteRtCreateOptions(&options));
    OK(LiteRtSetOptionsHardwareAccelerators(options,kLiteRtHwAcceleratorNpu));
    char config[64];
    snprintf(config,sizeof(config),"htp_performance_mode = %d\n",mode);
    LiteRtOpaqueOptions vendor;
    OK(LiteRtCreateOpaqueOptions("qualcomm",strdup(config),free,&vendor));
    OK(LiteRtAddOpaqueOptions(options,vendor));
    char name[64];
    for (int i=0;i<PAIRS;i++) {
        if (stride==1) {
            for (int j=2*i;j<2*i+2;j++) {
                snprintf(name,sizeof(name),"layer%d.aot",j);
                load(dec+j,name,6,3);
            }
        } else {
            snprintf(name,sizeof(name),"b1_%d.aot",2*i);
            load(dec+i,name,8,5);
        }
        if (batch>1) {
            snprintf(name,sizeof(name),"b%d_%d.aot",batch,2*i);
            load(pre+i,name,4,5);
            if (check) {
                check_pair(batch);
                goto done;
            }
        }
    }
    for (int i=0;i<11;i++) {
        snprintf(name,sizeof(name),getenv("NB_Q4_HEAD") ? "q4head%d.aot" : "head%d.aot",i);
        load(head+i,name,1,1);
    }
    double loaded=now();
    int next=-1;
    if (batch>1) next=step(ids,0,n,batch,true);
    else for (int i=0;i<n;i++) next=step(ids+i,i,1,1,i==n-1);
    double first=now();
    int generated=1;
    while (generated<limit && next!=166101) {
        next=step(&next,n+generated-1,1,1,true);
        generated++;
    }
    double end=now();
    fprintf(stderr,"NB2 batch=%d mode=%d loadMs=%.2f ttftMs=%.2f tokens=%d decode=%.3f total=%.3f\n",
            batch,mode,loaded-start,first-loaded,generated,generated==1 ? 0 : (generated-1)*1000/(end-first),
            generated*1000/(end-loaded));
done:
    for (int i=0;i<PAIRS;i++) {
        release(pre+i);
        release(dec+i);
        release(dec+i+PAIRS);
        release(head+i);
    }
    fclose(embedding);
    LiteRtDestroyOptions(options);
    LiteRtDestroyEnvironment(env);
    return 0;
}
