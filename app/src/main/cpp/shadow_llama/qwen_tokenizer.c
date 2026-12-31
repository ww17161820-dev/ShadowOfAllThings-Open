#include "qwen_tokenizer.h"

#include <stdlib.h>
#include <stdio.h>
#include <string.h>

/* ------------------------------------------------------------------ 基础 */

static uint64_t fnv1a(const void *data, size_t n) {
    const uint8_t *p = (const uint8_t *) data;
    uint64_t h = 1469598103934665603ull;
    size_t i;
    for (i = 0; i < n; ++i) {
        h ^= (uint64_t) p[i];
        h *= 1099511628211ull;
    }
    return h;
}

static size_t table_size(size_t want) {
    size_t s = 64;
    while (s < want * 2) s <<= 1;
    return s;
}

static int utf8_put(uint32_t cp, char *out) {
    if (cp < 0x80) {
        out[0] = (char) cp;
        return 1;
    }
    if (cp < 0x800) {
        out[0] = (char) (0xC0 | (cp >> 6));
        out[1] = (char) (0x80 | (cp & 0x3F));
        return 2;
    }
    if (cp < 0x10000) {
        out[0] = (char) (0xE0 | (cp >> 12));
        out[1] = (char) (0x80 | ((cp >> 6) & 0x3F));
        out[2] = (char) (0x80 | (cp & 0x3F));
        return 3;
    }
    out[0] = (char) (0xF0 | (cp >> 18));
    out[1] = (char) (0x80 | ((cp >> 12) & 0x3F));
    out[2] = (char) (0x80 | ((cp >> 6) & 0x3F));
    out[3] = (char) (0x80 | (cp & 0x3F));
    return 4;
}

/* GPT-2/Qwen 的 byte ↔ unicode 双射表 */
static void init_byte_maps(sl_tokenizer *tok) {
    int b, i, n = 0;
    for (i = 0; i < 0x400; ++i) tok->byte_of_cp[i] = -1;
    for (b = 0; b < 256; ++b) {
        int printable = (b >= 33 && b <= 126) || (b >= 161 && b <= 172) || (b >= 174 && b <= 255);
        if (printable) {
            tok->cp_of_byte[b] = (uint32_t) b;
        } else {
            tok->cp_of_byte[b] = (uint32_t) (256 + n);
            n++;
        }
    }
    for (b = 0; b < 256; ++b) {
        uint32_t cp = tok->cp_of_byte[b];
        if (cp < 0x400u) tok->byte_of_cp[cp] = b;
    }
}

/* ------------------------------------------------------------------ 词表 */

static int vocab_lookup(const sl_tokenizer *tok, const char *s, size_t len) {
    uint64_t h;
    size_t mask, idx;
    int probe;
    if (!tok->ready || tok->vocab_bucket == NULL || s == NULL) return -1;
    h = fnv1a(s, len);
    mask = tok->vocab_mask;
    idx = (size_t) h & mask;
    for (probe = 0; probe < 64; ++probe) {
        int32_t id = tok->vocab_bucket[idx];
        if (id < 0) return -1;
        if ((size_t) id < tok->model->n_tokens) {
            sl_str t = tok->model->tokens[id];
            if ((size_t) t.len == len && memcmp(t.ptr, s, len) == 0) return id;
        }
        idx = (idx + 1) & mask;
    }
    return -1;
}

static int merge_rank(const sl_tokenizer *tok, const char *key, size_t len) {
    uint64_t h;
    size_t mask, idx;
    int probe;
    h = fnv1a(key, len);
    mask = tok->merge_mask;
    idx = (size_t) h & mask;
    for (probe = 0; probe < 64; ++probe) {
        int32_t slot = tok->merge_bucket[idx];
        if (slot < 0) return -1;
        if ((size_t) slot < tok->model->n_merges) {
            sl_str m = tok->model->merges[slot];
            if ((size_t) m.len == len && memcmp(m.ptr, key, len) == 0) return slot;
        }
        idx = (idx + 1) & mask;
    }
    return -1;
}

int sl_tok_init(const sl_model *model, sl_tokenizer *tok) {
    size_t i, cap;
    if (model == NULL || tok == NULL) return 0;
    memset(tok, 0, sizeof(*tok));
    tok->model = model;
    init_byte_maps(tok);
    if (model->n_tokens == 0 || model->tokens == NULL) return 0;
    cap = table_size(model->n_tokens);
    tok->vocab_bucket = (int32_t *) malloc(cap * sizeof(int32_t));
    if (tok->vocab_bucket == NULL) return 0;
    for (i = 0; i < cap; ++i) tok->vocab_bucket[i] = -1;
    tok->vocab_mask = cap - 1;
    for (i = 0; i < model->n_tokens; ++i) {
        sl_str t = model->tokens[i];
        uint64_t h = fnv1a(t.ptr, t.len);
        size_t idx = (size_t) h & tok->vocab_mask;
        int probe;
        for (probe = 0; probe < 64; ++probe) {
            if (tok->vocab_bucket[idx] < 0) {
                tok->vocab_bucket[idx] = (int32_t) i;
                break;
            }
            idx = (idx + 1) & tok->vocab_mask;
        }
    }
    if (model->n_merges > 0 && model->merges != NULL) {
        cap = table_size(model->n_merges);
        tok->merge_bucket = (int32_t *) malloc(cap * sizeof(int32_t));
        if (tok->merge_bucket != NULL) {
            for (i = 0; i < cap; ++i) tok->merge_bucket[i] = -1;
            tok->merge_mask = cap - 1;
            for (i = 0; i < model->n_merges; ++i) {
                sl_str m = model->merges[i];
                uint64_t h = fnv1a(m.ptr, m.len);
                size_t idx = (size_t) h & tok->merge_mask;
                int probe;
                for (probe = 0; probe < 64; ++probe) {
                    if (tok->merge_bucket[idx] < 0) {
                        tok->merge_bucket[idx] = (int32_t) i;
                        break;
                    }
                    idx = (idx + 1) & tok->merge_mask;
                }
            }
        }
    }
    tok->ready = 1;
    return 1;
}

void sl_tok_free(sl_tokenizer *tok) {
    if (tok == NULL) return;
    if (tok->vocab_bucket != NULL) free(tok->vocab_bucket);
    if (tok->merge_bucket != NULL) free(tok->merge_bucket);
    tok->vocab_bucket = NULL;
    tok->merge_bucket = NULL;
    tok->ready = 0;
}

/* ------------------------------------------------------------------ 编码 */

typedef struct {
    uint32_t cp;
    int start;
    int len;
} sl_char;

static int decode_chars(const char *text, int n, sl_char **out) {
    sl_char *chars;
    int i = 0, count = 0;
    if (n <= 0) {
        *out = NULL;
        return 0;
    }
    chars = (sl_char *) malloc(sizeof(sl_char) * (size_t) n);
    if (chars == NULL) return -1;
    while (i < n) {
        unsigned char c = (unsigned char) text[i];
        uint32_t cp;
        int len = 1;
        if (c < 0x80) {
            cp = c;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < n) {
            cp = ((uint32_t) (c & 0x1F) << 6) | ((uint32_t) text[i + 1] & 0x3F);
            len = 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < n) {
            cp = ((uint32_t) (c & 0x0F) << 12) | (((uint32_t) text[i + 1] & 0x3F) << 6) |
                 ((uint32_t) text[i + 2] & 0x3F);
            len = 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < n) {
            cp = ((uint32_t) (c & 0x07) << 18) | (((uint32_t) text[i + 1] & 0x3F) << 12) |
                 (((uint32_t) text[i + 2] & 0x3F) << 6) | ((uint32_t) text[i + 3] & 0x3F);
            len = 4;
        } else {
            cp = c;
        }
        chars[count].cp = cp;
        chars[count].start = i;
        chars[count].len = len;
        count++;
        i += len;
    }
    *out = chars;
    return count;
}

static int is_space_cp(uint32_t cp) { return cp == ' ' || cp == '\t' || cp == '\n' || cp == '\r'; }

static int is_letter_cp(uint32_t cp) {
    return (cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z');
}

static int is_digit_cp(uint32_t cp) { return cp >= '0' && cp <= '9'; }

static int is_punct_cp(uint32_t cp) {
    return cp < 0x80 && !is_letter_cp(cp) && !is_digit_cp(cp) && !is_space_cp(cp);
}

static int is_wide_cp(uint32_t cp) {
    return cp >= 0x80 && !is_letter_cp(cp) && !is_digit_cp(cp) && !is_space_cp(cp);
}

/* 在字节串上做 BPE：先把字节映射成 unicode 码点序列，再按合并表归并。 */
static int bpe_piece(const sl_tokenizer *tok, const char *bytes, int n_bytes, int *out_ids,
                     int max_ids) {
    uint32_t *cps;
    int *start, *len;
    int n, i, written = 0;
    char key[SL_TOK_MAX_PIECE * 8 + 16];

    cps = (uint32_t *) malloc(sizeof(uint32_t) * (size_t) n_bytes);
    start = (int *) malloc(sizeof(int) * (size_t) n_bytes);
    len = (int *) malloc(sizeof(int) * (size_t) n_bytes);
    if (cps == NULL || start == NULL || len == NULL) {
        free(cps);
        free(start);
        free(len);
        return 0;
    }
    for (i = 0; i < n_bytes; ++i) {
        cps[i] = tok->cp_of_byte[(unsigned char) bytes[i]];
        start[i] = i;
        len[i] = 1;
    }
    n = n_bytes;

    while (n > 1) {
        int best_rank = -1, best_at = -1;
        int k;
        for (k = 0; k + 1 < n; ++k) {
            int used = 0;
            int j;
            for (j = 0; j < len[k]; ++j) used += utf8_put(cps[start[k] + j], key + used);
            key[used++] = ' ';
            for (j = 0; j < len[k + 1]; ++j) used += utf8_put(cps[start[k + 1] + j], key + used);
            {
                int rank = merge_rank(tok, key, (size_t) used);
                if (rank >= 0 && (best_rank < 0 || rank < best_rank)) {
                    best_rank = rank;
                    best_at = k;
                }
            }
        }
        if (best_rank < 0 || best_at < 0) break;
        /* 从左到右合并所有相同 pair（与参考实现一致的贪心合并） */
        {
            int merged = 0;
            int k2 = 0;
            int w = 0;
            while (k2 < n) {
                if (k2 + 1 < n) {
                    int used = 0;
                    int j;
                    for (j = 0; j < len[k2]; ++j) used += utf8_put(cps[start[k2] + j], key + used);
                    key[used++] = ' ';
                    for (j = 0; j < len[k2 + 1]; ++j) used += utf8_put(cps[start[k2 + 1] + j], key + used);
                    if (merge_rank(tok, key, (size_t) used) == best_rank) {
                        start[w] = start[k2];
                        len[w] = len[k2] + len[k2 + 1];
                        w++;
                        merged = 1;
                        k2 += 2;
                        continue;
                    }
                }
                start[w] = start[k2];
                len[w] = len[k2];
                w++;
                k2 += 1;
            }
            n = w;
            if (!merged) break;
        }
    }

    for (i = 0; i < n && written < max_ids; ++i) {
        int used = 0, j;
        for (j = 0; j < len[i]; ++j) used += utf8_put(cps[start[i] + j], key + used);
        {
            int id = vocab_lookup(tok, key, (size_t) used);
            if (id >= 0) {
                out_ids[written] = id;
                written++;
            } else if (len[i] == 1) {
                /* 没有该 token：诚实跳过，不塞 unk 污染语义 */
                continue;
            } else {
                /* 合并段不在词表：拆成单码点逐个落 token */
                int m;
                for (m = 0; m < len[i] && written < max_ids; ++m) {
                    int u2 = utf8_put(cps[start[i] + m], key);
                    int single = vocab_lookup(tok, key, (size_t) u2);
                    if (single >= 0) {
                        out_ids[written] = single;
                        written++;
                    }
                }
            }
        }
    }
    free(cps);
    free(start);
    free(len);
    return written;
}

/* ------------------------------------------------------------------ SentencePiece（Gemma）

 * Gemma 词表来自 SentencePiece：空格写作 U+2581（▁），没有 merges 表。
 * 这里用「贪心最长匹配」做确定性切分（与 SP 的 unigram 在绝大多数中文/英文上一致），
 * 未命中时退回 <0xXX> 字节 token；仍不命中就跳过该字节，绝不编造 token id。
 */
static int spm_encode(const sl_tokenizer *tok, const char *text, int *out_ids, int max_ids) {
    size_t len = strlen(text);
    char *buf;
    size_t cap = len * 3 + 8;
    size_t blen = 0;
    size_t pos;
    int written = 0;
    if (len == 0) return 0;
    buf = (char *) malloc(cap);
    if (buf == NULL) return 0;
    /* 句首补 ▁，内部空格同样替换成 ▁（SentencePiece 标准预处理） */
    buf[blen++] = (char) 0xE2;
    buf[blen++] = (char) 0x96;
    buf[blen++] = (char) 0x81;
    for (pos = 0; pos < len; ++pos) {
        unsigned char c = (unsigned char) text[pos];
        if (c == ' ') {
            if (blen + 3 >= cap) break;
            buf[blen++] = (char) 0xE2;
            buf[blen++] = (char) 0x96;
            buf[blen++] = (char) 0x81;
        } else {
            if (blen + 1 >= cap) break;
            buf[blen++] = (char) c;
        }
    }
    pos = 0;
    while (pos < blen && written < max_ids) {
        size_t max_len = blen - pos;
        size_t try_len;
        int hit = -1;
        if (max_len > 32) max_len = 32;
        for (try_len = max_len; try_len >= 1; --try_len) {
            size_t end = pos + try_len;
            if (end < blen) {
                unsigned char next = (unsigned char) buf[end];
                if (next >= 0x80 && next <= 0xBF) continue; /* 不能切在多字节字符中间 */
            }
            hit = vocab_lookup(tok, buf + pos, try_len);
            if (hit >= 0) {
                out_ids[written++] = hit;
                pos = end;
                break;
            }
        }
        if (hit >= 0) continue;
        {
            /* 字节回退 token：<0xXX> */
            char piece[8];
            int n = snprintf(piece, sizeof(piece), "<0x%02X>", (unsigned char) buf[pos]);
            int id = (n > 0) ? vocab_lookup(tok, piece, (size_t) n) : -1;
            if (id >= 0) out_ids[written++] = id;
            pos += 1;
        }
    }
    free(buf);
    return written;
}

int sl_tok_lookup(const sl_tokenizer *tok, const char *text) {
    size_t n;
    if (tok == NULL || !tok->ready || text == NULL) return -1;
    n = strlen(text);
    if (n == 0) return -1;
    return vocab_lookup(tok, text, n);
}

int sl_tok_encode(const sl_tokenizer *tok, const char *text, int *out_ids, int max_ids) {
    sl_char *chars = NULL;
    int n, i = 0, written = 0;
    if (tok == NULL || !tok->ready || text == NULL || out_ids == NULL || max_ids <= 0) return 0;
    if (tok->model != NULL && tok->model->spm) {
        return spm_encode(tok, text, out_ids, max_ids);
    }
    n = decode_chars(text, (int) strlen(text), &chars);
    if (n <= 0) {
        free(chars);
        return 0;
    }
    while (i < n && written < max_ids) {
        int start_cp = i;
        int k;
        /* Qwen ChatML 控制符：整段命中优先，避免被 BPE 切碎后失去语义 */
        {
            static const char *const specials[] = {
                "<|im_start|>", "<|im_end|>", "<|endoftext|>", "<|endofprompt|>", "<|end|>"
            };
            const char *rest = text + chars[i].start;
            size_t rl = strlen(rest);
            int si;
            int hit = 0;
            for (si = 0; si < 5 && !hit; ++si) {
                size_t sl = strlen(specials[si]);
                if (rl >= sl && memcmp(rest, specials[si], sl) == 0) {
                    int id = vocab_lookup(tok, specials[si], sl);
                    if (id >= 0) {
                        int limit = chars[i].start + (int) sl;
                        out_ids[written] = id;
                        written++;
                        while (i < n && chars[i].start < limit) i++;
                        hit = 1;
                    }
                }
            }
            if (hit) continue;
        }
        if (is_space_cp(chars[i].cp)) {
            int j = i;
            while (j < n && is_space_cp(chars[j].cp)) j++;
            if (j - i == 1 && j < n) {
                i = j; /* 单空格并入后一个词 */
            } else {
                int b0 = chars[i].start;
                int b1 = chars[j - 1].start + chars[j - 1].len;
                written += bpe_piece(tok, text + b0, b1 - b0, out_ids + written, max_ids - written);
                i = j;
                continue;
            }
        }
        k = i;
        if (k < n && is_letter_cp(chars[k].cp)) {
            while (k < n && is_letter_cp(chars[k].cp)) k++;
        } else if (k < n && is_digit_cp(chars[k].cp)) {
            k = k + 1;
        } else if (k < n && is_punct_cp(chars[k].cp)) {
            while (k < n && is_punct_cp(chars[k].cp)) k++;
        } else if (k < n && is_wide_cp(chars[k].cp)) {
            int cap = 32;
            k = k + 1;
            while (k < n && k - i < cap && is_wide_cp(chars[k].cp)) k++;
        } else {
            k = k + 1;
        }
        if (k <= i) k = i + 1;
        {
            int b0 = chars[start_cp].start;
            int b1 = chars[k - 1].start + chars[k - 1].len;
            written += bpe_piece(tok, text + b0, b1 - b0, out_ids + written, max_ids - written);
        }
        i = k;
    }
    free(chars);
    return written;
}

/* ------------------------------------------------------------------ 解码 */

int sl_tok_piece(const sl_tokenizer *tok, int id, char *out, size_t out_size) {
    sl_str t;
    int written = 0;
    size_t i = 0;
    if (tok == NULL || !tok->ready || out == NULL || out_size == 0) return 0;
    if (id < 0 || (size_t) id >= tok->model->n_tokens) return 0;
    t = tok->model->tokens[id];
    while (i < (size_t) t.len) {
        unsigned char c = (unsigned char) t.ptr[i];
        uint32_t cp;
        int len = 1;
        if (c < 0x80) {
            cp = c;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < (size_t) t.len) {
            cp = ((uint32_t) (c & 0x1F) << 6) | ((uint32_t) t.ptr[i + 1] & 0x3F);
            len = 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < (size_t) t.len) {
            cp = ((uint32_t) (c & 0x0F) << 12) | (((uint32_t) t.ptr[i + 1] & 0x3F) << 6) |
                 ((uint32_t) t.ptr[i + 2] & 0x3F);
            len = 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < (size_t) t.len) {
            cp = ((uint32_t) (c & 0x07) << 18) | (((uint32_t) t.ptr[i + 1] & 0x3F) << 12) |
                 (((uint32_t) t.ptr[i + 2] & 0x3F) << 6) | ((uint32_t) t.ptr[i + 3] & 0x3F);
            len = 4;
        } else {
            cp = c;
        }
        i += (size_t) len;
        if (tok->model != NULL && tok->model->spm) {
            /* SentencePiece：▁(U+2581) 还原成空格，其余码点原样输出 */
            if (cp == 0x2581u) {
                if ((size_t) written < out_size) out[written++] = ' ';
            } else if (cp < 0x80u) {
                if ((size_t) written < out_size) out[written++] = (char) cp;
            } else if (cp < 0x800u) {
                if ((size_t) written + 2 <= out_size) {
                    out[written++] = (char) (0xC0 | (cp >> 6));
                    out[written++] = (char) (0x80 | (cp & 0x3F));
                }
            } else if (cp < 0x10000u) {
                if ((size_t) written + 3 <= out_size) {
                    out[written++] = (char) (0xE0 | (cp >> 12));
                    out[written++] = (char) (0x80 | ((cp >> 6) & 0x3F));
                    out[written++] = (char) (0x80 | (cp & 0x3F));
                }
            } else if ((size_t) written + 4 <= out_size) {
                out[written++] = (char) (0xF0 | (cp >> 18));
                out[written++] = (char) (0x80 | ((cp >> 12) & 0x3F));
                out[written++] = (char) (0x80 | ((cp >> 6) & 0x3F));
                out[written++] = (char) (0x80 | (cp & 0x3F));
            }
            continue;
        }
        if (cp < 0x400u) {
            int b = tok->byte_of_cp[cp];
            if (b >= 0 && (size_t) written < out_size) {
                out[written] = (char) b;
                written++;
            }
        }
    }
    return written;
}
