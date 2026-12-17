cmake_minimum_required(VERSION 3.22.1)
project(RiderMeshOpus LANGUAGES C)
include(FetchContent)

# Official Xiph.Org release, verified by SHA256. Build-only dependency;
# no Internet connection is required at app runtime.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_DRED OFF CACHE BOOL "" FORCE)
set(OPUS_OSCE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
FetchContent_Declare(opus
    URL https://downloads.xiph.org/releases/opus/opus-1.6.1.tar.gz
    URL_HASH SHA256=6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)
FetchContent_MakeAvailable(opus)
add_library(ridermesh_opus SHARED ridermesh_opus.c)
target_link_libraries(ridermesh_opus PRIVATE opus)
target_include_directories(ridermesh_opus PRIVATE "${opus_SOURCE_DIR}/include")
target_compile_features(ridermesh_opus PRIVATE c_std_99)
target_compile_options(ridermesh_opus PRIVATE -Wall -Wextra)
