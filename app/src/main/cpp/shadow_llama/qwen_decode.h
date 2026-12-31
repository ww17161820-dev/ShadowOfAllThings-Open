/* Qwen2/Qwen3 Transformer 前向解码（纯 C11，无 STL / 无第三方库）
 *
 * 覆盖：词嵌入行取用、RMSNorm、RoPE（rotate-half）、GQA 因果注意力、SwiGLU FFN、
 * KV cache、最终输出投影与贪心采样；按层反量化（不整模型展开），8GB 运存手机可跑。
 *
 * 诚实边界：这里只做数学计算，不承诺具体 token/s；实际速度由调用方实测并如实展示。
 */
#ifndef SL_QWEN_DECODE_H
#define SL_QWEN_DECODE_H

#include <stddef.h>

#include "gguf_file.h"
#include "qwen_tokenizer.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct sl_session sl_session;

/* 增量文本回调：由 JNI 层桥接到 Kotlin，逐段吐出已解码的中文/英文片段。 */
typedef void (*sl_delta_fn)(void *user, const char *text, int len);

/* 打断回调：返回非 0 时立即停止生成（已产出的文本照常回放，不丢）。 */
typedef int (*sl_cancel_fn)(void *user);

sl_session *sl_session_open(const char *path, int n_ctx, char *err, size_t err_size);
/* 从 APK 内未压缩资产的 fd 区间零拷贝打开（mmap 后不持有 fd）；语义同 sl_session_open。 */
sl_session *sl_session_open_fd(int fd, int64_t offset, int64_t length, int n_ctx, char *err,
                               size_t err_size);
void sl_session_close(sl_session *s);

/* 会话配置单行串：layers=..|embd=..|heads=..|kv=..|ff=..|ctx=..|vocab=..|arch=.. */
void sl_session_info(const sl_session *s, char *out, size_t out_size);

/**
 * 生成：prompt 为已按对话模板拼好的纯文本。
 * 返回实际生成的 token 数；-1 表示失败，err 写明具体原因（绝不返回假文本）。
 */
int sl_session_generate(sl_session *s, const char *prompt, int max_tokens, sl_delta_fn cb,
                        void *user, sl_cancel_fn cancel, void *cancel_user, char *err,
                        size_t err_size);

/**
 * 诊断/对账用：按给定 token id 序列前向一次，logits 留在会话里，
 * 供 [sl_session_copy_logits] 拷出与参考实现逐元素对比（不参与线上生成）。
 */
int sl_session_eval(sl_session *s, const int *ids, int n_ids, char *err, size_t err_size);

/* 拷出最近一次前向的 logits（最多 n 个），返回实际拷贝数量。 */
int sl_session_copy_logits(const sl_session *s, float *out, int n);

#ifdef __cplusplus
}
#endif

#endif /* SL_QWEN_DECODE_H */
