/*
 * QuickJS 求值核心（无 JNI 依赖，可在桌面直接编译验证）。
 *
 * 设计：每次求值新建 runtime + context，做完即释放——
 * 沙箱里的脚本互不共享全局状态，一个脚本把引擎搞崩也不污染下一次。
 * 超时靠 JS_SetInterruptHandler 在每个字节码边界检查 deadline，内存靠 JS_SetMemoryLimit 硬兜。
 * 事件循环：内置 setTimeout / setInterval / clearTimeout / clearInterval，
 * 求值后泵 Promise 微任务（JS_ExecutePendingJob），所以 await / then / 定时器回调都能真跑完。
 * 明确边界：没有 DOM、没有 fetch/XHR、没有 ES module 解析器，这些都如实报 undefined。
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "quickjs.h"
#include "shadow_qjs_core.h"

#define MAX_TIMERS 32
#define MAX_MICROTASKS 20000

typedef struct {
    char *data;
    size_t len;
    size_t cap;
} OutBuf;

typedef struct {
    JSValue fn;
    int64_t due_ms;
    int interval_ms;
    int active;
    int id;
} ShadowTimer;

typedef struct {
    int64_t deadline_ms;
    JSRuntime *rt;
    OutBuf *out;
    ShadowTimer timers[MAX_TIMERS];
    int next_id;
    ShadowHostCall host;   /* 脚本 API 宿主回调；NULL=未接入 */
    void *host_ud;
} ShadowCtx;

static void out_init(OutBuf *b) {
    b->cap = 1024;
    b->data = (char *) malloc(b->cap);
    b->len = 0;
    if (b->data) b->data[0] = '\0';
}

static void out_append(OutBuf *b, const char *s, size_t n) {
    if (!b->data || !s || n == 0) return;
    if (b->len + n + 1 > b->cap) {
        size_t next = b->cap;
        while (next < b->len + n + 1) next *= 2;
        char *p = (char *) realloc(b->data, next);
        if (!p) return;
        b->data = p;
        b->cap = next;
    }
    memcpy(b->data + b->len, s, n);
    b->len += n;
    b->data[b->len] = '\0';
}

static int64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t) ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static int qjs_interrupt(JSRuntime *rt, void *opaque) {
    (void) rt;
    ShadowCtx *c = (ShadowCtx *) opaque;
    if (c->deadline_ms <= 0) return 0;
    return now_ms() > c->deadline_ms;
}

static JSValue js_log(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void) this_val;
    ShadowCtx *c = (ShadowCtx *) JS_GetContextOpaque(ctx);
    if (!c || !c->out) return JS_UNDEFINED;
    OutBuf *buf = c->out;
    for (int i = 0; i < argc; i++) {
        size_t n = 0;
        const char *s = JS_ToCStringLen(ctx, &n, argv[i]);
        if (!s) continue;
        if (i > 0) out_append(buf, " ", 1);
        out_append(buf, s, n);
        JS_FreeCString(ctx, s);
    }
    out_append(buf, "\n", 1);
    return JS_UNDEFINED;
}

static ShadowCtx *ctx_of(JSContext *ctx) {
    return (ShadowCtx *) JS_GetContextOpaque(ctx);
}

static JSValue js_set_timer(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv, int repeat) {
    (void) this_val;
    ShadowCtx *c = ctx_of(ctx);
    if (!c || argc < 1) return JS_NewInt32(ctx, -1);
    int32_t delay = 0;
    if (argc >= 2) JS_ToInt32(ctx, &delay, argv[1]);
    if (delay < 0) delay = 0;
    if (delay > 60000) delay = 60000;
    for (int i = 0; i < MAX_TIMERS; i++) {
        if (c->timers[i].active) continue;
        c->timers[i].active = 1;
        c->timers[i].id = ++c->next_id;
        c->timers[i].fn = JS_DupValue(ctx, argv[0]);
        c->timers[i].due_ms = now_ms() + delay;
        c->timers[i].interval_ms = repeat ? (delay > 0 ? delay : 1) : 0;
        return JS_NewInt32(ctx, c->timers[i].id);
    }
    out_append(c->out, "⚠️ 定时器已满（上限 32），新的 setTimeout 被忽略\n",
               strlen("⚠️ 定时器已满（上限 32），新的 setTimeout 被忽略\n"));
    return JS_NewInt32(ctx, -1);
}

static JSValue js_set_timeout(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    return js_set_timer(ctx, this_val, argc, argv, 0);
}

static JSValue js_set_interval(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    return js_set_timer(ctx, this_val, argc, argv, 1);
}

static JSValue js_clear_timer(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void) this_val;
    ShadowCtx *c = ctx_of(ctx);
    if (!c || argc < 1) return JS_UNDEFINED;
    int32_t id = -1;
    JS_ToInt32(ctx, &id, argv[0]);
    for (int i = 0; i < MAX_TIMERS; i++) {
        if (c->timers[i].active && c->timers[i].id == id) {
            JS_FreeValue(ctx, c->timers[i].fn);
            c->timers[i].active = 0;
            break;
        }
    }
    return JS_UNDEFINED;
}

/* 脚本 API 桥：JS 侧 __shadowNative(name, argsJson) → 宿主同步执行 → JSON 文本回传 */
static JSValue js_shadow_native(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void) this_val;
    ShadowCtx *c = ctx_of(ctx);
    if (!c || !c->host) return JS_ThrowInternalError(ctx, "脚本 API 宿主未接入");
    if (argc < 1) return JS_ThrowTypeError(ctx, "__shadowNative 缺少 API 名称");
    const char *name = JS_ToCString(ctx, argv[0]);
    if (!name) return JS_EXCEPTION;
    const char *args = (argc >= 2) ? JS_ToCString(ctx, argv[1]) : NULL;
    char *reply = c->host(name, args ? args : "[]", c->host_ud);
    JS_FreeCString(ctx, name);
    if (args) JS_FreeCString(ctx, args);
    if (!reply) return JS_ThrowInternalError(ctx, "脚本 API 宿主调用失败");
    JSValue out = JS_NewString(ctx, reply);
    free(reply);
    return out;
}

/* 回调里抛的异常不能吞掉，否则用户看到"跑完了"其实中间全炸了 */
static void drain_exception(JSContext *ctx, ShadowCtx *c) {
    if (!JS_HasException(ctx)) return;
    JSValue exc = JS_GetException(ctx);
    const char *msg = JS_ToCString(ctx, exc);
    if (msg) {
        out_append(c->out, "⚠️ 未捕获异常：", strlen("⚠️ 未捕获异常："));
        out_append(c->out, msg, strlen(msg));
        out_append(c->out, "\n", 1);
        JS_FreeCString(ctx, msg);
    }
    JS_FreeValue(ctx, exc);
}

static void pump(JSContext *ctx, ShadowCtx *c) {
    int micro = 0;
    for (;;) {
        int64_t now = now_ms();
        if (c->deadline_ms > 0 && now > c->deadline_ms) break;

        int worked = 0;
        for (int i = 0; i < MAX_TIMERS; i++) {
            ShadowTimer *t = &c->timers[i];
            if (!t->active || t->due_ms > now) continue;
            JSValue ret = JS_Call(ctx, t->fn, JS_UNDEFINED, 0, NULL);
            JS_FreeValue(ctx, ret);
            drain_exception(ctx, c);
            worked = 1;
            if (t->interval_ms > 0) {
                t->due_ms = now + t->interval_ms;
            } else {
                JS_FreeValue(ctx, t->fn);
                t->active = 0;
            }
        }

        JSContext *job_ctx = NULL;
        while (micro < MAX_MICROTASKS && JS_ExecutePendingJob(c->rt, &job_ctx) > 0) {
            micro++;
            worked = 1;
            if (job_ctx) drain_exception(job_ctx, c);
        }

        if (!worked) {
            int waiting = 0;
            for (int i = 0; i < MAX_TIMERS; i++) {
                if (c->timers[i].active) {
                    waiting = 1;
                    break;
                }
            }
            if (!waiting) break;
            usleep(3000);
        }
    }
    if (micro >= MAX_MICROTASKS) {
        const char *msg = "⚠️ 微任务过多，已强制停止（疑似死循环 Promise）\n";
        out_append(c->out, msg, strlen(msg));
    }
}

/* 判断是不是 thenable（Promise 或类 Promise 对象） */
static int is_thenable(JSContext *ctx, JSValueConst v) {
    if (!JS_IsObject(v)) return 0;
    JSValue then = JS_GetPropertyStr(ctx, v, "then");
    int yes = JS_IsFunction(ctx, then);
    JS_FreeValue(ctx, then);
    return yes;
}

static void clear_timers(JSContext *ctx, ShadowCtx *c) {    for (int i = 0; i < MAX_TIMERS; i++) {
        if (c->timers[i].active) {
            JS_FreeValue(ctx, c->timers[i].fn);
            c->timers[i].active = 0;
        }
    }
}

const char *shadow_qjs_version(void) {
    static char buf[64];
    snprintf(buf, sizeof(buf), "%d.%d.%d", QJS_VERSION_MAJOR, QJS_VERSION_MINOR, QJS_VERSION_PATCH);
    return buf;
}

void shadow_qjs_eval_host(const char *code, int timeout_ms, int memory_kb,
                          ShadowHostCall host, void *host_ud, ShadowEval *result) {
    memset(result, 0, sizeof(*result));
    if (!code) {
        result->error = strdup("空脚本");
        return;
    }

    int64_t started = now_ms();
    ShadowCtx shadow;
    memset(&shadow, 0, sizeof(shadow));
    OutBuf out;
    out_init(&out);
    shadow.out = &out;
    shadow.deadline_ms = started + (timeout_ms > 0 ? timeout_ms : 2500);
    shadow.host = host;
    shadow.host_ud = host_ud;

    JSRuntime *rt = JS_NewRuntime();
    JSContext *ctx = NULL;
    char *errbuf = NULL;
    int ok = 0;

    if (!rt) {
        errbuf = strdup("QuickJS runtime 创建失败");
        goto done;
    }
    shadow.rt = rt;
    JS_SetMemoryLimit(rt, (size_t) (memory_kb > 0 ? memory_kb : 32768) * 1024);
    JS_SetMaxStackSize(rt, 512 * 1024);
    JS_SetInterruptHandler(rt, qjs_interrupt, &shadow);

    ctx = JS_NewContext(rt);
    if (!ctx) {
        errbuf = strdup("QuickJS context 创建失败");
        goto done;
    }
    JS_SetContextOpaque(ctx, &shadow);

    JSValue global = JS_GetGlobalObject(ctx);
    JS_SetPropertyStr(ctx, global, "__shadowLog", JS_NewCFunction(ctx, js_log, "log", 1));
    JS_SetPropertyStr(ctx, global, "print", JS_NewCFunction(ctx, js_log, "print", 1));
    JS_SetPropertyStr(ctx, global, "setTimeout", JS_NewCFunction(ctx, js_set_timeout, "setTimeout", 2));
    JS_SetPropertyStr(ctx, global, "setInterval", JS_NewCFunction(ctx, js_set_interval, "setInterval", 2));
    JS_SetPropertyStr(ctx, global, "clearTimeout", JS_NewCFunction(ctx, js_clear_timer, "clearTimeout", 1));
    JS_SetPropertyStr(ctx, global, "clearInterval", JS_NewCFunction(ctx, js_clear_timer, "clearInterval", 1));
    if (host) {
        JS_SetPropertyStr(ctx, global, "__shadowNative",
                          JS_NewCFunction(ctx, js_shadow_native, "__shadowNative", 2));
    }
    JS_FreeValue(ctx, global);

    static const char *BOOT =
            "var console={log:__shadowLog,info:__shadowLog,warn:__shadowLog,error:__shadowLog,debug:__shadowLog};";
    JSValue boot = JS_Eval(ctx, BOOT, strlen(BOOT), "<shadow-boot>", JS_EVAL_TYPE_GLOBAL);
    JS_FreeValue(ctx, boot);

    JSValue value = JS_Eval(ctx, code, strlen(code), "<shadow>", JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(value)) {
        JSValue exc = JS_GetException(ctx);
        const char *msg = JS_ToCString(ctx, exc);
        errbuf = strdup(msg ? msg : "脚本抛出异常");
        if (msg) JS_FreeCString(ctx, msg);
        JS_FreeValue(ctx, exc);
    } else {
        if (!JS_IsUndefined(value)) {
            if (JS_IsString(value)) {
                const char *msg = JS_ToCString(ctx, value);
                if (msg) {
                    out_append(&out, msg, strlen(msg));
                    JS_FreeCString(ctx, msg);
                }
            } else if (is_thenable(ctx, value)) {
                // 顶层就是 Promise：结果已在微任务里跑完，别再打一个没意义的 "{}"
            } else {
                JSValue json = JS_JSONStringify(ctx, value, JS_UNDEFINED, JS_UNDEFINED);
                const char *msg = JS_ToCString(ctx, (JS_IsException(json) || JS_IsUndefined(json)) ? value : json);
                if (msg) {
                    out_append(&out, msg, strlen(msg));
                    JS_FreeCString(ctx, msg);
                }
                JS_FreeValue(ctx, json);
            }
            out_append(&out, "\n", 1);
        }
        pump(ctx, &shadow);
        ok = 1;
    }
    JS_FreeValue(ctx, value);

done:
    if (ctx) {
        clear_timers(ctx, &shadow);
        JS_FreeContext(ctx);
    }
    if (rt) JS_FreeRuntime(rt);

    result->ok = ok;
    result->elapsed_ms = now_ms() - started;
    result->output = out.data ? out.data : strdup("");
    result->error = errbuf ? errbuf : strdup("");
}

void shadow_qjs_free(ShadowEval *result) {
    if (!result) return;
    free(result->output);
    free(result->error);
    result->output = NULL;
    result->error = NULL;
}

void shadow_qjs_eval(const char *code, int timeout_ms, int memory_kb, ShadowEval *result) {
    shadow_qjs_eval_host(code, timeout_ms, memory_kb, NULL, NULL, result);
}
