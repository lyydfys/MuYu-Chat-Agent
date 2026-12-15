cmake_minimum_required(VERSION 3.18)
project(mca_dit C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

if(NOT SDCPP_SOURCE_DIR OR NOT SDCPP_LIB_PATH)
    message(FATAL_ERROR "SDCPP_SOURCE_DIR and SDCPP_LIB_PATH must be provided.")
endif()

add_library(mca_dit SHARED mca_dit_adapter.cpp)

target_include_directories(mca_dit PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${SDCPP_SOURCE_DIR}/include"
)

if(DEFINED HEXAGON_SDK_ROOT AND IS_DIRECTORY "${HEXAGON_SDK_ROOT}/incs")
    target_include_directories(mca_dit PRIVATE
        "${HEXAGON_SDK_ROOT}/incs"
        "${HEXAGON_SDK_ROOT}/incs/stddef"
    )
    target_compile_definitions(mca_dit PRIVATE MCA_DIT_HAS_HEXAGON_INCS=1)
endif()

target_link_libraries(mca_dit PRIVATE
    "${SDCPP_LIB_PATH}"
    log
    dl
)

target_compile_options(mca_dit PRIVATE -fvisibility=hidden -O2)
target_link_options(mca_dit PRIVATE
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/mca_dit.map"
    "-Wl,-s"
    "-Wl,--gc-sections"
)
