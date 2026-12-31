#include "qwen_decode.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define SL_MAX_CTX 4096
#define SL_MIN_CTX 256

struct sl_session {
    sl_model *model;
    sl_tokenizer tok;
    int n_ctx;
    int n_embd;
    int n_head;
    int n_head_kv;
    int head_dim;
    int kv_dim;
    int q_dim;
    int n_ff;
    int n_layer;
    int n_vocab;
    int group; /* n_head / n_head_kv */

    /* Gemma 家族（v5.1.3）：四段 norm / GeGLU / QK-norm / 分层 RoPE / 滑动窗口 / 软截断 */
    int is_gemma;
    int sliding_window;
    int sw_len;
    unsigned char sw[64];
    float attn_softcap;
    float final_softcap;
    float rope_theta_local;
    int qk_norm_dim;

    float *x;
    float *xb;
    float *xb2;
    float *h1;
    float *h2;
    float *q;
    float *norm;
    float *att;
    float *scratch;
    size_t scratch_cap;
    float *row;
    float *freq;
    float *freq_local;
    float *k_cache;
    float *v_cache;
    float *logits;
    int *ids;
    int ids_cap;
};

static int fail(char *err, size_t err_size, const char *why) {
    if (err != NULL && err_size > 0) snprintf(err, err_size, "%s", why);
    return 0;
}

static void *xcalloc(size_t n, size_t sz) { return calloc(n ? n : 1, sz); }

/* 从任意元素偏移反量化 count 个元素（行起点不必对齐 block）。 */
static int dequant_range(const uint8_t *base, int type, uint64_t elem_start, uint64_t count,
                         float *dst) {
    int bs = sl_type_block_size(type);
    int bb = sl_type_bytes(type);
    uint64_t blk, off, done = 0;
    float tmp[256];
    if (bs <= 0 || bb <= 0 || base == NULL) return 0;
    if (bs == 1) {
        return sl_dequant(base + elem_start * (uint64_t) bb, type, dst, count) == (long) count;
    }
    blk = elem_start / (uint64_t) bs;
    off = elem_start % (uint64_t) bs;
    while (done < count) {
        uint64_t take = (uint64_t) bs - off;
        if (take > count - done) take = count - done;
        if (sl_dequant(base + blk * (uint64_t) bb, type, tmp, (uint64_t) bs) != (long) bs) return 0;
        memcpy(dst + done, tmp + off, (size_t) take * sizeof(float));
        done += take;
        blk++;
        off = 0;
    }
    return 1;
}

/* 整张量反量化到 scratch（要求整张量元素数是 block 的整数倍，否则诚实失败）。 */
static float *load_tensor(sl_session *s, const char *name, uint64_t *n_out) {
    const sl_tensor *t = sl_model_tensor(s->model, name);
    const uint8_t *p;
    uint64_t bytes = 0;
    if (n_out != NULL) *n_out = 0;
    if (t == NULL) return NULL;
    if (t->n_elements > (uint64_t) s->scratch_cap) return NULL;
    p = sl_tensor_data(s->model, t, &bytes);
    if (p == NULL) return NULL;
    if (sl_dequant(p, (int) t->type, s->scratch, t->n_elements) != (long) t->n_elements) return NULL;
    if (n_out != NULL) *n_out = t->n_elements;
    return s->scratch;
}

static void matmul_vec(float *out, const float *w, const float *x, int n_out, int n_in) {
    int o, i;
    for (o = 0; o < n_out; ++o) {
        const float *row = w + (size_t) o * (size_t) n_in;
        float acc = 0.0f;
        for (i = 0; i < n_in; ++i) acc += row[i] * x[i];
        out[o] = acc;
    }
}

static void rmsnorm(float *out, const float *x, const float *w, int n, float eps) {
    float ss = 0.0f;
    float scale;
    int i;
    for (i = 0; i < n; ++i) ss += x[i] * x[i];
    ss = ss / (float) n + eps;
    scale = 1.0f / sqrtf(ss);
    for (i = 0; i < n; ++i) out[i] = w[i] * x[i] * scale;
}

static void rope_apply(const float *freq, int head_dim, float *v, int n_heads, int pos) {
    int h, i;
    int hd = head_dim;
    for (h = 0; h < n_heads; ++h) {
        float *base = v + (size_t) h * (size_t) hd;
        for (i = 0; i < hd / 2; ++i) {
            float val = (float) pos * freq[i];
            float c = cosf(val);
            float sn = sinf(val);
            float x0 = base[i];
            float x1 = base[i + hd / 2];
            base[i] = x0 * c - x1 * sn;
            base[i + hd / 2] = x0 * sn + x1 * c;
        }
    }
}

static void softmax(float *v, int n) {
    float max = v[0];
    float sum = 0.0f;
    int i;
    for (i = 1; i < n; ++i) if (v[i] > max) max = v[i];
    for (i = 0; i < n; ++i) {
        v[i] = expf(v[i] - max);
        sum += v[i];
    }
    if (sum <= 0.0f) sum = 1.0f;
    for (i = 0; i < n; ++i) v[i] /= sum;
}

static int ensure_ids(sl_session *s, int cap) {
    int *p;
    if (cap <= s->ids_cap) return 1;
    p = (int *) realloc(s->ids, sizeof(int) * (size_t) cap);
    if (p == NULL) return 0;
    s->ids = p;
    s->ids_cap = cap;
    return 1;
}

/* --------------------------- Gemma 家族前向（GeGLU + 四段 norm + QK-norm + 滑动窗口） --------- */

static float gelu_tanh(float v) {
    /* gelu_pytorch_tanh：Gemma 官方激活 */
    float c = 0.7978845608f * (v + 0.044715f * v * v * v);
    return 0.5f * v * (1.0f + tanhf(c));
}

/* 按 head_dim 逐头做 RMSNorm（Gemma QK-norm），weight 长度 = head_dim。 */
static void rmsnorm_heads(const float *w, float *v, int n_heads, int head_dim, float eps) {
    int h, i;
    for (h = 0; h < n_heads; ++h) {
        float *base = v + (size_t) h * (size_t) head_dim;
        float ss = 0.0f;
        float scale;
        for (i = 0; i < head_dim; ++i) ss += base[i] * base[i];
        ss = ss / (float) head_dim + eps;
        scale = 1.0f / sqrtf(ss);
        for (i = 0; i < head_dim; ++i) base[i] = w[i] * base[i] * scale;
    }
}

/* 取 1D 归一化权重到 dst（长度 n），返回 1/0。 */
static int load_row(const sl_model *m, const char *name, int n, float *dst) {
    const sl_tensor *t = sl_model_tensor(m, name);
    const uint8_t *p;
    uint64_t bytes = 0;
    if (t == NULL || n <= 0) return 0;
    p = sl_tensor_data(m, t, &bytes);
    if (p == NULL) return 0;
    return dequant_range(p, (int) t->type, 0, (uint64_t) n, dst);
}

static int is_local_layer(const sl_session *s, int layer) {
    if (s->sliding_window <= 0) return 0;
    if (s->sw_len > 0) {
        if (layer < s->sw_len) return s->sw[layer] ? 1 : 0;
        return 0;
    }
    /* 元数据没给 per-layer 模式时的兜底：Gemma3 官方 5 局部 + 1 全局 */
    return ((layer % 6) == 5) ? 0 : 1;
}

static int forward_token_gemma(sl_session *s, int token, int pos, int need_logits, char *err,
                               size_t err_size) {
    const sl_model *m = s->model;
    const sl_tensor *emb = sl_model_tensor(m, "token_embd.weight");
    const uint8_t *emb_data;
    uint64_t emb_bytes = 0;
    char name[64];
    int layer;
    float emb_scale;

    if (emb == NULL) return fail(err, err_size, "权重缺少 token_embd.weight");
    emb_data = sl_tensor_data(m, emb, &emb_bytes);
    if (emb_data == NULL) return fail(err, err_size, "词嵌入张量越界");
    if (token < 0 || (uint64_t) token >= emb->dims[1]) {
        return fail(err, err_size, "token id 超出词表范围");
    }
    if (!dequant_range(emb_data, (int) emb->type, (uint64_t) token * (uint64_t) s->n_embd,
                       (uint64_t) s->n_embd, s->x)) {
        return fail(err, err_size, "词嵌入行反量化失败");
    }
    emb_scale = sqrtf((float) s->n_embd);
    {
        int i;
        for (i = 0; i < s->n_embd; ++i) s->x[i] *= emb_scale;
    }

    for (layer = 0; layer < s->n_layer; ++layer) {
        const sl_tensor *tn;
        const uint8_t *tp;
        uint64_t bytes = 0;
        float *w;
        int h;
        int local = is_local_layer(s, layer);
        const float *freq = local ? s->freq_local : s->freq;

        /* 1) attn_norm → q/k/v */
        snprintf(name, sizeof(name), "blk.%d.attn_norm.weight", layer);
        if (!load_row(m, name, s->n_embd, s->norm)) {
            return fail(err, err_size, "权重缺少 blk.N.attn_norm.weight");
        }
        rmsnorm(s->xb, s->x, s->norm, s->n_embd, m->rms_eps);

        snprintf(name, sizeof(name), "blk.%d.attn_q.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "attn_q 权重缺失或反量化失败");
        matmul_vec(s->q, w, s->xb, s->q_dim, s->n_embd);

        {
            float *krow = s->k_cache +
                ((size_t) layer * (size_t) s->n_ctx + (size_t) pos) * (size_t) s->kv_dim;
            float *vrow = s->v_cache +
                ((size_t) layer * (size_t) s->n_ctx + (size_t) pos) * (size_t) s->kv_dim;
            snprintf(name, sizeof(name), "blk.%d.attn_k.weight", layer);
            w = load_tensor(s, name, NULL);
            if (w == NULL) return fail(err, err_size, "attn_k 权重缺失或反量化失败");
            matmul_vec(krow, w, s->xb, s->kv_dim, s->n_embd);
            snprintf(name, sizeof(name), "blk.%d.attn_v.weight", layer);
            w = load_tensor(s, name, NULL);
            if (w == NULL) return fail(err, err_size, "attn_v 权重缺失或反量化失败");
            matmul_vec(vrow, w, s->xb, s->kv_dim, s->n_embd);
        }

        /* 2) QK-norm（Gemma3 有，Gemma2 无：张量存在才做，绝不凭空加） */
        snprintf(name, sizeof(name), "blk.%d.attn_q_norm.weight", layer);
        tn = sl_model_tensor(m, name);
        if (tn != NULL) {
            if (!load_row(m, name, s->head_dim, s->row)) {
                return fail(err, err_size, "attn_q_norm 反量化失败");
            }
            rmsnorm_heads(s->row, s->q, s->n_head, s->head_dim, m->rms_eps);
        }
        snprintf(name, sizeof(name), "blk.%d.attn_k_norm.weight", layer);
        tn = sl_model_tensor(m, name);
        if (tn != NULL) {
            float *krow = s->k_cache +
                ((size_t) layer * (size_t) s->n_ctx + (size_t) pos) * (size_t) s->kv_dim;
            if (!load_row(m, name, s->head_dim, s->row)) {
                return fail(err, err_size, "attn_k_norm 反量化失败");
            }
            rmsnorm_heads(s->row, krow, s->n_head_kv, s->head_dim, m->rms_eps);
        }

        /* 3) RoPE（局部层用局部基频，全局层用全局基频） */
        rope_apply(freq, s->head_dim, s->q, s->n_head, pos);
        {
            float *krow = s->k_cache +
                ((size_t) layer * (size_t) s->n_ctx + (size_t) pos) * (size_t) s->kv_dim;
            rope_apply(freq, s->head_dim, krow, s->n_head_kv, pos);
        }

        /* 4) 因果注意力（局部层限制在滑动窗口内） */
        {
            float scale = 1.0f / sqrtf((float) s->head_dim);
            int lo = 0;
            if (local && s->sliding_window > 0 && pos - s->sliding_window + 1 > 0) {
                lo = pos - s->sliding_window + 1;
            }
            for (h = 0; h < s->n_head; ++h) {
                int kvh = (s->group > 1) ? h / s->group : h;
                const float *qh = s->q + (size_t) h * (size_t) s->head_dim;
                float *out = s->xb + (size_t) h * (size_t) s->head_dim;
                int t, i;
                if (kvh >= s->n_head_kv) kvh = s->n_head_kv - 1;
                for (t = lo; t <= pos; ++t) {
                    const float *krow = s->k_cache +
                        ((size_t) layer * (size_t) s->n_ctx + (size_t) t) * (size_t) s->kv_dim +
                        (size_t) kvh * (size_t) s->head_dim;
                    float acc = 0.0f;
                    for (i = 0; i < s->head_dim; ++i) acc += qh[i] * krow[i];
                    acc *= scale;
                    if (s->attn_softcap > 0.0f) {
                        acc = s->attn_softcap * tanhf(acc / s->attn_softcap);
                    }
                    s->att[t - lo] = acc;
                }
                softmax(s->att, pos - lo + 1);
                for (i = 0; i < s->head_dim; ++i) out[i] = 0.0f;
                for (t = lo; t <= pos; ++t) {
                    const float *vrow = s->v_cache +
                        ((size_t) layer * (size_t) s->n_ctx + (size_t) t) * (size_t) s->kv_dim +
                        (size_t) kvh * (size_t) s->head_dim;
                    float wgt = s->att[t - lo];
                    for (i = 0; i < s->head_dim; ++i) out[i] += wgt * vrow[i];
                }
            }
        }

        /* 5) 输出投影 + post_attention_norm（Gemma 的 sandwich norm） */
        snprintf(name, sizeof(name), "blk.%d.attn_output.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "attn_output 权重缺失或反量化失败");
        matmul_vec(s->xb2, w, s->xb, s->n_embd, s->q_dim);
        snprintf(name, sizeof(name), "blk.%d.post_attention_norm.weight", layer);
        if (load_row(m, name, s->n_embd, s->norm)) {
            rmsnorm(s->row, s->xb2, s->norm, s->n_embd, m->rms_eps);
            {
                int i;
                for (i = 0; i < s->n_embd; ++i) s->x[i] += s->row[i];
            }
        } else {
            int i;
            for (i = 0; i < s->n_embd; ++i) s->x[i] += s->xb2[i];
        }

        /* 6) ffn_norm → GeGLU → down → post_ffw_norm */
        snprintf(name, sizeof(name), "blk.%d.ffn_norm.weight", layer);
        if (!load_row(m, name, s->n_embd, s->norm)) {
            return fail(err, err_size, "权重缺少 blk.N.ffn_norm.weight");
        }
        rmsnorm(s->xb, s->x, s->norm, s->n_embd, m->rms_eps);

        snprintf(name, sizeof(name), "blk.%d.ffn_gate.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "ffn_gate 权重缺失或反量化失败");
        matmul_vec(s->h1, w, s->xb, s->n_ff, s->n_embd);
        snprintf(name, sizeof(name), "blk.%d.ffn_up.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "ffn_up 权重缺失或反量化失败");
        matmul_vec(s->h2, w, s->xb, s->n_ff, s->n_embd);
        {
            int i;
            for (i = 0; i < s->n_ff; ++i) s->h1[i] = gelu_tanh(s->h1[i]) * s->h2[i];
        }
        snprintf(name, sizeof(name), "blk.%d.ffn_down.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "ffn_down 权重缺失或反量化失败");
        matmul_vec(s->xb2, w, s->h1, s->n_embd, s->n_ff);
        snprintf(name, sizeof(name), "blk.%d.post_ffw_norm.weight", layer);
        if (load_row(m, name, s->n_embd, s->norm)) {
            rmsnorm(s->row, s->xb2, s->norm, s->n_embd, m->rms_eps);
            {
                int i;
                for (i = 0; i < s->n_embd; ++i) s->x[i] += s->row[i];
            }
        } else {
            int i;
            for (i = 0; i < s->n_embd; ++i) s->x[i] += s->xb2[i];
        }
        (void) tp;
        (void) bytes;
    }

    if (!need_logits) return 1;

    if (!load_row(m, "output_norm.weight", s->n_embd, s->norm)) {
        return fail(err, err_size, "权重缺少 output_norm.weight");
    }
    rmsnorm(s->xb, s->x, s->norm, s->n_embd, m->rms_eps);
    {
        const sl_tensor *ow = sl_model_tensor(m, "output.weight");
        const uint8_t *data;
        uint64_t bytes = 0;
        int type;
        int v;
        if (ow == NULL) ow = sl_model_tensor(m, "token_embd.weight");
        if (ow == NULL) return fail(err, err_size, "缺少输出投影与词嵌入");
        data = sl_tensor_data(m, ow, &bytes);
        if (data == NULL) return fail(err, err_size, "输出投影张量越界");
        type = (int) ow->type;
        if (ow->n_elements < (uint64_t) s->n_vocab * (uint64_t) s->n_embd) {
            return fail(err, err_size, "输出投影行数与词表不一致（tied embedding 不匹配）");
        }
        for (v = 0; v < s->n_vocab; ++v) {
            float acc = 0.0f;
            int i;
            if (!dequant_range(data, type, (uint64_t) v * (uint64_t) s->n_embd,
                               (uint64_t) s->n_embd, s->row)) {
                return fail(err, err_size, "输出投影行反量化失败");
            }
            for (i = 0; i < s->n_embd; ++i) acc += s->row[i] * s->xb[i];
            if (s->final_softcap > 0.0f) {
                acc = s->final_softcap * tanhf(acc / s->final_softcap);
            }
            s->logits[v] = acc;
        }
    }
    return 1;
}

/* 单 token 前向：填充 KV cache；need_logits=1 时额外算输出 logits。 */
static int forward_token(sl_session *s, int token, int pos, int need_logits, char *err,
                         size_t err_size) {
    const sl_model *m = s->model;
    const sl_tensor *emb;
    const uint8_t *emb_data;
    uint64_t emb_bytes = 0;
    char name[64];
    int layer;

    if (s->is_gemma) return forward_token_gemma(s, token, pos, need_logits, err, err_size);

    emb = sl_model_tensor(m, "token_embd.weight");
    if (emb == NULL) return fail(err, err_size, "权重缺少 token_embd.weight");
    emb_data = sl_tensor_data(m, emb, &emb_bytes);
    if (emb_data == NULL) return fail(err, err_size, "词嵌入张量越界");
    if (token < 0 || (uint64_t) token >= emb->dims[1]) {
        return fail(err, err_size, "token id 超出词表范围");
    }
    if (!dequant_range(emb_data, (int) emb->type, (uint64_t) token * (uint64_t) s->n_embd,
                       (uint64_t) s->n_embd, s->x)) {
        return fail(err, err_size, "词嵌入行反量化失败");
    }

    for (layer = 0; layer < s->n_layer; ++layer) {
        const sl_tensor *tn;
        const uint8_t *tp;
        uint64_t bytes = 0;
        float *w;
        int h;

        snprintf(name, sizeof(name), "blk.%d.attn_norm.weight", layer);
        tn = sl_model_tensor(m, name);
        if (tn == NULL) return fail(err, err_size, "权重缺少 blk.N.attn_norm.weight");
        tp = sl_tensor_data(m, tn, &bytes);
        if (tp == NULL) return fail(err, err_size, "attn_norm 张量越界");
        if (!dequant_range(tp, (int) tn->type, 0, (uint64_t) s->n_embd, s->norm)) {
            return fail(err, err_size, "attn_norm 反量化失败");
        }
        rmsnorm(s->xb, s->x, s->norm, s->n_embd, m->rms_eps);

        snprintf(name, sizeof(name), "blk.%d.attn_q.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "attn_q 权重缺失或反量化失败");
        matmul_vec(s->q, w, s->xb, s->n_embd, s->n_embd);
        snprintf(name, sizeof(name), "blk.%d.attn_q.bias", layer);
        tn = sl_model_tensor(m, name);
        if (tn != NULL) {
            int i;
            tp = sl_tensor_data(m, tn, &bytes);
            if (tp == NULL || !dequant_range(tp, (int) tn->type, 0, (uint64_t) s->n_embd, s->row)) {
                return fail(err, err_size, "attn_q 偏置反量化失败");
            }
            for (i = 0; i < s->n_embd; ++i) s->q[i] += s->row[i];
        }
        rope_apply(s->freq, s->head_dim, s->q, s->n_head, pos);

        snprintf(name, sizeof(name), "blk.%d.attn_k.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "attn_k 权重缺失或反量化失败");
        {
            float *krow = s->k_cache +
                ((size_t) layer * (size_t) s->n_ctx + (size_t) pos) * (size_t) s->kv_dim;
            matmul_vec(krow, w, s->xb, s->kv_dim, s->n_embd);
            snprintf(name, sizeof(name), "blk.%d.attn_k.bias", layer);
            tn = sl_model_tensor(m, name);
            if (tn != NULL) {
                int i;
                tp = sl_tensor_data(m, tn, &bytes);
                if (tp == NULL ||
                    !dequant_range(tp, (int) tn->type, 0, (uint64_t) s->kv_dim, s->row)) {
                    return fail(err, err_size, "attn_k 偏置反量化失败");
                }
                for (i = 0; i < s->kv_dim; ++i) krow[i] += s->row[i];
            }
            rope_apply(s->freq, s->head_dim, krow, s->n_head_kv, pos);
        }

        snprintf(name, sizeof(name), "blk.%d.attn_v.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "attn_v 权重缺失或反量化失败");
        {
            float *vrow = s->v_cache +
                ((size_t) layer * (size_t) s->n_ctx + (size_t) pos) * (size_t) s->kv_dim;
            matmul_vec(vrow, w, s->xb, s->kv_dim, s->n_embd);
            snprintf(name, sizeof(name), "blk.%d.attn_v.bias", layer);
            tn = sl_model_tensor(m, name);
            if (tn != NULL) {
                int i;
                tp = sl_tensor_data(m, tn, &bytes);
                if (tp == NULL ||
                    !dequant_range(tp, (int) tn->type, 0, (uint64_t) s->kv_dim, s->row)) {
                    return fail(err, err_size, "attn_v 偏置反量化失败");
                }
                for (i = 0; i < s->kv_dim; ++i) vrow[i] += s->row[i];
            }
        }

        {
            float scale = 1.0f / sqrtf((float) s->head_dim);
            for (h = 0; h < s->n_head; ++h) {
                int kvh = (s->group > 1) ? h / s->group : h;
                const float *qh = s->q + (size_t) h * (size_t) s->head_dim;
                float *out = s->xb + (size_t) h * (size_t) s->head_dim;
                int t, i;
                if (kvh >= s->n_head_kv) kvh = s->n_head_kv - 1;
                for (t = 0; t <= pos; ++t) {
                    const float *krow = s->k_cache +
                        ((size_t) layer * (size_t) s->n_ctx + (size_t) t) * (size_t) s->kv_dim +
                        (size_t) kvh * (size_t) s->head_dim;
                    float acc = 0.0f;
                    for (i = 0; i < s->head_dim; ++i) acc += qh[i] * krow[i];
                    s->att[t] = acc * scale;
                }
                softmax(s->att, pos + 1);
                for (i = 0; i < s->head_dim; ++i) out[i] = 0.0f;
                for (t = 0; t <= pos; ++t) {
                    const float *vrow = s->v_cache +
                        ((size_t) layer * (size_t) s->n_ctx + (size_t) t) * (size_t) s->kv_dim +
                        (size_t) kvh * (size_t) s->head_dim;
                    float wgt = s->att[t];
                    for (i = 0; i < s->head_dim; ++i) out[i] += wgt * vrow[i];
                }
            }
        }

        snprintf(name, sizeof(name), "blk.%d.attn_output.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "attn_output 权重缺失或反量化失败");
        matmul_vec(s->xb2, w, s->xb, s->n_embd, s->n_embd);
        {
            int i;
            for (i = 0; i < s->n_embd; ++i) s->x[i] += s->xb2[i];
        }

        snprintf(name, sizeof(name), "blk.%d.ffn_norm.weight", layer);
        tn = sl_model_tensor(m, name);
        if (tn == NULL) return fail(err, err_size, "权重缺少 blk.N.ffn_norm.weight");
        tp = sl_tensor_data(m, tn, &bytes);
        if (tp == NULL) return fail(err, err_size, "ffn_norm 张量越界");
        if (!dequant_range(tp, (int) tn->type, 0, (uint64_t) s->n_embd, s->norm)) {
            return fail(err, err_size, "ffn_norm 反量化失败");
        }
        rmsnorm(s->xb, s->x, s->norm, s->n_embd, m->rms_eps);

        snprintf(name, sizeof(name), "blk.%d.ffn_gate.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "ffn_gate 权重缺失或反量化失败");
        matmul_vec(s->h1, w, s->xb, s->n_ff, s->n_embd);

        snprintf(name, sizeof(name), "blk.%d.ffn_up.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "ffn_up 权重缺失或反量化失败");
        matmul_vec(s->h2, w, s->xb, s->n_ff, s->n_embd);
        {
            int i;
            for (i = 0; i < s->n_ff; ++i) {
                float g = s->h1[i];
                s->h1[i] = (g / (1.0f + expf(-g))) * s->h2[i];
            }
        }
        snprintf(name, sizeof(name), "blk.%d.ffn_down.weight", layer);
        w = load_tensor(s, name, NULL);
        if (w == NULL) return fail(err, err_size, "ffn_down 权重缺失或反量化失败");
        matmul_vec(s->xb2, w, s->h1, s->n_embd, s->n_ff);
        {
            int i;
            for (i = 0; i < s->n_embd; ++i) s->x[i] += s->xb2[i];
        }
    }

    if (!need_logits) return 1;

    {
        const sl_tensor *tn = sl_model_tensor(m, "output_norm.weight");
        const uint8_t *tp;
        uint64_t bytes = 0;
        if (tn == NULL) return fail(err, err_size, "权重缺少 output_norm.weight");
        tp = sl_tensor_data(m, tn, &bytes);
        if (tp == NULL) return fail(err, err_size, "output_norm 张量越界");
        if (!dequant_range(tp, (int) tn->type, 0, (uint64_t) s->n_embd, s->norm)) {
            return fail(err, err_size, "output_norm 反量化失败");
        }
        rmsnorm(s->xb, s->x, s->norm, s->n_embd, m->rms_eps);
    }
    {
        const sl_tensor *ow = sl_model_tensor(m, "output.weight");
        const uint8_t *data;
        uint64_t bytes = 0;
        int type;
        int v;
        if (ow == NULL) {
            ow = sl_model_tensor(m, "token_embd.weight");
            if (ow == NULL) return fail(err, err_size, "缺少输出投影与词嵌入");
        }
        data = sl_tensor_data(m, ow, &bytes);
        if (data == NULL) return fail(err, err_size, "输出投影张量越界");
        type = (int) ow->type;
        if (ow->n_elements < (uint64_t) s->n_vocab * (uint64_t) s->n_embd) {
            return fail(err, err_size, "输出投影行数与词表不一致（tied embedding 不匹配）");
        }
        for (v = 0; v < s->n_vocab; ++v) {
            float acc = 0.0f;
            int i;
            if (!dequant_range(data, type, (uint64_t) v * (uint64_t) s->n_embd,
                               (uint64_t) s->n_embd, s->row)) {
                return fail(err, err_size, "输出投影行反量化失败");
            }
            for (i = 0; i < s->n_embd; ++i) acc += s->row[i] * s->xb[i];
            s->logits[v] = acc;
        }
    }
    return 1;
}

static sl_session *session_from_model(sl_model *model, int n_ctx, char *err, size_t err_size) {
    sl_session *s;
    const sl_tensor *emb;
    size_t max_tensor;
    int ctx;

    s = (sl_session *) xcalloc(1, sizeof(sl_session));
    if (s == NULL) {
        sl_model_close(model);
        fail(err, err_size, "会话分配失败");
        return NULL;
    }
    s->model = model;
    ctx = n_ctx;
    if (ctx <= 0) ctx = s->model->n_ctx_train > 0 ? s->model->n_ctx_train : 2048;
    if (ctx > SL_MAX_CTX) ctx = SL_MAX_CTX;
    if (ctx < SL_MIN_CTX) ctx = SL_MIN_CTX;
    s->n_ctx = ctx;
    s->n_layer = s->model->n_layer;
    s->n_embd = s->model->n_embd;
    s->n_head = s->model->n_head;
    s->n_head_kv = s->model->n_head_kv;
    s->n_ff = s->model->n_ff;
    s->head_dim = s->model->head_dim > 0 ? s->model->head_dim : (s->n_embd / s->n_head);
    if (s->head_dim <= 0) s->head_dim = s->n_embd / s->n_head;
    s->q_dim = s->head_dim * s->n_head;
    s->kv_dim = s->head_dim * s->n_head_kv;
    s->group = s->n_head / s->n_head_kv;
    if (s->group <= 0) s->group = 1;
    s->is_gemma = (strncmp(s->model->arch, "gemma", 5) == 0) ? 1 : 0;
    s->sliding_window = s->model->sliding_window;
    s->attn_softcap = s->model->attn_softcap;
    s->final_softcap = s->model->final_softcap;
    s->rope_theta_local = 10000.0f;
    s->qk_norm_dim = s->head_dim;
    {
        int i;
        s->sw_len = s->model->sw_pattern_len;
        if (s->sw_len > 64) s->sw_len = 64;
        for (i = 0; i < s->sw_len; ++i) s->sw[i] = s->model->sw_pattern[i];
    }

    emb = sl_model_tensor(s->model, "token_embd.weight");
    if (emb == NULL || emb->n_dims != 2) {
        fail(err, err_size, "词嵌入维度异常");
        sl_session_close(s);
        return NULL;
    }
    s->n_vocab = (int) emb->dims[1];
    if (s->n_vocab <= 0 || s->n_vocab > 300000) {
        fail(err, err_size, "词表规模异常");
        sl_session_close(s);
        return NULL;
    }
    if (!sl_tok_init(s->model, &s->tok)) {
        fail(err, err_size, "词表/合并表缺失（不是可对话的指令模型）");
        sl_session_close(s);
        return NULL;
    }

    max_tensor = (size_t) s->n_embd * (size_t) s->n_ff;
    if ((size_t) s->n_embd * (size_t) s->n_embd > max_tensor) {
        max_tensor = (size_t) s->n_embd * (size_t) s->n_embd;
    }
    s->scratch_cap = max_tensor;
    s->scratch = (float *) xcalloc(max_tensor, sizeof(float));
    s->x = (float *) xcalloc((size_t) s->n_embd, sizeof(float));
    s->xb = (float *) xcalloc((size_t) (s->q_dim > s->n_embd ? s->q_dim : s->n_embd), sizeof(float));
    s->xb2 = (float *) xcalloc((size_t) s->n_embd, sizeof(float));
    s->q = (float *) xcalloc((size_t) (s->q_dim > s->n_embd ? s->q_dim : s->n_embd), sizeof(float));
    s->norm = (float *) xcalloc((size_t) s->n_embd, sizeof(float));
    s->row = (float *) xcalloc((size_t) s->n_embd, sizeof(float));
    s->h1 = (float *) xcalloc((size_t) s->n_ff, sizeof(float));
    s->h2 = (float *) xcalloc((size_t) s->n_ff, sizeof(float));
    s->att = (float *) xcalloc((size_t) s->n_ctx, sizeof(float));
    s->logits = (float *) xcalloc((size_t) s->n_vocab, sizeof(float));
    s->freq = (float *) xcalloc((size_t) (s->head_dim / 2 > 0 ? s->head_dim / 2 : 1), sizeof(float));
    s->freq_local = (float *) xcalloc((size_t) (s->head_dim / 2 > 0 ? s->head_dim / 2 : 1), sizeof(float));
    s->k_cache = (float *) xcalloc(
        (size_t) s->n_layer * (size_t) s->n_ctx * (size_t) s->kv_dim, sizeof(float));
    s->v_cache = (float *) xcalloc(
        (size_t) s->n_layer * (size_t) s->n_ctx * (size_t) s->kv_dim, sizeof(float));
    if (s->scratch == NULL || s->x == NULL || s->xb == NULL || s->xb2 == NULL || s->q == NULL ||
        s->norm == NULL || s->row == NULL || s->h1 == NULL || s->h2 == NULL || s->att == NULL ||
        s->logits == NULL || s->freq == NULL || s->freq_local == NULL || s->k_cache == NULL ||
        s->v_cache == NULL) {
        fail(err, err_size, "推理缓冲区分配失败（内存不足）");
        sl_session_close(s);
        return NULL;
    }
    {
        int i;
        for (i = 0; i < s->head_dim / 2; ++i) {
            float exponent = (float) (2 * i) / (float) s->head_dim;
            s->freq[i] = powf(s->model->rope_theta, -exponent);
            s->freq_local[i] = powf(s->rope_theta_local, -exponent);
        }
    }
    if (!ensure_ids(s, 512)) {
        fail(err, err_size, "token 缓冲分配失败");
        sl_session_close(s);
        return NULL;
    }
    if (err != NULL && err_size > 0) err[0] = '\0';
    return s;
}

sl_session *sl_session_open(const char *path, int n_ctx, char *err, size_t err_size) {
    sl_model *m;
    char why[SL_ERR_MAX];
    why[0] = '\0';
    m = sl_model_open(path, why, sizeof(why));
    if (m == NULL) {
        fail(err, err_size, why[0] ? why : "GGUF 打开失败");
        return NULL;
    }
    return session_from_model(m, n_ctx, err, err_size);
}

sl_session *sl_session_open_fd(int fd, int64_t offset, int64_t length, int n_ctx, char *err,
                               size_t err_size) {
    sl_model *m;
    char why[SL_ERR_MAX];
    why[0] = '\0';
    m = sl_model_open_fd(fd, offset, length, why, sizeof(why));
    if (m == NULL) {
        fail(err, err_size, why[0] ? why : "GGUF 打开失败");
        return NULL;
    }
    return session_from_model(m, n_ctx, err, err_size);
}

void sl_session_close(sl_session *s) {
    if (s == NULL) return;
    sl_tok_free(&s->tok);
    free(s->x);
    free(s->xb);
    free(s->xb2);
    free(s->h1);
    free(s->h2);
    free(s->q);
    free(s->norm);
    free(s->att);
    free(s->scratch);
    free(s->row);
    free(s->freq);
    free(s->freq_local);
    free(s->k_cache);
    free(s->v_cache);
    free(s->logits);
    free(s->ids);
    if (s->model != NULL) sl_model_close(s->model);
    free(s);
}

void sl_session_info(const sl_session *s, char *out, size_t out_size) {
    if (out == NULL || out_size == 0) return;
    if (s == NULL) {
        snprintf(out, out_size, "ERR|会话为空");
        return;
    }
    snprintf(out, out_size, "layers=%d|embd=%d|heads=%d|kv=%d|ff=%d|ctx=%d|vocab=%d|rope=%.1f|arch=%s",
             s->n_layer, s->n_embd, s->n_head, s->n_head_kv, s->n_ff, s->n_ctx, s->n_vocab,
             (double) s->model->rope_theta, s->model->arch);
}

/* 返回完整 UTF-8 前缀长度：末尾不完整的多字节字符留到下一段再吐。 */
static int utf8_complete_len(const unsigned char *buf, int len) {
    int i = 0;
    while (i < len) {
        unsigned char c = buf[i];
        int need;
        if (c < 0x80) {
            need = 1;
        } else if ((c & 0xE0) == 0xC0) {
            need = 2;
        } else if ((c & 0xF0) == 0xE0) {
            need = 3;
        } else if ((c & 0xF8) == 0xF0) {
            need = 4;
        } else {
            need = 1;
        }
        if (i + need > len) break;
        i += need;
    }
    return i;
}

static int is_stop_token(const sl_session *s, int id) {
    if (id == s->model->eos_id) return 1;
    if (id < 0) return 0;
    if ((size_t) id < s->model->n_tokens) {
        sl_str t = s->model->tokens[id];
        if (t.len == 10 && memcmp(t.ptr, "<|im_end|>", 10) == 0) return 1;
        if (t.len == 13 && memcmp(t.ptr, "<|endoftext|>", 13) == 0) return 1;
    }
    return 0;
}

static int greedy_argmax(const float *logits, int n) {
    float best = logits[0];
    int best_id = 0;
    int i;
    for (i = 1; i < n; ++i) {
        if (logits[i] > best) {
            best = logits[i];
            best_id = i;
        }
    }
    return best_id;
}

int sl_session_generate(sl_session *s, const char *prompt, int max_tokens, sl_delta_fn cb,
                        void *user, sl_cancel_fn cancel, void *cancel_user, char *err,
                        size_t err_size) {
    int n_prompt;
    int i;
    int pos;
    int emitted = 0;
    char piece[32];
    char outbuf[256];
    int out_len = 0;

    if (s == NULL || prompt == NULL) {
        fail(err, err_size, "会话或提示为空");
        return -1;
    }
    if (max_tokens <= 0) max_tokens = 64;
    if (max_tokens > 512) max_tokens = 512;
    if ((int) strlen(prompt) == 0) {
        fail(err, err_size, "提示为空");
        return -1;
    }
    if (!ensure_ids(s, (int) strlen(prompt) + 32)) {
        fail(err, err_size, "token 缓冲不足");
        return -1;
    }
    /* Gemma 指令模型按官方对话模板构造 token：<bos><start_of_turn>user\n{prompt}<end_of_turn>\n<start_of_turn>model\n。
     * 缺 BOS 或轮次标记时真实 1B 权重会塌缩成重复符号或只会续写；特殊 token 只能按词表精确 id 写入。 */
    {
        int st = sl_tok_lookup(&s->tok, "<start_of_turn>");
        int et = sl_tok_lookup(&s->tok, "<end_of_turn>");
        if (s->model->spm && st >= 0 && et >= 0) {
            int n = 0;
            if (s->model->bos_id >= 0 && n < s->ids_cap) s->ids[n++] = s->model->bos_id;
            if (n < s->ids_cap) s->ids[n++] = st;
            n += sl_tok_encode(&s->tok, "user\n", s->ids + n, s->ids_cap - n);
            n += sl_tok_encode(&s->tok, prompt, s->ids + n, s->ids_cap - n);
            if (n < s->ids_cap) s->ids[n++] = et;
            n += sl_tok_encode(&s->tok, "\n", s->ids + n, s->ids_cap - n);
            if (n < s->ids_cap) s->ids[n++] = st;
            n += sl_tok_encode(&s->tok, "model\n", s->ids + n, s->ids_cap - n);
            if (n >= s->ids_cap) n = s->ids_cap - 1;
            n_prompt = n;
        } else {
            n_prompt = sl_tok_encode(&s->tok, prompt, s->ids, s->ids_cap);
            /* 其他 SentencePiece 模型至少补 BOS */
            if (s->model->spm && s->model->bos_id >= 0 &&
                (n_prompt == 0 || s->ids[0] != s->model->bos_id) && n_prompt + 1 < s->ids_cap) {
                memmove(s->ids + 1, s->ids, sizeof(int) * (size_t) n_prompt);
                s->ids[0] = s->model->bos_id;
                n_prompt++;
            }
        }
    }
    if (n_prompt <= 0) {
        fail(err, err_size, "分词结果为空（提示里没有可识别文本）");
        return -1;
    }
    if (n_prompt > s->n_ctx - 8) {
        fail(err, err_size, "提示超出上下文窗口（请缩短输入）");
        return -1;
    }
    for (i = 0; i < n_prompt; ++i) {
        int last = (i == n_prompt - 1);
        if (!forward_token(s, s->ids[i], i, last, err, err_size)) return -1;
    }
    pos = n_prompt - 1;
    out_len = 0;
    for (i = 0; i < max_tokens; ++i) {
        int next;
        if (cancel != NULL && cancel(cancel_user)) break;
        next = greedy_argmax(s->logits, s->n_vocab);
        int bl, complete;
        if (is_stop_token(s, next)) break;
        bl = sl_tok_piece(&s->tok, next, piece, sizeof(piece));
        if (bl > 0) {
            if (out_len + bl <= (int) sizeof(outbuf)) {
                memcpy(outbuf + out_len, piece, (size_t) bl);
                out_len += bl;
            }
            complete = utf8_complete_len((const unsigned char *) outbuf, out_len);
            if (complete > 0) {
                if (cb != NULL) cb(user, outbuf, complete);
                emitted++;
                memmove(outbuf, outbuf + complete, (size_t) (out_len - complete));
                out_len -= complete;
            }
        }
        if (pos + 1 >= s->n_ctx) break;
        pos++;
        if (!forward_token(s, next, pos, 1, err, err_size)) return -1;
    }
    if (out_len > 0 && cb != NULL) cb(user, outbuf, out_len);
    if (err != NULL && err_size > 0) err[0] = '\0';
    return emitted;
}

int sl_session_eval(sl_session *s, const int *ids, int n_ids, char *err, size_t err_size) {
    int i;
    if (s == NULL || ids == NULL || n_ids <= 0) return fail(err, err_size, "eval 参数为空");
    if (n_ids > s->n_ctx) return fail(err, err_size, "eval 序列超过上下文长度");
    for (i = 0; i < n_ids; ++i) {
        if (!forward_token(s, ids[i], i, i == n_ids - 1, err, err_size)) return 0;
    }
    if (err != NULL && err_size > 0) err[0] = '\0';
    return 1;
}

int sl_session_copy_logits(const sl_session *s, float *out, int n) {
    int i;
    if (s == NULL || out == NULL || n <= 0) return 0;
    if (n > s->n_vocab) n = s->n_vocab;
    for (i = 0; i < n; ++i) out[i] = s->logits[i];
    return n;
}
