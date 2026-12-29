/* 端侧原生推理桥 · GGUF 元数据解析（纯 C11，无 STL 依赖）
 *
 * 之所以用纯 C：工程侧 CMake 以 -DANDROID_STL=none 编译（QuickJS 只需要 C 运行时），
 * 引入 libc++ 会额外增加 APK 体积与 ABI 风险；解析 GGUF 头本身不需要任何 C++ 设施。
 *
 * 诚实边界：本文件只负责「读懂权重文件」；Transformer 前向解码未编入内核时，
 * JNI 层明确返回 KERNEL_NOT_COMPILED，Kotlin 侧如实回落，不假装能推理。
 */
#ifndef SHADOW_GGUF_META_H
#define SHADOW_GGUF_META_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

#define SHADOW_GGUF_ARCH_MAX 64
#define SHADOW_GGUF_NAME_MAX 64
#define SHADOW_GGUF_ERROR_MAX 128

typedef struct {
    int valid;
    unsigned int version;
    unsigned long long tensor_count;
    unsigned long long kv_count;
    char architecture[SHADOW_GGUF_ARCH_MAX];
    char name[SHADOW_GGUF_NAME_MAX];
    char error[SHADOW_GGUF_ERROR_MAX];
} shadow_gguf_info;

/* 解析 GGUF v2/v3 头部与元数据；越界/截断/未知类型返回 valid=0 并写明原因。 */
shadow_gguf_info shadow_gguf_read(const char *path, unsigned long long max_meta_bytes);

/* 单行协议串：OK|v=3|tensors=291|kv=24|arch=qwen2|name=... 或 ERR|原因 */
void shadow_gguf_describe(const shadow_gguf_info *info, char *out, size_t out_size);

#ifdef __cplusplus
}
#endif

#endif /* SHADOW_GGUF_META_H */
