cmake_minimum_required(VERSION 3.22)
project(mca_draft_calibration LANGUAGES C CXX)
set(LLAMA_BUILD_COMMON ON)
set(LLAMA_BUILD_TESTS OFF)
set(LLAMA_BUILD_EXAMPLES OFF)
set(LLAMA_BUILD_TOOLS OFF)
set(LLAMA_BUILD_APP OFF)
set(LLAMA_BUILD_SERVER OFF)
set(LLAMA_OPENSSL OFF)
set(LLAMA_CURL OFF)
set(BUILD_SHARED_LIBS OFF)
set(LLAMA_ALL_WARNINGS OFF)
set(GGML_ALL_WARNINGS OFF)
set(LLAMA_SRC "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp")
add_subdirectory("${LLAMA_SRC}" llama EXCLUDE_FROM_ALL)
set(reranker "${CMAKE_CURRENT_LIST_DIR}/../../../../core/native/src/main/cpp/mca/llm")
set_property(SOURCE "${LLAMA_SRC}/common/speculative.cpp" TARGET_DIRECTORY llama-common
    APPEND PROPERTY INCLUDE_DIRECTORIES "${reranker}")
set_property(SOURCE "${LLAMA_SRC}/common/speculative.cpp" TARGET_DIRECTORY llama-common
    APPEND PROPERTY COMPILE_DEFINITIONS MCA_DRAFT_RERANKER=1)
set_property(SOURCE "${LLAMA_SRC}/common/speculative.cpp" TARGET_DIRECTORY llama-common
    APPEND PROPERTY OBJECT_DEPENDS "${reranker}/moe_draft_reranker.hpp")
# Only this offline executable needs the selector components. The application
# retains the upstream lattice size and has no capture hook or dataset IO.
get_target_property(srcs llama SOURCES)
list(FILTER srcs EXCLUDE REGEX "models/dflash2[.]cpp$")
set(selector_source "${LLAMA_SRC}/src/models/dflash2.cpp")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${selector_source}")
file(READ "${selector_source}" selector)
set(pad "auto * padded = ggml_pad(ctx0, row, n_embd - row_used, 0, 0, 0);")
string(FIND "${selector}" "${pad}" pos)
if(pos EQUAL -1)
    message(FATAL_ERROR "Review the DFlash2 selector before calibrating this llama.cpp revision")
endif()
string(REPLACE "${pad}" [=[
        GGML_ASSERT(n_embd >= row_used + top_k + rank);
        row = ggml_concat(ctx0, row, unary_run, 0);
        row = ggml_concat(ctx0, row, gate_run, 0);
        auto * padded = ggml_pad(ctx0, row, n_embd - row_used - top_k - rank, 0, 0, 0);
]=] selector "${selector}")
file(CONFIGURE OUTPUT "${CMAKE_CURRENT_BINARY_DIR}/selector.cpp" CONTENT "${selector}" @ONLY)
set_source_files_properties("${CMAKE_CURRENT_BINARY_DIR}/selector.cpp" TARGET_DIRECTORY llama
    PROPERTIES SKIP_UNITY_BUILD_INCLUSION ON OBJECT_DEPENDS "${selector_source}")
set_source_files_properties("${LLAMA_SRC}/src/models/dflash.cpp" TARGET_DIRECTORY llama
    PROPERTIES SKIP_UNITY_BUILD_INCLUSION ON)
set_property(SOURCE "${LLAMA_SRC}/src/llama-model.cpp" "${LLAMA_SRC}/src/models/dflash.cpp"
    "${CMAKE_CURRENT_BINARY_DIR}/selector.cpp" TARGET_DIRECTORY llama
    APPEND PROPERTY OBJECT_DEPENDS "${LLAMA_SRC}/src/models/models.h")
set_property(TARGET llama PROPERTY SOURCES "${srcs};${CMAKE_CURRENT_BINARY_DIR}/selector.cpp")
target_include_directories(llama PRIVATE "${LLAMA_SRC}/src/models")
add_executable(mca_draft_teacher teacher.cpp)
target_include_directories(mca_draft_teacher PRIVATE "${reranker}")
target_compile_features(mca_draft_teacher PRIVATE cxx_std_17)
target_link_libraries(mca_draft_teacher PRIVATE llama-common llama)
option(MCA_DRAFT_WIDE "Enable W01 candidate capture for the offline teacher" ON)
if(MCA_DRAFT_WIDE)
    set_property(SOURCE "${LLAMA_SRC}/common/speculative.cpp" TARGET_DIRECTORY llama-common
        APPEND PROPERTY COMPILE_DEFINITIONS MCA_DRAFT_WIDE=1)
    set_property(SOURCE "${CMAKE_CURRENT_BINARY_DIR}/selector.cpp" TARGET_DIRECTORY llama
        APPEND PROPERTY INCLUDE_DIRECTORIES "${reranker}")
    set_property(SOURCE "${CMAKE_CURRENT_BINARY_DIR}/selector.cpp" TARGET_DIRECTORY llama
        APPEND PROPERTY COMPILE_DEFINITIONS MCA_DRAFT_WIDE=1)
    target_compile_definitions(mca_draft_teacher PRIVATE MCA_DRAFT_WIDE=1)
endif()
add_executable(mca_draft_history_contract_test history_contract_test.cpp)
target_include_directories(mca_draft_history_contract_test PRIVATE "${reranker}")
target_compile_features(mca_draft_history_contract_test PRIVATE cxx_std_17)
enable_testing()
add_test(NAME mca_draft_history_contract COMMAND mca_draft_history_contract_test)
set(htp "${LLAMA_SRC}/ggml/src/ggml-hexagon")
add_executable(mca_pack_experts pack_experts.cpp "${htp}/htp-repack.cpp")
target_compile_features(mca_pack_experts PRIVATE cxx_std_17)
target_include_directories(mca_pack_experts PRIVATE "${reranker}" "${htp}" "${LLAMA_SRC}/ggml/src")
target_link_libraries(mca_pack_experts PRIVATE ggml-base vendor::hash)
if(MSVC)
    target_compile_options(mca_draft_teacher PRIVATE /utf-8)
endif()
