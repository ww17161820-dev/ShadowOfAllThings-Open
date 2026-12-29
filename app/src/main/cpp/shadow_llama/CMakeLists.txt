cmake_minimum_required(VERSION 3.22.1)
project(shadowllama C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

# 端侧原生推理桥：GGUF 解析 + 纯 C11 Transformer 前向解码（Q4_K / Q4_0 / F16 等反量化）。
# 全部源码为纯 C，不引入 libc++，因此可在 -DANDROID_STL=none 下编译（与 QuickJS 共用同一约束）。
add_library(shadow_llama SHARED
        gguf_meta.c
        gguf_file.c
        qwen_tokenizer.c
        qwen_decode.c
        shadow_llama_bridge.c)

target_include_directories(shadow_llama PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

target_compile_options(shadow_llama PRIVATE
        -O3
        -fvisibility=hidden
        -Wno-unused-parameter
        -Wno-unused-function)

# 解码算子内核默认编入：未编入时 JNI 会如实返回 KERNEL_NOT_COMPILED，但默认必须真的能推理。
option(SHADOW_DECODER_KERNEL "编入内置 Transformer 解码算子内核" ON)
if (SHADOW_DECODER_KERNEL)
    target_compile_definitions(shadow_llama PRIVATE SHADOW_DECODER_KERNEL=1)
endif ()

find_library(log-lib log)
target_link_libraries(shadow_llama ${log-lib} m)

# Android 15+ 16KB 页设备兼容
target_link_options(shadow_llama PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384")
