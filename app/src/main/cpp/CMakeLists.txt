cmake_minimum_required(VERSION 3.22.1)
project(shadowquickjs C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

add_library(shadowquickjs SHARED
        shadow_qjs_core.c
        quickjs_jni.c
        quickjs/quickjs.c
        quickjs/libregexp.c
        quickjs/libunicode.c
        quickjs/cutils.c
        quickjs/xsum.c)

target_include_directories(shadowquickjs PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${CMAKE_CURRENT_SOURCE_DIR}/quickjs)

target_compile_options(shadowquickjs PRIVATE        -O2
        -fvisibility=hidden
        -D_GNU_SOURCE
        -Wno-unused-parameter
        -Wno-unused-variable
        -Wno-unused-function
        -Wno-sign-compare
        -Wno-unused-but-set-variable)

find_library(log-lib log)
target_link_libraries(shadowquickjs ${log-lib} m)

# Android 15+ 16KB 页设备兼容：链接阶段把 LOAD 段对齐到 0x4000
target_link_options(shadowquickjs PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384")

# 端侧原生推理桥（libshadow_llama）：GGUF 解析 + 纯 C11 反量化 + Qwen 前向解码
# 解码算子内核默认编入（SHADOW_DECODER_KERNEL=ON）；显式 -DSHADOW_DECODER_KERNEL=OFF 时才退回
# 仅元数据解析，此时 JNI 如实返回 KERNEL_NOT_COMPILED。
add_subdirectory(shadow_llama)

# 真 PTY（libshadowpty）：forkpty + poll + TIOCSWINSZ，给内置终端用
add_library(shadowpty SHARED
        shadow_pty/shadow_pty.c)
target_link_libraries(shadowpty ${log-lib})
target_link_options(shadowpty PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384")
