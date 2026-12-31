#define _POSIX_C_SOURCE 200809L

/* 端侧原生推理桥 · JNI 层（libshadow_llama，纯 C11，零第三方库）
 *
 * 导出：
 *  · nativeProbe()              —— 内核能力探针（DECODER_READY / KERNEL_NOT_COMPILED）
 *  · nativeInspectGguf(path)    —— 真实解析 GGUF 头（魔数/版本/张量数/架构）
 *  · nativeDescribeWeights(path)—— 打开权重并返回真实配置（层数/维度/词表/上下文）
 *  · nativeGenerateStream(path, prompt, maxTokens, sink) —— 逐段流式中文生成
 *  · nativeGenerate(prompt, n)  —— 旧签名：没有权重路径时诚实报错，不产出假文本
 *
 * 铁律：任何失败都返回 "ERR|原因"，绝不返回空串或编造文本冒充回答。
 */
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "gguf_meta.h"
#include "qwen_decode.h"

#ifndef SHADOW_DECODER_KERNEL
#define SHADOW_DECODER_KERNEL 0
#endif

#define SHADOW_MAX_META_BYTES (8ull * 1024ull * 1024ull)
#define SHADOW_FINAL_MAX (64 * 1024)

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static sl_session *g_session = NULL;
static char g_session_path[512];
static volatile int g_abort = 0;

static int cancel_requested(void *user) {
    (void) user;
    return g_abort;
}

static long now_ms(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (long) ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

static int copy_jstring(JNIEnv *env, jstring value, char *out, size_t out_size) {
    const char *raw;
    if (value == NULL || out == NULL || out_size == 0) return 0;
    raw = (*env)->GetStringUTFChars(env, value, NULL);
    if (raw == NULL) return 0;
    snprintf(out, out_size, "%s", raw);
    (*env)->ReleaseStringUTFChars(env, value, raw);
    return 1;
}

/* UTF-8 → UTF-16：NewStringUTF 只接受修改版 UTF-8，中文/emoji 走 NewString 才不乱码。 */
static jstring to_jstring_utf8(JNIEnv *env, const char *text, int len) {
    jchar stack_buf[1024];
    jchar *wbuf = stack_buf;
    jsize wlen = 0;
    int i = 0;
    jstring result;

    if (text == NULL) return (*env)->NewString(env, NULL, 0);
    if (len < 0) len = (int) strlen(text);
    if (len * 2 + 2 > (int) (sizeof(stack_buf) / sizeof(stack_buf[0]))) {
        wbuf = (jchar *) malloc(sizeof(jchar) * (size_t) (len * 2 + 2));
        if (wbuf == NULL) return NULL;
    }
    while (i < len) {
        unsigned char c = (unsigned char) text[i];
        uint32_t cp;
        int need;
        if (c < 0x80) {
            cp = c;
            need = 1;
        } else if ((c & 0xE0) == 0xC0) {
            cp = (uint32_t) (c & 0x1F);
            need = 2;
        } else if ((c & 0xF0) == 0xE0) {
            cp = (uint32_t) (c & 0x0F);
            need = 3;
        } else if ((c & 0xF8) == 0xF0) {
            cp = (uint32_t) (c & 0x07);
            need = 4;
        } else {
            cp = 0xFFFDu;
            need = 1;
        }
        if (i + need > len) break;
        {
            int k;
            for (k = 1; k < need; ++k) cp = (cp << 6) | ((uint32_t) text[i + k] & 0x3F);
        }
        i += need;
        if (cp >= 0x10000u) {
            cp -= 0x10000u;
            wbuf[wlen++] = (jchar) (0xD800 + (cp >> 10));
            wbuf[wlen++] = (jchar) (0xDC00 + (cp & 0x3FF));
        } else {
            wbuf[wlen++] = (jchar) cp;
        }
    }
    result = (*env)->NewString(env, wbuf, wlen);
    if (wbuf != stack_buf) free(wbuf);
    return result;
}

static jstring to_jstring(JNIEnv *env, const char *text) {
    return to_jstring_utf8(env, text, text == NULL ? 0 : (int) strlen(text));
}

/* 流式回调：把原生解出的文本段推给 Kotlin 的 NativeTokenSink.onDelta。 */
typedef struct {
    JNIEnv *env;
    jobject sink;
    jmethodID mid;
    int failed;
} sink_ctx;

static void sink_emit(sink_ctx *ctx, const char *text, int len) {
    jstring part;
    if (ctx == NULL || ctx->failed || ctx->sink == NULL || ctx->mid == NULL) return;
    part = to_jstring_utf8(ctx->env, text, len);
    if (part == NULL) {
        ctx->failed = 1;
        if ((*ctx->env)->ExceptionCheck(ctx->env)) (*ctx->env)->ExceptionClear(ctx->env);
        return;
    }
    (*ctx->env)->CallVoidMethod(ctx->env, ctx->sink, ctx->mid, part);
    (*ctx->env)->DeleteLocalRef(ctx->env, part);
    if ((*ctx->env)->ExceptionCheck(ctx->env)) {
        (*ctx->env)->ExceptionClear(ctx->env);
        ctx->failed = 1;
    }
}

/* 组合回调：一份写全文缓冲（返回给 Kotlin 落库），一份推流（界面逐字显示）。 */
typedef struct {
    char *buf;
    int len;
    int cap;
    sink_ctx *sink;
} collector;

static void collect_cb(void *user, const char *text, int len) {
    collector *c = (collector *) user;
    if (c == NULL) return;
    if (len > 0 && c->len + len < c->cap - 1) {
        memcpy(c->buf + c->len, text, (size_t) len);
        c->len += len;
        c->buf[c->len] = '\0';
    }
    sink_emit(c->sink, text, len);
}

JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeProbe(JNIEnv *env, jobject self) {
    (void) self;
#if SHADOW_DECODER_KERNEL
    return to_jstring(env,
                      "DECODER_READY|gguf=v3|forward=qwen2-gqa|dequant=q4_k,q4_0,f16,q5_k,q6_k,q4_1,q5_0,q5_1,q8_0,f32");
#else
    return to_jstring(env, "KERNEL_NOT_COMPILED|gguf-meta=2|decoder=none");
#endif
}

JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeInspectGguf(JNIEnv *env, jobject self,
                                                                    jstring path) {
    char file[512];
    char out[512];
    shadow_gguf_info info;
    (void) self;
    if (!copy_jstring(env, path, file, sizeof(file))) return to_jstring(env, "ERR|权重路径为空");
    info = shadow_gguf_read(file, SHADOW_MAX_META_BYTES);
    shadow_gguf_describe(&info, out, sizeof(out));
    return to_jstring(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeDescribeWeights(JNIEnv *env, jobject self,
                                                                        jstring path) {
    char file[512];
    char err[SL_ERR_MAX];
    char info[256];
    char out[320];
    sl_session *s;
    (void) self;
    if (!copy_jstring(env, path, file, sizeof(file))) return to_jstring(env, "ERR|权重路径为空");
#if !SHADOW_DECODER_KERNEL
    return to_jstring(env, "ERR|NATIVE_KERNEL_NOT_COMPILED");
#else
    s = sl_session_open(file, 0, err, sizeof(err));
    if (s == NULL) {
        snprintf(out, sizeof(out), "ERR|%s", err[0] ? err : "会话创建失败");
        return to_jstring(env, out);
    }
    sl_session_info(s, info, sizeof(info));
    sl_session_close(s);
    snprintf(out, sizeof(out), "OK|%s", info);
    return to_jstring(env, out);
#endif
}

static jstring do_generate_stream(JNIEnv *env, const char *source_key, const char *file,
                                  int use_fd, int fd, int64_t off, int64_t len,
                                  jstring prompt, jint max_tokens, jobject sink) {
    char text[8192];
    char err[SL_ERR_MAX];
    char *out;
    char header[96];
    char *merged;
    int hn;
    int n;
    long started;
    long elapsed;
    sl_session *s;
    sink_ctx ctx;
    collector col;
    jstring result;

    if (!copy_jstring(env, prompt, text, sizeof(text))) return to_jstring(env, "ERR|提示为空");
#if !SHADOW_DECODER_KERNEL
    (void) max_tokens;
    (void) sink;
    return to_jstring(env, "ERR|NATIVE_KERNEL_NOT_COMPILED");
#else
    out = (char *) calloc(1, SHADOW_FINAL_MAX);
    if (out == NULL) return to_jstring(env, "ERR|输出缓冲分配失败");
    memset(&ctx, 0, sizeof(ctx));
    if (sink != NULL) {
        jclass cls;
        ctx.env = env;
        ctx.sink = sink;
        cls = (*env)->GetObjectClass(env, sink);
        if (cls != NULL) {
            ctx.mid = (*env)->GetMethodID(env, cls, "onDelta", "(Ljava/lang/String;)V");
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                ctx.mid = NULL;
            }
            (*env)->DeleteLocalRef(env, cls);
        }
    }

    pthread_mutex_lock(&g_lock);
    if (g_session == NULL || strcmp(g_session_path, source_key) != 0) {
        if (g_session != NULL) sl_session_close(g_session);
        g_session = NULL;
        g_session_path[0] = '\0';
        err[0] = '\0';
        if (use_fd) {
            g_session = sl_session_open_fd(fd, off, len, 0, err, sizeof(err));
        } else {
            g_session = sl_session_open(file, 0, err, sizeof(err));
        }
        if (g_session != NULL) snprintf(g_session_path, sizeof(g_session_path), "%s", source_key);
    }
    s = g_session;
    if (s == NULL) {
        pthread_mutex_unlock(&g_lock);
        free(out);
        snprintf(header, sizeof(header), "ERR|%s", err[0] ? err : "权重加载失败");
        return to_jstring(env, header);
    }
    col.buf = out;
    col.len = 0;
    col.cap = SHADOW_FINAL_MAX;
    col.sink = &ctx;
    started = now_ms();
    err[0] = '\0';
    g_abort = 0;
    n = sl_session_generate(s, text, (int) max_tokens, collect_cb, &col, cancel_requested, NULL, err,
                            sizeof(err));
    elapsed = now_ms() - started;
    pthread_mutex_unlock(&g_lock);

    if (n < 0) {
        free(out);
        snprintf(header, sizeof(header), "ERR|%s", err[0] ? err : "生成失败");
        return to_jstring(env, header);
    }
    hn = snprintf(header, sizeof(header), "OK|ms=%ld|tok=%d|", elapsed, n);
    merged = (char *) malloc((size_t) hn + (size_t) col.len + 1);
    if (merged == NULL) {
        free(out);
        return to_jstring(env, "ERR|结果拼接失败");
    }
    memcpy(merged, header, (size_t) hn);
    memcpy(merged + hn, out, (size_t) col.len);
    merged[hn + col.len] = '\0';
    free(out);
    result = to_jstring_utf8(env, merged, hn + col.len);
    free(merged);
    return result;
#endif
}

JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeGenerateStream(JNIEnv *env, jobject self,
                                                                        jstring path,
                                                                        jstring prompt,
                                                                        jint max_tokens,
                                                                        jobject sink) {
    char file[512];
    (void) self;
    if (!copy_jstring(env, path, file, sizeof(file))) return to_jstring(env, "ERR|权重路径为空");
    return do_generate_stream(env, file, file, 0, -1, 0, 0, prompt, max_tokens, sink);
}

/* APK 内未压缩 GGUF 资产：直接对 AssetFileDescriptor 的 [offset, offset+length) mmap，
 * 不复制到私有目录、不占双份存储；会话按区间缓存，后续 token 不再重复解析头部。 */
JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeGenerateStreamFd(JNIEnv *env, jobject self,
                                                                          jint fd, jlong offset,
                                                                          jlong length,
                                                                          jstring prompt,
                                                                          jint max_tokens,
                                                                          jobject sink) {
    char key[96];
    (void) self;
    if (fd < 0 || length <= 0) return to_jstring(env, "ERR|资产权重描述符无效");
    snprintf(key, sizeof(key), "asset:%lld:%lld", (long long) offset, (long long) length);
    return do_generate_stream(env, key, NULL, 1, (int) fd, (int64_t) offset, (int64_t) length,
                              prompt, max_tokens, sink);
}

JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeDescribeWeightsFd(JNIEnv *env, jobject self,
                                                                          jint fd, jlong offset,
                                                                          jlong length) {
    char err[SL_ERR_MAX];
    char info[256];
    char out[320];
    sl_session *s;
    (void) self;
    if (fd < 0 || length <= 0) return to_jstring(env, "ERR|资产权重描述符无效");
#if !SHADOW_DECODER_KERNEL
    return to_jstring(env, "ERR|NATIVE_KERNEL_NOT_COMPILED");
#else
    err[0] = '\0';
    s = sl_session_open_fd((int) fd, (int64_t) offset, (int64_t) length, 0, err, sizeof(err));
    if (s == NULL) {
        snprintf(out, sizeof(out), "ERR|%s", err[0] ? err : "会话创建失败");
        return to_jstring(env, out);
    }
    sl_session_info(s, info, sizeof(info));
    sl_session_close(s);
    snprintf(out, sizeof(out), "OK|%s", info);
    return to_jstring(env, out);
#endif
}

JNIEXPORT void JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeAbort(JNIEnv *env, jobject self) {
    (void) env;
    (void) self;
    g_abort = 1;
}

/* 8 GB 运存保护：系统低内存/切后台时立刻释放会话（KV cache 与临时缓冲），权重 mmap 也随之解除。
 * 下次生成按需重新 mmap 打开，不常驻、不 OOM。返回是否真的释放了一个活动会话。 */
JNIEXPORT jboolean JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeReleaseSession(JNIEnv *env, jobject self) {
    jboolean released = JNI_FALSE;
    (void) env;
    (void) self;
    g_abort = 1;
    pthread_mutex_lock(&g_lock);
    if (g_session != NULL) {
        sl_session_close(g_session);
        g_session = NULL;
        g_session_path[0] = '\0';
        released = JNI_TRUE;
    }
    pthread_mutex_unlock(&g_lock);
    return released;
}

JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_dialog_NativeBrainKernel_nativeGenerate(JNIEnv *env, jobject self,
                                                                 jstring prompt, jint max_tokens) {
    (void) self;
    (void) prompt;
    (void) max_tokens;
#if SHADOW_DECODER_KERNEL
    return to_jstring(env, "ERR|WEIGHTS_PATH_REQUIRED|请用 nativeGenerateStream 指定权重路径");
#else
    return to_jstring(env, "ERR|NATIVE_KERNEL_NOT_COMPILED");
#endif
}
