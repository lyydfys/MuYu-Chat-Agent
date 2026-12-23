set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${CMAKE_CURRENT_LIST_DIR}/lco.cl")
file(READ "${CMAKE_CURRENT_LIST_DIR}/lco.cl" MCA_LCO_KERNEL)
configure_file("${CMAKE_CURRENT_LIST_DIR}/kernel.in" "${CMAKE_CURRENT_BINARY_DIR}/mca-lco-kernel.h" @ONLY)
unset(MCA_LCO_KERNEL)
set_property(SOURCE "${CMAKE_CURRENT_LIST_DIR}/../../../../core/native/src/main/cpp/llama_model_mmap_prefetch_override.cpp"
        TARGET_DIRECTORY llama APPEND PROPERTY INCLUDE_DIRECTORIES
        "${CMAKE_CURRENT_LIST_DIR}" "${CMAKE_CURRENT_BINARY_DIR}" "${MCA_OPENCL_HEADERS_ROOT}")
set_property(SOURCE "${CMAKE_CURRENT_LIST_DIR}/../../../../core/native/src/main/cpp/llama_model_mmap_prefetch_override.cpp"
        TARGET_DIRECTORY llama APPEND PROPERTY COMPILE_DEFINITIONS MCA_LCO_CL_LAB=1)

# Production hybrid mode uses its own OpenCL queue. The full GPU graph
# and diagnostic property overrides are reserved for lab builds.
if(NOT MCA_LCO_CL_LAB)
    return()
endif()
set_property(SOURCE "${CMAKE_CURRENT_LIST_DIR}/../../../../core/native/src/main/cpp/llama_model_mmap_prefetch_override.cpp"
        TARGET_DIRECTORY llama APPEND PROPERTY COMPILE_DEFINITIONS MCA_LCO_DIAGNOSTICS=1)
# Both sides of the internal extension must be compiled together.
target_include_directories(ggml-opencl PRIVATE "${CMAKE_CURRENT_LIST_DIR}")
target_compile_definitions(ggml-opencl PRIVATE MCA_LCO_CL_LAB=1)

# Only the experimental Android build has the DSpark placement override.
set_property(SOURCE
        "${CMAKE_CURRENT_SOURCE_DIR}/native_engine_speculative.cpp"
        "${CMAKE_CURRENT_SOURCE_DIR}/mca/llm/llama_dflash.cpp"
        "${CMAKE_CURRENT_SOURCE_DIR}/mca/llm/llama_speculative_engine.cpp"
        APPEND PROPERTY COMPILE_DEFINITIONS MCA_LCO_CL_LAB=1)
set_property(SOURCE "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp/src/llama-context.cpp"
        TARGET_DIRECTORY llama APPEND PROPERTY COMPILE_DEFINITIONS MCA_LCO_CL_LAB=1)
