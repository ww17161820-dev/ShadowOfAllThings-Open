/* GGUF v2/v3 读取 + 纯 C11 反量化算子内核
 *
 * 反量化覆盖：F32 / F16 / Q4_0 / Q4_1 / Q5_0 / Q5_1 / Q8_0 / Q4_K / Q5_K / Q6_K。
 * Q2_K / Q3_K 未实现时 sl_dequant 明确返回 -1，调用方据此诚实报错，绝不给出假数值。
 */
#include "gguf_file.h"

#include <fcntl.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#define SL_GGUF_MAGIC 0x46554747u
#define SL_MAX_KV 8192
#define SL_MAX_ARRAY 2097152u

/* ------------------------------------------------------------------ 小工具 */

static void set_err(char *err, size_t size, const char *why) {
    if (err != NULL && size > 0) snprintf(err, size, "%s", why);
}

static float fp16_to_fp32(uint16_t h) {
    uint32_t sign = (uint32_t) (h & 0x8000u) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t man = h & 0x3FFu;
    uint32_t out;
    float f;
    if (exp == 0) {
        if (man == 0) {
            out = sign;
        } else {
            exp = 127 - 15 + 1;
            while ((man & 0x400u) == 0) {
                man <<= 1;
                exp--;
            }
            man &= 0x3FFu;
            out = sign | (exp << 23) | (man << 13);
        }
    } else if (exp == 31) {
        out = sign | 0x7F800000u | (man << 13);
    } else {
        out = sign | ((exp + 127 - 15) << 23) | (man << 13);
    }
    memcpy(&f, &out, sizeof(f));
    return f;
}

static uint16_t rd_u16(const uint8_t *p) { return (uint16_t) (p[0] | ((uint16_t) p[1] << 8)); }

static uint32_t rd_u32(const uint8_t *p) {
    return (uint32_t) p[0] | ((uint32_t) p[1] << 8) | ((uint32_t) p[2] << 16) | ((uint32_t) p[3] << 24);
}

static uint64_t rd_u64(const uint8_t *p) {
    uint64_t lo = rd_u32(p);
    uint64_t hi = rd_u32(p + 4);
    return lo | (hi << 32);
}

/* ------------------------------------------------------------------ 反量化 */

int sl_type_block_size(int type) {
    switch (type) {
        case SL_TYPE_F32:
        case SL_TYPE_F16:
            return 1;
        case SL_TYPE_Q4_0:
        case SL_TYPE_Q4_1:
        case SL_TYPE_Q5_0:
        case SL_TYPE_Q5_1:
        case SL_TYPE_Q8_0:
            return 32;
        case SL_TYPE_Q4_K:
        case SL_TYPE_Q5_K:
        case SL_TYPE_Q6_K:
            return 256;
        default:
            return 0;
    }
}

int sl_type_bytes(int type) {
    switch (type) {
        case SL_TYPE_F32: return 4;
        case SL_TYPE_F16: return 2;
        case SL_TYPE_Q4_0: return 18;
        case SL_TYPE_Q4_1: return 20;
        case SL_TYPE_Q5_0: return 22;
        case SL_TYPE_Q5_1: return 24;
        case SL_TYPE_Q8_0: return 34;
        case SL_TYPE_Q4_K: return 144;
        case SL_TYPE_Q5_K: return 176;
        case SL_TYPE_Q6_K: return 210;
        default: return 0;
    }
}

static void dequant_q4_0(const uint8_t *src, float *dst, uint64_t n) {
    const int bs = 32;
    uint64_t i;
    for (i = 0; i + bs <= n; i += bs) {
        const uint8_t *b = src + (i / bs) * 18;
        float d = fp16_to_fp32(rd_u16(b));
        int j;
        for (j = 0; j < 16; ++j) {
            int lo = (int) (b[2 + j] & 0x0F) - 8;
            int hi = (int) (b[2 + j] >> 4) - 8;
            dst[i + j] = d * (float) lo;
            dst[i + j + 16] = d * (float) hi;
        }
    }
    if (i < n) {
        const uint8_t *b = src + (i / bs) * 18;
        float d = fp16_to_fp32(rd_u16(b));
        uint64_t j;
        for (j = 0; i + j < n; ++j) {
            int v = (j < 16) ? (int) (b[2 + j] & 0x0F) - 8 : (int) (b[2 + (j - 16)] >> 4) - 8;
            dst[i + j] = d * (float) v;
        }
    }
}

static void dequant_q4_1(const uint8_t *src, float *dst, uint64_t n) {
    uint64_t i;
    for (i = 0; i + 32 <= n; i += 32) {
        const uint8_t *b = src + (i / 32) * 20;
        float d = fp16_to_fp32(rd_u16(b));
        float m = fp16_to_fp32(rd_u16(b + 2));
        int j;
        for (j = 0; j < 16; ++j) {
            dst[i + j] = d * (float) (b[4 + j] & 0x0F) + m;
            dst[i + j + 16] = d * (float) (b[4 + j] >> 4) + m;
        }
    }
}

static void dequant_q5_0(const uint8_t *src, float *dst, uint64_t n) {
    uint64_t i;
    for (i = 0; i + 32 <= n; i += 32) {
        const uint8_t *b = src + (i / 32) * 22;
        float d = fp16_to_fp32(rd_u16(b));
        uint32_t qh = rd_u32(b + 2);
        int j;
        for (j = 0; j < 16; ++j) {
            int x0 = (int) (b[6 + j] & 0x0F) | (int) (((qh >> j) & 1u) << 4);
            int x1 = (int) (b[6 + j] >> 4) | (int) (((qh >> (j + 16)) & 1u) << 4);
            dst[i + j] = d * (float) (x0 - 16);
            dst[i + j + 16] = d * (float) (x1 - 16);
        }
    }
}

static void dequant_q5_1(const uint8_t *src, float *dst, uint64_t n) {
    uint64_t i;
    for (i = 0; i + 32 <= n; i += 32) {
        const uint8_t *b = src + (i / 32) * 24;
        float d = fp16_to_fp32(rd_u16(b));
        float m = fp16_to_fp32(rd_u16(b + 2));
        uint32_t qh = rd_u32(b + 4);
        int j;
        for (j = 0; j < 16; ++j) {
            int x0 = (int) (b[8 + j] & 0x0F) | (int) (((qh >> j) & 1u) << 4);
            int x1 = (int) (b[8 + j] >> 4) | (int) (((qh >> (j + 16)) & 1u) << 4);
            dst[i + j] = d * (float) x0 + m;
            dst[i + j + 16] = d * (float) x1 + m;
        }
    }
}

static void dequant_q8_0(const uint8_t *src, float *dst, uint64_t n) {
    uint64_t i;
    for (i = 0; i + 32 <= n; i += 32) {
        const uint8_t *b = src + (i / 32) * 34;
        float d = fp16_to_fp32(rd_u16(b));
        int j;
        for (j = 0; j < 32; ++j) dst[i + j] = d * (float) ((int8_t) b[2 + j]);
    }
}

static void get_scale_min_k4(int j, const uint8_t *q, uint8_t *d, uint8_t *m) {
    if (j < 4) {
        *d = (uint8_t) (q[j] & 63);
        *m = (uint8_t) (q[j + 4] & 63);
    } else {
        *d = (uint8_t) ((q[j + 4] & 0x0F) | ((q[j - 4] >> 6) << 4));
        *m = (uint8_t) ((q[j + 4] >> 4) | ((q[j] >> 6) << 4));
    }
}

static void dequant_q4_k(const uint8_t *src, float *dst, uint64_t n) {
    uint64_t i;
    for (i = 0; i + 256 <= n; i += 256) {
        const uint8_t *b = src + (i / 256) * 144;
        float d = fp16_to_fp32(rd_u16(b));
        float dmin = fp16_to_fp32(rd_u16(b + 2));
        const uint8_t *scales = b + 4;
        const uint8_t *qs = b + 16;
        int is = 0;
        int j;
        for (j = 0; j < 256; j += 64) {
            uint8_t sc = 0, m = 0;
            float d1, m1, d2, m2;
            int l;
            get_scale_min_k4(is + 0, scales, &sc, &m);
            d1 = d * (float) sc;
            m1 = dmin * (float) m;
            get_scale_min_k4(is + 1, scales, &sc, &m);
            d2 = d * (float) sc;
            m2 = dmin * (float) m;
            for (l = 0; l < 32; ++l) dst[i + j + l] = d1 * (float) (qs[l] & 0x0F) - m1;
            for (l = 0; l < 32; ++l) dst[i + j + l + 32] = d2 * (float) (qs[l] >> 4) - m2;
            qs += 32;
            is += 2;
        }
    }
}

static void dequant_q5_k(const uint8_t *src, float *dst, uint64_t n) {
    uint64_t i;
    for (i = 0; i + 256 <= n; i += 256) {
        const uint8_t *b = src + (i / 256) * 176;
        float d = fp16_to_fp32(rd_u16(b));
        float dmin = fp16_to_fp32(rd_u16(b + 2));
        const uint8_t *scales = b + 4;
        const uint8_t *qh = b + 16;
        const uint8_t *qs = b + 48;
        int is = 0;
        int j;
        uint8_t u1 = 1, u2 = 2;
        for (j = 0; j < 256; j += 64) {
            uint8_t sc = 0, m = 0;
            float d1, m1, d2, m2;
            int l;
            get_scale_min_k4(is + 0, scales, &sc, &m);
            d1 = d * (float) sc;
            m1 = dmin * (float) m;
            get_scale_min_k4(is + 1, scales, &sc, &m);
            d2 = d * (float) sc;
            m2 = dmin * (float) m;
            for (l = 0; l < 32; ++l) {
                int v0 = (int) (qs[l] & 0x0F) + ((qh[l] & u1) ? 16 : 0);
                int v1 = (int) (qs[l] >> 4) + ((qh[l] & u2) ? 16 : 0);
                dst[i + j + l] = d1 * (float) v0 - m1;
                dst[i + j + l + 32] = d2 * (float) v1 - m2;
            }
            qs += 32;
            is += 2;
            u1 = (uint8_t) (u1 << 2);
            u2 = (uint8_t) (u2 << 2);
        }
    }
}

static void dequant_q6_k(const uint8_t *src, float *dst, uint64_t n) {
    uint64_t i;
    for (i = 0; i + 256 <= n; i += 256) {
        const uint8_t *b = src + (i / 256) * 210;
        const uint8_t *ql = b;
        const uint8_t *qh = b + 128;
        const int8_t *sc = (const int8_t *) (b + 192);
        float d = fp16_to_fp32(rd_u16(b + 208));
        int nblk;
        for (nblk = 0; nblk < 256; nblk += 128) {
            int l;
            for (l = 0; l < 32; ++l) {
                int is = l / 16;
                int q1 = (int) ((ql[l] & 0x0F) | (((qh[l] >> 0) & 3) << 4)) - 32;
                int q2 = (int) ((ql[l + 32] & 0x0F) | (((qh[l] >> 2) & 3) << 4)) - 32;
                int q3 = (int) ((ql[l] >> 4) | (((qh[l] >> 4) & 3) << 4)) - 32;
                int q4 = (int) ((ql[l + 32] >> 4) | (((qh[l] >> 6) & 3) << 4)) - 32;
                dst[i + nblk + l] = d * (float) sc[is + 0] * (float) q1;
                dst[i + nblk + l + 32] = d * (float) sc[is + 2] * (float) q2;
                dst[i + nblk + l + 64] = d * (float) sc[is + 4] * (float) q3;
                dst[i + nblk + l + 96] = d * (float) sc[is + 6] * (float) q4;
            }
            ql += 64;
            qh += 32;
            sc += 8;
        }
    }
}

long sl_dequant(const uint8_t *src, int type, float *dst, uint64_t n) {
    uint64_t i;
    if (src == NULL || dst == NULL || n == 0) return -1;
    if (sl_type_block_size(type) == 0) return -1;
    if (type != SL_TYPE_F32 && type != SL_TYPE_F16 && (n % (uint64_t) sl_type_block_size(type)) != 0) {
        return -1;
    }
    switch (type) {
        case SL_TYPE_F32:
            memcpy(dst, src, (size_t) (n * 4));
            return (long) n;
        case SL_TYPE_F16:
            for (i = 0; i < n; ++i) dst[i] = fp16_to_fp32(rd_u16(src + i * 2));
            return (long) n;
        case SL_TYPE_Q4_0:
            dequant_q4_0(src, dst, n);
            return (long) n;
        case SL_TYPE_Q4_1:
            dequant_q4_1(src, dst, n);
            return (long) n;
        case SL_TYPE_Q5_0:
            dequant_q5_0(src, dst, n);
            return (long) n;
        case SL_TYPE_Q5_1:
            dequant_q5_1(src, dst, n);
            return (long) n;
        case SL_TYPE_Q8_0:
            dequant_q8_0(src, dst, n);
            return (long) n;
        case SL_TYPE_Q4_K:
            dequant_q4_k(src, dst, n);
            return (long) n;
        case SL_TYPE_Q5_K:
            dequant_q5_k(src, dst, n);
            return (long) n;
        case SL_TYPE_Q6_K:
            dequant_q6_k(src, dst, n);
            return (long) n;
        default:
            return -1;
    }
}

/* ------------------------------------------------------------------ GGUF 解析 */

typedef struct {
    const uint8_t *base;
    size_t size;
    size_t pos;
    int bad;
} cur_t;

static int cur_need(cur_t *c, size_t bytes) {
    if (c->bad || c->pos + bytes > c->size) {
        c->bad = 1;
        return 0;
    }
    return 1;
}

static uint8_t cur_u8(cur_t *c) {
    if (!cur_need(c, 1)) return 0;
    return c->base[c->pos++];
}

static uint32_t cur_u32(cur_t *c) {
    uint32_t v;
    if (!cur_need(c, 4)) return 0;
    v = rd_u32(c->base + c->pos);
    c->pos += 4;
    return v;
}

static uint64_t cur_u64(cur_t *c) {
    uint64_t v;
    if (!cur_need(c, 8)) return 0;
    v = rd_u64(c->base + c->pos);
    c->pos += 8;
    return v;
}

static void cur_skip(cur_t *c, uint64_t bytes) {
    if (bytes > (uint64_t) (c->size)) {
        c->bad = 1;
        return;
    }
    if (!cur_need(c, (size_t) bytes)) return;
    c->pos += (size_t) bytes;
}

/* 读取字符串视图（不复制内容，指向 mmap 区）。 */
static sl_str cur_str(cur_t *c) {
    sl_str s;
    uint64_t len = cur_u64(c);
    s.ptr = NULL;
    s.len = 0;
    if (c->bad) return s;
    if (len > (uint64_t) c->size) {
        c->bad = 1;
        return s;
    }
    if (!cur_need(c, (size_t) len)) return s;
    s.ptr = (const char *) (c->base + c->pos);
    s.len = (uint32_t) len;
    c->pos += (size_t) len;
    return s;
}

static int str_eq(sl_str s, const char *lit) {
    size_t n = strlen(lit);
    return s.len == n && memcmp(s.ptr, lit, n) == 0;
}

static int str_ends_with(sl_str s, const char *suffix) {
    size_t n = strlen(suffix);
    if (s.len < n) return 0;
    return memcmp(s.ptr + (s.len - n), suffix, n) == 0;
}

/* 元数据值类型（GGUF 规范） */
enum {
    KV_UINT8 = 0, KV_INT8 = 1, KV_UINT16 = 2, KV_INT16 = 3,
    KV_UINT32 = 4, KV_INT32 = 5, KV_FLOAT32 = 6, KV_BOOL = 7,
    KV_STRING = 8, KV_ARRAY = 9, KV_UINT64 = 10, KV_INT64 = 11, KV_FLOAT64 = 12
};

typedef struct {
    int is_int;
    int64_t i;
    double f;
} num_t;

/* 读取标量；返回 0 表示失败。 */
static int read_num(cur_t *c, uint32_t type, num_t *out) {
    out->is_int = 1;
    out->i = 0;
    out->f = 0.0;
    switch (type) {
        case KV_UINT8: out->i = cur_u8(c); return !c->bad;
        case KV_INT8: out->i = (int8_t) cur_u8(c); return !c->bad;
        case KV_UINT16: {
            uint32_t a = cur_u8(c), b = cur_u8(c);
            out->i = (int64_t) (a | (b << 8));
            return !c->bad;
        }
        case KV_INT16: {
            uint32_t a = cur_u8(c), b = cur_u8(c);
            out->i = (int16_t) (a | (b << 8));
            return !c->bad;
        }
        case KV_UINT32: out->i = (int64_t) cur_u32(c); return !c->bad;
        case KV_INT32: out->i = (int32_t) cur_u32(c); return !c->bad;
        case KV_BOOL: out->i = cur_u8(c); return !c->bad;
        case KV_UINT64: out->i = (int64_t) cur_u64(c); return !c->bad;
        case KV_INT64: out->i = (int64_t) cur_u64(c); return !c->bad;
        case KV_FLOAT32: {
            uint32_t bits = cur_u32(c);
            float f;
            memcpy(&f, &bits, 4);
            out->is_int = 0;
            out->f = (double) f;
            return !c->bad;
        }
        case KV_FLOAT64: {
            uint64_t bits = cur_u64(c);
            double d;
            memcpy(&d, &bits, 8);
            out->is_int = 0;
            out->f = d;
            return !c->bad;
        }
        default:
            return 0;
    }
}

static void skip_value(cur_t *c, uint32_t type, int depth) {
    if (depth > 4) {
        c->bad = 1;
        return;
    }
    switch (type) {
        case KV_UINT8: case KV_INT8: case KV_BOOL: cur_skip(c, 1); return;
        case KV_UINT16: case KV_INT16: cur_skip(c, 2); return;
        case KV_UINT32: case KV_INT32: case KV_FLOAT32: cur_skip(c, 4); return;
        case KV_UINT64: case KV_INT64: case KV_FLOAT64: cur_skip(c, 8); return;
        case KV_STRING: (void) cur_str(c); return;
        case KV_ARRAY: {
            uint32_t inner = cur_u32(c);
            uint64_t count = cur_u64(c);
            uint64_t i;
            if (c->bad || count > SL_MAX_ARRAY) {
                c->bad = 1;
                return;
            }
            for (i = 0; i < count; ++i) {
                if (c->bad) return;
                skip_value(c, inner, depth + 1);
            }
            return;
        }
        default:
            c->bad = 1;
            return;
    }
}

static int read_str_array(cur_t *c, sl_str **out, size_t *count, size_t limit) {
    uint32_t inner = cur_u32(c);
    uint64_t n = cur_u64(c);
    uint64_t i;
    sl_str *arr;
    if (c->bad || inner != KV_STRING || n == 0 || n > limit) return 0;
    arr = (sl_str *) calloc((size_t) n, sizeof(sl_str));
    if (arr == NULL) return 0;
    for (i = 0; i < n; ++i) {
        arr[i] = cur_str(c);
        if (c->bad) {
            free(arr);
            return 0;
        }
    }
    *out = arr;
    *count = (size_t) n;
    return 1;
}

static int read_i32_array(cur_t *c, int32_t **out, size_t *count, size_t limit) {
    uint32_t inner = cur_u32(c);
    uint64_t n = cur_u64(c);
    uint64_t i;
    int32_t *arr;
    if (c->bad || inner != KV_INT32 || n == 0 || n > limit) return 0;
    arr = (int32_t *) calloc((size_t) n, sizeof(int32_t));
    if (arr == NULL) return 0;
    for (i = 0; i < n; ++i) {
        arr[i] = (int32_t) cur_u32(c);
        if (c->bad) {
            free(arr);
            return 0;
        }
    }
    *out = arr;
    *count = (size_t) n;
    return 1;
}

static int match_key(sl_str key, const char *suffix) { return str_ends_with(key, suffix); }

/* 解析已经 mmap 好的逻辑区间：base 指向 GGUF 第 0 字节，size 为逻辑长度；
 * map_raw/map_bytes 是 munmap 真正需要的页对齐区间（普通整文件 mmap 时二者相同）。 */
static sl_model *model_from_map(void *base, size_t size, void *map_raw, size_t map_bytes,
                                char *err, size_t err_size) {
    cur_t cur;
    sl_model *m;
    uint32_t magic, version;
    uint64_t n_tensors = 0, n_kv = 0;
    uint64_t i;
    uint64_t alignment = 32;

    m = (sl_model *) calloc(1, sizeof(sl_model));
    if (m == NULL) {
        munmap(map_raw, map_bytes);
        set_err(err, err_size, "模型结构分配失败");
        return NULL;
    }
    m->map = base;
    m->size = size;
    m->map_raw = map_raw;
    m->map_bytes = map_bytes;
    m->rope_theta = 10000.0f;
    m->rms_eps = 1e-6f;
    m->eos_id = -1;
    m->bos_id = -1;
    m->eos_im_end = -1;

    memset(&cur, 0, sizeof(cur));
    cur.base = (const uint8_t *) base;
    cur.size = size;

    magic = cur_u32(&cur);
    if (cur.bad || magic != SL_GGUF_MAGIC) {
        snprintf(m->error, sizeof(m->error), "魔数不是 GGUF");
        goto fail;
    }
    version = cur_u32(&cur);
    if (version < 2 || version > 3) {
        snprintf(m->error, sizeof(m->error), "只支持 GGUF v2/v3（实际 v%u）", version);
        goto fail;
    }
    n_tensors = cur_u64(&cur);
    n_kv = cur_u64(&cur);
    if (cur.bad || n_tensors > 4096 || n_kv > SL_MAX_KV) {
        snprintf(m->error, sizeof(m->error), "张量数/元数据条数异常");
        goto fail;
    }

    for (i = 0; i < n_kv; ++i) {
        sl_str key = cur_str(&cur);
        uint32_t type;
        num_t num;
        if (cur.bad) break;
        type = cur_u32(&cur);
        if (cur.bad) break;
        if (type == KV_STRING) {
            sl_str val = cur_str(&cur);
            if (cur.bad) break;
            if (str_eq(key, "general.architecture")) {
                size_t n = val.len < sizeof(m->arch) - 1 ? val.len : sizeof(m->arch) - 1;
                memcpy(m->arch, val.ptr, n);
                m->arch[n] = '\0';
            } else if (str_eq(key, "tokenizer.ggml.model")) {
                /* Gemma 走 SentencePiece（无 merges），Qwen 走字节级 BPE */
                if (val.len >= 3 && (val.ptr[0] == 'l' || val.ptr[0] == 's')) m->spm = 1;
            }
            continue;
        }
        if (type == KV_ARRAY) {
            if (str_eq(key, "tokenizer.ggml.tokens")) {
                if (!read_str_array(&cur, &m->tokens, &m->n_tokens, SL_MAX_TOKENS)) {
                    if (cur.bad) break;
                    skip_value(&cur, KV_ARRAY, 0);
                }
                continue;
            }
            if (str_eq(key, "tokenizer.ggml.merges")) {
                if (!read_str_array(&cur, &m->merges, &m->n_merges, SL_MAX_MERGES)) {
                    if (cur.bad) break;
                    skip_value(&cur, KV_ARRAY, 0);
                }
                continue;
            }
            if (str_eq(key, "tokenizer.ggml.token_type")) {
                if (!read_i32_array(&cur, &m->token_types, &m->n_token_types, SL_MAX_TOKENS)) {
                    if (cur.bad) break;
                    skip_value(&cur, KV_ARRAY, 0);
                }
                continue;
            }
            if (str_eq(key, "gemma3.attention.sliding_window_pattern") ||
                str_eq(key, "gemma2.attention.sliding_window_pattern") ||
                str_eq(key, "attention.sliding_window_pattern")) {
                uint32_t inner = cur_u32(&cur);
                uint64_t count = cur_u64(&cur);
                uint64_t k;
                if (cur.bad || count > 64) {
                    cur.bad = 1;
                    break;
                }
                if (inner != 7 && inner != 0 && inner != 1) {
                    skip_value(&cur, KV_ARRAY, 0);
                    if (cur.bad) break;
                    continue;
                }
                for (k = 0; k < count; ++k) {
                    uint8_t flag = (uint8_t) cur_u8(&cur);
                    if (cur.bad) break;
                    m->sw_pattern[k] = flag ? 1 : 0;
                }
                m->sw_pattern_len = (int) count;
                if (cur.bad) break;
                continue;
            }
            skip_value(&cur, KV_ARRAY, 0);
            if (cur.bad) break;
            continue;
        }
        if (!read_num(&cur, type, &num)) {
            cur.bad = 1;
            break;
        }
        if (match_key(key, "block_count")) {
            m->n_layer = (int) num.i;
        } else if (match_key(key, "embedding_length")) {
            m->n_embd = (int) num.i;
        } else if (match_key(key, "feed_forward_length")) {
            m->n_ff = (int) num.i;
        } else if (match_key(key, "attention.head_count")) {
            m->n_head = (int) num.i;
        } else if (match_key(key, "attention.head_count_kv")) {
            m->n_head_kv = (int) num.i;
        } else if (match_key(key, "attention.layer_norm_rms_epsilon")) {
            m->rms_eps = num.is_int ? (float) num.i : (float) num.f;
        } else if (match_key(key, "attention.key_length")) {
            m->head_dim = (int) num.i;
        } else if (match_key(key, "attention.value_length")) {
            if (m->head_dim <= 0) m->head_dim = (int) num.i;
        } else if (match_key(key, "attention.sliding_window")) {
            m->sliding_window = (int) num.i;
        } else if (match_key(key, "attn_logit_softcapping")) {
            m->attn_softcap = num.is_int ? (float) num.i : (float) num.f;
        } else if (match_key(key, "final_logit_softcapping")) {
            m->final_softcap = num.is_int ? (float) num.i : (float) num.f;
        } else if (match_key(key, "rope.freq_base")) {
            m->rope_theta = num.is_int ? (float) num.i : (float) num.f;
        } else if (match_key(key, "context_length")) {
            m->n_ctx_train = (int) num.i;
        } else if (str_eq(key, "general.alignment")) {
            alignment = (uint64_t) num.i;
        } else if (str_eq(key, "tokenizer.ggml.eos_token_id")) {
            m->eos_id = (int) num.i;
        } else if (str_eq(key, "tokenizer.ggml.bos_token_id")) {
            m->bos_id = (int) num.i;
        }
    }
    if (cur.bad) {
        snprintf(m->error, sizeof(m->error), "元数据区被截断或越界（文件损坏）");
        goto fail;
    }
    if (m->n_layer <= 0 || m->n_embd <= 0 || m->n_head <= 0) {
        snprintf(m->error, sizeof(m->error), "缺少 layer/embd/head 配置（不是可推理的 LLM 权重）");
        goto fail;
    }
    if (m->n_head_kv <= 0) m->n_head_kv = m->n_head;
    if (m->n_ff <= 0) m->n_ff = m->n_embd * 4;
    /* Gemma 系列没有 merges 表：按 SentencePiece 处理（缺 tokenizer.ggml.model 时兜底） */
    if (!m->spm && (m->n_merges == 0 || m->merges == NULL) &&
        strncmp(m->arch, "gemma", 5) == 0) {
        m->spm = 1;
    }

    /* 张量表 */
    m->tensors = (sl_tensor *) calloc((size_t) n_tensors, sizeof(sl_tensor));
    if (m->tensors == NULL && n_tensors > 0) {
        snprintf(m->error, sizeof(m->error), "张量表分配失败");
        goto fail;
    }
    m->n_tensors = (size_t) n_tensors;
    for (i = 0; i < n_tensors; ++i) {
        sl_tensor *t = &m->tensors[i];
        sl_str name = cur_str(&cur);
        uint32_t n_dims;
        uint32_t d;
        size_t n = name.len < SL_NAME_MAX - 1 ? name.len : SL_NAME_MAX - 1;
        if (cur.bad) break;
        memcpy(t->name, name.ptr, n);
        t->name[n] = '\0';
        n_dims = cur_u32(&cur);
        if (cur.bad || n_dims > 4) {
            snprintf(m->error, sizeof(m->error), "张量维度数异常");
            goto fail;
        }
        t->n_dims = n_dims;
        t->n_elements = 1;
        for (d = 0; d < n_dims; ++d) {
            t->dims[d] = cur_u64(&cur);
            t->n_elements *= t->dims[d];
        }
        t->type = cur_u32(&cur);
        t->offset = cur_u64(&cur);
        if (cur.bad) break;
    }
    if (cur.bad) {
        snprintf(m->error, sizeof(m->error), "张量表被截断（文件损坏）");
        goto fail;
    }
    if (alignment == 0 || (alignment & (alignment - 1)) != 0) alignment = 32;
    m->data_offset = ((uint64_t) cur.pos + alignment - 1) / alignment * alignment;
    if (m->data_offset >= (uint64_t) m->size) {
        snprintf(m->error, sizeof(m->error), "数据段偏移超出文件大小");
        goto fail;
    }
    m->error[0] = '\0';
    return m;

fail:
    {
        char reason[SL_ERR_MAX];
        snprintf(reason, sizeof(reason), "%s", m->error[0] ? m->error : "GGUF 解析失败");
        sl_model_close(m);
        set_err(err, err_size, reason);
        return NULL;
    }
}

sl_model *sl_model_open(const char *path, char *err, size_t err_size) {
    int fd;
    struct stat st;
    void *map;

    if (path == NULL || path[0] == '\0') {
        set_err(err, err_size, "权重路径为空");
        return NULL;
    }
    fd = open(path, O_RDONLY);
    if (fd < 0) {
        set_err(err, err_size, "无法打开权重文件（不存在或无权限）");
        return NULL;
    }
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        set_err(err, err_size, "权重文件状态异常");
        return NULL;
    }
    if ((uint64_t) st.st_size < 24) {
        close(fd);
        set_err(err, err_size, "权重文件过小，不是 GGUF");
        return NULL;
    }
    map = mmap(NULL, (size_t) st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (map == MAP_FAILED) {
        set_err(err, err_size, "权重文件 mmap 失败（内存不足或文件不可读）");
        return NULL;
    }
    return model_from_map(map, (size_t) st.st_size, map, (size_t) st.st_size, err, err_size);
}

sl_model *sl_model_open_fd(int fd, int64_t offset, int64_t length, char *err, size_t err_size) {
    long page;
    off_t aligned;
    size_t delta;
    size_t map_bytes;
    void *raw;

    if (fd < 0) {
        set_err(err, err_size, "权重 fd 无效");
        return NULL;
    }
    if (offset < 0 || length < 24) {
        set_err(err, err_size, "权重区间过小或偏移非法，不是 GGUF");
        return NULL;
    }
    page = sysconf(_SC_PAGESIZE);
    if (page <= 0) page = 4096;
    aligned = (off_t) (offset - (offset % (int64_t) page));
    delta = (size_t) (offset - (int64_t) aligned);
    if ((uint64_t) length > (uint64_t) SIZE_MAX - (uint64_t) delta) {
        set_err(err, err_size, "权重区间超出可映射上限");
        return NULL;
    }
    map_bytes = delta + (size_t) length;
    raw = mmap(NULL, map_bytes, PROT_READ, MAP_PRIVATE, fd, aligned);
    if (raw == MAP_FAILED) {
        set_err(err, err_size, "资产权重 mmap 失败（内存不足或资产被压缩）");
        return NULL;
    }
    return model_from_map((uint8_t *) raw + delta, (size_t) length, raw, map_bytes, err, err_size);
}

void sl_model_close(sl_model *m) {
    if (m == NULL) return;
    if (m->tensors != NULL) free(m->tensors);
    if (m->tokens != NULL) free(m->tokens);
    if (m->merges != NULL) free(m->merges);
    if (m->token_types != NULL) free(m->token_types);
    if (m->map_raw != NULL) {
        munmap(m->map_raw, m->map_bytes);
    } else if (m->map != NULL) {
        munmap(m->map, m->size);
    }
    free(m);
}

const sl_tensor *sl_model_tensor(const sl_model *m, const char *name) {
    size_t i;
    if (m == NULL || name == NULL) return NULL;
    for (i = 0; i < m->n_tensors; ++i) {
        if (strcmp(m->tensors[i].name, name) == 0) return &m->tensors[i];
    }
    return NULL;
}

const uint8_t *sl_tensor_data(const sl_model *m, const sl_tensor *t, uint64_t *bytes) {
    int bs, bb;
    uint64_t n_blocks, need;
    if (bytes != NULL) *bytes = 0;
    if (m == NULL || t == NULL) return NULL;
    bs = sl_type_block_size((int) t->type);
    bb = sl_type_bytes((int) t->type);
    if (bs == 0 || bb == 0) return NULL;
    if ((t->n_elements % (uint64_t) bs) != 0) return NULL;
    n_blocks = t->n_elements / (uint64_t) bs;
    need = n_blocks * (uint64_t) bb;
    if (m->data_offset + t->offset + need > (uint64_t) m->size) return NULL;
    if (bytes != NULL) *bytes = need;
    return (const uint8_t *) m->map + m->data_offset + t->offset;
}
