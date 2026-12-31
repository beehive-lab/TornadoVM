# Copyright (c) 2026, APT Group, Department of Computer Science,
# The University of Manchester.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

cmake_minimum_required (VERSION 3.15)

# See the matching note in cuda-jni/CMakeLists.txt: must be set before
# project() to affect CMAKE_MSVC_RUNTIME_LIBRARY below.
cmake_policy(SET CMP0091 NEW)

project (TornadoCuDnn)

# Only the JNI headers are used. Without components FindJNI also requires AWT, which headless JDKs
# (containers, CI) do not ship; asking for JVM alone needs CMake 3.24 (older versions ignore it).
find_package(JNI REQUIRED COMPONENTS JVM)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Header-only cudnn-frontend (NVIDIA-recommended interface to the cuDNN graph
# API), used for fused patterns such as SDPA / flash attention.
#
# A plain FetchContent_Populate() checks out cudnn-frontend's entire tree,
# including python/ and samples/ - full of deeply nested, long, discrete/
# template-mangled filenames (e.g. python/cudnn/discrete_grouped_gemm/
# discrete_grouped_gemm_dswiglu/discrete_B_blockscaled_grouped_gemm_dglu_dbias.py).
# Header-only: we only need its include/ directory (the frontend's own
# CMakeLists requires cmake >= 3.23 and is never invoked here), so sparse-
# checkout (cone mode) just that - same fix as cutlass-jni/CMakeLists.txt,
# and for the same reason: under a deep build path (e.g. a release-build
# worktree under the OS temp dir) the combined path length for those unused
# files exceeds Windows' 260-char MAX_PATH, and git's checkout fails with
# "unable to create file ...: Filename too long" even with core.longpaths=true
# set - confirmed in CI, this git-for-windows install doesn't fully honor that
# flag for the checkout inside git clone.
#
# The checkout is cached outside the build tree, as cutlass-jni's is, because `make` runs
# `mvn clean` and would otherwise fetch cudnn-frontend again on every build: on the CI runners'
# congested uplink that fetch was the step most CUDA builds died in ("RPC failed; curl 56",
# "fatal: early EOF"). Cache root: $TORNADOVM_DEPS_CACHE if set, else ~/.cache/tornadovm
# (Linux/macOS) or %LOCALAPPDATA%\tornadovm (Windows), else the build directory.
set(CUDNN_FRONTEND_VERSION "v1.25.0")
if(DEFINED ENV{TORNADOVM_DEPS_CACHE} AND NOT "$ENV{TORNADOVM_DEPS_CACHE}" STREQUAL "")
    set(_cudnn_frontend_cache_root "$ENV{TORNADOVM_DEPS_CACHE}")
elseif(WIN32 AND DEFINED ENV{LOCALAPPDATA})
    set(_cudnn_frontend_cache_root "$ENV{LOCALAPPDATA}/tornadovm")
elseif(NOT WIN32 AND DEFINED ENV{HOME})
    set(_cudnn_frontend_cache_root "$ENV{HOME}/.cache/tornadovm")
else()
    set(_cudnn_frontend_cache_root "${CMAKE_BINARY_DIR}/_deps")
endif()
file(TO_CMAKE_PATH "${_cudnn_frontend_cache_root}" _cudnn_frontend_cache_root)
set(CUDNN_FRONTEND_SOURCE_DIR "${_cudnn_frontend_cache_root}/cudnn-frontend-${CUDNN_FRONTEND_VERSION}")

if(NOT EXISTS "${CUDNN_FRONTEND_SOURCE_DIR}/include/cudnn_frontend.h")
    find_package(Git REQUIRED)
    file(MAKE_DIRECTORY "${_cudnn_frontend_cache_root}")
    # Several builds can share the cache (CI runners, parallel builds), so fetch under a lock into
    # a temporary directory and only rename it into place once the checkout succeeded: the final
    # directory is never partial.
    file(LOCK "${CUDNN_FRONTEND_SOURCE_DIR}.lock" GUARD PROCESS TIMEOUT 1800)
    if(NOT EXISTS "${CUDNN_FRONTEND_SOURCE_DIR}/include/cudnn_frontend.h")
        set(_cudnn_frontend_tmp "${CUDNN_FRONTEND_SOURCE_DIR}.tmp")
        file(REMOVE_RECURSE "${_cudnn_frontend_tmp}" "${CUDNN_FRONTEND_SOURCE_DIR}")
        file(MAKE_DIRECTORY "${_cudnn_frontend_tmp}")
        message(STATUS "Fetching cudnn-frontend ${CUDNN_FRONTEND_VERSION} into ${CUDNN_FRONTEND_SOURCE_DIR}")

        # As for CUTLASS: abort a transfer that stays below 1 KB/s for 60 s rather than hang, and
        # retry each step up to 3 times. --filter=blob:none makes the fetch a partial clone, so the
        # checkout downloads only the blobs under include/.
        set(_cudnn_frontend_git ${GIT_EXECUTABLE} -c http.lowSpeedLimit=1000 -c http.lowSpeedTime=60)
        # One git command per entry, arguments separated by spaces (a CMake list of lists would
        # flatten).
        set(_cudnn_frontend_steps
            "init -q"
            "remote add origin https://github.com/NVIDIA/cudnn-frontend.git"
            "sparse-checkout init --cone"
            "sparse-checkout set include"
            "fetch --depth 1 --filter=blob:none origin ${CUDNN_FRONTEND_VERSION}"
            "checkout -q FETCH_HEAD")
        foreach(_cudnn_frontend_step_str IN LISTS _cudnn_frontend_steps)
            separate_arguments(_cudnn_frontend_step UNIX_COMMAND "${_cudnn_frontend_step_str}")
            foreach(_cudnn_frontend_attempt RANGE 1 3)
                execute_process(
                    COMMAND ${_cudnn_frontend_git} ${_cudnn_frontend_step}
                    WORKING_DIRECTORY "${_cudnn_frontend_tmp}"
                    RESULT_VARIABLE _cudnn_frontend_git_rc
                )
                if(_cudnn_frontend_git_rc EQUAL 0)
                    break()
                endif()
                message(WARNING "cudnn-frontend: git ${_cudnn_frontend_step_str} failed (attempt ${_cudnn_frontend_attempt}/3)")
                execute_process(COMMAND ${CMAKE_COMMAND} -E sleep 10)
            endforeach()
            if(NOT _cudnn_frontend_git_rc EQUAL 0)
                file(REMOVE_RECURSE "${_cudnn_frontend_tmp}")
                message(FATAL_ERROR "cudnn-frontend sparse checkout failed: git ${_cudnn_frontend_step_str}")
            endif()
        endforeach()
        file(RENAME "${_cudnn_frontend_tmp}" "${CUDNN_FRONTEND_SOURCE_DIR}")
    endif()
    file(LOCK "${CUDNN_FRONTEND_SOURCE_DIR}.lock" RELEASE)
endif()
set(cudnn_frontend_SOURCE_DIR "${CUDNN_FRONTEND_SOURCE_DIR}")

set(CMAKE_BUILD_TYPE Release)
set(CMAKE_VERBOSE_MAKEFILE on)

if(MSVC)
	set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
	if(NOT CMAKE_CXX_COMPILER_ID STREQUAL Clang)
		set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} /MP")
	endif()
	set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} /EHsc")
else()
	set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O2")
	set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -fPIC")
	set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -export-dynamic")
	add_definitions(${CMAKE_CXX_FLAGS})
endif()

include_directories(
	source/
	${JNI_INCLUDE_DIRS}
	${CPLUS_INCLUDE_PATH}
	$ENV{CPLUS_INCLUDE_PATH}
	$ENV{C_INCLUDE_PATH}
)

# Prefer $CUDA_PATH and /usr/local/cuda over the CMake-discovered toolkit so
# headers and library come from the same toolkit the CUDA backend JIT uses
# (see the matching note in cuda-jni/src/main/cpp/CMakeLists.txt).
find_package(CUDAToolkit QUIET)

# NVIDIA's Windows cuDNN 9.x installer no longer merges its headers/libs into
# the CUDA toolkit's own include/lib directories (the layout every HINTS list
# below otherwise assumes). Instead it installs under its own tree (the
# CUDNN_ROOT env var the installer sets, e.g. "C:/Program Files/NVIDIA/CUDNN/
# v9.x"), nesting headers/libs one level deeper under a subdirectory named for
# the CUDA major version they target (e.g. include/13.3, lib/13.3/x64). Glob
# for the subdirectory matching the CUDA toolkit in use so headers/libs come
# from the same CUDA version family.
if(DEFINED ENV{CUDNN_ROOT} AND CUDAToolkit_FOUND)
    file(GLOB CUDNN_ROOT_INCLUDE_DIRS "$ENV{CUDNN_ROOT}/include/${CUDAToolkit_VERSION_MAJOR}.*")
    file(GLOB CUDNN_ROOT_LIB_DIRS "$ENV{CUDNN_ROOT}/lib/${CUDAToolkit_VERSION_MAJOR}.*/x64")
endif()

find_path(CUDA_INCLUDE_DIR cudnn.h
    HINTS
        $ENV{CUDA_PATH}/include
        /usr/local/cuda/include
        ${CUDAToolkit_INCLUDE_DIRS}
        ${CUDNN_ROOT_INCLUDE_DIRS}
        /usr/include
        /usr/include/x86_64-linux-gnu
        /usr/lib/cuda/include
)

# cudnn.h needs cuda toolkit headers (cudnn_version.h includes cuda_runtime.h)
find_path(CUDA_RT_INCLUDE_DIR cuda_runtime_api.h
    HINTS
        $ENV{CUDA_PATH}/include
        /usr/local/cuda/include
        ${CUDAToolkit_INCLUDE_DIRS}
)
if(CUDA_RT_INCLUDE_DIR)
    include_directories(${CUDA_RT_INCLUDE_DIR})
endif()

find_library(CUDNN_LIB cudnn
    HINTS
        $ENV{CUDA_PATH}/lib64
        /usr/local/cuda/lib64
        ${CUDAToolkit_LIBRARY_DIR}
        ${CUDNN_ROOT_LIB_DIRS}
        /usr/lib/x86_64-linux-gnu
)

# Without cuDNN the build skips this library with a warning, as cudf-jni does without libcudf, so a
# CUDA machine without cuDNN still builds the CUDA backend; tornado-cudnn then reports the fused
# SDPA path as unavailable when it is called. With TORNADO_CUDNN_REQUIRED set (release builds), a
# missing cuDNN fails the build instead of shipping SDKs without libtornado-cudnn.
if(NOT CUDA_INCLUDE_DIR OR NOT CUDNN_LIB)
    set(_tornado_cudnn_reason "no cuDNN found (looked for cudnn.h and libcudnn under $ENV{CUDA_PATH}, /usr/local/cuda, the CUDA toolkit and $ENV{CUDNN_ROOT}). Skipping the tornado-cudnn native library (the fused SDPA path will report it at runtime).")
    if(NOT "$ENV{TORNADO_CUDNN_REQUIRED}" STREQUAL "" AND NOT "$ENV{TORNADO_CUDNN_REQUIRED}" STREQUAL "0")
        message(FATAL_ERROR "TornadoVM cuDNN: ${_tornado_cudnn_reason} (TORNADO_CUDNN_REQUIRED is set, so this fails the build.)")
    endif()
    message(WARNING "TornadoVM cuDNN: ${_tornado_cudnn_reason}")
    return()
endif()

# Only the graph-API paths (fused SDPA and fused convolutions) still need a compiled shim: they are
# built on cudnn-frontend, a header-only C++ graph API with no C ABI, so java.lang.foreign cannot
# call it. The rest of the cuDNN surface is bound directly from Java (see CuDnnNativeLib), and its
# former translation unit has been deleted.
set(SOURCE_FILES "source/tornado-cudnn-sdpa.cpp" "source/tornado-cudnn-conv.cpp")
# Keeps the shim loadable on a glibc older than the build host's (see source/glibc_compat.cpp).
if(CMAKE_SYSTEM_NAME STREQUAL "Linux")
    list(APPEND SOURCE_FILES "source/glibc_compat.cpp")
endif()
add_library(tornado-cudnn SHARED ${SOURCE_FILES})


if(CUDA_INCLUDE_DIR)
    include_directories(${CUDA_INCLUDE_DIR})
endif()

if(CMAKE_HOST_WIN32)
    set_target_properties(tornado-cudnn PROPERTIES PREFIX "")
endif()

find_library(CUDART_LIB cudart
    HINTS
        $ENV{CUDA_PATH}/lib64
        /usr/local/cuda/lib64
        ${CUDAToolkit_LIBRARY_DIR}
        /usr/lib/x86_64-linux-gnu
)

# cudnn-frontend's SDPA graph path transitively includes the experimental
# sm90/sm100 prefill engine headers (see the toolkit guard comment in
# tornado-cudnn-sdpa.cpp), which call into NVRTC directly since this
# FetchContent is header-only (cudnn-frontend's own CMakeLists, which would
# otherwise select its dlopen-based NVRTC shim, is never invoked).
find_library(NVRTC_LIB nvrtc
    HINTS
        $ENV{CUDA_PATH}/lib64
        /usr/local/cuda/lib64
        ${CUDAToolkit_LIBRARY_DIR}
        /usr/lib/x86_64-linux-gnu
)

target_include_directories(tornado-cudnn PRIVATE ${cudnn_frontend_SOURCE_DIR}/include)

if(CUDNN_LIB AND CUDART_LIB AND NVRTC_LIB)
    target_link_libraries(tornado-cudnn ${JNI_LIB_DIRS} ${CUDNN_LIB} ${CUDART_LIB} ${NVRTC_LIB})
else()
    message(WARNING "Could not locate libcudnn/libcudart/libnvrtc via find_library; falling back to -lcudnn -lcudart -lnvrtc")
    target_link_libraries(tornado-cudnn ${JNI_LIB_DIRS} "-lcudnn -lcudart -lnvrtc")
endif()

message(STATUS "TornadoVM cuDNN: include=${CUDA_INCLUDE_DIR}; cudnn=${CUDNN_LIB}; nvrtc=${NVRTC_LIB}")
