#pragma once
#include "lco-device.hpp"

namespace mca::lco {
// Mirror commands while executing the reference path once. Only a complete,
// in-order kernel stream is eligible for replay. Borrowed for a single
// graph_compute invocation, never used as a cache or a resource owner.
struct Mirror {
    cl_command_queue recorder=nullptr;
    cl_command_queue queue=nullptr;
    unsigned launches=0, waits=0;
    std::vector<cl_mem> held;
    Resident *owner=nullptr;

    // A kernel may bind a short-lived image or FA workspace. Keep it
    // alive until this recording is evicted, even after ggml drops it.
    void hold(cl_mem mem) {
        if(!mem || status!=CL_SUCCESS) return;
        for(auto h:held) if(h==mem) return;
        if(held.size()>=2048) { reject(); return; }
        held.push_back(mem);
        status=owner->retain_mem(mem);
        if(status!=CL_SUCCESS) held.pop_back();
    }
    cl_int status=CL_SUCCESS;

    void reject() {
        if(status==CL_SUCCESS) status=CL_INVALID_OPERATION;
    }
};
inline thread_local Mirror *current=nullptr;

inline cl_int forward(cl_command_queue queue,cl_kernel kernel,cl_uint dims,
                      const size_t *offset,const size_t *global,const size_t *local,
                      cl_uint waits,const cl_event *deps,cl_event *done) {
    const auto rc=clEnqueueNDRangeKernel(queue,kernel,dims,offset,global,local,waits,deps,done);
    auto *m=current;
    if(m && m->status==CL_SUCCESS) {
        if(rc || waits || deps || done || queue!=m->queue) m->reject();
        else {
            m->status=clEnqueueNDRangeKernel(m->recorder,kernel,dims,offset,global,local,0,nullptr,nullptr);
            ++m->launches;
        }
    }
    return rc;
}
inline cl_int release_after_capture(cl_mem mem) {
    if(current) current->hold(mem);
    return clReleaseMemObject(mem);
}
inline void note_wait() {
    if(current) ++current->waits;
}
inline void reject_non_kernel() {
    if(current) current->reject();
}
} // namespace mca::lco

// Restricted to this translation unit in the lab target. Never elide a
// transfer, host read or event when the driver only records kernels.
#define clReleaseMemObject(mem) mca::lco::release_after_capture(mem)
#define clFinish(...) (mca::lco::note_wait(),clFinish(__VA_ARGS__))
#define clWaitForEvents(...) (mca::lco::note_wait(),clWaitForEvents(__VA_ARGS__))
#define clEnqueueNDRangeKernel(...) mca::lco::forward(__VA_ARGS__)
#define MCA_CL_UNRECORDED(fn,...) (mca::lco::reject_non_kernel(),fn(__VA_ARGS__))
#define clEnqueueCopyBuffer(...) MCA_CL_UNRECORDED(clEnqueueCopyBuffer,__VA_ARGS__)
#define clEnqueueFillBuffer(...) MCA_CL_UNRECORDED(clEnqueueFillBuffer,__VA_ARGS__)
#define clEnqueueMapBuffer(...) MCA_CL_UNRECORDED(clEnqueueMapBuffer,__VA_ARGS__)
#define clEnqueueUnmapMemObject(...) MCA_CL_UNRECORDED(clEnqueueUnmapMemObject,__VA_ARGS__)
#define clEnqueueWriteBuffer(...) MCA_CL_UNRECORDED(clEnqueueWriteBuffer,__VA_ARGS__)
#define clEnqueueReadBuffer(...) MCA_CL_UNRECORDED(clEnqueueReadBuffer,__VA_ARGS__)
#define clEnqueueBarrierWithWaitList(...) MCA_CL_UNRECORDED(clEnqueueBarrierWithWaitList,__VA_ARGS__)
#define clEnqueueMarkerWithWaitList(...) MCA_CL_UNRECORDED(clEnqueueMarkerWithWaitList,__VA_ARGS__)
