cmake_minimum_required(VERSION 3.22.1)
project(mca_sd_native LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(MCA_IMAGE_EXECUTION_MATH_DIR
        ${CMAKE_CURRENT_LIST_DIR}/../../../../native/src/main/cpp)
set(MCA_OPENCL_HEADERS_ROOT
        "${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/MNN/3rd_party/OpenCLHeaders"
        CACHE PATH "OpenCL headers used by the Android stable-diffusion.cpp backend")
set(MCA_HEXAGON_SDK_ROOT
        "$ENV{HEXAGON_SDK_ROOT}"
        CACHE PATH "Optional Qualcomm Hexagon DSP SDK root for GGML_HEXAGON")
if(NOT MCA_HEXAGON_SDK_ROOT AND EXISTS "E:/tools/hexagon-sdk-extract/6.7.0.0/incs/remote.h")
    set(MCA_HEXAGON_SDK_ROOT "E:/tools/hexagon-sdk-extract/6.7.0.0")
endif()
list(APPEND CMAKE_MODULE_PATH "${MCA_IMAGE_EXECUTION_MATH_DIR}/cmake")

set(MCA_SD_ENABLE_OPENCL OFF)
set(MCA_SD_ENABLE_VULKAN OFF)
set(MCA_SD_ENABLE_HEXAGON OFF)
if(DEFINED ANDROID_ABI)
    message(STATUS "MCA stable-diffusion Android ABI: ${ANDROID_ABI}")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
        set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
        set(GGML_OPENMP ON CACHE BOOL "" FORCE)
        set(MCA_SD_ENABLE_OPENCL ON)

        set(MCA_VULKAN_HPP_INC "${CMAKE_CURRENT_LIST_DIR}/../../../third_party/vulkan-hpp/include")
        set(MCA_NDK_ROOT "${ANDROID_NDK}")
        if(NOT MCA_NDK_ROOT AND CMAKE_ANDROID_NDK)
            set(MCA_NDK_ROOT "${CMAKE_ANDROID_NDK}")
        endif()
        if(CMAKE_HOST_SYSTEM_NAME STREQUAL "Windows")
            set(MCA_HOST_TAG "windows-x86_64")
            set(MCA_GLSLC_NAME "glslc.exe")
        elseif(CMAKE_HOST_SYSTEM_NAME STREQUAL "Linux")
            set(MCA_HOST_TAG "linux-x86_64")
            set(MCA_GLSLC_NAME "glslc")
        elseif(CMAKE_HOST_SYSTEM_NAME STREQUAL "Darwin")
            set(MCA_HOST_TAG "darwin-x86_64")
            set(MCA_GLSLC_NAME "glslc")
        else()
            set(MCA_HOST_TAG "")
            set(MCA_GLSLC_NAME "glslc")
        endif()
        set(MCA_VULKAN_GLSLC "${MCA_NDK_ROOT}/shader-tools/${MCA_HOST_TAG}/${MCA_GLSLC_NAME}")
        set(MCA_SPIRV_HEADERS_DIR "${MCA_NDK_ROOT}/sources/third_party/shaderc/third_party/spirv-tools/external/spirv-headers/include")
        set(MCA_VULKAN_LIB "${CMAKE_SYSROOT}/usr/lib/aarch64-linux-android/${ANDROID_PLATFORM_LEVEL}/libvulkan.so")
        if(NOT EXISTS "${MCA_VULKAN_LIB}")
            set(MCA_VULKAN_LIB "${CMAKE_SYSROOT}/usr/lib/aarch64-linux-android/26/libvulkan.so")
        endif()
        if(EXISTS "${MCA_VULKAN_HPP_INC}/vulkan/vulkan.hpp"
                AND EXISTS "${MCA_VULKAN_GLSLC}"
                AND EXISTS "${MCA_SPIRV_HEADERS_DIR}/spirv/unified1/spirv.hpp"
                AND EXISTS "${MCA_VULKAN_LIB}")
            set(_mca_vk_host_toolchain "")
            if(CMAKE_HOST_SYSTEM_NAME STREQUAL "Windows")
                set(_mca_cl_exe "")
                set(_mca_include_env "$ENV{INCLUDE}")
                set(_mca_lib_env "$ENV{LIB}")
                set(_mca_mt_exe "")
                set(_mca_rc_exe "")
                if(DEFINED ENV{VSINSTALLDIR} AND _mca_include_env AND _mca_lib_env)
                    find_program(_mca_cl_exe NAMES cl NO_CMAKE_FIND_ROOT_PATH)
                    find_program(_mca_mt_exe NAMES mt NO_CMAKE_FIND_ROOT_PATH)
                    find_program(_mca_rc_exe NAMES rc NO_CMAKE_FIND_ROOT_PATH)
                endif()
                if(NOT _mca_cl_exe)
                    foreach(_vs_root IN ITEMS
                            "C:/Program Files (x86)/Microsoft Visual Studio/2022"
                            "C:/Program Files/Microsoft Visual Studio/2022"
                            "D:/Program Files/Microsoft Visual Studio/2022")
                        foreach(_vs_edition IN ITEMS BuildTools Community Professional Enterprise)
                            set(_vcvars_candidate "${_vs_root}/${_vs_edition}/VC/Auxiliary/Build/vcvars64.bat")
                            if(EXISTS "${_vcvars_candidate}")
                                set(_probe_cmd "${CMAKE_CURRENT_BINARY_DIR}/_mca_probe_vcvars.cmd")
                                file(TO_NATIVE_PATH "${_vcvars_candidate}" _vcvars_win)
                                file(WRITE "${_probe_cmd}"
                                        "@echo off\r\ncall \"${_vcvars_win}\" >nul 2>&1\r\necho __INC__=%INCLUDE%\r\necho __LIB__=%LIB%\r\nfor /f \"delims=\" %%i in ('where cl 2^>nul') do if not defined _MCA_CL set \"_MCA_CL=%%i\"\r\nfor /f \"delims=\" %%i in ('where mt 2^>nul') do if not defined _MCA_MT set \"_MCA_MT=%%i\"\r\nfor /f \"delims=\" %%i in ('where rc 2^>nul') do if not defined _MCA_RC set \"_MCA_RC=%%i\"\r\necho __CL__=%_MCA_CL%\r\necho __MT__=%_MCA_MT%\r\necho __RC__=%_MCA_RC%\r\n")
                                execute_process(
                                        COMMAND cmd /d /c "${_probe_cmd}"
                                        OUTPUT_VARIABLE _vcvars_out
                                        RESULT_VARIABLE _vcvars_rc)
                                file(REMOVE "${_probe_cmd}")
                                if(_vcvars_rc EQUAL 0 AND _vcvars_out)
                                    if(_vcvars_out MATCHES "__INC__=([^\r\n]+)")
                                        set(_mca_include_env "${CMAKE_MATCH_1}")
                                    endif()
                                    if(_vcvars_out MATCHES "__LIB__=([^\r\n]+)")
                                        set(_mca_lib_env "${CMAKE_MATCH_1}")
                                    endif()
                                    if(_vcvars_out MATCHES "__CL__=([^\r\n]*cl\\.exe)")
                                        file(TO_CMAKE_PATH "${CMAKE_MATCH_1}" _mca_cl_exe)
                                    endif()
                                    if(_vcvars_out MATCHES "__MT__=([^\r\n]*mt\\.exe)")
                                        file(TO_CMAKE_PATH "${CMAKE_MATCH_1}" _mca_mt_exe)
                                    endif()
                                    if(_vcvars_out MATCHES "__RC__=([^\r\n]*rc\\.exe)")
                                        file(TO_CMAKE_PATH "${CMAKE_MATCH_1}" _mca_rc_exe)
                                    endif()
                                endif()
                            endif()
                            if(_mca_cl_exe AND _mca_include_env AND _mca_lib_env)
                                break()
                            endif()
                        endforeach()
                        if(_mca_cl_exe AND _mca_include_env AND _mca_lib_env)
                            break()
                        endif()
                    endforeach()
                endif()
                if(_mca_cl_exe AND EXISTS "${_mca_cl_exe}" AND _mca_include_env AND _mca_lib_env)
                    get_filename_component(_mca_msvc_bin "${_mca_cl_exe}" DIRECTORY)
                    set(_mca_link_exe "${_mca_msvc_bin}/link.exe")
                    file(TO_CMAKE_PATH "${_mca_include_env}" _mca_inc_list)
                    file(TO_CMAKE_PATH "${_mca_lib_env}" _mca_lib_list)
                    set(_mca_inc_flags "")
                    foreach(_dir IN LISTS _mca_inc_list)
                        if(_dir)
                            string(APPEND _mca_inc_flags " /I\"${_dir}\"")
                        endif()
                    endforeach()
                    set(_mca_lib_flags "")
                    foreach(_dir IN LISTS _mca_lib_list)
                        if(_dir)
                            string(APPEND _mca_lib_flags " /LIBPATH:\"${_dir}\"")
                        endif()
                    endforeach()
                    string(STRIP "${_mca_inc_flags}" _mca_inc_flags)
                    string(STRIP "${_mca_lib_flags}" _mca_lib_flags)
                    set(_mca_mt_line "")
                    if(_mca_mt_exe AND EXISTS "${_mca_mt_exe}")
                        set(_mca_mt_line "set(CMAKE_MT \"${_mca_mt_exe}\")\n")
                    endif()
                    set(_mca_rc_line "")
                    if(_mca_rc_exe AND EXISTS "${_mca_rc_exe}")
                        set(_mca_rc_line "set(CMAKE_RC_COMPILER \"${_mca_rc_exe}\")\n")
                    endif()
                    set(_mca_vk_host_toolchain "${CMAKE_CURRENT_BINARY_DIR}/mca-vulkan-host-toolchain.cmake")
                    file(WRITE "${_mca_vk_host_toolchain}"
                            "set(CMAKE_SYSTEM_NAME Windows)\n"
                            "set(CMAKE_BUILD_TYPE Release)\n"
                            "set(CMAKE_C_COMPILER \"${_mca_cl_exe}\")\n"
                            "set(CMAKE_CXX_COMPILER \"${_mca_cl_exe}\")\n"
                            "set(CMAKE_LINKER \"${_mca_link_exe}\")\n"
                            "${_mca_mt_line}"
                            "${_mca_rc_line}"
                            "set(CMAKE_C_FLAGS_INIT [=[/O2 ${_mca_inc_flags}]=])\n"
                            "set(CMAKE_CXX_FLAGS_INIT [=[/O2 /EHsc ${_mca_inc_flags}]=])\n"
                            "set(CMAKE_EXE_LINKER_FLAGS_INIT [=[${_mca_lib_flags}]=])\n"
                            "set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)\n"
                            "set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY NEVER)\n"
                            "set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE NEVER)\n"
                            "set(CMAKE_RUNTIME_OUTPUT_DIRECTORY \"${CMAKE_CURRENT_BINARY_DIR}\")\n"
                            "foreach(CONFIG IN ITEMS DEBUG RELEASE MINSIZEREL RELWITHDEBINFO)\n"
                            "    set(CMAKE_RUNTIME_OUTPUT_DIRECTORY_\${CONFIG} \"${CMAKE_CURRENT_BINARY_DIR}\")\n"
                            "endforeach()\n")
                    set(GGML_VULKAN_SHADERS_GEN_TOOLCHAIN "${_mca_vk_host_toolchain}" CACHE FILEPATH "" FORCE)
                    set(_mca_host_cxx "${_mca_cl_exe}")
                endif()
            else()
                find_program(_mca_host_cxx NAMES g++ clang++ NO_CMAKE_FIND_ROOT_PATH)
            endif()
            if(_mca_host_cxx)
                set(Vulkan_INCLUDE_DIR "${CMAKE_SYSROOT}/usr/include" CACHE PATH "" FORCE)
                set(Vulkan_LIBRARY "${MCA_VULKAN_LIB}" CACHE FILEPATH "" FORCE)
                set(Vulkan_GLSLC_EXECUTABLE "${MCA_VULKAN_GLSLC}" CACHE FILEPATH "" FORCE)
                set(MCA_SD_ENABLE_VULKAN ON)
                message(STATUS "MCA stable-diffusion: Vulkan GPU backend enabled (glslc=${MCA_VULKAN_GLSLC}, host_cxx=${_mca_host_cxx}).")
            else()
                set(SD_VULKAN OFF CACHE BOOL "" FORCE)
                set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
                message(STATUS "MCA stable-diffusion: Vulkan headers/glslc found, but no host C++ compiler is available for vulkan-shaders-gen; disabling GGML_VULKAN.")
            endif()
        else()
            set(SD_VULKAN OFF CACHE BOOL "" FORCE)
            set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
            message(STATUS "MCA stable-diffusion: Vulkan prerequisites incomplete; disabling GGML_VULKAN.")
        endif()
        if(MCA_HEXAGON_SDK_ROOT
                AND EXISTS "${MCA_HEXAGON_SDK_ROOT}/incs/remote.h"
                AND EXISTS "${CMAKE_CURRENT_LIST_DIR}/mca/sd/hexagon_idl/htp_iface_stub.c")
            set(MCA_SD_ENABLE_HEXAGON ON)
            message(STATUS "MCA stable-diffusion: Hexagon SDK (${MCA_HEXAGON_SDK_ROOT}) + pre-generated FastRPC IDL detected; enabling GGML_HEXAGON (MCA_SD_HEXAGON=1).")
        else()
            message(STATUS "MCA stable-diffusion: Hexagon SDK/IDL not present; building arm64-v8a without Hexagon (MCA_SD_HEXAGON=0).")
        endif()
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(GGML_SYSTEM_ARCH "x86" CACHE STRING "" FORCE)
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
        set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
        set(SD_VULKAN OFF CACHE BOOL "" FORCE)
        set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    else()
        message(FATAL_ERROR "Unsupported ABI: ${ANDROID_ABI}")
    endif()
endif()

set(SDCPP_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/stable-diffusion.cpp)
if(NOT EXISTS ${SDCPP_SRC}/CMakeLists.txt)
    message(FATAL_ERROR "stable-diffusion.cpp source is missing at ${SDCPP_SRC}")
endif()
if(NOT EXISTS ${SDCPP_SRC}/ggml/CMakeLists.txt)
    message(FATAL_ERROR "stable-diffusion.cpp ggml submodule is missing. Run: git -C third_party/stable-diffusion.cpp submodule update --init ggml")
endif()

set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SD_WEBP OFF CACHE BOOL "" FORCE)
set(SD_WEBM OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_GGML_LIB OFF CACHE BOOL "" FORCE)
set(SD_USE_SYSTEM_GGML OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(SD_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
if(MCA_SD_ENABLE_OPENCL)
    set(SD_OPENCL ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_TARGET_VERSION "220" CACHE STRING "" FORCE)
else()
    set(SD_OPENCL OFF CACHE BOOL "" FORCE)
    set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
endif()
if(MCA_SD_ENABLE_VULKAN)
    set(SD_VULKAN ON CACHE BOOL "" FORCE)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
else()
    set(SD_VULKAN OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
endif()
# Keep upstream submodule GGML_HEXAGON OFF during add_subdirectory so Windows CMake never invokes
# Linux-only qaic/ExternalProject inside third_party/stable-diffusion.cpp; instead we compile the
# exact upstream ggml-hexagon host driver below against our WSL-generated FastRPC IDL stub.
set(GGML_HEXAGON OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)

add_subdirectory(${SDCPP_SRC} build-stable-diffusion)

if(MCA_SD_ENABLE_VULKAN AND TARGET ggml-vulkan)
    target_compile_definitions(ggml-vulkan PRIVATE VK_NO_PROTOTYPES)
    target_include_directories(ggml-vulkan BEFORE PRIVATE
            "${MCA_VULKAN_HPP_INC}"
            "${MCA_SPIRV_HEADERS_DIR}")
endif()

if(MCA_SD_ENABLE_HEXAGON)
    add_library(mca_ggml_hexagon STATIC
            ${CMAKE_CURRENT_LIST_DIR}/mca/sd/hexagon_idl/htp_iface_stub.c
            ${SDCPP_SRC}/ggml/src/ggml-hexagon/ggml-hexagon.cpp
            ${SDCPP_SRC}/ggml/src/ggml-hexagon/htp-drv.cpp)
    set_target_properties(mca_ggml_hexagon PROPERTIES POSITION_INDEPENDENT_CODE ON)
    target_include_directories(mca_ggml_hexagon PRIVATE
            ${MCA_HEXAGON_SDK_ROOT}/incs
            ${MCA_HEXAGON_SDK_ROOT}/incs/stddef
            ${MCA_HEXAGON_SDK_ROOT}/ipc/fastrpc/incs
            ${MCA_HEXAGON_SDK_ROOT}/utils/examples
            ${CMAKE_CURRENT_LIST_DIR}/mca/sd/hexagon_idl
            ${SDCPP_SRC}/ggml/include
            ${SDCPP_SRC}/ggml/src
            ${SDCPP_SRC}/ggml/src/ggml-hexagon
            ${SDCPP_SRC}/ggml/src/ggml-hexagon/htp)
    target_link_libraries(mca_ggml_hexagon PRIVATE ggml-base log dl)
    target_link_libraries(ggml PUBLIC mca_ggml_hexagon)
    target_compile_definitions(ggml PUBLIC GGML_USE_HEXAGON)
endif()

if(MCA_SD_ENABLE_OPENCL AND TARGET ggml-opencl)
    target_sources(ggml-opencl PRIVATE
            ${MCA_IMAGE_EXECUTION_MATH_DIR}/mca_opencl_dispatch.cpp)
    target_include_directories(ggml-opencl PRIVATE
            ${MCA_IMAGE_EXECUTION_MATH_DIR})
    set_source_files_properties(
            ${SDCPP_SRC}/ggml/src/ggml-opencl/ggml-opencl.cpp
            TARGET_DIRECTORY ggml-opencl
            PROPERTIES COMPILE_OPTIONS "-include;${CMAKE_CURRENT_LIST_DIR}/mca/sd/sd_opencl_compat.h")
endif()

target_sources(stable-diffusion PRIVATE
        ${MCA_IMAGE_EXECUTION_MATH_DIR}/image_execution_math.cpp
        ${MCA_IMAGE_EXECUTION_MATH_DIR}/image_execution_math_tiling.cpp
        ${MCA_IMAGE_EXECUTION_MATH_DIR}/image_execution_math_ultrafix.cpp)
# T2B18 / R7-C7: the shared image_execution_math split above adds two TUs to this static
# library; keep their DWARF at line-table depth (-g1), like the T2B14/T2B16 split TUs, so
# the packaged libmca_sd_native.so stays bounded; code bytes and symbols are unchanged
# (size evidence: T2B18 b-REPORT.md).
set_source_files_properties(
        ${MCA_IMAGE_EXECUTION_MATH_DIR}/image_execution_math_tiling.cpp
        ${MCA_IMAGE_EXECUTION_MATH_DIR}/image_execution_math_ultrafix.cpp
        TARGET_DIRECTORY stable-diffusion
        PROPERTIES COMPILE_OPTIONS "-g1")
target_include_directories(stable-diffusion PRIVATE
        ${MCA_IMAGE_EXECUTION_MATH_DIR})

# vocab.cpp embeds huge tokenizer tables; Android NDK clang can OOM at Release -O3
# on Windows hosts. Keep this data-heavy file unoptimized while optimizing kernels.
set_source_files_properties(
        ${SDCPP_SRC}/src/tokenizers/vocab/vocab.cpp
        TARGET_DIRECTORY stable-diffusion
        PROPERTIES COMPILE_OPTIONS "-O0")

# Runtime lifecycle state for this DSO is intentionally backend-local.  The core
# native CMake project compiles the same source pair into its own DSOs; a STATIC
# singleton is never assumed to be unique across libraries or processes.  The
# Kotlin RuntimeSupervisor remains the authoritative process epoch.  Hidden
# visibility keeps ProcessRuntimeHost::instance() from being preempted by another
# DSO that happens to export the same implementation symbol.
add_library(mca_sd_runtime_backend_local STATIC
        ${MCA_IMAGE_EXECUTION_MATH_DIR}/mca/runtime/process_runtime_host.cpp
        ${MCA_IMAGE_EXECUTION_MATH_DIR}/mca/runtime/backend_runtime.cpp)
target_include_directories(mca_sd_runtime_backend_local PRIVATE
        ${MCA_IMAGE_EXECUTION_MATH_DIR})
set_target_properties(mca_sd_runtime_backend_local PROPERTIES
        POSITION_INDEPENDENT_CODE ON
        CXX_VISIBILITY_PRESET hidden
        C_VISIBILITY_PRESET hidden)

add_library(mca_sd_native SHARED
        stable_diffusion_bridge.cpp
        sd_video_generate.cpp
        sd_prompt_token_measure.cpp
        sd_anima_tokenize.cpp
        sd_generate_request.cpp
        sd_generate_context.cpp
        sd_generate_execute.cpp
        sd_generate_publish.cpp
# T2B17 / R7-C6: the five extracted generate-phase TUs intentionally carry no per-file
# -fvisibility=hidden.  The cross-TU split helpers are declared hidden in
# stable_diffusion_bridge_internal.hpp; a whole-TU hidden flag would also hide pre-existing
# weak template exports of the moved bodies and shrink the .so export surface (measured).
# The header pragma keeps the pre-split export set byte-identical (see b-REPORT.md).
        mca/sd/sd_progress_reporter.cpp
        mca/sd/sd_schedule_resolver.cpp
        mca/sd/sd_lora_adapter.cpp
        mca/sd/sd_image_io.cpp
        mca/sd/sd_textual_inversion.cpp
        mca/sd/sd_contract_parser.cpp
        mca/sd/sd_component_resolver.cpp
        mca/sd/sd_output_transaction.cpp
        mca/sd/sd_input_contract.cpp
        mca/sd/sd_phase_machine.cpp
        mca/sd/sd_request.cpp
        mca/sd/sd_runtime_owner.cpp
        mca/sd/sd_runtime_diagnostics.cpp
        mca/sd/sd_upscaler.cpp
        mca/sd/sd_context_key.cpp
        mca/sd/sd_effective_config.cpp
        mca/sd/sd_controlnet_adapter.cpp
        mca/sd/sd_inpaint_processor.cpp
        mca/sd/sd_preview_encoder.cpp
        mca/sd/sd_evidence_verifier.cpp
        mca/sd/sd_response_builder.cpp
        mca/sd/mca_dit_client.cpp
        ${MCA_IMAGE_EXECUTION_MATH_DIR}/mca/common/logging.cpp)
target_include_directories(mca_sd_native PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}
        ${SDCPP_SRC}/include
        ${SDCPP_SRC}/src
        ${SDCPP_SRC}/thirdparty
        ${SDCPP_SRC}/ggml/include
        ${MCA_IMAGE_EXECUTION_MATH_DIR})
if(MCA_SD_ENABLE_HEXAGON)
    target_include_directories(mca_sd_native PRIVATE
            ${MCA_HEXAGON_SDK_ROOT}/incs
            ${MCA_HEXAGON_SDK_ROOT}/incs/stddef
            ${MCA_HEXAGON_SDK_ROOT}/ipc/fastrpc/incs)
endif()
if(DEFINED ANDROID_ABI AND ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(mca_sd_native PRIVATE
            MCA_SD_ARM64=1
            MCA_SD_CPU_KLEIDIAI=1
            MCA_SD_OPENMP=1
            MCA_SD_OPENCL=1
            MCA_SD_VULKAN=$<IF:$<BOOL:${MCA_SD_ENABLE_VULKAN}>,1,0>
            MCA_SD_HEXAGON=$<IF:$<BOOL:${MCA_SD_ENABLE_HEXAGON}>,1,0>)
elseif(DEFINED ANDROID_ABI AND ANDROID_ABI STREQUAL "x86_64")
    target_compile_definitions(mca_sd_native PRIVATE MCA_SD_X86_64=1 MCA_SD_VULKAN=0 MCA_SD_HEXAGON=0)
endif()
if(MCA_SD_ENABLE_OPENCL)
    target_link_libraries(mca_sd_native PRIVATE mca_sd_runtime_backend_local stable-diffusion android log dl)
else()
    target_link_libraries(mca_sd_native PRIVATE mca_sd_runtime_backend_local stable-diffusion android log)
endif()
# The shipped APK also carries an out-of-tree HappyYzy libstable-diffusion.so (for the
# external video engine) that exports a different build of the same sd_* C ABI. Keeping
# this library's statically-linked copies exported would let the dynamic linker bind one
# engine's internal calls to the other's implementation; the two sd_ctx_params_t layouts
# differ, so that is silent memory corruption rather than an error. Hide every symbol
# pulled in from a static archive; JNI entry points compiled directly into this target
# stay exported. Gate: tools/verify-engine-abi.sh (check 1 must report no duplicates).
target_link_options(mca_sd_native PRIVATE "-Wl,--exclude-libs,ALL")

# Lightweight RIFE frame interpolation bridge: dlopens the already-packaged libonnxruntime.so
# (zero link-time coupling to sherpa-onnx or sd.cpp). Uses MIT ORT v1.28.2 C API headers.
add_library(mca_rife_ort SHARED
        rife_ort_bridge.cpp)
target_include_directories(mca_rife_ort PRIVATE
        ${CMAKE_CURRENT_LIST_DIR})
target_link_libraries(mca_rife_ort PRIVATE log dl)
target_link_options(mca_rife_ort PRIVATE "-Wl,--exclude-libs,ALL")

# Lightweight YuNet + CodeFormer face restoration bridge: dlopens libonnxruntime.so lazily
# (zero link-time coupling, zero OpenCV dependency).
add_library(mca_codeformer_ort SHARED
        codeformer_ort_bridge.cpp)
target_include_directories(mca_codeformer_ort PRIVATE
        ${CMAKE_CURRENT_LIST_DIR})
target_link_libraries(mca_codeformer_ort PRIVATE log dl)
target_link_options(mca_codeformer_ort PRIVATE "-Wl,--exclude-libs,ALL")

# Isolated MiniMax-H3 audiovisual bridge: dlopens the shipped external libstable-diffusion.so
# (commit abd08f81) using its own self-contained C ABI header so it never collides with
# libmca_sd_native.so's statically linked stable-diffusion.cpp symbols or struct layouts.
add_library(mca_minimax_h3 SHARED
        mca_minimax_h3_bridge.cpp)
target_include_directories(mca_minimax_h3 PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}
        ${SDCPP_SRC}/thirdparty)
target_link_libraries(mca_minimax_h3 PRIVATE log dl)
target_link_options(mca_minimax_h3 PRIVATE "-Wl,--exclude-libs,ALL")
