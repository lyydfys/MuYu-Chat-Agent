cmake_minimum_required(VERSION 3.22)
project(qwenimage21_jni LANGUAGES C CXX)

# Standalone reproducibility target for the pinned JNI bridge + native
# OpenCL/Vulkan/Hexagon-HTP layer-streaming DMD2 2-step DiT engine. The Qwen MNN
# binary is imported from this directory and must be loaded in an isolated
# Android process before the JNI library (see README-MCA.md).
get_filename_component(MCA_ROOT "${CMAKE_CURRENT_LIST_DIR}/../.." ABSOLUTE)
set(QWEN21_MNN "${CMAKE_CURRENT_LIST_DIR}/arm64-v8a/libmca_qwenimage21_mnn.so")
set(QWEN21_CPP "${MCA_ROOT}/core/qwenimage21/src/main/cpp")

if(NOT EXISTS "${QWEN21_MNN}")
    message(FATAL_ERROR "Missing pinned Qwen MNN runtime: ${QWEN21_MNN}")
endif()

add_library(mca_qwenimage21_mnn SHARED IMPORTED GLOBAL)
set_target_properties(mca_qwenimage21_mnn PROPERTIES
    IMPORTED_LOCATION "${QWEN21_MNN}"
    IMPORTED_SONAME "libmca_qwenimage21_mnn.so"
    IMPORTED_NO_SONAME FALSE
)

add_library(qwenimage21_jni SHARED
    "${QWEN21_CPP}/qwenimage21_jni.cpp"
    "${QWEN21_CPP}/dit_cl/cl_loader.cpp"
    "${QWEN21_CPP}/dit_cl/ring_streamer.cpp"
    "${QWEN21_CPP}/dit_cl/dit_engine.cpp"
    "${QWEN21_CPP}/dit_cl/vk_loader.cpp"
    "${QWEN21_CPP}/dit_cl/vk_engine.cpp"
    "${QWEN21_CPP}/dit_cl/gemm_bench.cpp"
    "${QWEN21_CPP}/dit_htp/htp_engine.cpp"
    "${QWEN21_CPP}/dit_htp/qi21_htp_stub.c"
)
target_include_directories(qwenimage21_jni PRIVATE
    "${CMAKE_CURRENT_LIST_DIR}/include"
    "${QWEN21_CPP}/dit_cl"
    "${QWEN21_CPP}/dit_htp"
    "${QWEN21_CPP}/dit_htp/fastrpc_compat"
)
target_compile_features(qwenimage21_jni PRIVATE cxx_std_17)
target_compile_options(qwenimage21_jni PRIVATE -O3 -fexceptions)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(qwenimage21_jni PRIVATE -march=armv8.2-a+fp16)
endif()
target_link_options(qwenimage21_jni PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(qwenimage21_jni PRIVATE mca_qwenimage21_mnn log android dl)
