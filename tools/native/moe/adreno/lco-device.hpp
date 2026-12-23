#pragma once
#include <CL/cl.h>
#include <CL/cl_ext_qcom.h>
#include <mutex>
#include <vector>
#include "ggml.h"
#include <cstdint>
#include <cstring>

// Private, versioned interface between the experimental OpenCL module and
// llama. The model retains the context. The graph owns no OpenCL handles.
namespace mca::lco {
inline constexpr char api_name[]="mca_lco_opencl_v2";
struct Device {
    cl_context context;
    cl_device_id device;
    cl_platform_id platform;
};
using QueryDevice=Device (*)(ggml_backend_dev_t);
using Dispatch=cl_int (*)(void *,cl_command_queue,cl_mem,size_t,cl_mem,size_t,size_t);
// Only the model owns these handles. A scheduler split can borrow a slot
// for one invocation. No ggml tensor pointers are dereferenced on replay.
struct Resident {
    struct Slot {
        cl_recording_qcom handle=nullptr;
        std::vector<unsigned char> key;
        std::vector<cl_mem> held;
        unsigned attempts=0, hits=0, misses=0, waits=0;
        int experts=0, attention=0;
        bool embedding=false;
    } slots[3];
    std::mutex lock;
    cl_command_queue recorder=nullptr;
    decltype(&::clNewRecordingQCOM) begin=nullptr;
    decltype(&::clEndRecordingQCOM) end=nullptr;
    decltype(&::clReleaseRecordingQCOM) release=nullptr;
    cl_int (*submit)(void *,cl_command_queue,cl_recording_qcom)=nullptr;
    decltype(&::clRetainMemObject) retain_mem=nullptr;
    decltype(&::clReleaseMemObject) release_mem=nullptr;
    Dispatch mirror=nullptr;
    unsigned expert_launches=7;
    void *owner=nullptr;
};
struct Operation {
    uint64_t signature;
    Dispatch dispatch;
    void *object;
    cl_context context;
    Resident *resident;
};
inline constexpr uint64_t signature=0xb2d12ab5e426ac72ULL;
inline constexpr size_t offset=GGML_MAX_OP_PARAMS-sizeof(Operation);
static_assert(offset>=sizeof(ggml_custom_op_t)+2*sizeof(void *),"custom callback overlap");
inline void mark(ggml_tensor *node,Dispatch fn,void *obj,cl_context context,Resident *resident=nullptr) {
    const Operation op={signature,fn,obj,context,resident};
    std::memcpy(reinterpret_cast<char *>(node->op_params)+offset,&op,sizeof(op));
}
inline Operation operation(const ggml_tensor *node) {
    Operation op{};
    std::memcpy(&op,reinterpret_cast<const char *>(node->op_params)+offset,sizeof(op));
    return op;
}
} // namespace mca::lco
