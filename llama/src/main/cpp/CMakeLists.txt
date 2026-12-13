cmake_minimum_required(VERSION 3.31.6)
project("sae-llama" VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(DEFINED ANDROID_ABI)
    message(STATUS "Sae Model Studio target ABI: ${ANDROID_ABI}")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
        set(GGML_CPU_ARM_ARCH "armv8-a" CACHE STRING "" FORCE)
        set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
        set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(GGML_SYSTEM_ARCH "x86" CACHE STRING "" FORCE)
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
        set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    else()
        message(FATAL_ERROR "Unsupported ABI for Sae Model Studio: ${ANDROID_ABI}")
    endif()
endif()

set(LOCAL_LLAMA_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp")

if(EXISTS "${LOCAL_LLAMA_DIR}/CMakeLists.txt")
    message(STATUS "Using local llama.cpp source at ${LOCAL_LLAMA_DIR}")
    set(LLAMA_SRC "${LOCAL_LLAMA_DIR}")
    add_subdirectory("${LLAMA_SRC}" build-llama)
else()
    message(STATUS "Fetching pinned ggml-org/llama.cpp source via FetchContent...")
    include(FetchContent)
    set(LLAMA_COMMIT "6790357d4f99d81e3ead72b4e7f64e33467d6066")
    FetchContent_Declare(
        llama_cpp
        URL "https://github.com/ggml-org/llama.cpp/archive/${LLAMA_COMMIT}.tar.gz"
        DOWNLOAD_EXTRACT_TIMESTAMP TRUE
    )
    FetchContent_MakeAvailable(llama_cpp)
    set(LLAMA_SRC "${llama_cpp_SOURCE_DIR}")
endif()

add_library(sae_llama SHARED
    sae_llama_jni.cpp
)

target_compile_definitions(sae_llama PRIVATE
    GGML_SYSTEM_ARCH=${GGML_SYSTEM_ARCH}
    GGML_CPU_KLEIDIAI=$<BOOL:${GGML_CPU_KLEIDIAI}>
    GGML_OPENMP=$<BOOL:${GGML_OPENMP}>
)

target_include_directories(sae_llama PRIVATE
    ${LLAMA_SRC}
    ${LLAMA_SRC}/common
    ${LLAMA_SRC}/include
    ${LLAMA_SRC}/ggml/include
    ${LLAMA_SRC}/ggml/src
)

target_link_libraries(sae_llama
    llama
    llama-common
    android
    log
)

target_link_options(sae_llama PRIVATE
    -Wl,--gc-sections
    -Wl,--strip-all
)
