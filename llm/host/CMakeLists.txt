# Host (x86-64 Linux) build of the LLM core and its test binary. Not used by Gradle.
#   cmake -S llm/host -B ~/w/build-llm-host -DCMAKE_BUILD_TYPE=Release && cmake --build ~/w/build-llm-host -j16 --target vb_llm_test
cmake_minimum_required(VERSION 3.22)
project(vb_llm_host LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_C_STANDARD 11)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()
foreach(option LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES LLAMA_BUILD_SERVER
        LLAMA_BUILD_APP LLAMA_CURL LLAMA_OPENSSL GGML_OPENMP GGML_VULKAN GGML_OPENCL GGML_CUDA GGML_METAL GGML_RPC)
    set(${option} OFF CACHE BOOL "" FORCE)
endforeach()
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE ON CACHE BOOL "" FORCE)
set(VB_LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../third_party/llama.cpp" CACHE PATH "llama.cpp checkout")
add_subdirectory("${VB_LLAMA_DIR}" llama EXCLUDE_FROM_ALL)
add_executable(vb_llm_test ../src/test/cpp/vb_llm_test.cpp ../src/main/cpp/vb_llm.cpp)
target_include_directories(vb_llm_test PRIVATE "${VB_LLAMA_DIR}/include" "${VB_LLAMA_DIR}/ggml/include")
target_link_libraries(vb_llm_test PRIVATE llama)

# JNI library for JVM tests of the Kotlin layer against the real model (needs a JDK):
#   cmake -DVB_JNI=ON ...; build target vb_llm; run gradle with -Pvb.llm.libdir=<build dir> -Pvb.llm.model=<gguf>
option(VB_JNI "build libvb_llm.so (JNI) for the host" OFF)
if(VB_JNI)
    find_package(JNI REQUIRED COMPONENTS JVM)
    add_library(vb_llm SHARED ../src/main/cpp/vb_llm.cpp ../src/main/cpp/vb_llm_jni.cpp)
    target_include_directories(vb_llm PRIVATE "${VB_LLAMA_DIR}/include" "${VB_LLAMA_DIR}/ggml/include" ${JNI_INCLUDE_DIRS})
    target_link_libraries(vb_llm PRIVATE llama)
endif()
