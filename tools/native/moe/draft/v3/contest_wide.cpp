// Offline host benchmark. All variants share sampler, prefix and rollback.
#include "common.h"
#include "llama.h"
#include "llama-cpp.h"
#include "sampling.h"
#include "speculative.h"
#include "renewal_reference_wide.hpp"
#include "prefix_reference.hpp"
#include <chrono>
#include <csignal>
#include <iostream>
#include <iomanip>
#include <numeric>
#include <string>

namespace {
using namespace independent;
using Clock=std::chrono::steady_clock;
using Support=std::vector<llama_token_data>;
using Proposals=std::vector<Support>;
constexpr int layers[]={20,24,28,32,36};
volatile std::sig_atomic_t stop_flag=0;
void handle_stop(int) { stop_flag=1; }
bool aborted(void *) { return stop_flag!=0; }
void check_stop() { need(!stop_flag,"cancelled"); }

double seconds(Clock::time_point start) {
    return std::chrono::duration<double>(Clock::now()-start).count();
}

Array read_features(llama_context *ctx, int row, int count) {
    need(row>=0 && row<count && count<=int(llama_n_batch(ctx)), "invalid feature position");
    Array x;
    x.reserve(Renewal::features);
    for (auto l : layers) {
        auto *p=llama_get_embeddings_layer_inp(ctx,l);
        need(p!=nullptr,"missing feature");
        p+=size_t(row)*2048;
        double norm=0;
        for (int i=0;i<2048;++i) norm+=double(p[i])*p[i];
        need(norm>1.e-12 && std::isfinite(norm),"bad layer input");
        x.insert(x.end(),p,p+2048);
    }
    return x;
}

void validate(const llama_tokens &draft,const Proposals &q,int width) {
    need(int(draft.size())==width && q.size()==draft.size(),"incomplete proposal");
    for (int j=0;j<width;++j) {
        const auto &a=q[j];
        need(!a.empty() && a.size()<=Renewal::max_rows + Prefix::lookback,"bad support size");
        double mass=0.;
        bool present=false;
        static thread_local std::vector<uint8_t> seen(Renewal::vocab);
        for (auto &x : a) {
            need(x.id>=0 && x.id<Renewal::vocab && !seen[x.id],"bad ID");
            seen[x.id]=1;
            need(std::isfinite(x.p) && x.p>=0 && x.p<=1,"bad probability");
            mass+=x.p;
            present|=x.id==draft[j] && x.p>0;
        }
        for (auto &x : a) seen[x.id]=0;
        need(present && std::abs(mass-1.0)<1.e-5,"invalid probability mass");
    }
}

int draw(const Support &q,std::mt19937 &rng) {
    const double r=std::generate_canonical<double,53>(rng);
    double sum=0;
    int last=-1;
    for (const auto &x:q) {
        if (x.p<=0) continue;
        last=x.id;
        if (r<(sum+=x.p)) return last;
    }
    need(last>=0 && std::abs(sum-1.)<1.e-5,"empty draw");
    return last;
}

void propose(Renewal &model,const Array &features,int width,int anchor,float temp,
             std::mt19937 &rng,llama_tokens &draft,Proposals &q) {
    model.begin(features);
    for (int step=0;step<width;++step) {
        check_stop();
        auto y=model.step(step==0?anchor:draft.back());
        const float mx=*std::max_element(y.begin(),y.end());
        double mass=0;
        q.emplace_back();
        auto &row=q.back();
        row.reserve(y.size());
        for (size_t i=0;i<y.size();++i) {
            float prob=std::exp((y[i]-mx)/temp);
            mass+=prob;
            row.push_back({model.global[i],y[i],prob});
        }
        for (auto &x:row) x.p=float(x.p/mass);
        draft.push_back(draw(row,rng));
    }
}

common_params_sampling settings(uint32_t seed) {
    common_params_sampling p;
    p.seed=seed;
    p.temp=.6f;
    p.top_k=20;
    p.top_p=.9f;
    p.min_p=0.f;
    p.penalty_repeat=1.05f;
    p.penalty_last_n=64;
    return p;
}

struct Experiment {
    std::string kind;
    int width,limit;
    uint32_t seed;
    llama_model_ptr target,reference;
    llama_context_ptr ctx,aux;
    std::unique_ptr<Renewal> renewal;
    std::unique_ptr<Prefix> prefix;

    Experiment(const std::string &name,const char *file,const char *draft,int w,int n,uint32_t s)
        : kind(name),width(w),limit(n),seed(s) {
        need((kind=="gru" || kind=="prefix" || kind=="dflash2" || kind=="mtp" || kind=="target") &&
             width>=0 && width<=7 && (width==0)==(kind=="target") &&
             limit>=2 && limit<=8192 && seed!=LLAMA_DEFAULT_SEED,"configuration");
        if (kind=="gru") renewal=std::make_unique<Renewal>(draft);
        if (kind=="prefix") {
            need(width<=Prefix::width,"prefix width");
            prefix=std::make_unique<Prefix>(draft);
        }
        auto mp=llama_model_default_params();
        mp.n_gpu_layers=0;
        mp.load_mode=LLAMA_LOAD_MODE_MMAP;
        mp.lazy_mode=LLAMA_LAZY_MODE_ON;
        mp.use_extra_bufts=false;
        mp.load_mtp=kind=="mtp";
        target.reset(llama_model_load_from_file(file,mp));
        need(target && llama_model_n_layer(target.get())==40 &&
             llama_vocab_n_tokens(llama_model_get_vocab(target.get()))==Renewal::vocab,"wrong target");
        auto cp=llama_context_default_params();
        cp.n_ctx=16384;
        cp.n_batch=512;
        cp.n_ubatch=32;
        cp.n_threads=cp.n_threads_batch=6;
        cp.no_perf=true;
        cp.type_k=cp.type_v=GGML_TYPE_F16;
        cp.n_seq_max=1;
        cp.n_rs_seq=cp.n_outputs_max=width+1;
        ctx.reset(llama_init_from_model(target.get(),cp));
        need(bool(ctx) && llama_n_rs_seq(ctx.get())>=uint32_t(width),"rollback capacity");
        llama_set_abort_callback(ctx.get(),aborted,nullptr);
        if (renewal || prefix) for (int l : layers) llama_set_embeddings_layer_inp(ctx.get(),l,true);
        if (kind=="dflash2" || kind=="mtp") {
            cp.ctx_other=ctx.get();
            cp.n_rs_seq=0;
            if (kind=="dflash2") {
                reference.reset(llama_model_load_from_file(draft,mp));
                need(reference && llama_model_dflash_variant(reference.get())==LLAMA_DFLASH_VARIANT_DFLASH2 &&
                     llama_model_dflash_selector_top_k(reference.get())==16,"wrong reference");
            } else cp.ctx_type=LLAMA_CONTEXT_TYPE_MTP;
            aux.reset(llama_init_from_model(reference?reference.get():target.get(),cp));
            need(bool(aux),"draft context failed");
            llama_set_abort_callback(aux.get(),aborted,nullptr);
        }
    }

    common_speculative_ptr engine() {
        if (!aux) return {};
        common_params_speculative spec{};
        spec.types={reference?COMMON_SPECULATIVE_TYPE_DRAFT_DFLASH2:COMMON_SPECULATIVE_TYPE_DRAFT_MTP};
        spec.draft.ctx_tgt=ctx.get();
        spec.draft.ctx_dft=aux.get();
        spec.draft.n_max=width;
        spec.draft.p_min=0.f;
        spec.draft.n_min=0;
        spec.draft.backend_sampling=false;
        spec.draft.probabilistic=true;
        common_speculative_ptr result(common_speculative_init(spec,1));
        need(bool(result),"engine initialization");
        return result;
    }

    void run(int task,const std::string &question,std::ostream &out,int cancel_after) {
        auto start=Clock::now();
        auto *vocab=llama_model_get_vocab(target.get());
        llama_memory_clear(llama_get_memory(ctx.get()),false);
        if (prefix) prefix->reset();
        if (aux) llama_memory_clear(llama_get_memory(aux.get()),false);
        auto driver=engine();
        auto cfg=settings(seed);
        common_sampler_ptr sampler(common_sampler_init(target.get(),cfg));
        need(bool(sampler),"target sampler");
        std::mt19937 rng(seed^0x85ebca6bu);
        std::string prompt="<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n"+
          question+"<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        auto history=common_tokenize(ctx.get(),prompt,true,true);
        int n_prompt=int(history.size());
        need(n_prompt>1 && n_prompt+limit+width<16384,"prompt too long");
        common_batch batch(ctx.get());
        Array features;
        for (int i=0;i<n_prompt;++i) {
            check_stop();
            batch.add(history[i],i,0,i+1==n_prompt);
            if (batch.size()==32 || i+1==n_prompt) {
                need(llama_process(ctx.get(),LLAMA_PROCESS_TYPE_DECODE,batch.get())==0,"prefill");
                if (driver) need(common_speculative_process(driver.get(),batch),"draft prefill");
                if ((renewal || prefix) && i+1==n_prompt) features=read_features(ctx.get(),batch.size()-1,batch.size());
                batch.clear();
            }
        }
        if (driver) common_speculative_begin(driver.get(),0,history);
        auto pending=common_sampler_sample(sampler.get(),ctx.get(),-1);
        common_sampler_accept(sampler.get(),pending,true);
        const auto first=Clock::now();
        const double ttft=seconds(start);
        llama_tokens output;
        bool eog=llama_vocab_is_eog(vocab,pending);
        if (!eog) output.push_back(pending);
        int count=0,accepted_total=0,drafted=0,partial=0,full=0,rollbacks=0;
        double propose_s=0,verify_s=0,inject_s=0,sample_s=0;
        std::vector<int> histogram(width+1);
        while (!eog && int(output.size())<limit) {
            if (cancel_after>=0 && count==cancel_after) stop_flag=1;
            check_stop();
            const int w=std::min(width,limit-int(output.size())-1);
            const int base=int(history.size());
            need(base==n_prompt+int(output.size())-1,"anchor drift");
            llama_tokens draft;
            Proposals q;
            auto phase=Clock::now();
            if (w && driver) {
                auto &params=common_speculative_get_draft_params(driver.get(),0);
                params={true,w,base,pending,&history,&draft,&q,cfg.temp,cfg.seed};
                struct Clear {
                    common_speculative_draft_params &params;
                    ~Clear(){params={};}
                } guard{params};
                common_speculative_draft(driver.get());
                need(llama_memory_seq_rm(llama_get_memory(aux.get()),0,base,-1),"draft rewind failed");
            } else if (w && renewal) {
                propose(*renewal,features,w,pending,cfg.temp,rng,draft,q);
            } else if (w && prefix) {
                prefix->append(features,pending);
                for (int step=0;step<w;++step) {
                    check_stop();
                    auto distribution=prefix->step(step ? draft.back() : pending,cfg.temp);
                    q.emplace_back();
                    auto &row=q.back();
                    row.reserve(distribution.size());
                    for (const auto &pair:distribution) {
                        row.push_back({pair.first,0.f,pair.second});
                    }
                    draft.push_back(draw(row,rng));
                }
            }
            validate(draft,q,w);
            propose_s+=seconds(phase);
            check_stop();
            phase=Clock::now();
            batch.clear();
            batch.add(pending,base,0,true);
            for (int i=0;i<w;++i) batch.add(draft[i],base+1+i,0,true);
            need(llama_process(ctx.get(),LLAMA_PROCESS_TYPE_DECODE,batch.get())==0,"target decode");
            llama_synchronize(ctx.get());
            verify_s+=seconds(phase);
            check_stop();
            phase=Clock::now();
            if (driver) need(common_speculative_process(driver.get(),batch),"draft synchronize");
            inject_s+=seconds(phase);
            phase=Clock::now();
            std::vector<int> idx(w+1);
            std::iota(idx.begin(),idx.end(),0);
            const auto tokens=common_sampler_sample_and_accept_n_rejection(sampler.get(),ctx.get(),idx,draft,q);
            need(!tokens.empty() && int(tokens.size())<=w+1,"verification result");
            const auto stop=std::find_if(tokens.begin(),tokens.end(),[&](int id){return llama_vocab_is_eog(vocab,id);});
            eog=stop!=tokens.end();
            int accepted=std::min(int(stop-tokens.begin()),int(tokens.size())-1);
            if (driver && w) common_speculative_accept(driver.get(),0,accepted);
            for (int i=0;i<accepted;++i) need(draft[i]==tokens[i],"accepted prefix differs");
            check_stop();
            if (prefix) {
                // Confirmed proposal j follows verifier row j. Rejected rows must
                // never be eligible for future retrieval.
                const auto commit=Clock::now();
                for (int j=0;j<accepted;++j) {
                    prefix->append(read_features(ctx.get(),j,batch.size()),tokens[j]);
                }
                const double elapsed=seconds(commit);
                inject_s+=elapsed;
                sample_s-=elapsed;
            }
            if (renewal || prefix) features=read_features(ctx.get(),accepted,batch.size());
            history.push_back(pending);
            history.insert(history.end(),tokens.begin(),tokens.begin()+accepted);
            output.insert(output.end(),tokens.begin(),stop);
            pending=tokens[accepted];
            const int keep=base+1+accepted;
            need(llama_memory_seq_rm(llama_get_memory(ctx.get()),0,keep,-1),"target rollback");
            if (aux) need(llama_memory_seq_rm(llama_get_memory(aux.get()),0,keep,-1),"draft rollback");
            need(int(history.size())==keep && llama_memory_seq_pos_max(llama_get_memory(ctx.get()),0)==keep-1,
                 "target cache position drift");
            sample_s+=seconds(phase);
            ++count;
            ++histogram[accepted];
            accepted_total+=accepted;
            drafted+=w;
            full+=(w>0 && accepted==w);
            partial+=w<width;
            rollbacks+=accepted<w;
        }
        const double decode=seconds(first);
        const double total=seconds(start);
        need(int(output.size())==1+count+accepted_total-int(eog) && (eog || int(output.size())==limit),
            "delivered token count");
        out<<std::setprecision(10)<<"{\"task\":"<<task<<",\"kind\":\""<<kind<<"\",\"seed\":"<<seed
           <<",\"limit\":"<<limit<<",\"width\":"<<width<<",\"prompt\":"<<n_prompt<<",\"generated\":"<<output.size()
           <<",\"rounds\":"<<count<<",\"accepted\":"<<accepted_total<<",\"drafted\":"<<drafted
           <<",\"eog\":"<<int(eog)<<",\"partial\":"<<partial<<",\"full\":"<<full<<",\"rollback\":"<<rollbacks
           <<",\"ttft\":"<<ttft<<",\"decode\":"<<decode<<",\"total\":"<<total
           <<",\"propose\":"<<propose_s<<",\"target\":"<<verify_s<<",\"injection\":"<<inject_s
           <<",\"sampling_and_rollback\":"<<sample_s<<",\"hist\":[";
        for (int i=0;i<=width;++i) out<<(i?",":"")<<histogram[i];
        out<<"],\"tokens\":[";
        for (size_t i=0;i<output.size();++i) out<<(i?",":"")<<output[i];
        out<<"]}"<<std::endl;
        need(out.good(),"result write");
        std::cout<<"task="<<task<<" rounds="<<count<<" accepted="<<accepted_total<<" emitted="<<output.size()
                 <<" total_s="<<total<<" decode_s="<<decode<<std::endl;
    }
};

void main_run(char **argv) {
    // kind target draft fixture result width cap seed begin end cancelAfter
    std::ifstream in(argv[4],std::ios::binary);
    need(in.good() && !std::ifstream(argv[5],std::ios::binary).good(),"input/output");
    int32_t tasks;
    in.read(reinterpret_cast<char *>(&tasks),4);
    int from=std::stoi(argv[9]),to=std::stoi(argv[10]),cancel=std::stoi(argv[11]);
    need(in.good() && tasks>=1 && tasks<=4096 && from>=0 && from<to && to<=tasks,"task range");
    std::vector<std::string> questions;
    for (int i=0;i<tasks;++i) {
        int32_t n;
        in.read(reinterpret_cast<char *>(&n),4);
        need(in.good() && n>0 && n<=8192,"question length");
        std::string s(n,'\0');
        in.read(s.data(),n);
        need(in.good() && s.find("<|")==std::string::npos,"invalid question");
        questions.push_back(s);
    }
    need(in.peek()==EOF,"extra input");
    Experiment test(argv[1],argv[2],argv[3],std::stoi(argv[6]),std::stoi(argv[7]),std::stoul(argv[8]));
    std::ofstream out(argv[5],std::ios::binary);
    need(out.good(),"cannot create output");
    for (int i=from;i<to;++i) test.run(i,questions[i],out,cancel);
    out.close();
    need(out.good(),"result close");
}
}

int main(int argc,char **argv) {
    if (argc!=12) return 2;
    std::signal(SIGINT,handle_stop);
    llama_backend_init();
    int status=0;
    try { main_run(argv); }
    catch (const std::exception &e) {
        std::cerr<<e.what()<<std::endl;
        status=stop_flag?130:1;
    }
    llama_backend_free();
    return status;
}
