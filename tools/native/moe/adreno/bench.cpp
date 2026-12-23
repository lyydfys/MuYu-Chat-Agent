// ARM64 device probe. Links ggml-base only for the independent CPU reference.
#define CL_TARGET_OPENCL_VERSION 200
#define CL_USE_DEPRECATED_OPENCL_1_2_APIS
#include <CL/cl.h>
#include "ggml.h"
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <numeric>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

namespace {
constexpr size_t plane = 450560, stride = plane*3, bytes = stride*160;
constexpr int samples = 36;
double now() {
    using namespace std::chrono;
    return duration<double,std::milli>(steady_clock::now().time_since_epoch()).count();
}
void require(bool ok, const char *what) {
    if (!ok) { fprintf(stderr,"failed: %s\n",what); exit(2); }
}
void check(cl_int code, int line) {
    if (code) { fprintf(stderr,"OpenCL error %d line %d\n", code,line); exit(3); }
}
#define CHECK(x) check((x),__LINE__)
std::vector<char> read_file(const char *name, size_t n=0) {
    FILE *f=fopen(name,"rb");
    require(f!=nullptr,name);
    fseek(f,0,SEEK_END);
    const auto size=ftell(f);
    require(size>0 && (!n || size==long(n)),name);
    rewind(f);
    std::vector<char> data(size+1);
    require(fread(data.data(),1,size,f)==size_t(size),name);
    fclose(f);
    return data;
}
void memory(const char *label) {
    FILE *fp=fopen("/proc/self/status","r");
    if(!fp)return;
    char buf[256];
    printf("%s ",label);
    while(fgets(buf,sizeof(buf),fp)) {
        if(!strncmp(buf,"RssAnon:",8)||!strncmp(buf,"RssFile:",8)||!strncmp(buf,"VmRSS:",6)) {
            buf[strcspn(buf,"\n")]=0;
            printf("%s ",buf);
        }
    }
    fclose(fp);
    puts("");
    fp=fopen("/proc/self/smaps","r");
    if (!fp) return;
    std::string path;
    size_t rss=0, pss=0;
    while(fgets(buf,sizeof(buf),fp)) {
        if(strstr(buf,"-") && strchr(buf,':') && !strstr(buf,"Flags")) path=buf;
        if(sscanf(buf,"Rss: %zu",&rss) && rss>65536) printf("region %zu KiB %s",rss,path.c_str());
        size_t k;
        if(sscanf(buf,"Pss: %zu",&k)) pss+=k;
    }
    printf("pss_kib=%zu\n",pss);
    fclose(fp);
}
template<class T> T load(void *lib,const char *name) {
    auto ptr=reinterpret_cast<T>(dlsym(lib,name));
    require(ptr!=nullptr,name);
    return ptr;
}
#define CLFUNC(fn) auto fn=load<decltype(&::fn)>(lib,#fn)

struct Reference {
    std::array<int,16> ids;
    std::array<float,2048> result{};
    std::array<float,8192> mid{};
    Reference(const uint8_t *raw,const float *router,const float *bias,const float *x) {
        std::array<float,160> prob{};
        std::array<int,160> rank{};
        for(int i=0;i<160;i++){
            double v=0;
            for(int j=0;j<2048;j++) v+=double(x[j])*router[i*2048+j];
            prob[i]=1./(1.+exp(-v));
            rank[i]=i;
        }
        std::stable_sort(rank.begin(),rank.end(),[&](int a,int b){
            return prob[a]+bias[a]>prob[b]+bias[b];
        });
        std::copy_n(rank.begin(),16,ids.begin());
        double sum=0;
        for(int id:ids) sum+=prob[id];
        auto dot=[](const uint8_t *p,const float *a,int n){
            float row[2048];
            ggml_get_type_traits(GGML_TYPE_Q3_K)->to_float(p,row,n);
            double s=0;
            for(int j=0;j<n;j++) s+=double(row[j])*a[j];
            return s;
        };
        for(int j=0;j<16;j++) {
            const auto *p=raw+ids[j]*stride;
            for(int i=0;i<512;i++) {
                double gate=dot(p+i*880,x,2048);
                double up=dot(p+plane+i*880,x,2048);
                mid[j*512+i]=gate*up/(1.+exp(-gate));
            }
            for(int i=0;i<2048;i++) result[i]+=dot(p+2*plane+i*220,mid.data()+512*j,512)*3.66*prob[ids[j]]/std::max(sum,6.103515625e-5);
        }
    }
};
template<size_t N>
double error(const std::array<float,N> &ref,const std::array<float,N> &v){
    double num=0,den=0;
    for(int i=0;i<N;i++){
        require(std::isfinite(v[i]),"nonfinite");
        num+=pow(v[i]-ref[i],2); den+=pow(ref[i],2);
    }
    require(std::isfinite(num) && std::isfinite(den) && den>0,"invalid reference or output");
    return sqrt(num/den);
}
}

int main(int argc,char **argv){
    setbuf(stdout,nullptr);
    require(argc==2,"bench host|alloc|copy");
    const std::string mode=argv[1];
    void *lib=dlopen("libOpenCL.so",RTLD_NOW|RTLD_LOCAL);
    if(!lib) lib=dlopen("/vendor/lib64/libOpenCL.so",RTLD_NOW|RTLD_LOCAL);
    require(lib,"OpenCL driver");
    CLFUNC(clGetPlatformIDs); CLFUNC(clGetDeviceIDs); CLFUNC(clGetDeviceInfo);
    CLFUNC(clCreateContext); CLFUNC(clCreateCommandQueue); CLFUNC(clCreateBuffer);
    CLFUNC(clCreateProgramWithSource); CLFUNC(clBuildProgram); CLFUNC(clGetProgramBuildInfo);
    CLFUNC(clCreateKernel); CLFUNC(clSetKernelArg); CLFUNC(clEnqueueNDRangeKernel);
    CLFUNC(clEnqueueWriteBuffer); CLFUNC(clEnqueueReadBuffer); CLFUNC(clFinish);
    CLFUNC(clEnqueueMapBuffer); CLFUNC(clEnqueueUnmapMemObject);
    CLFUNC(clGetEventProfilingInfo); CLFUNC(clReleaseEvent);
    CLFUNC(clReleaseMemObject); CLFUNC(clReleaseCommandQueue); CLFUNC(clReleaseKernel);
    CLFUNC(clReleaseProgram); CLFUNC(clReleaseContext);
    cl_platform_id platform;
    cl_device_id dev;
    cl_int rc;
    CHECK(clGetPlatformIDs(1,&platform,nullptr));
    CHECK(clGetDeviceIDs(platform,CL_DEVICE_TYPE_GPU,1,&dev,nullptr));
    char info[8192];
    for(auto key:{CL_DEVICE_NAME,CL_DEVICE_VERSION,CL_DRIVER_VERSION,CL_DEVICE_EXTENSIONS}){
        CHECK(clGetDeviceInfo(dev,key,sizeof(info),info,nullptr));
        printf("%s\n",info);
    }
    cl_ulong maxalloc=0;
    CHECK(clGetDeviceInfo(dev,CL_DEVICE_MAX_MEM_ALLOC_SIZE,sizeof(maxalloc),&maxalloc,nullptr));
    printf("max_alloc=%llu mode=%s\n",(unsigned long long)maxalloc,mode.c_str());
    auto ctx=clCreateContext(nullptr,1,&dev,nullptr,nullptr,&rc); CHECK(rc);
    auto q=clCreateCommandQueue(ctx,dev,CL_QUEUE_PROFILING_ENABLE,&rc); CHECK(rc);
    auto src=read_file("lco.cl");
    const char *str=src.data();
    auto program=clCreateProgramWithSource(ctx,1,&str,nullptr,&rc);CHECK(rc);
    rc=clBuildProgram(program,1,&dev,"-cl-std=CL2.0",nullptr,nullptr);
    if(rc) {
        clGetProgramBuildInfo(program,dev,CL_PROGRAM_BUILD_LOG,sizeof(info),info,nullptr);
        fprintf(stderr,"%s\n",info);CHECK(rc);
    }
    const int fd=open("weights",O_RDONLY);
    struct stat st{};
    require(fd>=0 && fstat(fd,&st)==0 && st.st_size==bytes,"weights");
    auto *raw=static_cast<uint8_t *>(mmap(nullptr,bytes,PROT_READ,MAP_PRIVATE,fd,0));
    require(raw!=MAP_FAILED,"mmap");
    auto input=read_file("input",samples*8192), gate=read_file("gate",160*8192), bias=read_file("bias",640);
    auto buffer=[&](size_t size,cl_mem_flags flags=CL_MEM_READ_WRITE,void *data=nullptr){
        auto b=clCreateBuffer(ctx,flags,size,data,&rc);CHECK(rc);
        return b;
    };
    auto write=[&](cl_mem b,const void *data,size_t n){
        CHECK(clEnqueueWriteBuffer(q,b,CL_TRUE,0,n,data,0,nullptr,nullptr));
    };
    auto read=[&](cl_mem b,auto &data){
        CHECK(clEnqueueReadBuffer(q,b,CL_TRUE,0,sizeof(data),data.data(),0,nullptr,nullptr));
    };
    memory("before");
    const double t0=now();
    cl_mem w;
    if(mode=="host") w=buffer(bytes,CL_MEM_READ_ONLY|CL_MEM_USE_HOST_PTR,raw);
    else if(mode=="copy") w=buffer(bytes,CL_MEM_READ_ONLY|CL_MEM_COPY_HOST_PTR,raw);
    else {
        require(mode=="alloc","allocation mode");
        w=buffer(bytes,CL_MEM_READ_ONLY|CL_MEM_ALLOC_HOST_PTR);
        auto *p=clEnqueueMapBuffer(q,w,CL_TRUE,CL_MAP_WRITE_INVALIDATE_REGION,0,bytes,0,nullptr,nullptr,&rc);CHECK(rc);
        size_t done=0;
        while(done<bytes) {
            auto n=pread(fd,static_cast<char *>(p)+done,bytes-done,done);
            require(n>0,"weight read");
            done+=n;
        }
        CHECK(clEnqueueUnmapMemObject(q,w,p,0,nullptr,nullptr));
    }
    close(fd);
    CHECK(clFinish(q));
    printf("bind_ms=%.3f\n",now()-t0);memory("bound");
    cl_mem x=buffer(8192), routing=buffer(160*8192), b=buffer(640), prob=buffer(640), ids=buffer(64);
    cl_mem mix=buffer(64), mid=buffer(8192*4), out=buffer(32768*4), result=buffer(8192);
    write(routing,gate.data(),160*8192);write(b,bias.data(),640);
    auto probe=clCreateKernel(program,"probe_width",&rc); CHECK(rc);
    CHECK(clSetKernelArg(probe,0,sizeof(prob),&prob));
    size_t lanes=64;
    CHECK(clEnqueueNDRangeKernel(q,probe,1,nullptr,&lanes,&lanes,0,nullptr,nullptr));
    cl_uint width=0;
    CHECK(clEnqueueReadBuffer(q,prob,CL_TRUE,0,sizeof(width),&width,0,nullptr,nullptr));
    CHECK(clReleaseKernel(probe));
    require(width==lanes,"incompatible subgroup width");
    cl_kernel kernels[5];
    auto set=[&](int index,const char *name,std::initializer_list<cl_mem> args){
        auto k=kernels[index]=clCreateKernel(program,name,&rc); CHECK(rc);
        int i=0;for(auto arg:args)CHECK(clSetKernelArg(k,i++,sizeof(arg),&arg));
    };
    set(0,"router",{x,routing,prob});set(1,"select16",{prob,b,ids,mix});
    float scale=3.66f;CHECK(clSetKernelArg(kernels[1],4,4,&scale));
    set(2,"gate_up",{w,x,ids,mid});set(3,"down",{w,mid,ids,mix,out});set(4,"merge16",{out,result});
    size_t local[]={64,160,64,64,64},global[]={64*160,160,64*8192,64*8192,2048};
    std::vector<Reference> refs;
    for(int i=0;i<samples;i++) refs.emplace_back(raw,(float*)gate.data(),(float*)bias.data(),(float*)(input.data()+8192*i));
    memory("ref");
    double peak=0,peak_mid=0,stage[5]{};
    std::vector<double> times;
    for(int i=0;i<samples;i++){
        cl_event ev[5];
        double t=now();
        write(x,input.data()+i*8192,8192);
        for(int k=0;k<5;k++)
            CHECK(clEnqueueNDRangeKernel(q,kernels[k],1,nullptr,&global[k],&local[k],0,nullptr,&ev[k]));
        std::array<float,2048> got{};
        read(result,got);
        double elapsed=now()-t;
        if(i>=4) times.push_back(elapsed);
        std::array<int,16> route{};
        read(ids,route);
        if(route!=refs[i].ids) {
            for(int j=0;j<16;j++) printf("%d/%d ",route[j],refs[i].ids[j]);
            require(false,"router mismatch");
        }
        std::array<float,8192> actual{};
        read(mid,actual);
        peak=std::max(peak,error(refs[i].result,got));
        peak_mid=std::max(peak_mid,error(refs[i].mid,actual));
        for(int k=0;k<5;k++){
            cl_ulong start,end;
            CHECK(clGetEventProfilingInfo(ev[k],CL_PROFILING_COMMAND_START,8,&start,nullptr));
            CHECK(clGetEventProfilingInfo(ev[k],CL_PROFILING_COMMAND_END,8,&end,nullptr));
            if(i>=4) stage[k]+=(end-start)*1e-6/(samples-4);
            CHECK(clReleaseEvent(ev[k]));
        }
    }
    memory("ran");
    // Same input/route sequence as the isolated runs, ordered on one queue.
    // No host wait or route readback between successive FFNs.
    cl_command_queue stream=clCreateCommandQueue(ctx,dev,0,&rc);CHECK(rc);
    std::array<std::array<float,2048>,samples> results{};
    std::vector<double> batches;
    for(int n=0;n<10;n++){
        double t=now();
        for(int i=0;i<samples;i++) {
            CHECK(clEnqueueWriteBuffer(stream,x,CL_FALSE,0,8192,input.data()+8192*i,0,nullptr,nullptr));
            for (int k=0;k<5;k++) CHECK(clEnqueueNDRangeKernel(stream,kernels[k],1,nullptr,&global[k],&local[k],0,nullptr,nullptr));
            CHECK(clEnqueueReadBuffer(stream,result,CL_FALSE,0,8192,results[i].data(),0,nullptr,nullptr));
        }
        CHECK(clFinish(stream));
        batches.push_back((now()-t)/samples);
        for(int i=0;i<samples;i++) peak=std::max(peak,error(refs[i].result,results[i]));
    }
    CHECK(clReleaseCommandQueue(stream));
    std::sort(batches.begin(),batches.end());
    printf("queued_ms min=%.4f median=%.4f p90=%.4f\n",batches[0],(batches[4]+batches[5])/2,batches[8]);
    std::sort(times.begin(),times.end());
    printf("%s samples=%d relL2=%.7g mid=%.7g p50_ms=%.4f p90_ms=%.4f stages_ms=",mode.c_str(),samples,peak,peak_mid,(times[15]+times[16])/2,times[28]);
    for(double s:stage)printf(" %.4f",s);
    puts("");
    for(auto k:kernels) CHECK(clReleaseKernel(k));
    for(auto mem:{w,x,routing,b,prob,ids,mix,mid,out,result}) CHECK(clReleaseMemObject(mem));
    CHECK(clReleaseProgram(program));CHECK(clReleaseCommandQueue(q));CHECK(clReleaseContext(ctx));
    munmap(raw,bytes);
    return peak<0.0001 && peak_mid<0.0001 ? 0 : 1;
}
