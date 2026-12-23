// Standalone greedy verifier. Each request clears both contexts.
#include "llama.h"
#include "htp_tree.h"
#include "htp_mlp.h"
#include "fence_policy.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

void history_begin(void);
void history_accept(int n);
int history_copy(const int *output,int count,int width,int vocab,int *tokens);

static bool code_start(struct llama_context *ctx,int token) {
    char text[128];
    int n=llama_token_to_piece(llama_model_get_vocab(llama_get_model(ctx)),token,text,sizeof(text),0,false);
    if(n<3 || n>sizeof(text)) return false;
    for(int i=0;i+2<n;i++) if(!memcmp(text+i,"```",3)) return true;
    return false;
}

static bool scan_piece(struct llama_context *ctx,FencePolicy *policy,int token) {
    char piece[1024];
    int n=llama_token_to_piece(llama_model_get_vocab(llama_get_model(ctx)),token,piece,sizeof(piece),0,false);
    if(n<0 || n>sizeof(piece)) return false;
    fence_bytes(policy,piece,n);
    return true;
}

// An optimization hint for this isolated 128-token prompt harness only.
// A missed hint leaves the entire response on normal greedy decoding.
static bool code_hint(struct llama_context *ctx,const int *prompt,int n) {
    char text[8192];
    size_t used=0;
    const struct llama_vocab *vocab=llama_model_get_vocab(llama_get_model(ctx));
    for(int i=0;i<n;i++) {
        int size=llama_token_to_piece(vocab,prompt[i],text+used,sizeof(text)-1-used,0,false);
        if(size<0 || size>sizeof(text)-1-used) return false;
        for(int j=0;j<size;j++) {
            char *c=text+used+j;
            if(*c>='A' && *c<='Z') *c+='a'-'A';
        }
        used+=size;
    }
    text[used]=0;
    const char *hints[]={"代码","编程","函数","脚本","code block","python","javascript",
                         "html","typescript","c++","rust","sql","```","~~~"};
    for(size_t i=0;i<sizeof(hints)/sizeof(hints[0]);i++)
        if(strstr(text,hints[i])) return true;
    return false;
}

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC,&t);
    return t.tv_sec+t.tv_nsec*1e-9;
}

typedef struct {
    struct llama_context *target,*draft;
    struct llama_batch_ext *batch,*target_batch;
    const int32_t *layers;
    int mask;
    bool device;
    bool trace,retry,structural;
    FILE *teacher,*taps,*forced,*hidden;
    Mlp *mlp;
    Calibration calibration[WIDTH-1];
    float threshold;
    int checks;
    float features[128][5*DIM];
} Session;

// Record the state before consuming the pending token. The next decision
// is the label, never part of the input. No draft or batched verification.
static int save_taps(Session *s,int row) {
    const int layers[]={22,43};
    for(int k=0;k<2;k++) {
        const float *x=llama_get_embeddings_layer_inp(s->target,layers[k]);
        if(!x || fwrite(x+row*DIM,sizeof(float),DIM,s->taps)!=DIM) return 0;
    }
    return 1;
}

static int inject(Session *s,int pos,int n,const int *path) {
    llama_batch_ext_clear(s->batch);
    if(!s->device) for(int k=0;k<5;k++) {
        const float *x=llama_get_embeddings_layer_inp(s->target,s->layers[k]);
        if(!x) return 0;
        for(int i=0;i<n;i++) memcpy(s->features[i]+k*DIM,x+(path?path[i]:i)*DIM,DIM*sizeof(float));
    }
    for(int i=0;i<n;i++) {
        llama_pos p=pos+i;
        int id=s->device?llama_batch_ext_add_embd_row(s->batch,0,path?path[i]:i):
            llama_batch_ext_add_embd(s->batch,0,(struct llama_embd){s->features[i],1,5*DIM});
        if(id!=i || !llama_batch_ext_set_pos(s->batch,i,&p)) return 0;
    }
    return llama_process(s->draft,LLAMA_PROCESS_TYPE_DECODE,s->batch)==0;
}

static const float *predict(Session *s,int pos,int token,int width) {
    llama_batch_ext_clear(s->batch);
    for(int i=0;i<width;i++) {
        llama_pos p=pos+i;
        int id=llama_batch_ext_add_token(s->batch,0,i?s->mask:token);
        if(s->hidden && !llama_batch_ext_set_output_logits(s->batch,i,true)) return NULL;
        if(id!=i || !llama_batch_ext_set_pos(s->batch,i,&p)) return NULL;
    }
    if(s->hidden) llama_set_embeddings(s->draft,true);
    if(llama_process(s->draft,LLAMA_PROCESS_TYPE_DECODE,s->batch)) return NULL;
    if(s->hidden) {
        const float *h=llama_get_embeddings(s->draft);
        if(!h || width!=WIDTH || fwrite(h+DIM,sizeof(float),7*DIM,s->hidden)!=7*DIM) return NULL;
        llama_set_embeddings(s->draft,false);
    }
    return llama_get_embeddings_nextn(s->draft);
}

static int greedy(struct llama_context *ctx,int i,float *margin) {
    const float *x=llama_get_logits_ith(ctx,i);
    if(!x) return -1;
    int best=0;
    float second=-INFINITY;
    for(int j=0;j<VOCAB;j++) {
        if(!isfinite(x[j])) return -1;
        if(j && x[j]>x[best]) {
            second=x[best];
            best=j;
        } else if(j && x[j]>second) second=x[j];
    }
    if(margin) *margin=x[best]-second;
    return best;
}

static bool boundary(struct llama_context *ctx,int token) {
    char piece[128];
    int size=llama_token_to_piece(llama_model_get_vocab(llama_get_model(ctx)),
                                  token,piece,sizeof(piece),0,false);
    return size>0 && size<=sizeof(piece) &&
           (piece[size-1]=='\n' || piece[size-1]=='`');
}

static int verify(Session *s,Node *nodes,int n,int pos,int *path,int *out,int remaining) {
    llama_memory_t kv=llama_get_memory(s->target);
    int leaves=branches(nodes,n);
    for(int j=1;j<leaves;j++) llama_memory_seq_cp(kv,0,j,0,pos);
    struct llama_batch_ext *b=s->target_batch;
    llama_batch_ext_clear(b);
    for(int i=0;i<n;i++) {
        llama_pos location=pos+nodes[i].depth;
        if(llama_batch_ext_add_token(b,nodes[i].branches[0],nodes[i].token)!=i) return -1;
        for(int j=1;j<nodes[i].count;j++)
            if(!llama_batch_ext_add_seq(b,i,nodes[i].branches[j])) return -1;
        if(!llama_batch_ext_set_pos(b,i,&location) || !llama_batch_ext_set_output_logits(b,i,true)) return -1;
    }
    if(llama_process(s->target,LLAMA_PROCESS_TYPE_DECODE,b)) return -1;
    int accepted=0,row=0;
    while(row>=0 && accepted<remaining) {
        float margin;
        int next=greedy(s->target,row,&margin);
        if(next<0) return -1;
        if(s->trace) fprintf(stderr,"GAP %d %d %d %d %.6f\n",pos+accepted,n,row,next,margin);
        if(n>1 && margin<=s->threshold &&
           (!s->structural || margin<=0.35f || boundary(s->target,nodes[row].token))) {
            // Do not publish this decision. Retain only the unambiguous prefix.
            // If even the root is uncertain, discard the entire speculative KV.
            s->retry=true;
            s->checks++;
            if(!accepted) {
                llama_memory_seq_keep(kv,0);
                if(!llama_memory_seq_rm(kv,0,pos,-1) ||
                   llama_memory_seq_pos_max(kv,0)!=pos-1) return -1;
                return 0;
            }
            break;
        }
        path[accepted]=row;
        out[accepted++]=next;
        if(next==EOS) break;
        row=child(nodes,n,row,next);
    }
    int chosen=nodes[path[accepted-1]].branches[0];
    llama_memory_seq_keep(kv,chosen);
    if(chosen) {
        llama_memory_seq_cp(kv,chosen,0,0,pos+accepted);
        llama_memory_seq_keep(kv,0);
    }
    if(!llama_memory_seq_rm(kv,0,pos+accepted,-1) ||
       llama_memory_seq_pos_max(kv,0)!=pos+accepted-1) return -1;
    return accepted;
}

static bool trim_pair(Session *s,int pos) {
    llama_memory_t target=llama_get_memory(s->target);
    llama_memory_t draft=llama_get_memory(s->draft);
    return llama_memory_seq_rm(target,0,pos,-1) &&
           llama_memory_seq_rm(draft,0,pos,-1) &&
           llama_memory_seq_pos_max(target,0)==pos-1 &&
           llama_memory_seq_pos_max(draft,0)==pos-1;
}

static int run(Session *s,const char *mode) {
    int prompt[128],output[1024],n,limit;
    while(scanf("%d",&n)==1) {
        if(scanf("%d",&limit)!=1 || n<1 || n>128 || limit<2 || n+limit>1016) return 4;
        for(int i=0;i<n;i++) if(scanf("%d",prompt+i)!=1 || prompt[i]<0 || prompt[i]>=VOCAB) return 5;
        const double start=now();
        llama_memory_clear(llama_get_memory(s->target),true);
        if(s->draft) llama_memory_clear(llama_get_memory(s->draft),true);
        llama_batch_ext_clear(s->target_batch);
        for(int i=0;i<n;i++) {
            if(llama_batch_ext_add_token(s->target_batch,0,prompt[i])!=i ||
               !llama_batch_ext_set_pos(s->target_batch,i,&i) ||
               !llama_batch_ext_set_output_logits(s->target_batch,i,i==n-1)) return 6;
        }
        if(llama_process(s->target,LLAMA_PROCESS_TYPE_DECODE,s->target_batch)) return 6;
        output[0]=greedy(s->target,-1,NULL);
        s->retry=false;
        s->checks=0;
        if(output[0]<0) return 7;
        int reference[1024],length=0;
        if(s->forced) {
            if(fscanf(s->forced,"%d",&length)!=1 || length<2 || length>limit) return 22;
            for(int i=0;i<length;i++)
                if(fscanf(s->forced,"%d",reference+i)!=1 || reference[i]<0 || reference[i]>=VOCAB ||
                   (reference[i]==EOS && i!=length-1)) return 22;
            if(length<limit && reference[length-1]!=EOS) return 22;
            printf("FORCED %d\n",length);
        }
        double first=now(),draft=0,verify_time=0;
        int count=1,rounds=0,split=0,proposals=0;
        int feature_row=n-1, proposed=0, accepted=0;
        const bool dynamic=!strcmp(mode,"dynamic");
        const bool local=dynamic || !strcmp(mode,"local");
        int width=!strcmp(mode,"compact")?4:WIDTH,narrow=0;
        const bool anchored=local || !strcmp(mode,"anchor");
        int resume=anchored?2*WIDTH:1;
        const bool safe=!strcmp(mode,"safe") || anchored;
        const bool automatic=!strcmp(mode,"auto");
        const bool adaptive=!strcmp(mode,"adaptive") || (!strcmp(mode,"routed") &&
            (code_start(s->target,output[0]) || code_hint(s->target,prompt,n)));
        FencePolicy policy={0};
        if(adaptive && !scan_piece(s->target,&policy,output[0])) return 15;
        bool active=adaptive?drafting(&policy):s->draft && strcmp(mode,"routed") &&
            (!(automatic || safe) || code_start(s->target,output[0]));
        int replayed=0;
        int copies=0,history_hits=0;
        history_begin();
        if((active || adaptive) && !inject(s,0,n,NULL)) return 8;
        while(s->forced ? count<length : count<limit && output[count-1]!=EOS) {
            if(s->taps && !save_taps(s,count==1?n-1:0)) return 21;
            int pos=n+count-1;
            Node nodes[WIDTH]={0};
            int path[WIDTH],size=1;
            double t=now();
            nodes[0].token=output[count-1];
            if(s->forced) nodes[0].token=reference[count-1];
            nodes[0].parent=-1;
            int copy[7];
            bool single=s->retry || count<resume;
            s->retry=false;
            int copied=!single && (automatic || (adaptive && active))?
                history_copy(output,count,limit-count>7?7:limit-count-1,VOCAB,copy):0;
            if(s->mlp && !single && count+1<limit) {
                const float *a=llama_get_embeddings_layer_inp(s->target,22);
                const float *b=llama_get_embeddings_layer_inp(s->target,43);
                if(!a || !b) return 23;
                float confidence[MLP_D];
                int len=mlp_guess(s->mlp,a+feature_row*DIM,b+feature_row*DIM,
                                  output[count-1],copy,confidence);
                if(len<0) return 23;
                if(!strcmp(mode,"gated") && (len<2 || confidence[0]<0.8f || confidence[1]<0.5f)) len=0;
                if(len>=limit-count) len=limit-count-1;
                for(int j=1;j<=len;j++)
                    nodes[j]=(Node){.parent=j-1,.depth=j,.token=copy[j-1]};
                size=len+1;
                proposed+=len;
                proposals+=len>0;
            } else if(copied) {
                copies++;
                size=copied+1;
                for(int j=1;j<size;j++)
                    nodes[j]=(Node){.parent=j-1,.depth=j,.token=copy[j-1]};
            } else if(!single && active && count+1<limit) {
                if(llama_memory_seq_pos_max(llama_get_memory(s->draft),0)!=pos-1) return 16;
                int budget=limit-count<width?limit-count:width;
                const float *x=predict(s,pos,output[count-1],width);
                if(!x) return 9;
                size=propose(nodes,output[count-1],x,budget,!strcmp(mode,"line"),
                             s->calibration[0].scale>0?s->calibration:NULL);
                if(size<1) return 10;
                // Save only the selector lattice. Always advance the teacher
                // with one greedy row so discarded branches never affect labels.
                if(s->teacher) {
                    for(int d=1;d<WIDTH;d++)
                        if(fwrite(x+d*DIM,sizeof(float),K+K*K,s->teacher)!=K+K*K) return 19;
                    nodes[0]=(Node){.token=output[count-1],.parent=-1};
                    size=1;
                }
                if(dynamic && width<WIDTH) narrow++;
                proposals++;
            }
            draft+=now()-t;
            t=now();
            int got=verify(s,nodes,size,pos,path,output+count,limit-count);
            if(got<0 || (!got && !s->retry)) return 11;
            if(s->mlp) {
                if(!got) return 23;
                feature_row=path[got-1];
                accepted+=got-1;
            }
            if(dynamic && size>1) width=next_width(width,got,proposals,s->checks);
            if(local && s->retry) {
                // Rebuild both contexts through the uncertain decision.
                // The next repair may not revisit this interval.
                int start_count=repair_start(count,got,resume);
                if(!trim_pair(s,n+start_count-1)) return 18;
                replayed+=count+got-start_count;
                resume=count+got+1;
                count=start_count;
                // Early repairs leave little useful speculative work. Drop
                // the draft for this request when no speculative prefix survived.
                if(start_count==2*WIDTH) {
                    active=false;
                    llama_memory_clear(llama_get_memory(s->draft),true);
                }
                s->retry=false;
                verify_time+=now()-t;
                continue;
            }
            // This isolated probe buffers all output. On uncertainty roll back
            // all speculative rows, including earlier KV, before publishing.
            if(safe && s->retry) {
                if(!llama_memory_seq_rm(llama_get_memory(s->target),0,n,-1) ||
                   llama_memory_seq_pos_max(llama_get_memory(s->target),0)!=n-1) return 17;
                llama_memory_clear(llama_get_memory(s->draft),true);
                active=s->retry=false;
                replayed=count+got-1;
                count=1;
                verify_time+=now()-t;
                continue;
            }
            if(!got) {
                if(copied) history_accept(0);
                verify_time+=now()-t;
                if(!llama_memory_seq_rm(llama_get_memory(s->draft),0,pos,-1)) return 12;
                continue;
            }
            if(copied) {
                history_accept(got-1);
                history_hits+=got-1;
            }
            split+=nodes[0].count>1;
            count+=got;
            rounds++;
            verify_time+=now()-t;
            if(automatic && rounds>=3 && count-1<3*rounds) active=false;
            if(adaptive) {
                if(active && !copied && size>1) observe_window(&policy,got);
                if(!active) advance_plain(&policy);
                for(int i=count-got;i<count;i++)
                    if(!scan_piece(s->target,&policy,output[i])) return 15;
                active=drafting(&policy);
            }
            if((active || adaptive) && count<limit && output[count-1]!=EOS) {
                t=now();
                if(!llama_memory_seq_rm(llama_get_memory(s->draft),0,pos,-1) || !inject(s,pos,got,path)) return 12;
                draft+=now()-t;
            }
        }
        double end=now();
        if(s->mlp) printf("MLP %d %d\n",proposed,accepted);
        if(dynamic) printf("NARROW %d\n",narrow);
        if(safe) printf("REPLAY %d\n",replayed);
        printf("RECHECK %.4f %d\n",s->threshold,s->checks);
        if(adaptive) printf("FENCE %d %d %d %d\n",policy.entered,policy.exited,policy.pauses,policy.retries);
        printf("HISTORY %d %d\n",copies,history_hits);
        printf("STATS %s %d %d %d %.6f %.6f\n",mode,rounds,proposals,split,draft,verify_time);
        printf("%s %d %.9f %.9f",s->forced?"REPLAY_LOGITS":"NBHTP",n,first-start,end-first);
        for(int i=0;i<count;i++) printf(" %d",output[i]);
        puts("");
        fflush(stdout);
    }
    return feof(stdin)?0:13;
}

int main(int argc,char **argv) {
    if(argc!=4 || (strcmp(argv[3],"plain") && strcmp(argv[3],"line") &&
                   strcmp(argv[3],"tree") && strcmp(argv[3],"auto") && strcmp(argv[3],"adaptive") &&
                   strcmp(argv[3],"routed") && strcmp(argv[3],"safe") && strcmp(argv[3],"anchor") &&
                   strcmp(argv[3],"local") && strcmp(argv[3],"dynamic") &&
                   strcmp(argv[3],"teacher") && strcmp(argv[3],"pair") && strcmp(argv[3],"calibrated") &&
                   strcmp(argv[3],"compact") && strcmp(argv[3],"taps") &&
                   strcmp(argv[3],"replay") && strcmp(argv[3],"mlp") &&
                   strcmp(argv[3],"gated"))) return 1;
    llama_backend_init();
    if(!ggml_backend_load("./libmca_ggml-cpu-android_armv8.2_1.so") ||
       !ggml_backend_load("./libggml-hexagon-mca.so")) return 2;
    ggml_backend_dev_t devices[]={ggml_backend_dev_by_name("HTP0"),NULL};
    if(!devices[0]) return 3;
    struct llama_model_params mp=llama_model_default_params();
    mp.devices=devices;
    mp.n_gpu_layers=99;
    mp.split_mode=LLAMA_SPLIT_MODE_NONE;
    struct llama_model *main=llama_model_load_from_file(argv[1],mp),*aux=NULL;
    static Session s;
    if(!strcmp(argv[3],"calibrated") || !strcmp(argv[3],"compact")) {
        FILE *f=fopen("calibration.txt","r");
        int valid=f!=NULL;
        for(int i=0;valid && i<WIDTH-1;i++) {
            Calibration *c=&s.calibration[i];
            valid=fscanf(f,"%f%f",&c->scale,&c->penalty)==2 &&
                  c->scale>=0.25f && c->scale<=3 && c->penalty>=0 && c->penalty<=16;
        }
        if(f) {
            if(fscanf(f," %*c")!=EOF || ferror(f)) valid=0;
            fclose(f);
        }
        if(!valid) {
            if(main) llama_model_free(main);
            llama_backend_free();
            return 20;
        }
    }
    s.trace=getenv("NB_TRACE_GAPS")!=NULL;
    s.threshold=(!strcmp(argv[3],"safe") || !strcmp(argv[3],"anchor"))?0.35f:-1;
    s.structural=(!strcmp(argv[3],"local") || !strcmp(argv[3],"dynamic")) && !getenv("NB_RECHECK");
    if(s.structural) s.threshold=0.60f;
    const char *threshold=getenv("NB_RECHECK");
    if(threshold) {
        char *tail;
        s.threshold=strtof(threshold,&tail);
        if(tail==threshold || *tail || !isfinite(s.threshold) || s.threshold<0) {
            if(main) llama_model_free(main);
            llama_backend_free();
            return 1;
        }
    }
    int rc=14;
    if(!main || llama_model_n_layer(main)!=44 || llama_vocab_n_tokens(llama_model_get_vocab(main))!=VOCAB) goto done;
    fprintf(stderr,"NBHTP layers=44 vocabulary=166144\n");
    struct llama_context_params cp=llama_context_default_params();
    cp.n_ctx=1024;
    cp.n_batch=cp.n_ubatch=128;
    cp.n_threads=cp.n_threads_batch=4;
    cp.n_seq_max=WIDTH;
    cp.kv_unified=true;
    cp.flash_attn_type=LLAMA_FLASH_ATTN_TYPE_ENABLED;
    s.target=llama_init_from_model(main,cp);
    if(!s.target) goto done;
    s.target_batch=llama_batch_ext_init(s.target);
    if(!s.target_batch) goto done;
    if(!strcmp(argv[3],"mlp") || !strcmp(argv[3],"gated")) {
        if(llama_model_n_embd(main)!=DIM || getenv("NB_RECHECK")) goto done;
        s.mlp=malloc(sizeof(Mlp));
        if(!s.mlp || !mlp_load(s.mlp,argv[2])) goto done;
        llama_set_embeddings_layer_inp(s.target,22,true);
        llama_set_embeddings_layer_inp(s.target,43,true);
    } else if(!strcmp(argv[3],"taps") || !strcmp(argv[3],"replay")) {
        if(llama_model_n_embd(main)!=DIM) goto done;
        llama_set_embeddings_layer_inp(s.target,22,true);
        llama_set_embeddings_layer_inp(s.target,43,true);
        if(!strcmp(argv[3],"replay")) {
            s.forced=fopen("reference.in","r");
            if(!s.forced) goto done;
        }
        s.taps=fopen("taps.f32","wbx");
        if(!s.taps) goto done;
    } else if(strcmp(argv[3],"plain")) {
        mp.no_host=true;
        mp.use_extra_bufts=false;
        aux=llama_model_load_from_file(argv[2],mp);
        if(!aux || llama_model_dflash_selector_top_k(aux)!=K || llama_model_target_layer_ids_n(aux)!=5 ||
           llama_model_n_embd(aux)!=DIM || llama_model_n_embd(main)!=DIM) goto done;
        s.mask=llama_vocab_mask(llama_model_get_vocab(aux));
        s.layers=llama_model_target_layer_ids(aux);
        cp.ctx_other=s.target;
        cp.n_seq_max=1;
        cp.n_outputs_max=8;
        if(!strcmp(argv[3],"pair")) cp.pooling_type=LLAMA_POOLING_TYPE_NONE;
        s.draft=llama_init_from_model(aux,cp);
        if(!s.draft) goto done;
        for(int i=0;i<5;i++) llama_set_embeddings_layer_inp(s.target,s.layers[i],true);
        llama_set_embeddings_layer_inp_dev(s.target,true);
        s.device=llama_supports_embd_row(s.draft);
        if(!s.device) llama_set_embeddings_layer_inp_dev(s.target,false);
        fprintf(stderr,"NB draft device features=%d\n",s.device);
        llama_set_embeddings_nextn(s.draft,true,false);
        llama_set_causal_attn(s.draft,false);
        s.batch=llama_batch_ext_init(s.draft);
        if(!s.batch) goto done;
    }
    if(!strcmp(argv[3],"pair")) {
        s.hidden=fopen("hidden.f32","wbx");
        if(!s.hidden) goto done;
    }
    if(!strcmp(argv[3],"teacher") || s.hidden) {
        s.teacher=fopen("selector.f32","wbx");
        if(!s.teacher) goto done;
    }
    rc=run(&s,argv[3]);
    if(s.forced && (fscanf(s.forced," %*c")!=EOF || ferror(s.forced))) rc=22;
    if(s.taps && fclose(s.taps)!=0) rc=21;
    if(s.teacher && fclose(s.teacher)!=0) rc=19;
done:
    if(s.hidden && fclose(s.hidden)) rc=19;
    free(s.mlp);
    if(s.forced) fclose(s.forced);
    if(s.target_batch) llama_batch_ext_free(s.target_batch);
    if(s.batch) llama_batch_ext_free(s.batch);
    if(s.draft) llama_free(s.draft);
    if(s.target) llama_free(s.target);
    if(aux) llama_model_free(aux);
    if(main) llama_model_free(main);
    llama_backend_free();
    return rc;
}
