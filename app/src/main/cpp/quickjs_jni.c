/*
 * JNI 薄壳：只做 jstring ↔ C 字符串的搬运，所有求值逻辑在 shadow_qjs_core.c 里，
 * 那份代码可以直接在桌面上编出来跑（见仓库外的手工验证），不用真机就能验算法。
 */
#include <jni.h>
#include <stdlib.h>

#include "shadow_qjs_core.h"

static jstring new_jstring(JNIEnv *env, const char *s) {
    return (*env)->NewStringUTF(env, s ? s : "");
}

JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_script_QuickJsBridge_nativeVersion(JNIEnv *env, jobject thiz) {
    (void) thiz;
    return new_jstring(env, shadow_qjs_version());
}

/* 返回 [ok, output, error, elapsedMs] */
JNIEXPORT jobjectArray JNICALL
Java_com_shadow_allthings_script_QuickJsBridge_nativeEval(
        JNIEnv *env, jobject thiz, jstring jcode, jint timeout_ms, jint memory_kb) {
    (void) thiz;
    if (!jcode) return NULL;
    const char *code = (*env)->GetStringUTFChars(env, jcode, NULL);
    if (!code) return NULL;

    jclass string_class = (*env)->FindClass(env, "java/lang/String");
    jobjectArray result = (*env)->NewObjectArray(env, 4, string_class, NULL);

    ShadowEval eval;
    shadow_qjs_eval(code, timeout_ms, memory_kb, &eval);

    char elapsed_buf[24];
    snprintf(elapsed_buf, sizeof(elapsed_buf), "%lld", eval.elapsed_ms);

    (*env)->SetObjectArrayElement(env, result, 0, new_jstring(env, eval.ok ? "1" : "0"));
    (*env)->SetObjectArrayElement(env, result, 1, new_jstring(env, eval.output ? eval.output : ""));
    (*env)->SetObjectArrayElement(env, result, 2, new_jstring(env, eval.error ? eval.error : ""));
    (*env)->SetObjectArrayElement(env, result, 3, new_jstring(env, elapsed_buf));

    shadow_qjs_free(&eval);
    (*env)->ReleaseStringUTFChars(env, jcode, code);
    return result;
}
