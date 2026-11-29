# Native layer of the :llm module: llama.cpp (pinned fork, CPU only) + the Vibeboard scoring core + JNI.
cmake_minimum_required(VERSION 3.22)
project(vb_llm LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Optimised native code in every Gradle build type: a Debug llama.cpp is unusably slow on a phone.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

set(VB_LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/llama.cpp" CACHE PATH "llama.cpp checkout")
if(NOT EXISTS "${VB_LLAMA_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "third_party/llama.cpp is empty: run `git submodule update --init third_party/llama.cpp`")
endif()

foreach(option LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES LLAMA_BUILD_SERVER
        LLAMA_BUILD_APP LLAMA_BUILD_MTMD LLAMA_CURL LLAMA_OPENSSL GGML_OPENMP GGML_VULKAN GGML_OPENCL GGML_HEXAGON
        GGML_CUDA GGML_METAL GGML_RPC GGML_LLAMAFILE GGML_NATIVE)
    set(${option} OFF CACHE BOOL "" FORCE)
endforeach()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    # Phones differ in CPU features (dotprod, i8mm, SVE...): ship every CPU variant as its own library and let
    # ggml pick the best one the running CPU supports (never an illegal instruction on older devices).
    set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
    set(VB_BACKEND_DL ON)
else()
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)   # x86_64 emulator: one static baseline CPU backend
endif()

# 16 KB page-size compatible libraries (Android 15+ devices with 16 KB pages), for every library we build.
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
set(CMAKE_MODULE_LINKER_FLAGS "${CMAKE_MODULE_LINKER_FLAGS} -Wl,-z,max-page-size=16384")

# No path of the build machine in the binaries: source paths compiled into assertion messages and debug information are
# written relative to the repository (they were absolute paths of the machine that built the APK).
get_filename_component(VB_REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
add_compile_options("-ffile-prefix-map=${VB_REPO_ROOT}/=")
add_subdirectory("${VB_LLAMA_DIR}" llama EXCLUDE_FROM_ALL)

add_library(vb_llm SHARED vb_llm.cpp vb_llm_jni.cpp)
target_include_directories(vb_llm PRIVATE "${VB_LLAMA_DIR}/include" "${VB_LLAMA_DIR}/ggml/include")
target_link_libraries(vb_llm PRIVATE llama log)
if(VB_BACKEND_DL)
    target_compile_definitions(vb_llm PRIVATE VB_BACKEND_DL=1)
    # the CPU variants are loaded at run time, so nothing links them: build them with the library
    foreach(variant android_armv8.0_1 android_armv8.2_1 android_armv8.2_2 android_armv8.6_1 android_armv9.0_1
            android_armv9.2_1 android_armv9.2_2)
        if(TARGET ggml-cpu-${variant})
            add_dependencies(vb_llm ggml-cpu-${variant})
        endif()
    endforeach()
endif()
