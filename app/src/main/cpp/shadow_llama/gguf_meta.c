#include "gguf_meta.h"

#include <stdio.h>
#include <string.h>

#define GGUF_MAGIC 0x46554747u /* "GGUF" 小端 */

/* 元数据类型枚举（GGUF 规范） */
enum {
    T_UINT8 = 0,
    T_INT8 = 1,
    T_UINT16 = 2,
    T_INT16 = 3,
    T_UINT32 = 4,
    T_INT32 = 5,
    T_FLOAT32 = 6,
    T_BOOL = 7,
    T_STRING = 8,
    T_ARRAY = 9,
    T_UINT64 = 10,
    T_INT64 = 11,
    T_FLOAT64 = 12
};

typedef struct {
    FILE *file;
    unsigned long long limit;
    unsigned long long used;
    char error[SHADOW_GGUF_ERROR_MAX];
} reader;

static void reader_fail(reader *r, const char *why) {
    if (r->error[0] == '\0') {
        snprintf(r->error, sizeof(r->error), "%s", why);
    }
}

static int read_raw(reader *r, void *out, size_t bytes) {
    if (r->used + bytes > r->limit) {
        reader_fail(r, "元数据超过上限或文件被截断");
        return 0;
    }
    if (fread(out, 1, bytes, r->file) != bytes) {
        reader_fail(r, "读取不足（文件截断）");
        return 0;
    }
    r->used += bytes;
    return 1;
}

static int read_u32(reader *r, unsigned int *out) { return read_raw(r, out, sizeof(*out)); }

static int read_u64(reader *r, unsigned long long *out) { return read_raw(r, out, sizeof(*out)); }

static int skip_bytes(reader *r, unsigned long long bytes) {
    if (r->used + bytes > r->limit) {
        reader_fail(r, "元数据超过上限或文件被截断");
        return 0;
    }
    if (fseek(r->file, (long)bytes, SEEK_CUR) != 0) {
        reader_fail(r, "定位失败");
        return 0;
    }
    r->used += bytes;
    return 1;
}

/* 读取字符串：只保留前 keep-1 字节，其余丢弃但不占用堆。 */
static int read_string(reader *r, char *out, size_t keep) {
    unsigned long long len = 0;
    unsigned long long i;
    if (!read_u64(r, &len)) return 0;
    if (len > r->limit) {
        reader_fail(r, "字符串长度异常");
        return 0;
    }
    for (i = 0; i < len; ++i) {
        int ch = fgetc(r->file);
        if (ch == EOF) {
            reader_fail(r, "字符串被截断");
            return 0;
        }
        if (out != NULL && keep > 0 && i + 1 < keep) {
            out[i] = (char)ch;
            out[i + 1] = '\0';
        }
    }
    if (out != NULL && keep > 0 && len == 0) out[0] = '\0';
    r->used += len;
    return 1;
}

static int skip_value(reader *r, unsigned int type, char *text_out, size_t text_size, int depth) {
    if (depth > 4) {
        reader_fail(r, "数组嵌套过深");
        return 0;
    }
    switch (type) {
        case T_UINT8:
        case T_INT8:
        case T_BOOL:
            return skip_bytes(r, 1);
        case T_UINT16:
        case T_INT16:
            return skip_bytes(r, 2);
        case T_UINT32:
        case T_INT32:
        case T_FLOAT32:
            return skip_bytes(r, 4);
        case T_UINT64:
        case T_INT64:
        case T_FLOAT64:
            return skip_bytes(r, 8);
        case T_STRING:
            return read_string(r, text_out, text_size);
        case T_ARRAY: {
            unsigned int inner = 0;
            unsigned long long count = 0;
            unsigned long long i;
            if (!read_u32(r, &inner)) return 0;
            if (!read_u64(r, &count)) return 0;
            if (count > (1ull << 22)) {
                reader_fail(r, "数组长度异常");
                return 0;
            }
            for (i = 0; i < count; ++i) {
                if (!skip_value(r, inner, NULL, 0, depth + 1)) return 0;
            }
            return 1;
        }
        default:
            reader_fail(r, "未知元数据类型");
            return 0;
    }
}

shadow_gguf_info shadow_gguf_read(const char *path, unsigned long long max_meta_bytes) {
    shadow_gguf_info info;
    reader rd;
    unsigned int magic = 0;
    unsigned int version = 0;
    unsigned long long tensor_count = 0;
    unsigned long long kv_count = 0;
    unsigned long long i;
    int ok;
    FILE *file;

    memset(&info, 0, sizeof(info));
    if (path == NULL || path[0] == '\0') {
        snprintf(info.error, sizeof(info.error), "权重路径为空");
        return info;
    }
    file = fopen(path, "rb");
    if (file == NULL) {
        snprintf(info.error, sizeof(info.error), "无法打开权重文件");
        return info;
    }
    memset(&rd, 0, sizeof(rd));
    rd.file = file;
    rd.limit = max_meta_bytes;
    ok = 0;
    do {
        if (!read_u32(&rd, &magic)) break;
        if (magic != GGUF_MAGIC) {
            reader_fail(&rd, "魔数不是 GGUF");
            break;
        }
        if (!read_u32(&rd, &version)) break;
        if (version < 2 || version > 3) {
            reader_fail(&rd, "只支持 GGUF v2/v3");
            break;
        }
        if (!read_u64(&rd, &tensor_count)) break;
        if (!read_u64(&rd, &kv_count)) break;
        if (kv_count > 4096) {
            reader_fail(&rd, "元数据条目数异常");
            break;
        }
        ok = 1;
        for (i = 0; i < kv_count; ++i) {
            char key[128];
            unsigned int type = 0;
            char text[SHADOW_GGUF_NAME_MAX];
            key[0] = '\0';
            text[0] = '\0';
            if (!read_string(&rd, key, sizeof(key))) {
                ok = 0;
                break;
            }
            if (!read_u32(&rd, &type)) {
                ok = 0;
                break;
            }
            if (type == T_STRING) {
                if (!read_string(&rd, text, sizeof(text))) {
                    ok = 0;
                    break;
                }
            } else if (!skip_value(&rd, type, text, sizeof(text), 0)) {
                ok = 0;
                break;
            }
            if (strcmp(key, "general.architecture") == 0 && text[0] != '\0') {
                snprintf(info.architecture, sizeof(info.architecture), "%s", text);
            } else if (strcmp(key, "general.name") == 0 && text[0] != '\0') {
                snprintf(info.name, sizeof(info.name), "%s", text);
            }
        }
        if (!ok) break;
        info.valid = 1;
        info.version = version;
        info.tensor_count = tensor_count;
        info.kv_count = kv_count;
    } while (0);
    if (!info.valid && info.error[0] == '\0') {
        snprintf(info.error, sizeof(info.error), "%s", rd.error[0] ? rd.error : "GGUF 解析失败");
    }
    fclose(file);
    return info;
}

void shadow_gguf_describe(const shadow_gguf_info *info, char *out, size_t out_size) {
    if (out == NULL || out_size == 0) return;
    if (info == NULL) {
        snprintf(out, out_size, "ERR|空指针");
        return;
    }
    if (!info->valid) {
        snprintf(out, out_size, "ERR|%s", info->error[0] ? info->error : "GGUF 解析失败");
        return;
    }
    snprintf(out, out_size, "OK|v=%u|tensors=%llu|kv=%llu|arch=%s|name=%s",
             info->version,
             info->tensor_count,
             info->kv_count,
             info->architecture[0] ? info->architecture : "unknown",
             info->name[0] ? info->name : "unknown");
}
