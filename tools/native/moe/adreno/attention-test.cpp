// Android arm64 diagnostic. No scheduler fallback. Timings include backend dispatch
// and the host activation round trip, excluding projections and MoE.
#ifdef MCA_TEST_OPENCL
#include "ggml-opencl.h"
#else
#include "ggml-hexagon.h"
#endif
#include "ggml-alloc.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <vector>

static void require(bool ok, const char * why) {
    if (!ok) { fprintf(stderr,"FAIL %s\n",why); std::exit(1); }
}
static void measure(ggml_backend_t backend, int n, int batch) {
    constexpr int dim=128, heads=32, group=16;
    auto ctx=ggml_init({4<<20,nullptr,true});
    require(ctx,"context");
    auto q=ggml_new_tensor_3d(ctx,GGML_TYPE_F32,dim,heads,batch);
    auto k=ggml_new_tensor_3d(ctx,GGML_TYPE_F16,dim,2,n);
    auto v=ggml_dup_tensor(ctx,k);
    auto mask=ggml_new_tensor_2d(ctx,GGML_TYPE_F16,n,batch);
    auto transpose=[&](ggml_tensor *t){return ggml_permute(ctx,t,0,2,1,3);};
    const float scale=1.f/std::sqrt(float(dim));
    auto out=ggml_flash_attn_ext(ctx,transpose(q),transpose(k),transpose(v),mask,scale,0,0);
    ggml_prec_set_acc(out,GGML_PREC_F32);
    auto graph=ggml_new_graph(ctx);
    ggml_build_forward_expand(graph,out);
    auto buf=ggml_backend_alloc_ctx_tensors(ctx,backend);
    require(buf && ggml_backend_supports_op(backend,out),"unsupported attention");
    std::vector<float> query(ggml_nelements(q)), got(ggml_nelements(out));
    std::vector<ggml_fp16_t> keys(ggml_nelements(k)),values(keys.size()),m(n*batch);
    std::mt19937 rng(1729);
    std::normal_distribution<float> rand;
    for(auto &x:query) x=rand(rng);
    for(auto &x:keys) x=ggml_fp32_to_fp16(rand(rng));
    for(auto &x:values) x=ggml_fp32_to_fp16(rand(rng));
    for(int b=0;b<batch;b++) for(int i=n-61-batch+b+1;i<n;i++)
        m[b*n+i]=ggml_fp32_to_fp16(-INFINITY);
    ggml_backend_tensor_set(k,keys.data(),0,ggml_nbytes(k));
    ggml_backend_tensor_set(v,values.data(),0,ggml_nbytes(v));
    ggml_backend_tensor_set(mask,m.data(),0,ggml_nbytes(mask));
    auto run=[&]{
        ggml_backend_tensor_set(q,query.data(),0,ggml_nbytes(q));
        require(ggml_backend_graph_compute(backend,graph)==GGML_STATUS_SUCCESS,"attention compute");
        ggml_backend_tensor_get(out,got.data(),0,ggml_nbytes(out));
    };
    run();
    std::vector<double> times;
    for(int j=0;j<11;j++) {
        auto start=ggml_time_us();
        for(int rep=0;rep<5;rep++) run();
        times.push_back((ggml_time_us()-start)/5.);
    }
    std::sort(times.begin(),times.end());
    double err=0,ref=0;
    for(int b=0;b<batch;b++) for(int h=0;h<heads;h++) {
        const int row=(b*heads+h)*dim;
        double sum=0, accum[dim]={};
        for(int i=0;i<n-61-batch+b+1;i++) {
            const int off=(i*2+h/group)*dim;
            double score=0;
            for(int j=0;j<dim;j++) score+=query[row+j]*ggml_fp16_to_fp32(keys[off+j]);
            double weight=std::exp(score*scale);
            sum+=weight;
            for(int j=0;j<dim;j++) accum[j]+=weight*ggml_fp16_to_fp32(values[off+j]);
        }
        for(int j=0;j<dim;j++) {
            double val=accum[j]/sum;
            err+=std::pow(got[row+j]-val,2);
            ref+=val*val;
        }
    }
    printf("kv=%d queries=%d median_us=%.1f p90_us=%.1f projected28_ms=%.3f relL2=%.6g\n",
           n,batch,times[5],times[9],times[5]*.028,std::sqrt(err/ref));
    require(ref>0 && std::sqrt(err/ref)<0.01,"masked GQA16 reference");
    ggml_backend_buffer_free(buf);
    ggml_free(ctx);
}
int main() {
    setbuf(stdout,nullptr);
#ifdef MCA_TEST_OPENCL
    auto backend=ggml_backend_opencl_init();
    require(backend && ggml_backend_is_opencl(backend),"OpenCL init");
#else
    auto reg=ggml_backend_hexagon_reg();
    require(reg && ggml_backend_reg_dev_count(reg),"HTP registration");
    auto backend=ggml_backend_dev_init(ggml_backend_reg_dev_get(reg,0),nullptr);
    require(backend && ggml_backend_is_hexagon(backend),"HTP init");
#endif
    for(int batch:{1,4}) for(int n:{1024,1792,2048,2304,4096,8192,16384})
        measure(backend,n,batch);
    ggml_backend_free(backend);
    puts("PASS masked GQA16");
}

