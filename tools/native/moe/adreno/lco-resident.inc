// Included after the OpenCL tensor layout and custom-op checks.
namespace mca::lco {
class DecodeCapture final {
    Resident *owner=nullptr;
    Resident::Slot *slot=nullptr;
    std::unique_lock<std::mutex> lock;
    Mirror mirror;
    cl_recording_qcom pending=nullptr;
    int experts=0, attention=0;
    bool embedding=false;
    std::vector<unsigned char> key;
    std::vector<cl_mem> bindings;

    template<typename T> void append(const T &value) {
        const auto *p=reinterpret_cast<const unsigned char *>(&value);
        key.insert(key.end(),p,p+sizeof(value));
    }
    void binding(const ggml_tensor *t) {
        append(t->type);
        append(t->ne);
        append(t->nb);
        append(t->buffer);
        append(t->extra);
        append(t->data);
        append(t->view_offs);
        // Quantized weight layouts have separate planes. Their descriptors
        // belong to this same immutable model for the lifetime of the cache.
        if(t->extra && !ggml_is_quantized(t->type)) {
            const auto *extra=static_cast<const ggml_tensor_extra_cl *>(t->extra);
            bindings.push_back(extra->data_device);
            append(extra->data_device);
            append(extra->offset);
        }
    }
    static bool computes(const ggml_tensor *n) {
        return (n->flags & GGML_TENSOR_FLAG_COMPUTE) && !ggml_is_empty(n) &&
            n->op!=GGML_OP_NONE && n->op!=GGML_OP_RESHAPE && n->op!=GGML_OP_VIEW &&
            n->op!=GGML_OP_TRANSPOSE && n->op!=GGML_OP_PERMUTE;
    }
    bool eligible(ggml_backend_t backend,const ggml_cgraph *graph) {
        if(current || g_ggml_backend_opencl_devices.size()!=1) return false;
        for(int i=0;i<graph->n_nodes;i++) {
            auto *n=graph->nodes[i];
            if(!computes(n)) continue;
            if(n->op==GGML_OP_FLASH_ATTN_EXT) {
                if(n->src[0]->ne[1]!=1) return false;
                ++attention;
            }
            if(n->op!=GGML_OP_CUSTOM) continue;
            if(n->ne[1]!=1 || !mca_lco_supported(backend->device,n)) return false;
            auto op=operation(n);
            if(!op.resident || (owner && owner!=op.resident)) return false;
            owner=op.resident;
            if(n->src[0]->type==GGML_TYPE_I32) embedding=true;
            else ++experts;
        }
        return owner && experts>0;
    }
public:
    enum Action { normal, replayed, failed };
    Action start(ggml_backend_t backend,const ggml_cgraph *graph,cl_command_queue q) {
        if(!eligible(backend,graph)) return normal;
        lock=std::unique_lock<std::mutex>(owner->lock,std::try_to_lock);
        if(!lock.owns_lock()) return normal;
        slot=&owner->slots[embedding ? 0 : (experts>1 ? 1 : 2)];
        if(!slot->handle && slot->misses>=8) return normal;
        append(q);
        append(graph->n_nodes);
        for(int i=0;i<graph->n_nodes;i++) {
            auto *n=graph->nodes[i];
            append(n->op);
            append(n->flags);
            if(!computes(n)) continue;
            append(n->op_params);
            binding(n);
            int sources=0;
            for(auto *src:n->src) {
                if(!src) break;
                binding(src);
                ++sources;
            }
            append(sources);
        }
        if(slot->handle && slot->key==key) {
            const auto rc=owner->submit(owner->owner,q,slot->handle);
            if(rc!=CL_SUCCESS) {
                GGML_LOG_ERROR("MCA CL LES: resident submit failed rc=%d\n",rc);
                return failed;
            }
            ++slot->hits;
            slot->misses=0;
            if(slot->hits==1 || slot->hits%128==0)
                GGML_LOG_INFO("MCA CL LES: resident hits=%u attention=%d experts=%d embed=%d\n",
                              slot->hits,attention,experts,int(embedding));
            return replayed;
        }
        if(slot->misses>=8) return normal;
        ++slot->misses;
        ++slot->attempts;
        mirror.owner=owner;
        for(auto mem:bindings) mirror.hold(mem);
        if(mirror.status!=CL_SUCCESS) return normal;
        cl_int rc=CL_SUCCESS;
        pending=owner->begin(owner->recorder,&rc);
        if(rc!=CL_SUCCESS || !pending) {
            GGML_LOG_WARN("MCA CL LES: resident begin failed rc=%d\n",rc);
            return normal;
        }
        mirror.recorder=owner->recorder;
        mirror.queue=q;
        current=&mirror;
        return normal;
    }
    void custom(const Operation &op,cl_mem src,size_t from,cl_mem dst,size_t to,bool lookup) {
        if(!pending || mirror.status) return;
        auto fn=lookup ? op.dispatch : owner->mirror;
        mirror.status=fn(op.object,mirror.recorder,src,from,dst,to,1);
        mirror.launches+=lookup ? 1 : owner->expert_launches;
    }
    void complete() {
        if(!pending) return;
        current=nullptr;
        auto rc=owner->end(pending);
        slot->waits+=mirror.waits;
        GGML_LOG_INFO("MCA CL LES: capture attention=%d experts=%d embed=%d kernels=%u status=%d end=%d\n",
                      attention,experts,int(embedding),mirror.launches,mirror.status,rc);
        if(!rc && !mirror.status && mirror.launches) {
            if(slot->handle) owner->release(slot->handle);
            slot->held.swap(mirror.held);
            slot->attention=attention;
            slot->experts=experts;
            slot->embedding=embedding;
            slot->handle=pending;
            slot->key.swap(key);
        } else owner->release(pending);
        pending=nullptr;
    }
    ~DecodeCapture() {
        if(pending) {
            current=nullptr;
            owner->end(pending);
            owner->release(pending);
        }
        for(auto mem:mirror.held) owner->release_mem(mem);
    }
};
} // namespace mca::lco
