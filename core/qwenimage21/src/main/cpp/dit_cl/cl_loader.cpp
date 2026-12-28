#include "cl_loader.h"

#include <cstdio>
#include <cstring>
#include <dlfcn.h>

namespace qi21 {

#define LOAD_CL_SYM(name)                                                       \
    do {                                                                        \
        name = reinterpret_cast<decltype(name)>(dlsym(lib, #name));             \
        if (!name) {                                                            \
            fprintf(stderr, "[ClApi] missing symbol: %s\n", #name);             \
            return false;                                                       \
        }                                                                       \
    } while (0)

bool ClApi::load() {
    if (lib) return true;
#if defined(__APPLE__)
    const char* paths[] = {
        "/System/Library/Frameworks/OpenCL.framework/OpenCL",
    };
#else
    const char* paths[] = {
        "/vendor/lib64/libOpenCL.so",
        "/system/vendor/lib64/libOpenCL.so",
        "/system/lib64/libOpenCL.so",
        "libOpenCL.so",
        "libOpenCL.so.1",
        "/vendor/lib64/egl/libGLES_mali.so",
        "/system/vendor/lib64/egl/libGLES_mali.so",
        "libGLES_mali.so",
    };
#endif
    for (const char* p : paths) {
        lib = dlopen(p, RTLD_NOW | RTLD_LOCAL);
        if (lib) break;
    }
    if (!lib) {
        fprintf(stderr, "[ClApi] failed to dlopen libOpenCL: %s\n", dlerror());
        return false;
    }

    LOAD_CL_SYM(clGetPlatformIDs);
    LOAD_CL_SYM(clGetDeviceIDs);
    LOAD_CL_SYM(clGetDeviceInfo);
    LOAD_CL_SYM(clCreateContext);
    LOAD_CL_SYM(clReleaseContext);
    LOAD_CL_SYM(clCreateCommandQueue);
    LOAD_CL_SYM(clReleaseCommandQueue);
    LOAD_CL_SYM(clCreateBuffer);
    LOAD_CL_SYM(clCreateSubBuffer);
    LOAD_CL_SYM(clReleaseMemObject);
    LOAD_CL_SYM(clCreateProgramWithSource);
    LOAD_CL_SYM(clBuildProgram);
    LOAD_CL_SYM(clGetProgramBuildInfo);
    LOAD_CL_SYM(clReleaseProgram);
    LOAD_CL_SYM(clCreateKernel);
    LOAD_CL_SYM(clReleaseKernel);
    LOAD_CL_SYM(clSetKernelArg);
    LOAD_CL_SYM(clEnqueueNDRangeKernel);
    LOAD_CL_SYM(clEnqueueReadBuffer);
    LOAD_CL_SYM(clEnqueueWriteBuffer);
    LOAD_CL_SYM(clEnqueueMapBuffer);
    LOAD_CL_SYM(clEnqueueUnmapMemObject);
    LOAD_CL_SYM(clEnqueueCopyBuffer);
    LOAD_CL_SYM(clFlush);
    LOAD_CL_SYM(clFinish);
    LOAD_CL_SYM(clWaitForEvents);
    LOAD_CL_SYM(clReleaseEvent);
    return true;
}

void ClApi::unload() {
    if (lib) {
        dlclose(lib);
        lib = nullptr;
    }
}

bool ClEnv::init(bool verbose) {
    if (!api.load()) return false;

    cl_uint nplat = 0;
    if (api.clGetPlatformIDs(0, nullptr, &nplat) != CL_SUCCESS || nplat == 0) {
        fprintf(stderr, "[ClEnv] no OpenCL platforms found\n");
        return false;
    }
    cl_platform_id plats[8];
    if (nplat > 8) nplat = 8;
    api.clGetPlatformIDs(nplat, plats, nullptr);

    for (cl_uint i = 0; i < nplat; ++i) {
        cl_uint ndev = 0;
        if (api.clGetDeviceIDs(plats[i], CL_DEVICE_TYPE_GPU, 1, &device, &ndev) == CL_SUCCESS && ndev > 0) {
            platform = plats[i];
            break;
        }
    }
    if (!device) {
        fprintf(stderr, "[ClEnv] no OpenCL GPU device found\n");
        return false;
    }

    char buf[1024] = {};
    api.clGetDeviceInfo(device, CL_DEVICE_NAME, sizeof(buf), buf, nullptr);
    device_name = buf;
    memset(buf, 0, sizeof(buf));
    api.clGetDeviceInfo(device, CL_DEVICE_VERSION, sizeof(buf), buf, nullptr);
    device_version = buf;
    api.clGetDeviceInfo(device, CL_DEVICE_MAX_COMPUTE_UNITS, sizeof(compute_units), &compute_units, nullptr);
    api.clGetDeviceInfo(device, CL_DEVICE_GLOBAL_MEM_SIZE, sizeof(global_mem_bytes), &global_mem_bytes, nullptr);
    api.clGetDeviceInfo(device, CL_DEVICE_LOCAL_MEM_SIZE, sizeof(local_mem_bytes), &local_mem_bytes, nullptr);
    api.clGetDeviceInfo(device, CL_DEVICE_MEM_BASE_ADDR_ALIGN, sizeof(mem_base_addr_align), &mem_base_addr_align, nullptr);

    size_t ext_len = 0;
    api.clGetDeviceInfo(device, CL_DEVICE_EXTENSIONS, 0, nullptr, &ext_len);
    std::string exts(ext_len, '\0');
    api.clGetDeviceInfo(device, CL_DEVICE_EXTENSIONS, ext_len, exts.data(), nullptr);
    has_fp16 = exts.find("cl_khr_fp16") != std::string::npos;
    has_subgroups = exts.find("cl_khr_subgroups") != std::string::npos;

    cl_int err = CL_SUCCESS;
    context = api.clCreateContext(nullptr, 1, &device, nullptr, nullptr, &err);
    if (err != CL_SUCCESS || !context) {
        fprintf(stderr, "[ClEnv] clCreateContext failed: %d\n", err);
        return false;
    }
    queue = api.clCreateCommandQueue(context, device, 0, &err);
    if (err != CL_SUCCESS || !queue) {
        fprintf(stderr, "[ClEnv] clCreateCommandQueue failed: %d\n", err);
        return false;
    }
    io_queue = api.clCreateCommandQueue(context, device, 0, &err);
    if (err != CL_SUCCESS || !io_queue) {
        fprintf(stderr, "[ClEnv] clCreateCommandQueue(io) failed: %d\n", err);
        return false;
    }

    if (verbose) {
        printf("[ClEnv] GPU: %s (%s)\n", device_name.c_str(), device_version.c_str());
        printf("[ClEnv] CUs=%u, GlobalMem=%.1f MiB, LocalMem=%u KiB, fp16=%d, subgroups=%d\n",
               compute_units, global_mem_bytes / 1048576.0, (unsigned)(local_mem_bytes / 1024),
               has_fp16 ? 1 : 0, has_subgroups ? 1 : 0);
    }
    return true;
}

void ClEnv::destroy() {
    if (io_queue) { api.clReleaseCommandQueue(io_queue); io_queue = nullptr; }
    if (queue) { api.clReleaseCommandQueue(queue); queue = nullptr; }
    if (context) { api.clReleaseContext(context); context = nullptr; }
    device = nullptr;
    platform = nullptr;
}

}  // namespace qi21
