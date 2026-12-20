#include <cassert>
#include <cstdio>
#include <vector>
#include <filesystem>
#include <algorithm>
#include <cstring>
#include <dirent.h>
#define XXH_INLINE_ALL
#include "moe_tile_reader.hpp"
namespace fs=std::filesystem;
using namespace mca::llama;
using Pool=MoeTransferPool;
using L=MoeTileLayout;
static void pack(const void *layout, void *dst, const void *src, size_t bytes) {
    assert(layout && bytes==L::stride);
    memset(dst,*static_cast<const unsigned char*>(src),bytes);
}
int main(int argc, char**argv) {
    assert(argc==2);
    char name[256];
    snprintf(name,sizeof(name),"%s/mca-test-XXXXXX",argv[1]);
    assert(mkdtemp(name));
    const std::string path=std::string(name)+"/model";
    std::vector<unsigned char> keys(L::parts*L::experts);
    for(size_t i=0;i<keys.size();++i) keys[i]=static_cast<unsigned char>(i+1);
    Pool pool(5);
    auto source=[&](unsigned l,unsigned e,unsigned ip, Pool::Segment &job) {
        assert(!l && e<256 && ip<3);
        job={nullptr,&keys[3*e+ip],L::stride,&keys,pack};
        return true;
    };
    {
        MoeTileReader failed;
        assert(!failed.build_wave(path,pool,source,0));
        int seen=0;
        assert(!failed.build_wave(path,pool,[&](auto l,auto e,auto ip,auto &job) {
            return ++seen<49 && source(l,e,ip,job);
        },1));
        assert(!failed.covers(0) && fs::is_empty(name));
        printf("rejected incomplete source after %d callbacks\n",seen);
        assert(seen==49);
    }
    {
        MoeTileReader wave;
        assert(wave.build_wave(path,pool,source,1));
        assert(wave.covers(0) && !wave.covers(1) && fs::is_empty(name));
        constexpr size_t n=8;
        std::vector<unsigned char> out(n*3*L::stride);
        for(size_t k=0;k<L::experts;k+=n){
            Pool::Segment jobs[3*n]{};
            assert(wave.begin(0));
            for(size_t i=0;i<3*n;++i) {
                unsigned e=(k+i%n)*137%256;
                source(0,e,i/n,jobs[i]);
                jobs[i].dst=out.data()+i*L::stride;
                assert(wave.assign(jobs[i],0,e,i/n));
            }
            auto ticket=pool.begin();
            assert(ticket.publish(jobs,n,true));
            ticket.wait();
            for(auto &job:jobs){
                auto *b=static_cast<uint8_t*>(job.dst);
                auto expected=*static_cast<const unsigned char*>(job.src);
                assert(std::all_of(b,b+job.bytes,[=](uint8_t x){return x==expected;}));
            }
        }
        assert(!wave.faults() && wave.grouped()==256 && wave.direct().calls()==257);
        assert(wave.bytes()==L::stride*768);
        printf("%llu grouped reads, %llu bytes exact\n",(unsigned long long)wave.grouped(),(unsigned long long)wave.bytes());
        int fd=-1;
        for(auto &e:fs::directory_iterator("/proc/self/fd")){
            const auto link=fs::read_symlink(e.path()).string();
            if(link.find(path+".wave-")==0){
                int f=std::stoi(e.path().filename());
                if((fcntl(f,F_GETFL)&O_ACCMODE)==O_RDWR)fd=f;
            }
        }
        assert(fd>=0);
        uint8_t corrupt=9;
        assert(pwrite(fd,&corrupt,1,L::header_bytes)==1 && !fdatasync(fd));
        Pool::Segment job{};
        source(0,0,0,job);
        job.dst=out.data();
        assert(wave.assign(job,0,0,0));
        pool.submit(&job,1);
        assert(wave.faults()==1 && out[0]==1 && !wave.begin(0));
        assert(!wave.covers(0));
        printf("corrupt read rejected, source fallback and invalidation passed\n");
    }
    assert(fs::is_empty(name));
    assert(rmdir(name)==0);
    for(auto &e:fs::directory_iterator("/proc/self/fd"))
        assert(fs::read_symlink(e.path()).string().find(path+".wave-")!=0);
    puts("no descriptors retained");
}
