/* 端侧推理 · GGUF 权重文件读取（纯 C11，无 STL / 无第三方库）
 *
 * 只做“把权重文件按 GGUF v2/v3 规范读进来”这一件事：
 *  · 元数据标量（层数 / 维度 / 头数 / RoPE 基频 / RMS eps 等）
 *  · 词表与合并表（Qwen2/Qwen3 的 tokenizer.ggml.tokens / merges / token_type）
 *  · 张量表（名字、维度、量化类型、相对 data 段偏移）
 * 全部数据通过 mmap 只读映射，不复制 400MB 权重进堆，8GB 运存手机不会 OOM。
 */
#ifndef SL_GGUF_FILE_H
#define SL_GGUF_FILE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define SL_ERR_MAX 192
#define SL_NAME_MAX 96
#define SL_MAX_TOKENS 262144
#define SL_MAX_MERGES 524288

/* GGML 量化类型（与 ggml 类型编号一致） */
enum {
    SL_TYPE_F32 = 0,
    SL_TYPE_F16 = 1,
    SL_TYPE_Q4_0 = 2,
    SL_TYPE_Q4_1 = 3,
    SL_TYPE_Q5_0 = 6,
    SL_TYPE_Q5_1 = 7,
    SL_TYPE_Q8_0 = 8,
    SL_TYPE_Q8_1 = 9,
    SL_TYPE_Q2_K = 10,
    SL_TYPE_Q3_K = 11,
    SL_TYPE_Q4_K = 12,
    SL_TYPE_Q5_K = 13,
    SL_TYPE_Q6_K = 14
};

typedef struct {
    char name[SL_NAME_MAX];
    uint32_t n_dims;
    uint64_t dims[4];
    uint32_t type;
    uint64_t offset;
    uint64_t n_elements;
} sl_tensor;

typedef struct {
    const char *ptr;
    uint32_t len;
} sl_str;

typedef struct {
    void *map;
    size_t size;
    /* APK 内未压缩资产按 fd + 偏移 mmap 时，逻辑起点可能与页对齐起点不同：
     * map_raw/map_bytes 保存 munmap 真正需要的原始区间，map 始终指向逻辑文件第 0 字节。 */
    void *map_raw;
    size_t map_bytes;

    sl_tensor *tensors;
    size_t n_tensors;
    uint64_t data_offset;

    sl_str *tokens;
    size_t n_tokens;
    sl_str *merges;
    size_t n_merges;
    int32_t *token_types;
    size_t n_token_types;

    int n_layer;
    int n_embd;
    int n_head;
    int n_head_kv;
    int n_ff;
    int n_ctx_train;
    float rope_theta;
    float rms_eps;
    int eos_id;
    int bos_id;
    int eos_im_end;
    /* v5.1.3 Gemma 家族：head_dim 可与 n_embd/n_head 不等；滑动窗口按层交替；软截断（Gemma2）可选。 */
    int head_dim;
    int sliding_window;
    int sw_pattern_len;
    unsigned char sw_pattern[64];
    float attn_softcap;
    float final_softcap;
    int spm; /* 1 = SentencePiece 词表（Gemma），0 = 字节级 BPE（Qwen） */
    char arch[32];

    char error[SL_ERR_MAX];
} sl_model;

/* 打开并解析权重；失败返回 NULL，err 写入具体原因（路径为空 / 截断 / 非 GGUF / 架构不支持）。 */
sl_model *sl_model_open(const char *path, char *err, size_t err_size);

/* 直接从已打开 fd 的 [offset, offset+length) 区间 mmap（用于 APK 内未压缩资产零拷贝加载）。
 * 不拥有 fd 生命周期，函数返回前完成 mmap，调用方可立即关闭 fd；失败语义同 sl_model_open。 */
sl_model *sl_model_open_fd(int fd, int64_t offset, int64_t length, char *err, size_t err_size);
void sl_model_close(sl_model *m);

const sl_tensor *sl_model_tensor(const sl_model *m, const char *name);

/* 张量原始字节指针与长度；越界/未知类型返回 NULL（绝不做越界读）。 */
const uint8_t *sl_tensor_data(const sl_model *m, const sl_tensor *t, uint64_t *bytes);

/* 该量化类型每个 block 的元素数与字节数；未知类型返回 0。 */
int sl_type_block_size(int type);
int sl_type_bytes(int type);

/* 反量化一行到 dst（n 个 float）；成功返回写入元素数，失败返回 -1。 */
long sl_dequant(const uint8_t *src, int type, float *dst, uint64_t n);

#ifdef __cplusplus
}
#endif

#endif /* SL_GGUF_FILE_H */
