#ifndef MCA_SD_OPENCL_COMPAT_H
#define MCA_SD_OPENCL_COMPAT_H

#ifndef CL_TARGET_OPENCL_VERSION
#define CL_TARGET_OPENCL_VERSION 220
#endif

#include <CL/cl.h>

#ifndef CL_VERSION_3_0
typedef cl_ulong cl_properties;
typedef cl_properties cl_mem_properties;
#ifdef __cplusplus
extern "C" {
#endif
extern CL_API_ENTRY cl_mem CL_API_CALL clCreateBufferWithProperties(
        cl_context context,
        const cl_mem_properties *properties,
        cl_mem_flags flags,
        size_t size,
        void *host_ptr,
        cl_int *errcode_ret);
#ifdef __cplusplus
}
#endif
#endif

#endif // MCA_SD_OPENCL_COMPAT_H
