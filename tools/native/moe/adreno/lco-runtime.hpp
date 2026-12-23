#pragma once
// Experimental Android LES1 path. One owner and one in-order queue per model.
// The graph references model-owned descriptors; no process-wide CL state.
#define CL_TARGET_OPENCL_VERSION 200
#define CL_USE_DEPRECATED_OPENCL_1_2_APIS
#include <CL/cl.h>
#include <CL/cl_ext_qcom.h>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <array>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstdio>
#include <cmath>
#include "mca-lco-kernel.h"
#include "lco-device.hpp"

namespace mca::lco {
class Runtime final {
    static constexpr size_t plane=450560, stride=3*plane, bytes=160*stride;
    static constexpr int max_batch=32;
    struct Layer {
        Runtime * owner=nullptr;
        const llama_layer * source=nullptr;
        cl_mem packed=nullptr, router=nullptr, bias=nullptr;
        cl_recording_qcom recording=nullptr;
    };
    void *lib=nullptr;
    cl_context ctx=nullptr;
    cl_command_queue queue=nullptr;
    cl_program program=nullptr;
    std::array<cl_kernel,5> kernels{};
    std::array<Layer,28> layers{};
    cl_mem x=nullptr, prob=nullptr, ids=nullptr, mix=nullptr, mid=nullptr, out=nullptr, result=nullptr;
    std::mutex mutex;
    int first=28;
    bool failed=false;
    uint64_t batches=0, rows=0, micros=0;
    float scale=0;
    unsigned mode=0, tuning=0;
    static constexpr unsigned file_view=1, paired=2, merged=4, batched=8;
    unsigned mapped=0, copied=0;
    uint64_t bulk_calls=0, bulk_rows=0;
    Device graph{};
    cl_command_queue active_queue=nullptr;
    cl_kernel embedding_kernel=nullptr;
    cl_mem embedding_weights=nullptr;
    const ggml_tensor *embedding=nullptr;
    uint64_t device_calls=0, device_rows=0, lookups=0;
    cl_command_queue recorder=nullptr;
    decltype(&::clNewRecordingQCOM) begin_record=nullptr;
    decltype(&::clEndRecordingQCOM) end_record=nullptr;
    decltype(&::clReleaseRecordingQCOM) release_record=nullptr;
    decltype(&::clEnqueueRecordingQCOM) replay=nullptr;
    uint64_t replays=0;
    Resident resident;
    cl_kernel transfer=nullptr;
    uint64_t switches=0;
    // Only model-owned memory may remain in use if ggml cancels between nodes.
    struct Pending {
        std::array<float,2048*max_batch> input{}, output{};
        cl_event ready=nullptr;
        const Layer *layer=nullptr;
        uint64_t ticket=0;
        int64_t issued=0, submitted=0;
    } pending;
    uint64_t joined=0, abandoned=0, retries=0, submit_us=0, shared_us=0, wait_us=0;
    uint64_t single=0, single_us=0;
    uint64_t head_calls=0, head_us=0;
    cl_kernel head_kernel=nullptr;
    cl_mem head_weights=nullptr, head_result=nullptr;
    const ggml_tensor *head=nullptr;
    bool head_failed=false;
#define MCA_LCO_CL_FNS(F) \
    F(clGetPlatformIDs) F(clGetDeviceIDs) F(clGetDeviceInfo) F(clCreateContext) \
    F(clCreateCommandQueue) F(clCreateProgramWithSource) F(clBuildProgram) \
    F(clCreateKernel) F(clSetKernelArg) F(clCreateBuffer) F(clEnqueueNDRangeKernel) \
    F(clEnqueueWriteBuffer) F(clEnqueueReadBuffer) F(clEnqueueMapBuffer) F(clEnqueueUnmapMemObject) \
    F(clFlush) F(clWaitForEvents) F(clReleaseEvent) F(clGetExtensionFunctionAddressForPlatform) \
    F(clRetainContext) F(clRetainMemObject) F(clEnqueueCopyBuffer) F(clRetainCommandQueue) \
    F(clFinish) F(clReleaseMemObject) F(clReleaseKernel) F(clReleaseProgram) \
    F(clReleaseCommandQueue) F(clReleaseContext)
#define MCA_LCO_DECLARE(f) decltype(&::f) f=nullptr;
    MCA_LCO_CL_FNS(MCA_LCO_DECLARE)
#undef MCA_LCO_DECLARE
    static void check(cl_int code) {
        if (code!=CL_SUCCESS) throw std::runtime_error("OpenCL status "+std::to_string(code));
    }
    static size_t available_mib() {
        FILE *fp=fopen("/proc/meminfo","r");
        if (!fp) return 0;
        char line[160]; size_t kb=0;
        while(fgets(line,sizeof(line),fp)) if(sscanf(line,"MemAvailable: %zu",&kb)==1) break;
        fclose(fp);
        return kb/1024;
    }
    void init() {
        lib=dlopen("libOpenCL.so",RTLD_NOW|RTLD_LOCAL);
        if (!lib) throw std::runtime_error("OpenCL loader unavailable");
#define MCA_LCO_LOAD(f) f=reinterpret_cast<decltype(f)>(dlsym(lib,#f)); if (!f) throw std::runtime_error(#f);
        MCA_LCO_CL_FNS(MCA_LCO_LOAD)
#undef MCA_LCO_LOAD
#undef MCA_LCO_CL_FNS
        cl_platform_id platform; cl_device_id dev; cl_int rc;
        if(graph.context) {
            platform=graph.platform;
            dev=graph.device;
            check(clRetainContext(graph.context));
            ctx=graph.context;
        } else {
            check(clGetPlatformIDs(1,&platform,nullptr));
            check(clGetDeviceIDs(platform,CL_DEVICE_TYPE_GPU,1,&dev,nullptr));
            ctx=clCreateContext(nullptr,1,&dev,nullptr,nullptr,&rc); check(rc);
        }
        queue=clCreateCommandQueue(ctx,dev,0,&rc); check(rc);
        const char *text=lco_source;
        program=clCreateProgramWithSource(ctx,1,&text,nullptr,&rc); check(rc);
        if(tuning & merged) {
            size_t limit=0;
            if(clGetDeviceInfo(dev,CL_DEVICE_MAX_WORK_GROUP_SIZE,sizeof(limit),&limit,nullptr) || limit<256)
                tuning&=~merged;
        }
        std::string options="-cl-std=CL2.0";
        if(tuning & paired) options+=" -DLCO_PAIR";
        if(tuning & merged) options+=" -DLCO_MERGE";
        rc=clBuildProgram(program,1,&dev,options.c_str(),nullptr,nullptr);
        if(rc!=CL_SUCCESS) {
            auto info=reinterpret_cast<decltype(&::clGetProgramBuildInfo)>(dlsym(lib,"clGetProgramBuildInfo"));
            char log[4096]={};
            if(info && !info(program,dev,CL_PROGRAM_BUILD_LOG,sizeof(log),log,nullptr))
                LLAMA_LOG_WARN("MCA CL LES: kernel build error %.500s\n",log);
            if(!(tuning & (paired|merged))) check(rc);
            tuning&=~(paired|merged);
            check(clBuildProgram(program,1,&dev,"-cl-std=CL2.0",nullptr,nullptr));
        }
        // A reduction must span exactly one 64-lane workgroup. Test the
        // executed subgroup width before admitting any routed graph.
        auto probe=clCreateKernel(program,"probe_width",&rc); check(rc);
        try {
            prob=buffer(640);
            check(clSetKernelArg(probe,0,sizeof(prob),&prob));
            size_t n=64;
            check(clEnqueueNDRangeKernel(queue,probe,1,nullptr,&n,&n,0,nullptr,nullptr));
            cl_uint width=0;
            check(clEnqueueReadBuffer(queue,prob,CL_TRUE,0,sizeof(width),&width,0,nullptr,nullptr));
            if(width!=64) throw std::runtime_error("incompatible subgroup reduction");
        } catch (...) { clReleaseKernel(probe); throw; }
        clReleaseKernel(probe);
        if(tuning & merged) {
            auto query=reinterpret_cast<decltype(&::clGetKernelWorkGroupInfo)>(
                dlsym(lib,"clGetKernelWorkGroupInfo"));
            auto candidate=clCreateKernel(program,"down_merge",&rc);
            size_t limit=0;
            if(rc || !candidate || !query ||
               query(candidate,dev,CL_KERNEL_WORK_GROUP_SIZE,sizeof(limit),&limit,nullptr) || limit<256)
                tuning&=~merged;
            if(candidate) clReleaseKernel(candidate);
        }
        const char *names[]={"router","select16","gate_up",tuning & merged ? "down_merge" : "down","merge16"};
        for(int i=0;i<(tuning & merged ? 4 : 5);i++) {
            kernels[i]=clCreateKernel(program,names[i],&rc);
            check(rc);
        }
        size_t n=(tuning & batched) ? max_batch : 1;
        if(n>1) {
            clReleaseMemObject(prob);
            prob=nullptr;
            prob=buffer(640*n);
        }
        x=buffer(8192*n);
        ids=buffer(64*n);
        mix=buffer(64*n);
        mid=buffer(32768*n);
        if(!(tuning & merged)) out=buffer(131072*n);
        result=buffer(8192*n);
        check(clSetKernelArg(kernels[1],4,sizeof(scale),&scale));
        if(mode & 2) setup_recorder(platform,dev);
        if(graph.context && recorder && (mode & 4)) {
            transfer=clCreateKernel(program,"transfer_row",&rc);
            if(rc==CL_SUCCESS && transfer) {
                resident.recorder=recorder;
                resident.begin=begin_record;
                resident.end=end_record;
                resident.release=release_record;
                resident.retain_mem=clRetainMemObject;
                resident.release_mem=clReleaseMemObject;
                resident.expert_launches=(tuning & merged) ? 6 : 7;
                resident.owner=this;
                resident.submit=submit_graph;
                resident.mirror=mirror_graph;
            }
        }
    }
    void setup_recorder(cl_platform_id platform,cl_device_id dev) {
        char extensions[16384]{};
        if(clGetDeviceInfo(dev,CL_DEVICE_EXTENSIONS,sizeof(extensions),extensions,nullptr)!=CL_SUCCESS ||
                !std::strstr(extensions,"cl_qcom_recordable_queues")) return;
        auto resolve=[&](const char *name) {
            auto *sym=clGetExtensionFunctionAddressForPlatform(platform,name);
            return sym ? sym : dlsym(lib,name);
        };
        begin_record=reinterpret_cast<decltype(begin_record)>(resolve("clNewRecordingQCOM"));
        end_record=reinterpret_cast<decltype(end_record)>(resolve("clEndRecordingQCOM"));
        release_record=reinterpret_cast<decltype(release_record)>(resolve("clReleaseRecordingQCOM"));
        replay=reinterpret_cast<decltype(replay)>(resolve("clEnqueueRecordingQCOM"));
        if(!begin_record || !end_record || !release_record || !replay) return;
        cl_int rc;
        recorder=clCreateCommandQueue(ctx,dev,CL_QUEUE_RECORDABLE_QCOM,&rc);
        if(rc!=CL_SUCCESS) recorder=nullptr;
    }
    cl_mem buffer(size_t n,void *p=nullptr) {
        cl_int rc;
        auto mem=clCreateBuffer(ctx,p ? CL_MEM_COPY_HOST_PTR|CL_MEM_READ_ONLY : CL_MEM_READ_WRITE,n,p,&rc);
        check(rc);
        return mem;
    }
    // Map exactly the original LES1 range from the already-validated fd.
    // Use a private mapping so driver access cannot modify the GGUF. The
    // OpenCL object owns the mapping until the last recorded use is gone.
    static void CL_CALLBACK unmap_weights(cl_mem,void *ptr) {
        munmap(ptr,bytes);
    }
    cl_mem map_weights(int fd,size_t offset) {
        const long page=sysconf(_SC_PAGESIZE);
        if(page<=0 || offset%size_t(page)) return nullptr;
        struct stat st{};
        if(fstat(fd,&st) || !S_ISREG(st.st_mode) || st.st_size<0 ||
           uint64_t(st.st_size)<bytes || offset>uint64_t(st.st_size)-bytes) return nullptr;
        auto attach=reinterpret_cast<decltype(&::clSetMemObjectDestructorCallback)>(
                dlsym(lib,"clSetMemObjectDestructorCallback"));
        if(!attach) return nullptr;
        void *ptr=mmap(nullptr,bytes,PROT_READ|PROT_WRITE,MAP_PRIVATE,fd,off_t(offset));
        if(ptr==MAP_FAILED) return nullptr;
        cl_int rc;
        cl_mem mem=clCreateBuffer(ctx,CL_MEM_READ_ONLY|CL_MEM_USE_HOST_PTR,bytes,ptr,&rc);
        if(rc==CL_SUCCESS && mem && attach(mem,unmap_weights,ptr)==CL_SUCCESS) return mem;
        if(mem) clReleaseMemObject(mem);
        munmap(ptr,bytes);
        return nullptr;
    }
    void upload(Layer &l,const llama_layer &src,int fd,const void *base,size_t length) {
        if (!src.lco_packed || ggml_nbytes(src.lco_packed)!=bytes) throw std::runtime_error("invalid LES1 weights");
        const auto addr=reinterpret_cast<uintptr_t>(src.lco_packed->data);
        const auto begin=reinterpret_cast<uintptr_t>(base);
        if (!src.ffn_gate_inp || !src.ffn_exp_probs_b || !base || addr<begin || length<bytes || addr-begin>length-bytes ||
                !src.ffn_gate_inp->data || !src.ffn_exp_probs_b->data ||
                !src.ffn_gate_inp->buffer || !src.ffn_exp_probs_b->buffer ||
                ggml_nbytes(src.ffn_gate_inp)!=160*8192 || ggml_nbytes(src.ffn_exp_probs_b)!=640 ||
                src.ffn_gate_inp->type!=GGML_TYPE_F32 || src.ffn_exp_probs_b->type!=GGML_TYPE_F32 ||
                !ggml_backend_buffer_is_host(src.ffn_gate_inp->buffer) ||
                !ggml_backend_buffer_is_host(src.ffn_exp_probs_b->buffer))
            throw std::runtime_error("invalid mapped source");
        l.owner=this; l.source=&src;
        if(tuning & file_view) l.packed=map_weights(fd,addr-begin);
        if(l.packed) ++mapped;
        else {
            load_copy(l,fd,addr-begin);
            ++copied;
        }
        l.router=buffer(160*8192,src.ffn_gate_inp->data);
        l.bias=buffer(640,src.ffn_exp_probs_b->data);
    }
    void load_copy(Layer &l,int fd,size_t offset) {
        cl_int rc;
        l.packed=clCreateBuffer(ctx,CL_MEM_ALLOC_HOST_PTR|CL_MEM_READ_ONLY,bytes,nullptr,&rc); check(rc);
        auto *dst=static_cast<uint8_t *>(clEnqueueMapBuffer(queue,l.packed,CL_TRUE,
                CL_MAP_WRITE_INVALIDATE_REGION,0,bytes,0,nullptr,nullptr,&rc));
        check(rc);
        size_t done=0;
        while (done<bytes) {
            auto n=pread(fd,dst+done,bytes-done,static_cast<off_t>(offset+done));
            if(n<0 && errno==EINTR) continue;
            if(n<=0) break;
            done+=n;
        }
        check(clEnqueueUnmapMemObject(queue,l.packed,dst,0,nullptr,nullptr));
        check(clFinish(queue));
        if(done!=bytes) throw std::runtime_error("short expert read");
    }
    void bind_layer(const Layer &l) {
        auto bind=[&](int k,std::initializer_list<cl_mem> args) {
            int i=0;
            for(auto arg:args) check(clSetKernelArg(kernels[k],i++,sizeof(arg),&arg));
        };
        bind(0,{x,l.router,prob}); bind(1,{prob,l.bias,ids,mix});
        bind(2,{l.packed,x,ids,mid});
        bind(3,{l.packed,mid,ids,mix,tuning & merged ? result : out});
        if(!(tuning & merged)) bind(4,{out,result});
    }
    void dispatch(cl_command_queue q,size_t n=1) {
        size_t local[]={64,160,64,64,64};
        const size_t global[]={64*160,160,64*8192,64*8192,2048};
        if(tuning & merged) local[3]=256;
        for(int k=0;k<(tuning & merged ? 4 : 5);k++) {
            const size_t grid[]={global[k],n},group[]={local[k],1};
            check(clEnqueueNDRangeKernel(q,kernels[k],n==1 ? 1 : 2,nullptr,grid,group,0,nullptr,nullptr));
        }
    }
    void evaluate(const Layer &l,const float *input,float *output,size_t count,cl_event *done=nullptr) {
        if(count>1 && (tuning & batched)) {
            bind_layer(l);
            check(clEnqueueWriteBuffer(queue,x,CL_FALSE,0,8192*count,input,0,nullptr,nullptr));
            dispatch(queue,count);
            check(clEnqueueReadBuffer(queue,result,done ? CL_FALSE : CL_TRUE,
                                      0,8192*count,output,0,nullptr,done));
            ++bulk_calls;
            bulk_rows+=count;
            return;
        }
        if (!l.recording) bind_layer(l);
        for(size_t i=0;i<count;i++) {
            check(clEnqueueWriteBuffer(queue,x,CL_FALSE,0,8192,input+2048*i,0,nullptr,nullptr));
            if(l.recording) {
                check(replay(queue,l.recording,0,nullptr,0,nullptr,0,nullptr,0,nullptr,0,nullptr,nullptr));
                ++replays;
            } else dispatch(queue);
            const bool last=i+1==count;
            check(clEnqueueReadBuffer(queue,result,last && !done ? CL_TRUE : CL_FALSE,
                    0,8192,output+2048*i,0,nullptr,last ? done : nullptr));
        }
    }
    void record(Layer &l) {
        if(!recorder) return;
        cl_int rc;
        // Commands capture this layer's immutable router and packed weights.
        // Compare with ordinary submission after binding to detect stale args.
        try {
            auto &input=pending.input;
            for(int i=0;i<2048;i++) input[i]=float((i*37)%101-50)/256.f;
            evaluate(l,input.data(),pending.output.data(),1);
            auto rec=begin_record(recorder,&rc);
            check(rc);
            if(!rec) throw std::runtime_error("empty recording");
            try { dispatch(recorder); }
            catch(...) { end_record(rec); release_record(rec); throw; }
            l.recording=rec;
            check(end_record(rec));
            evaluate(l,input.data(),input.data()+2048,1);
            --replays;
            for(int i=0;i<2048;i++) {
                auto v=input[i+2048];
                if(!std::isfinite(v) || v!=pending.output[i])
                    throw std::runtime_error("recorded output differs");
            }
        } catch(const std::exception &e) {
            clFinish(queue);
            if(l.recording) release_record(l.recording);
            l.recording=nullptr;
            LLAMA_LOG_WARN("MCA CL LES: recording disabled (%s)\n",e.what());
            clReleaseCommandQueue(recorder);
            recorder=nullptr;
        }
    }
    // A driver failure after graph construction cannot return a partial row.
    // Recompute the whole routed branch from the immutable CPU mapping.
    void recover(const Layer &l,const float *input,float *output) const noexcept {
        const auto &src=*l.source;
        auto *router=static_cast<const float *>(src.ffn_gate_inp->data);
        auto *bias=static_cast<const float *>(src.ffn_exp_probs_b->data);
        float probs[160]; int rank[160];
        for(int i=0;i<160;i++) {
            float z=0;
            for(int j=0;j<2048;j++) z+=input[j]*router[i*2048+j];
            probs[i]=1.f/(1.f+std::exp(-z));
            rank[i]=i;
        }
        std::partial_sort(rank,rank+16,rank+160,[&](int a,int b){
            const float u=probs[a]+bias[a],v=probs[b]+bias[b];
            if (std::isnan(u) || std::isnan(v)) return std::isnan(u)==std::isnan(v)?a<b:std::isnan(v);
            return u==v?a<b:u>v;
        });
        float sum=0;
        for(int j=0;j<16;j++) sum+=probs[rank[j]];
        std::fill_n(output,2048,0.f);
        auto dot=[](const uint8_t *w,const float *a,int n){
            float row[2048];
            ggml_get_type_traits(GGML_TYPE_Q3_K)->to_float(w,row,n);
            float val=0;
            for(int j=0;j<n;j++) val+=row[j]*a[j];
            return val;
        };
        for(int j=0;j<16;j++) {
            const auto *p=static_cast<const uint8_t *>(src.lco_packed->data)+rank[j]*stride;
            float hidden[512];
            for(int i=0;i<512;i++) {
                float a=dot(p+i*880,input,2048);
                hidden[i]=a*dot(p+plane+i*880,input,2048)/(1.f+std::exp(-a));
            }
            const float coeff=scale*probs[rank[j]]/std::max(sum,6.103515625e-5f);
            for(int i=0;i<2048;i++) output[i]+=coeff*dot(p+2*plane+i*220,hidden,512);
        }
    }
    void release_ticket() noexcept {
        if(pending.ready) clReleaseEvent(pending.ready);
        pending.ready=nullptr;
        pending.layer=nullptr;
    }
    void disable(const std::exception &e) {
        clFinish(queue);
        release_ticket();
        failed=true;
        LLAMA_LOG_WARN("MCA CL LES: CPU recovery after %s\n",e.what());
    }
    static void submit(ggml_tensor *dst,int ith,int,void *ud) {
        if(ith) return;
        auto &l=*static_cast<Layer *>(ud);
        auto &rt=*l.owner;
        std::lock_guard<std::mutex> lock(rt.mutex);
        auto &p=rt.pending;
        uint64_t ticket=0;
        if(!rt.failed) {
            try {
                // A cancelled graph may never run its join. An interleaved
                // context can also replace this slot. Its join will resubmit.
                if(p.ready) {
                    check(rt.clWaitForEvents(1,&p.ready));
                    rt.release_ticket();
                    ++rt.abandoned;
                }
                p.issued=ggml_time_us();
                std::memcpy(p.input.data(),dst->src[0]->data,ggml_nbytes(dst->src[0]));
                rt.evaluate(l,p.input.data(),p.output.data(),dst->src[0]->ne[1],&p.ready);
                check(rt.clFlush(rt.queue));
                p.layer=&l;
                ticket=++p.ticket;
                p.submitted=ggml_time_us();
            } catch(const std::exception &e) { rt.disable(e); }
        }
        std::memcpy(dst->data,&ticket,sizeof(ticket));
    }
    #include "lco-graph.inc"

    static void compute(ggml_tensor *dst,int ith,int,void *ud) {
        if (ith) return;
        auto &l=*static_cast<Layer *>(ud);
        auto &rt=*l.owner;
        std::lock_guard<std::mutex> lock(rt.mutex);
        const auto *in=static_cast<const float *>(dst->src[0]->data);
        auto *output=static_cast<float *>(dst->data);
        if (!rt.failed) {
            try {
                rt.switch_queue(nullptr);
                const auto t=ggml_time_us();
                auto &p=rt.pending;
                uint64_t ticket=0;
                if(dst->src[1]) std::memcpy(&ticket,dst->src[1]->data,sizeof(ticket));
                int64_t spent;
                if(ticket && ticket==p.ticket && p.layer==&l && p.ready) {
                    check(rt.clWaitForEvents(1,&p.ready));
                    std::memcpy(output,p.output.data(),ggml_nbytes(dst));
                    rt.release_ticket();
                    const auto end=ggml_time_us();
                    rt.submit_us+=p.submitted-p.issued;
                    rt.shared_us+=t-p.submitted;
                    rt.wait_us+=end-t;
                    ++rt.joined;
                    spent=p.submitted-p.issued+end-t;
                } else {
                    if(ticket) ++rt.retries;
                    rt.evaluate(l,in,output,dst->ne[1]);
                    spent=ggml_time_us()-t;
                }
                rt.micros+=spent;
                if(dst->ne[1]==1) { ++rt.single; rt.single_us+=spent; }
                ++rt.batches;
                rt.rows+=dst->ne[1];
                if(rt.batches==1 || rt.batches%512==0)
                    LLAMA_LOG_INFO("MCA CL LES: batches=%llu rows=%llu elapsed_us=%llu\n",
                        (unsigned long long)rt.batches,(unsigned long long)rt.rows,(unsigned long long)rt.micros);
                return;
            } catch(const std::exception &e) { rt.disable(e); }
        }
        for(int64_t i=0;i<dst->ne[1];i++) rt.recover(l,in+2048*i,output+2048*i);
    }
    static float head_dot(const ggml_tensor *w,const float *input,int row) {
        float dequant[2048];
        const auto *bytes=static_cast<const uint8_t *>(w->data);
        ggml_get_type_traits(GGML_TYPE_Q6_K)->to_float(bytes+w->nb[1]*row,dequant,2048);
        double value=0;
        for(int j=0;j<2048;j++) value+=double(dequant[j])*input[j];
        return float(value);
    }
    void project(const float *input,float *output,size_t n) {
        const size_t local=64,global=64*n;
        check(clEnqueueWriteBuffer(queue,x,CL_FALSE,0,8192,input,0,nullptr,nullptr));
        check(clEnqueueNDRangeKernel(queue,head_kernel,1,nullptr,&global,&local,0,nullptr,nullptr));
        check(clEnqueueReadBuffer(queue,head_result,CL_TRUE,0,n*sizeof(float),output,0,nullptr,nullptr));
    }
    void init_head(const ggml_tensor *w) {
        if(!w || w->type!=GGML_TYPE_Q6_K || w->ne[0]!=2048 || w->ne[1]!=130560 ||
                w->ne[2]!=1 || w->ne[3]!=1 || !w->data || !w->buffer ||
                !ggml_backend_buffer_is_host(w->buffer) || !ggml_is_contiguous(w)) return;
        const auto t=ggml_time_us();
        try {
            cl_int rc;
            head_kernel=clCreateKernel(program,"vocab_q6",&rc);
            check(rc);
            head_weights=buffer(ggml_nbytes(w),w->data);
            head_result=buffer(sizeof(float)*w->ne[1]);
            check(clSetKernelArg(head_kernel,0,sizeof(head_weights),&head_weights));
            check(clSetKernelArg(head_kernel,1,sizeof(x),&x));
            check(clSetKernelArg(head_kernel,2,sizeof(head_result),&head_result));
            auto &input=pending.input;
            for(int i=0;i<2048;i++) input[i]=float((i*79)%211-105)/128.f;
            std::vector<float> values(w->ne[1]);
            project(input.data(),values.data(),values.size());
            double delta=0, norm=0;
            for(int j=0;j<=256;j++) {
                int row=int(j*(w->ne[1]-1)/256);
                const double ref=head_dot(w,input.data(),row);
                const double diff=values[row]-ref;
                delta+=diff*diff;
                norm+=ref*ref;
            }
            if(!(norm>0 && delta<1e-8*norm)) throw std::runtime_error("Q6_K check failed");
            head=w;
            LLAMA_LOG_INFO("MCA CL LES: Q6_K rows=257 rel_l2=%.8g load_ms=%lld\n",
                           std::sqrt(delta/norm),(long long)((ggml_time_us()-t)/1000));
        } catch(const std::exception &e) {
            clFinish(queue);
            if(head_kernel) clReleaseKernel(head_kernel);
            if(head_weights) clReleaseMemObject(head_weights);
            if(head_result) clReleaseMemObject(head_result);
            head_kernel=nullptr;
            head_weights=head_result=nullptr;
            LLAMA_LOG_WARN("MCA CL LES: retaining CPU logits (%s)\n",e.what());
        }
    }
    static void compute_head(ggml_tensor *dst,int ith,int,void *ud) {
        if(ith) return;
        auto &rt=*static_cast<Runtime *>(ud);
        std::lock_guard<std::mutex> lock(rt.mutex);
        const auto *in=static_cast<const float *>(dst->src[0]->data);
        auto *output=static_cast<float *>(dst->data);
        if(!rt.failed && !rt.head_failed) {
            try {
                const auto t=ggml_time_us();
                rt.project(in,output,dst->ne[0]);
                rt.head_us+=ggml_time_us()-t;
                ++rt.head_calls;
                return;
            } catch(const std::exception &e) {
                rt.clFinish(rt.queue);
                rt.head_failed=true;
                LLAMA_LOG_WARN("MCA CL LES: CPU logits recovery (%s)\n",e.what());
            }
        }
        for(int j=0;j<dst->ne[0];j++) output[j]=head_dot(rt.head,in,j);
    }
    Runtime()=default;
public:
    ~Runtime() {
        if(active_queue) {
            clFinish(active_queue);
            clReleaseCommandQueue(active_queue);
        }
        for(auto &slot:resident.slots) {
            if(slot.handle) release_record(slot.handle);
            for(auto mem:slot.held) clReleaseMemObject(mem);
            if(slot.attempts) LLAMA_LOG_INFO(
                "MCA CL LES: resident attempts=%u hits=%u switches=%llu waits=%u attention=%d experts=%d embed=%d held=%zu\n",
                slot.attempts,slot.hits,(unsigned long long)switches,slot.waits,
                slot.attention,slot.experts,int(slot.embedding),slot.held.size());
        }
        if(transfer) clReleaseKernel(transfer);
        if(embedding_kernel) clReleaseKernel(embedding_kernel);
        if(embedding_weights) clReleaseMemObject(embedding_weights);
        if(graph.context) LLAMA_LOG_INFO(
            "MCA CL LES: q3=%u mapped=%u copied=%u bulk_calls=%llu bulk_rows=%llu\n",
            tuning,mapped,copied,(unsigned long long)bulk_calls,(unsigned long long)bulk_rows);
        if(graph.context) LLAMA_LOG_INFO("MCA CL LES: direct=%llu rows=%llu embeddings=%llu\n",
            (unsigned long long)device_calls,(unsigned long long)device_rows,(unsigned long long)lookups);
        if(queue) clFinish(queue);
        release_ticket();
        for(auto &l:layers) if(l.recording) release_record(l.recording);
        if(recorder) clReleaseCommandQueue(recorder);
        if(head_kernel) clReleaseKernel(head_kernel);
        LLAMA_LOG_INFO("MCA CL LES: mode=%u joined=%llu abandoned=%llu retries=%llu replay=%llu submit_us=%llu shared_us=%llu wait_us=%llu\n",
            mode,(unsigned long long)joined,(unsigned long long)abandoned,(unsigned long long)retries,
            (unsigned long long)replays,(unsigned long long)submit_us,(unsigned long long)shared_us,(unsigned long long)wait_us);
        LLAMA_LOG_INFO("MCA CL LES: single=%llu single_us=%llu head_calls=%llu head_us=%llu head_failed=%d\n",
            (unsigned long long)single,(unsigned long long)single_us,(unsigned long long)head_calls,
            (unsigned long long)head_us,int(head_failed));
        for(auto k:kernels) if(k) clReleaseKernel(k);
        for(auto &l:layers) for(auto mem:{l.packed,l.router,l.bias}) if(mem) clReleaseMemObject(mem);
        for(auto mem:{x,prob,ids,mix,mid,out,result,head_weights,head_result}) if(mem) clReleaseMemObject(mem);
        if(program) clReleaseProgram(program);
        if(queue) clReleaseCommandQueue(queue);
        if(ctx) clReleaseContext(ctx);
        if(lib) dlclose(lib);
        LLAMA_LOG_INFO("MCA CL LES: closed batches=%llu rows=%llu elapsed_us=%llu fallback=%d\n",
                (unsigned long long)batches,(unsigned long long)rows,(unsigned long long)micros,int(failed));
    }
    static std::unique_ptr<Runtime> create(const std::vector<llama_layer> &layers,const llama_hparams &hp,
            int fd,const void *base,size_t length,const llama_model_params &params,const ggml_tensor *output,bool &cancelled,
            Device graph={},const ggml_tensor *tokens=nullptr,bool hybrid=false) {
        char arg[PROP_VALUE_MAX]{};
        if (hybrid) std::strcpy(arg, "27");
#ifdef MCA_LCO_DIAGNOSTICS
        else if (!__system_property_get("debug.mca.lco_cl",arg)) return {};
#else
        else return {};
#endif
        if(fd<0 || layers.size()!=28 ||
                hp.n_expert_groups>1 || hp.expert_weights_norm_eps>0 || !hp.expert_weights_norm ||
                hp.expert_gating_func!=LLAMA_EXPERT_GATING_FUNC_TYPE_SIGMOID) return {};
        char *end=nullptr;
        const long limit=std::strtol(arg,&end,10);
        if (*end || limit<1 || limit>27) return {};
        const auto t=ggml_time_us();
        std::unique_ptr<Runtime> rt;
        try {
            rt.reset(new Runtime);
            rt->scale=hp.expert_weights_scale==0.f ? 1.f : hp.expert_weights_scale;
            if (hybrid) {
                rt->mode = 3;
                rt->tuning = 15;
            }
#ifdef MCA_LCO_DIAGNOSTICS
            if(__system_property_get("debug.mca.lco_pipe",arg)==1 && arg[0]>='0' && arg[0]<='7')
                rt->mode=unsigned(arg[0]-'0');
            if((graph.context || hybrid) && __system_property_get("debug.mca.lco_q3",arg)>0) {
                char *last=nullptr;
                long value=std::strtol(arg,&last,10);
                if(!*last && value>0 && value<=15) rt->tuning=unsigned(value);
            }
#endif
            rt->graph=graph;
            if(hybrid) rt->mode&=3; // Keep the output projection on the trunk.
            if(graph.context) rt->mode&=6; // bit 4 requests resident decode with replay
            rt->init();
            for(int i=27;i>=28-limit;i--) {
                if(params.progress_callback && !params.progress_callback(1.f,params.progress_callback_user_data)) {
                    cancelled=true;
                    return {};
                }
                const size_t free=available_mib();
                // Leave headroom for KV, the nonexpert weights and the UI.
                if(free && free<(graph.context ? 960u : 1450u)) {
                    LLAMA_LOG_WARN("MCA CL LES: stop before layer %d available=%zu MiB\n",i,free);
                    break;
                }
                rt->upload(rt->layers[i],layers[i],fd,base,length);
                rt->record(rt->layers[i]);
                rt->first=i;
            }
        } catch(const std::exception &e) {
            LLAMA_LOG_WARN("MCA CL LES: initialization failed (%s), retaining CPU path\n",e.what());
            return {};
        }
        LLAMA_LOG_INFO("MCA CL LES: layers=%d requested=%ld free_mib=%zu load_ms=%lld\n",
                28-rt->first,limit,available_mib(),(long long)((ggml_time_us()-t)/1000));
        if(rt->first==28) return {};
        int count=0;
        for(const auto &l:rt->layers) if(l.recording) ++count;
        if(graph.context || hybrid) LLAMA_LOG_INFO("MCA CL LES: weights q3=%u mapped=%u copied=%u\n",
                rt->tuning,rt->mapped,rt->copied);
        LLAMA_LOG_INFO("MCA CL LES: pipeline=%u recorded_layers=%d\n",rt->mode,count);
        if(!graph.context && (rt->mode & 4) && available_mib()>1450) rt->init_head(output);
        if(graph.context && available_mib()>950) rt->init_lookup(tokens);
        return rt;
    }
    bool supports(const ggml_tensor *input,int layer) const {
        return layer>=first && layer<=27 && input->type==GGML_TYPE_F32 && input->ne[0]==2048 &&
            input->ne[1]>=1 && input->ne[1]<=max_batch && input->ne[2]==1 && input->ne[3]==1 &&
            ggml_is_contiguous(input);
    }
    ggml_tensor *launch(ggml_context *ctx0,ggml_tensor *input,int layer) {
        if(!(mode & 1) || !supports(input,layer)) return nullptr;
        return ggml_custom_4d(ctx0,GGML_TYPE_I32,2,1,1,1,&input,1,submit,1,&layers[layer]);
    }
    ggml_tensor *node(ggml_context *ctx0,ggml_tensor *input,int layer,ggml_tensor *ticket,ggml_tensor *shared) {
        if(!supports(input,layer)) return nullptr;
        ggml_tensor *args[]={input,ticket,shared};
        auto *result_node=ggml_custom_4d(ctx0,GGML_TYPE_F32,2048,input->ne[1],1,1,args,ticket?3:1,compute,1,&layers[layer]);
        if(graph.context) mark(result_node,device_ffn,&layers[layer],ctx,resident.recorder ? &resident : nullptr);
        return result_node;
    }
    ggml_tensor *lookup(ggml_context *ctx0,ggml_tensor *tokens) {
        if(!embedding || tokens->type!=GGML_TYPE_I32 || !ggml_is_contiguous(tokens) ||
           tokens->ne[0]!=ggml_nelements(tokens)) return nullptr;
        auto *node=ggml_custom_4d(ctx0,GGML_TYPE_F32,2048,tokens->ne[0],1,1,&tokens,1,cpu_lookup,1,this);
        mark(node,device_lookup,this,ctx,resident.recorder ? &resident : nullptr);
        return node;
    }
    ggml_tensor *logits(ggml_context *ctx0,ggml_tensor *input) {
        if(!head || input->ne[1]!=1 || !supports(input,27)) return nullptr;
        return ggml_custom_4d(ctx0,GGML_TYPE_F32,head->ne[1],1,1,1,&input,1,compute_head,1,this);
    }
};
} // namespace mca::lco
