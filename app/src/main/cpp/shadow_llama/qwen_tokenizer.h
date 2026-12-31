/* Qwen2/Qwen3 字节级 BPE 分词器（纯 C11）
 *
 * 词表与合并表直接从 GGUF 元数据读取（tokenizer.ggml.tokens / merges / token_type），
 * 不内嵌任何外部词表文件；字节↔Unicode 映射与 GPT-2/Qwen 的 byte-level BPE 一致。
 */
#ifndef SL_QWEN_TOKENIZER_H
#define SL_QWEN_TOKENIZER_H

#include "gguf_file.h"

#ifdef __cplusplus
extern "C" {
#endif

#define SL_TOK_MAX_PIECE 48

typedef struct {
    const sl_model *model;
    int32_t *vocab_bucket;
    size_t vocab_mask;
    int32_t *merge_bucket;
    size_t merge_mask;
    int32_t byte_of_cp[0x400];
    uint32_t cp_of_byte[256];
    int ready;
} sl_tokenizer;

/* 构建词表哈希；词表缺失或为空返回 0（调用方必须诚实报错，不得退回假分词）。 */
int sl_tok_init(const sl_model *model, sl_tokenizer *tok);
void sl_tok_free(sl_tokenizer *tok);

/* 文本 → token id 序列；返回写入数量，max_ids 不足时截断并返回已写入数。 */
int sl_tok_encode(const sl_tokenizer *tok, const char *text, int *out_ids, int max_ids);

/* 精确查词表里某个 token 串的 id（如 <bos> / <start_of_turn>）；不存在返回 -1。 */
int sl_tok_lookup(const sl_tokenizer *tok, const char *text);

/* 单个 token → UTF-8 字节串；返回字节数（可能为 0，如控制符）。 */
int sl_tok_piece(const sl_tokenizer *tok, int id, char *out, size_t out_size);

#ifdef __cplusplus
}
#endif

#endif /* SL_QWEN_TOKENIZER_H */
