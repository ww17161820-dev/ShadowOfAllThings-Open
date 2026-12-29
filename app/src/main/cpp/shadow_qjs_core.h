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

const char *shadow_qjs_version(void);

void shadow_qjs_eval(const char *code, int timeout_ms, int memory_kb, ShadowEval *result);

void shadow_qjs_free(ShadowEval *result);

#ifdef __cplusplus
}
#endif

#endif
