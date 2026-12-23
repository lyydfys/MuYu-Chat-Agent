// Android integration probe for the model-owned LES OpenCL queue.
// Runs actual ggml custom callbacks in controlled order to exercise joins
// that a normal sequential chat cannot reliably trigger.
#include "llama-model.h"
#include "ggml-impl.h"
#include <algorithm>
#include <cassert>
#include <cstdlib>
#include <fcntl.h>
#include <stdexcept>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <unistd.h>
#undef LLAMA_LOG_INFO
#undef LLAMA_LOG_WARN
#define LLAMA_LOG_INFO(...) std::printf(__VA_ARGS__)
#define LLAMA_LOG_WARN(...) std::printf(__VA_ARGS__)
#include "lco-runtime.hpp"

namespace {
void require(bool value,const char *what) {
    if (!value) throw std::runtime_error(what);
}
struct Mapping {
    int fd;
    size_t size;
    void *ptr;
    ggml_backend_buffer_t buffer;
    Mapping(const char *path,size_t n): fd(open(path,O_RDONLY)),size(n) {
        struct stat st{};
        require(fd>=0 && fstat(fd,&st)==0 && size_t(st.st_size)==n,path);
        ptr=mmap(nullptr,n,PROT_READ,MAP_PRIVATE,fd,0);
        require(ptr!=MAP_FAILED,path);
        buffer=ggml_backend_cpu_buffer_from_ptr(ptr,n);
        require(buffer!=nullptr,path);
    }
    Mapping(const Mapping &)=delete;
    ~Mapping() {
        ggml_backend_buffer_free(buffer);
        munmap(ptr,size);
        close(fd);
    }
    ggml_tensor *tensor(ggml_context *ctx,ggml_type type,int cols,int rows) const {
        auto *v=ggml_new_tensor_2d(ctx,type,cols,rows);
        require(ggml_nbytes(v)==size,"shape");
        v->buffer=buffer;
        v->data=ptr;
        return v;
    }
};
void run(ggml_tensor *node) {
    require(node && node->op==GGML_OP_CUSTOM,"expected a GPU custom op");
    ggml_custom_op_params params{};
    std::memcpy(&params,node->op_params,sizeof(params));
    params.fun(node,0,1,params.userdata);
}
}

// Exercise the real cache with a minimal scheduler surface. Only the
// OpenCL tensor metadata and the registered-device list are stand-ins.
#include "lco-capture.hpp"
#undef clReleaseMemObject
#undef clEnqueueWriteBuffer
#undef clEnqueueReadBuffer
struct ggml_tensor_extra_cl { cl_mem data_device; cl_ulong offset; };
static std::array<int,1> g_ggml_backend_opencl_devices{};
static bool mca_lco_supported(ggml_backend_dev_t,const ggml_tensor *node) {
    return mca::lco::operation(node).signature==mca::lco::signature;
}
#include "ggml-backend-impl.h"
#include "lco-resident.inc"

// Verify the same callback interface used by the OpenCL graph scheduler,
// including nonzero view offsets and an in-order producer/consumer pair.
static void graph_test(const std::vector<llama_layer> &layers,const llama_hparams &hp,
                       const Mapping &packed,ggml_context *meta,ggml_context *ctx) {
    Mapping table("table",150405120);
    auto *weights=table.tensor(meta,GGML_TYPE_Q4_K,2048,130560);
    void *lib=dlopen("libOpenCL.so",RTLD_NOW|RTLD_LOCAL);
    require(lib,"OpenCL");
#define LOAD(f) auto f=reinterpret_cast<decltype(&::f)>(dlsym(lib,#f)); require(f,#f)
    LOAD(clGetPlatformIDs); LOAD(clGetDeviceIDs); LOAD(clCreateContext);
    LOAD(clCreateCommandQueue); LOAD(clCreateBuffer); LOAD(clEnqueueReadBuffer);
    LOAD(clEnqueueWriteBuffer); LOAD(clReleaseCommandQueue); LOAD(clReleaseContext);
    LOAD(clReleaseMemObject);
#undef LOAD
    mca::lco::Device dev{};
    require(!clGetPlatformIDs(1,&dev.platform,nullptr),"platform");
    require(!clGetDeviceIDs(dev.platform,CL_DEVICE_TYPE_GPU,1,&dev.device,nullptr),"device");
    cl_int rc;
    dev.context=clCreateContext(nullptr,1,&dev.device,nullptr,nullptr,&rc);
    require(!rc,"context");
    auto q=clCreateCommandQueue(dev.context,dev.device,0,&rc);
    require(!rc,"queue");
    bool cancelled=false;
    auto rt=mca::lco::Runtime::create(layers,hp,packed.fd,packed.ptr,packed.size,{},nullptr,cancelled,dev,weights);
    require(rt && !cancelled,"device runtime");
    auto alloc=[&] {
        auto mem=clCreateBuffer(dev.context,CL_MEM_READ_WRITE,32*8192+512,nullptr,&rc);
        require(!rc,"allocation");
        return mem;
    };
    auto ids=alloc(), tmp=alloc(), out=alloc();
    for(int count:{1,2,27,32}) {
        auto *tokens=ggml_new_tensor_1d(ctx,GGML_TYPE_I32,count);
        for(int i=0;i<count;i++) static_cast<int *>(tokens->data)[i]=i==0 ? 130559 : (i-1)*4001;
        auto *lookup=rt->lookup(ctx,tokens);
        require(lookup,"embedding graph");
        run(lookup);
        auto *routed=rt->node(ctx,lookup,27,nullptr,nullptr);
        run(routed);
        auto a=mca::lco::operation(lookup), b=mca::lco::operation(routed);
        require(a.context==dev.context && b.context==dev.context,"shared context");
        require(!clEnqueueWriteBuffer(q,ids,CL_FALSE,64,count*4,tokens->data,0,nullptr,nullptr),"write");
        require(!a.dispatch(a.object,q,ids,64,tmp,128,count),"lookup");
        require(!b.dispatch(b.object,q,tmp,128,out,256,count),"FFN");
        char mode[PROP_VALUE_MAX]={};
        __system_property_get("debug.mca.lco_pipe",mode);
        if(count==1 && !std::strcmp(mode,"6")) {
            auto *cache=b.resident;
            require(cache && cache==a.resident,"resident owner");
            using Capture=mca::lco::DecodeCapture;
            ggml_backend backend{};
            ggml_cgraph graph{};
            ggml_tensor *nodes[]={lookup,routed};
            graph.n_nodes=2;
            graph.nodes=nodes;
            lookup->flags|=GGML_TENSOR_FLAG_COMPUTE;
            routed->flags|=GGML_TENSOR_FLAG_COMPUTE;
            ggml_tensor_extra_cl in_meta{ids,64},mid_meta{tmp,128},out_meta{out,256};
            tokens->extra=&in_meta;
            lookup->extra=&mid_meta;
            routed->extra=&out_meta;
            auto capture=[&](bool reject) {
                Capture step;
                require(step.start(&backend,&graph,q)==Capture::normal && mca::lco::current,"cache miss");
                step.custom(a,ids,64,tmp,128,true);
                step.custom(b,tmp,128,out,256,false);
                if(reject) mca::lco::reject_non_kernel();
                step.complete();
            };
            capture(true);
            require(!cache->slots[0].handle,"reject non-kernel");
            capture(false);
            require(cache->slots[0].handle,"recording available");
            for(int token:{7,130558,41}) {
                static_cast<int *>(tokens->data)[0]=token;
                run(lookup);
                run(routed);
                require(!clEnqueueWriteBuffer(q,ids,CL_TRUE,64,sizeof(token),&token,0,nullptr,nullptr),"update id");
                Capture step;
                require(step.start(&backend,&graph,q)==Capture::replayed,"submit graph");
                float actual[2048];
                require(!clEnqueueReadBuffer(q,out,CL_TRUE,256,sizeof(actual),actual,0,nullptr,nullptr),"fetch");
                require(!std::memcmp(actual,routed->data,sizeof(actual)),"resident output mismatch");
            }
            out_meta.offset+=64;
            {
                Capture interrupted;
                require(interrupted.start(&backend,&graph,q)==Capture::normal && mca::lco::current,
                        "offset invalidation");
            }
            require(!mca::lco::current,"cancelled capture cleanup");
            out_meta.offset-=64;
            tokens->ne[0]++;
            {
                Capture changed;
                require(changed.start(&backend,&graph,q)==Capture::normal && mca::lco::current,
                        "shape invalidation");
            }
            capture(true);
            tokens->ne[0]--;
            require(cache->slots[0].hits==3 && cache->slots[0].held.size()==3,"cache accounting");
            // Restore the initial ID so all modes fingerprint the same row.
            static_cast<int *>(tokens->data)[0]=130559;
            run(lookup);
            run(routed);
            require(!clEnqueueWriteBuffer(q,ids,CL_TRUE,64,4,tokens->data,0,nullptr,nullptr),"reset token");
            Capture replay;
            require(replay.start(&backend,&graph,q)==Capture::replayed,"reuse after interrupted capture");
            tokens->extra=lookup->extra=routed->extra=nullptr;
            std::puts("PASS changed offset, shape, interrupted capture and non-kernel fallback");
            std::puts("PASS resident replay with three changed input IDs");
        }
        for(auto *ref:{lookup,routed}) {
            std::vector<float> data(count*2048);
            require(!clEnqueueReadBuffer(q,ref==lookup ? tmp : out,CL_TRUE,ref==lookup ? 128 : 256,
                                         data.size()*4,data.data(),0,nullptr,nullptr),"read");
            double delta=0,norm=0;
            for(size_t i=0;i<data.size();i++) {
                const double v=static_cast<float *>(ref->data)[i];
                delta+=(v-data[i])*(v-data[i]);
                norm+=v*v;
            }
            std::printf("device %s rows=%d error=%.8g\n",ref==lookup?"lookup":"FFN",count,std::sqrt(delta/norm));
            require(norm>0 && delta<1e-8*norm,"device parity");
            if(ref==routed) {
                uint64_t hash=14695981039346656037ULL;
                for(float value:data) {
                    uint32_t bits;
                    std::memcpy(&bits,&value,sizeof(bits));
                    hash=(hash^bits)*1099511628211ULL;
                }
                std::printf("FFN fingerprint n=%d %016llx\n",count,(unsigned long long)hash);
            }
        }
        if(count==1 || count==32) {
            std::vector<int64_t> times;
            int repeats=count==1 ? 32 : 1;
            for(int iter=0;iter<11;iter++) {
                const auto start=ggml_time_us();
                for(int rep=0;rep<repeats;rep++)
                    require(!b.dispatch(b.object,q,tmp,128,out,256,count),"timed FFN");
                float value;
                require(!clEnqueueReadBuffer(q,out,CL_TRUE,256,4,&value,0,nullptr,nullptr),"drain");
                if(iter>=2) times.push_back(ggml_time_us()-start);
            }
            std::sort(times.begin(),times.end());
            std::printf("device FFN rows=%d median_us_per_token=%.2f\n",count,times[4]/32.);
        }
    }
    for(auto mem:{ids,tmp,out}) clReleaseMemObject(mem);
    clReleaseCommandQueue(q);
    clReleaseContext(dev.context);
    rt.reset();
    dlclose(lib);
}

int main(int argc,char **argv) {
    setbuf(stdout,nullptr);
    Mapping packed("weights",216268800), gate("gate",160*8192), bias("bias",640);
    const bool hybrid=argc==2 && !std::strcmp(argv[1],"hybrid");
    Mapping trace("input",36*8192);
    auto *meta=ggml_init({1<<20,nullptr,true});
    auto *ctx=ggml_init({8<<20,nullptr,false});
    std::vector<llama_layer> layers(28);
    auto &layer=layers[27];
    layer.lco_packed=packed.tensor(meta,GGML_TYPE_I8,1351680,160);
    layer.ffn_gate_inp=gate.tensor(meta,GGML_TYPE_F32,2048,160);
    layer.ffn_exp_probs_b=bias.tensor(meta,GGML_TYPE_F32,160,1);
    std::unique_ptr<Mapping> head;
    if(!hybrid) head=std::make_unique<Mapping>("head",219340800);
    auto *vocab=head ? head->tensor(meta,GGML_TYPE_Q6_K,2048,130560) : nullptr;
    llama_hparams hp{};
    hp.expert_gating_func=LLAMA_EXPERT_GATING_FUNC_TYPE_SIGMOID;
    hp.expert_weights_norm=true;
    hp.expert_weights_scale=3.66f;
    if(argc==2 && !std::strcmp(argv[1],"graph")) {
        graph_test(layers,hp,packed,meta,ctx);
        ggml_free(ctx);
        ggml_free(meta);
        std::puts("PASS shared queue");
        return 0;
    }
    llama_model_params params{};
    bool cancelled=false;
    auto create=[&] {
        return mca::lco::Runtime::create(layers,hp,packed.fd,packed.ptr,packed.size,params,vocab,cancelled,{},nullptr,hybrid);
    };
    params.progress_callback=[](float,void *) {return false;};
    require(!create() && cancelled,"load cancellation");
    cancelled=false;
    params.progress_callback=nullptr;
    auto rt=create();
    require(rt && !cancelled,"runtime init");
    auto input=[&](int start,int n) {
        auto *v=ggml_new_tensor_2d(ctx,GGML_TYPE_F32,2048,n);
        std::memcpy(v->data,static_cast<float *>(trace.ptr)+start*2048,n*8192);
        return v;
    };
    auto *a=input(0,1), *b=input(1,32);
    require(!rt->launch(ctx,a,26) && !rt->launch(ctx,input(0,33),27),"unsupported graph");
    auto *sa=rt->node(ctx,a,27,nullptr,nullptr);
    auto *sb=rt->node(ctx,b,27,nullptr,nullptr);
    run(sa); run(sb);
    auto *ta=rt->launch(ctx,a,27), *tb=rt->launch(ctx,b,27);
    auto *ja=rt->node(ctx,a,27,ta,a), *jb=rt->node(ctx,b,27,tb,b);
    auto compare=[&] {
        require(!std::memcmp(sa->data,ja->data,8192),"stale single-token result");
        require(!std::memcmp(sb->data,jb->data,32*8192),"stale batch result");
    };
    run(ta); run(tb); run(ja); run(jb); compare();
    run(tb); run(ta); run(ja); run(tb); run(jb); compare();
    require(!rt->logits(ctx,b),"multiple output rows");
    if(hybrid) {
        require(!rt->logits(ctx,a),"trunk must own logits");
        for(int n:{1,4,16,32}) {
            auto *batch=rt->node(ctx,input(1,n),27,nullptr,nullptr);
            auto *one=rt->node(ctx,a,27,nullptr,nullptr);
            run(batch);
            for(int j=0;j<n;j++) {
                std::memcpy(a->data,static_cast<float *>(b->data)+2048*j,8192);
                run(one);
                require(!std::memcmp(one->data,static_cast<float *>(batch->data)+2048*j,8192),
                        "hybrid batch differs from single row");
            }
            std::vector<int64_t> times;
            for(int i=0;i<21;i++) {
                const auto start=ggml_time_us();
                run(batch);
                times.push_back(ggml_time_us()-start);
            }
            std::sort(times.begin(),times.end());
            std::printf("host FFN rows=%d median_us=%lld p90_us=%lld\n",n,
                        (long long)times[10],(long long)times[18]);
        }
        run(ta);
        ggml_free(ctx);
        rt.reset();
        ggml_free(meta);
        std::puts("PASS hybrid cancellation, interleaving, retry and batch parity");
        return 0;
    }
    auto *logits=rt->logits(ctx,a);
    run(logits);
    const auto *values=static_cast<float *>(logits->data);
    const auto *x=static_cast<float *>(a->data);
    double norm=0, delta=0;
    for(int i=0;i<130560;i++) {
        float row[2048];
        auto *p=static_cast<const uint8_t *>(head->ptr)+i*1680;
        ggml_get_type_traits(GGML_TYPE_Q6_K)->to_float(p,row,2048);
        double ref=0;
        for(int j=0;j<2048;j++) ref+=double(row[j])*x[j];
        delta+=(ref-values[i])*(ref-values[i]);
        norm+=ref*ref;
    }
    require(norm>0 && delta<1e-8*norm,"logits tolerance");
    std::printf("Q6_K full vocab rel_l2=%.8g\n",std::sqrt(delta/norm));
    // Isolate decode overhead without assuming that adjacent FFNs can
    // execute in parallel. Also time vocabulary projection after warm-up.
    auto measure=[&](const char *label,int n,auto op) {
        std::vector<int64_t> times;
        for(int i=0;i<n+4;i++) {
            const auto t=ggml_time_us();
            op();
            if(i>=4) times.push_back(ggml_time_us()-t);
        }
        std::sort(times.begin(),times.end());
        std::printf("%s n=%d median_us=%.1f p90_us=%lld\n",label,n,
            (times[n/2-1]+times[n/2])/2.,(long long)times[(9*n+9)/10-1]);
    };
    measure("serial",128,[&]{run(sa);});
    measure("split",128,[&]{run(ta);run(ja);});
    compare();
    measure("vocabulary",32,[&]{run(logits);});
    run(ta); // Simulate stopping the graph before its final join.
    ggml_free(ctx);
    rt.reset();
    ggml_free(meta);
    std::puts("PASS pipeline cancellation, interleaving, retry, batch and Q6_K");
}
