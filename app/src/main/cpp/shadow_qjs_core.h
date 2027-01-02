#ifndef SHADOW_QJS_CORE_H
#define SHADOW_QJS_CORE_H

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    int ok;             /* 1=求值成功（含事件循环跑完），0=抛出异常或引擎失败 */
    char *output;       /* console 输出 + 顶层表达式结果，调用方负责 free */
    char *error;        /* 异常文本，无异常时为空串 */
    long long elapsed_ms;
} ShadowEval;

/*
 * 脚本 API 宿主回调：JS 里每次调用 __shadowNative(name, argsJson) 都同步落到这里。
 * 返回值是 malloc 出来的 JSON 文本（形如 {"ok":true,"result":...}），由核心负责 free；
 * 返回 NULL 视为宿主不可用，JS 侧会收到异常。host 传 NULL 时脚本里没有宿主能力。
 */
typedef char *(*ShadowHostCall)(const char *name, const char *args_json, void *ud);

const char *shadow_qjs_version(void);

void shadow_qjs_eval(const char *code, int timeout_ms, int memory_kb, ShadowEval *result);

void shadow_qjs_eval_host(const char *code, int timeout_ms, int memory_kb,
                          ShadowHostCall host, void *host_ud, ShadowEval *result);

void shadow_qjs_free(ShadowEval *result);

#ifdef __cplusplus
}
#endif

#endif
