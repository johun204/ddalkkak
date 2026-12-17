cmake_minimum_required(VERSION 3.22)
project(fstllm C CXX)

set(CMAKE_CXX_STANDARD 17)

# llama.cpp 는 정적 라이브러리로 묶어 libfstllm.so 하나만 만든다
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
# 실기기(폴드8)에서 Q4_K 8x8 재배열 커널(ggml_gemm_q4_K_8x8_q8_K)이 이미지 디코딩 중 SIGSEGV → 재배열 끔
set(GGML_CPU_REPACK OFF CACHE BOOL "" FORCE)
# 폴드8(SM8850) 기준: dotprod·i8mm·fp16 사용
set(GGML_CPU_ARM_ARCH "armv8.6-a+dotprod+i8mm+fp16" CACHE STRING "" FORCE)

set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp)
add_subdirectory(${LLAMA_SRC} build-llama)

add_library(fstllm SHARED fst_llm.cpp)
target_link_libraries(fstllm mtmd llama ggml android log)
