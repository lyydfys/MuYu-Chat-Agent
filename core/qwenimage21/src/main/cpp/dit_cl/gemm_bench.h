#pragma once

#include <string>

namespace qi21 {

struct GemmBenchResult {
    bool opencl_ok = false;
    bool vulkan_ok = false;
    std::string opencl_device;
    std::string vulkan_device;
    double opencl_ms = 0.0;
    double opencl_gflops = 0.0;
    double vulkan_ms = 0.0;
    double vulkan_gflops = 0.0;
    double cosine_sim = 0.0;
    std::string summary;
};

// Runs identical W4A16 GEMM (M=1024, N=12288, K=4096) on both OpenCL and Vulkan
// and returns timing, GFLOPS, GPU device name, and numerical parity.
GemmBenchResult runGemmMicroBenchmark();

}  // namespace qi21
