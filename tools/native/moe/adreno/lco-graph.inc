// Included inside Runtime. Queue ownership stays with ggml; retain only
// while commands using our shared model scratch might still be outstanding.
    void switch_queue(cl_command_queue next) {
        if(active_queue==next) return;
        if(active_queue) {
            check(clFinish(active_queue));
            ++switches;
            clReleaseCommandQueue(active_queue);
            active_queue=nullptr;
        }
        if(next) check(clRetainCommandQueue(next));
        active_queue=next;
    }
    static cl_int submit_graph(void *owner,cl_command_queue q,cl_recording_qcom handle) {
        auto &rt=*static_cast<Runtime *>(owner);
        std::lock_guard<std::mutex> guard(rt.mutex);
        try {
            rt.switch_queue(q);
            return rt.replay(q,handle,0,nullptr,0,nullptr,0,nullptr,0,nullptr,0,nullptr,nullptr);
        } catch(const std::exception &) { return CL_INVALID_OPERATION; }
    }
    void copy_row(cl_mem src,cl_ulong from,cl_mem dst,cl_ulong to) {
        check(clSetKernelArg(transfer,0,sizeof(src),&src));
        check(clSetKernelArg(transfer,1,sizeof(from),&from));
        check(clSetKernelArg(transfer,2,sizeof(dst),&dst));
        check(clSetKernelArg(transfer,3,sizeof(to),&to));
        size_t global=512,local=64;
        check(clEnqueueNDRangeKernel(recorder,transfer,1,nullptr,&global,&local,0,nullptr,nullptr));
    }
    static cl_int mirror_graph(void *object,cl_command_queue q,cl_mem src,size_t from,
                               cl_mem dst,size_t to,size_t count) {
        if(count!=1 || (from|to)%4) return CL_INVALID_VALUE;
        auto &l=*static_cast<Layer *>(object);
        auto &rt=*l.owner;
        std::lock_guard<std::mutex> guard(rt.mutex);
        if(q!=rt.recorder) return CL_INVALID_COMMAND_QUEUE;
        try {
            rt.copy_row(src,from,rt.x,0);
            rt.bind_layer(l);
            rt.dispatch(q);
            rt.copy_row(rt.result,0,dst,to);
            return CL_SUCCESS;
        } catch(const std::exception &) { return CL_INVALID_OPERATION; }
    }
    static cl_int device_ffn(void *object,cl_command_queue q,cl_mem src,size_t src_offset,
                             cl_mem dst,size_t dst_offset,size_t count) {
        auto &l=*static_cast<Layer *>(object);
        auto &rt=*l.owner;
        std::lock_guard<std::mutex> guard(rt.mutex);
        if(!q || !src || !dst || !count || count>max_batch) return CL_INVALID_VALUE;
        try {
            rt.switch_queue(q);
            const bool bulk=count>1 && (rt.tuning & batched);
            if(bulk || !l.recording) rt.bind_layer(l);
            if(bulk) {
                check(rt.clEnqueueCopyBuffer(q,src,rt.x,src_offset,0,count*8192,0,nullptr,nullptr));
                rt.dispatch(q,count);
                check(rt.clEnqueueCopyBuffer(q,rt.result,dst,0,dst_offset,count*8192,0,nullptr,nullptr));
                ++rt.bulk_calls;
                rt.bulk_rows+=count;
            } else for(size_t i=0;i<count;i++) {
                check(rt.clEnqueueCopyBuffer(q,src,rt.x,src_offset+i*8192,0,8192,0,nullptr,nullptr));
                if(l.recording) {
                    check(rt.replay(q,l.recording,0,nullptr,0,nullptr,0,nullptr,0,nullptr,0,nullptr,nullptr));
                    ++rt.replays;
                } else rt.dispatch(q);
                check(rt.clEnqueueCopyBuffer(q,rt.result,dst,0,dst_offset+i*8192,8192,0,nullptr,nullptr));
            }
            ++rt.device_calls;
            rt.device_rows+=count;
            if(rt.device_calls==1 || rt.device_calls%1024==0)
                LLAMA_LOG_INFO("MCA CL LES: direct=%llu rows=%llu embeddings=%llu\n",
                    (unsigned long long)rt.device_calls,(unsigned long long)rt.device_rows,
                    (unsigned long long)rt.lookups);
            return CL_SUCCESS;
        } catch(const std::exception &e) {
            rt.clFinish(q);
            LLAMA_LOG_WARN("MCA CL LES: device graph error %s\n",e.what());
            return CL_INVALID_OPERATION;
        }
    }
    void init_lookup(const ggml_tensor *tokens) {
        if(!tokens || !tokens->buffer || !tokens->data || tokens->type!=GGML_TYPE_Q4_K ||
           tokens->ne[0]!=2048 || tokens->ne[1]!=130560 || !ggml_is_matrix(tokens) ||
           !ggml_is_contiguous(tokens) || !ggml_backend_buffer_is_host(tokens->buffer)) return;
        try {
            cl_int rc;
            embedding_kernel=clCreateKernel(program,"token_q4",&rc);
            check(rc);
            embedding_weights=buffer(ggml_nbytes(tokens),tokens->data);
            embedding=tokens;
        } catch(const std::exception &e) {
            LLAMA_LOG_WARN("MCA CL LES: CPU token lookup after %s\n",e.what());
        }
    }
    static cl_int device_lookup(void *object,cl_command_queue q,cl_mem src,size_t src_offset,
                               cl_mem dst,size_t dst_offset,size_t count) {
        auto &rt=*static_cast<Runtime *>(object);
        std::lock_guard<std::mutex> guard(rt.mutex);
        if(!q || !src || !dst || !count || count>SIZE_MAX/2048) return CL_INVALID_VALUE;
        try {
            if(q!=rt.recorder) rt.switch_queue(q);
            const cl_ulong from=src_offset,to=dst_offset;
            auto k=rt.embedding_kernel;
            check(rt.clSetKernelArg(k,0,sizeof(cl_mem),&rt.embedding_weights));
            check(rt.clSetKernelArg(k,1,sizeof(cl_mem),&src));
            check(rt.clSetKernelArg(k,2,sizeof(from),&from));
            check(rt.clSetKernelArg(k,3,sizeof(cl_mem),&dst));
            check(rt.clSetKernelArg(k,4,sizeof(to),&to));
            size_t global=count*2048,local=64;
            check(rt.clEnqueueNDRangeKernel(q,k,1,nullptr,&global,&local,0,nullptr,nullptr));
            if(q!=rt.recorder) ++rt.lookups;
            return CL_SUCCESS;
        } catch(const std::exception &e) {
            if(q!=rt.recorder) rt.clFinish(q);
            LLAMA_LOG_WARN("MCA CL LES: token lookup error %s\n",e.what());
            return CL_INVALID_OPERATION;
        }
    }
    static void cpu_lookup(ggml_tensor *dst,int ith,int,void *object) {
        if(ith) return;
        const auto *w=static_cast<Runtime *>(object)->embedding;
        const auto *tokens=static_cast<const int32_t *>(dst->src[0]->data);
        auto *output=static_cast<float *>(dst->data);
        for(int64_t i=0;i<dst->ne[1];i++) {
            GGML_ASSERT(tokens[i]>=0 && tokens[i]<w->ne[1]);
            ggml_get_type_traits(w->type)->to_float(static_cast<const uint8_t *>(w->data)+tokens[i]*w->nb[1],
                                                    output+2048*i,2048);
        }
    }
