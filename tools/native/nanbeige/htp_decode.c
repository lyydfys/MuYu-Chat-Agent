// Isolated Nanbeige timing harness. Input is repeated (prompt length, budget, IDs).
#include "llama.h"
#include <math.h>
#include <stdio.h>
#include <time.h>

static double now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec + ts.tv_nsec * 1e-9;
}

static int run(struct llama_context *ctx, const struct llama_vocab *vocab) {
    const int size=llama_vocab_n_tokens(vocab);
    llama_token prompt[1024], output[1024];
    int n,limit;
    while (scanf("%d",&n)==1) {
        if (scanf("%d",&limit)!=1 || n<1 || n>1024 || limit<2 || limit>1024 ||
            n+limit>llama_n_ctx(ctx)) return 4;
        for(int i=0;i<n;i++)
            if (scanf("%d",&prompt[i])!=1 || prompt[i]<0 || prompt[i]>=size) return 5;
        const double start=now();
        llama_memory_clear(llama_get_memory(ctx),true);
        double first=0;
        int count=0;
        while(count<limit) {
            struct llama_batch batch=count?llama_batch_get_one(output+count-1,1):llama_batch_get_one(prompt,n);
            if(llama_decode(ctx,batch)) return 6;
            const float *scores=llama_get_logits_ith(ctx,-1);
            if (!scores) return 7;
            int best=0;
            for(int i=0;i<size;i++) {
                if(!isfinite(scores[i])) return 8;
                if(scores[i]>scores[best]) best=i;
            }
            output[count++]=best;
            if(count==1) first=now();
            if(best==166101) break;
        }
        double end=now();
        printf("NBHTP %d %.9f %.9f",n,first-start,end-first);
        for(int i=0;i<count;i++) printf(" %d",output[i]);
        puts("");
        fflush(stdout);
    }
    return feof(stdin)?0:9;
}

int main(int argc,char **argv) {
    if(argc!=2) return 1;
    llama_backend_init();
    ggml_backend_dev_t devices[]={ggml_backend_dev_by_name("HTP0"),NULL};
    if(!devices[0]) return 2;
    struct llama_model_params mp=llama_model_default_params();
    mp.devices=devices;
    mp.n_gpu_layers=99;
    struct llama_model *model=llama_model_load_from_file(argv[1],mp);
    int result=3;
    if(model) {
        struct llama_context_params cp=llama_context_default_params();
        cp.n_ctx=1024;
        cp.n_threads=cp.n_threads_batch=4;
        cp.flash_attn_type=LLAMA_FLASH_ATTN_TYPE_ENABLED;
        const struct llama_vocab *v=llama_model_get_vocab(model);
        fprintf(stderr,"NBHTP layers=%d vocabulary=%d\n",llama_model_n_layer(model),llama_vocab_n_tokens(v));
        if(llama_model_n_layer(model)==44 && llama_vocab_n_tokens(v)==166144) {
            struct llama_context *ctx=llama_init_from_model(model,cp);
            if(ctx) {
                result=run(ctx,v);
                llama_free(ctx);
            }
        }
        llama_model_free(model);
    }
    llama_backend_free();
    return result;
}
