// Offline on-policy Qwen4 teacher. No drafter is loaded or executed.
#include "common.h"
#include "ggml.h"
#include "llama.h"
#include "llama-cpp.h"
#include "sampling.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>
namespace {
constexpr int D=2048, K=20, L[1]={39};
struct Header{char magic[8];int32_t layers,hidden,support,vocab;};
struct Row{int32_t task,step,chosen,count;};
static_assert(sizeof(Header)==24 && sizeof(Row)==16);
void need(bool x,const char*m){if(!x)throw std::runtime_error(m);}
void save(std::ofstream&o,llama_context*c,int task,int step,int token,
          const llama_token_data_array*p,int row){
 need(row>=0&&uint32_t(row)<llama_n_batch(c),"feature row outside batch");
 need(p->size>0&&p->size<=K,"support");
 Row r{task,step,token,int32_t(p->size)};
 o.write(reinterpret_cast<char*>(&r),sizeof(r));
 for(size_t j=0;j<p->size;++j){
  o.write(reinterpret_cast<const char*>(&p->data[j].id),4);
  o.write(reinterpret_cast<const char*>(&p->data[j].p),4);
 }
 for(int l:L){
  float*x=llama_get_embeddings_layer_inp(c,l);
  need(x!=nullptr,"missing target feature");
  const float * features=x+size_t(row)*D;
  double norm=0;
  for(int i=0;i<D;++i) norm+=double(features[i])*features[i];
  need(std::isfinite(norm)&&norm>1.e-12,"empty or nonfinite target feature");
  std::vector<ggml_fp16_t> compact(D);
  ggml_fp32_to_fp16_row(features,compact.data(),D);
  o.write(reinterpret_cast<const char*>(compact.data()),D*sizeof(ggml_fp16_t));
 }
 need(o.good(),"trace write");
}
void run(const char*target,const char*prompts,const char*output,int cap,int from,int to,int maxnew){
 std::ifstream in(prompts,std::ios::binary);
 need(in.good()&&cap>=32&&cap<=512&&from>=0&&from<to&&to<=4096&&maxnew>=cap&&maxnew<=512,"range");
 need(!std::ifstream(output,std::ios::binary).good(),"output exists");
 auto mp=llama_model_default_params();mp.n_gpu_layers=0;mp.load_mode=LLAMA_LOAD_MODE_MMAP;
 mp.lazy_mode=LLAMA_LAZY_MODE_ON;mp.use_extra_bufts=false;mp.load_mtp=false;
 llama_model_ptr model(llama_model_load_from_file(target,mp));need(bool(model),"model");
 auto*vocab=llama_model_get_vocab(model.get());
 need(llama_model_n_layer(model.get())==40&&llama_vocab_n_tokens(vocab)==248320,"wrong target");
 auto cp=llama_context_default_params();cp.n_ctx=16384;cp.n_batch=512;cp.n_ubatch=32;
 cp.n_seq_max=1;cp.n_threads=cp.n_threads_batch=6;cp.no_perf=true;
 llama_context_ptr ctx(llama_init_from_model(model.get(),cp));need(bool(ctx),"context");
 for(uint32_t l:L)llama_set_embeddings_layer_inp(ctx.get(),l,true);
 std::ofstream out(output,std::ios::binary);need(out.good(),"create output");
 Header hdr{{'M','C','A','V','3','P','0','3'},1,D,K,248320};
 out.write(reinterpret_cast<char*>(&hdr),sizeof(hdr));
 int32_t count=0;in.read(reinterpret_cast<char*>(&count),4);need(in.good()&&count==to,"prompt count");
 int64_t total=0;
 for(int task=0;task<to;++task){
  int32_t n=0;in.read(reinterpret_cast<char*>(&n),4);need(in.good()&&n>0&&n<=8192,"prompt size");
  std::string text(n,'\0');in.read(text.data(),n);need(in.good()&&text.find("<|")==std::string::npos,"prompt data");
  if(task<from)continue;
  llama_memory_clear(llama_get_memory(ctx.get()),false);
  common_params_sampling p;p.seed=42;p.temp=.6f;p.top_k=20;p.top_p=.9f;p.min_p=0.f;
  p.penalty_repeat=1.05f;p.penalty_last_n=64;
  common_sampler_ptr sampler(common_sampler_init(model.get(),p));need(bool(sampler),"sampler");
  std::string prompt="<|im_start|>system\n你是一个有帮助的助手。<|im_end|>\n<|im_start|>user\n"+
    text+"<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
  auto history=common_tokenize(ctx.get(),prompt,true,true);
  need(history.size()>1&&history.size()<=llama_n_batch(ctx.get())&&history.size()+maxnew+2<16384,"context");
  common_batch batch(ctx.get());
  for(int i=0;i<int(history.size());++i)batch.add(history[i],i,0,i+1==int(history.size()));
  need(llama_process(ctx.get(),LLAMA_PROCESS_TYPE_DECODE,batch.get())==0,"prefill");
  llama_token next=common_sampler_sample(sampler.get(),ctx.get(),-1);
  common_sampler_accept(sampler.get(),next,true);
  int step=0;
  while(step<cap&&step<maxnew){
   auto*distribution=common_sampler_get_candidates(sampler.get(),true);
   // Feature rows are local to the last llama_process batch, including prefill.
   const int rows=step==0?int(history.size()):1;
   save(out,ctx.get(),task,step,next,distribution,rows-1);
   ++step;++total;
   if(llama_vocab_is_eog(vocab,next)||step==cap)break;
   batch.clear();batch.add(next,int(history.size()),0,true);
   need(llama_process(ctx.get(),LLAMA_PROCESS_TYPE_DECODE,batch.get())==0,"decode");
   history.push_back(next);
   next=common_sampler_sample(sampler.get(),ctx.get(),-1);
   common_sampler_accept(sampler.get(),next,true);
  }
  need(step>0,"empty continuation");
  std::cout<<"task="<<task<<" rows="<<step<<" eog="<<(llama_vocab_is_eog(vocab,next)?1:0)<<" total="<<total<<std::endl;
  out.flush();need(out.good(),"flush");
 }
 out.close();need(out.good(),"close");
}
}
int main(int argc,char**argv){
 if(argc!=8)return 2;llama_backend_init();int status=0;
 try{run(argv[1],argv[2],argv[3],std::stoi(argv[4]),std::stoi(argv[5]),std::stoi(argv[6]),std::stoi(argv[7]));}
 catch(const std::exception&e){std::cerr<<e.what()<<std::endl;status=1;}
 llama_backend_free();return status;
}
